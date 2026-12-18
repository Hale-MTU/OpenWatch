package tech.mmarca.openwatch.devices.huawei

import java.time.Instant
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import tech.mmarca.openwatch.core.presentation.isPermissionFailure
import tech.mmarca.openwatch.data.repository.contract.DeviceRegistry
import tech.mmarca.openwatch.devices.core.DeviceLog
import tech.mmarca.openwatch.devices.core.RadioLeaseBusyException
import tech.mmarca.openwatch.devices.core.RadioLeaseOwner
import tech.mmarca.openwatch.devices.core.sync.DeviceSyncPhase
import tech.mmarca.openwatch.devices.core.sync.DeviceSyncPort
import tech.mmarca.openwatch.devices.core.sync.DeviceSyncProgress
import tech.mmarca.openwatch.devices.core.sync.DeviceSyncResult
import tech.mmarca.openwatch.devices.core.sync.ProgressUnit
import tech.mmarca.openwatch.devices.core.sync.SkippedSeries
import tech.mmarca.openwatch.devices.core.sync.SyncFailure
import tech.mmarca.openwatch.devices.core.sync.SyncTally
import tech.mmarca.openwatch.devices.core.sync.SyncTrigger
import tech.mmarca.openwatch.domain.model.BleSensorDevice
import tech.mmarca.openwatch.healthconnect.HealthConnectSyncDisabledException
import tech.mmarca.openwatch.healthconnect.isHealthConnectRateLimit

/**
 * A band's sync: a session under the key its pairing left, the band's clock set, its battery
 * and what it is read, and what it can do asked again when its software changed
 * ([HuaweiBandCheckIn]), then its data part by part. A Band 11 revokes a session about 25
 * seconds in: a sync that outlasts one goes on in a new session, from where it stopped.
 */
@Singleton
class HuaweiSyncService(
    private val registry: DeviceRegistry,
    private val store: HuaweiStore,
    private val sessions: HuaweiSessions,
    private val day: HuaweiDaySync,
    private val sleep: HuaweiSleepSync,
    private val stress: HuaweiStressSync,
    private val dictionary: HuaweiDictionaryPass,
    private val workouts: HuaweiWorkoutSync,
    private val checkIn: HuaweiBandCheckIn,
    private val now: () -> Instant,
) : DeviceSyncPort {

    @Inject
    constructor(
        registry: DeviceRegistry,
        store: HuaweiStore,
        sessions: HuaweiSessions,
        day: HuaweiDaySync,
        sleep: HuaweiSleepSync,
        stress: HuaweiStressSync,
        dictionary: HuaweiDictionaryPass,
        workouts: HuaweiWorkoutSync,
        checkIn: HuaweiBandCheckIn,
    ) : this(registry, store, sessions, day, sleep, stress, dictionary, workouts, checkIn, Instant::now)

    private val log = DeviceLog("Huawei")

    override fun canSync(device: BleSensorDevice): Boolean = device.integration == HuaweiWatches.INTEGRATION

    override suspend fun sync(
        device: BleSensorDevice,
        trigger: SyncTrigger,
        onProgress: ((DeviceSyncProgress) -> Unit)?,
    ): DeviceSyncResult = try {
        onProgress?.invoke(DeviceSyncProgress(DeviceSyncPhase.HANDSHAKE))
        val tally = Tally()
        var round = 1
        while (!sessions.open(device, RadioLeaseOwner.SYNC) { link -> ranOut(device, link, tally, onProgress, lastRound = round == MAX_ROUNDS) }) {
            round++
        }
        registry.markSynced(device.id, now())
        DeviceSyncResult.Succeeded(written = tally.written, skipped = tally.skipped)
    } catch (error: CancellationException) {
        throw error
    } catch (_: RadioLeaseBusyException) {
        DeviceSyncResult.Failed(SyncFailure.RadioBusy)
    } catch (_: HuaweiNotPairedException) {
        DeviceSyncResult.Failed(PAIR_AGAIN)
    } catch (error: SecurityException) {
        DeviceSyncResult.Failed(permissionFailure(error))
    } catch (error: HuaweiUnreachableException) {
        log.log("sync: band out of reach")
        DeviceSyncResult.Failed(SyncFailure.Unreachable)
    } catch (error: HuaweiBandBusyException) {
        DeviceSyncResult.Failed(SyncFailure.Interrupted)
    } catch (error: HuaweiProtocolException) {
        // A dropped link, a band gone silent, or an answer that does not read: worth another try.
        log.log("sync ended: ${error::class.simpleName}")
        DeviceSyncResult.Failed(SyncFailure.Interrupted)
    } catch (error: Exception) {
        when {
            error.isPermissionFailure() -> DeviceSyncResult.Failed(permissionFailure(error))
            error is HealthConnectSyncDisabledException -> DeviceSyncResult.Failed(SyncFailure.SyncPaused)
            error.isHealthConnectRateLimit() -> DeviceSyncResult.Failed(SyncFailure.RateLimited)
            else -> DeviceSyncResult.Failed(SyncFailure.Unknown(error))
        }
    }

    /** A refused Bluetooth call names the nearby-devices grant; anything else is Health Connect's. */
    private fun permissionFailure(error: Throwable): SyncFailure =
        if (error is SecurityException && error.message?.contains("BLUETOOTH", ignoreCase = true) == true) {
            SyncFailure.BluetoothPermission
        } else {
            SyncFailure.HealthConnectPermission
        }

    /**
     * One round of the sync on [link]: true when it ran to the end, false when the band revoked
     * the session part-way ([HuaweiLink.isRevoked]) and another round, on a new session, goes on
     * from where this one stopped. What each part wrote is kept in [tally] as it ends.
     */
    private suspend fun ranOut(
        device: BleSensorDevice,
        link: HuaweiLink,
        tally: Tally,
        onProgress: ((DeviceSyncProgress) -> Unit)?,
        lastRound: Boolean,
    ): Boolean = try {
        run(device, link, tally, onProgress)
        true
    } catch (error: HuaweiProtocolException) {
        if (!link.isRevoked || lastRound) throw error
        log.log("sync: session revoked part-way, going on in a new one")
        false
    }

    private suspend fun run(device: BleSensorDevice, link: HuaweiLink, tally: Tally, onProgress: ((DeviceSyncProgress) -> Unit)?) {
        checkIn.run(device, link)
        // A band that has the command, or one not asked yet what it has (asked at its pairing, so rarely).
        val capabilities = store.capabilities(device.id)
        if (capabilities.supports(HuaweiFitnessData.SERVICE, HuaweiFitnessData.STEP_COUNT) || !capabilities.hasService(HuaweiFitnessData.SERVICE)) {
            tally += day.sync(device, link) { done, total ->
                onProgress?.invoke(DeviceSyncProgress(DeviceSyncPhase.DOWNLOADING, total = total, done = done, unit = ProgressUnit.PAGES))
            }
        }
        if (sleep.applies(capabilities)) tally += sleep.sync(device, link, capabilities)
        if (stress.applies(capabilities)) stress.sync(device, link)
        tally.skipped += dictionary.sync(device, link, dictionary.classes(capabilities))
        if (workouts.applies(capabilities)) tally += workouts.sync(device, link, capabilities)
    }

    /** What a sync wrote and skipped, over every round. */
    private class Tally {
        val written = mutableMapOf<SyncTally, Int>()
        val skipped = mutableSetOf<SkippedSeries>()

        operator fun plusAssign(outcome: HuaweiDayOutcome) {
            for ((kind, count) in outcome.written) written[kind] = (written[kind] ?: 0) + count
            skipped += outcome.skipped
        }
    }

    private companion object {
        /** Sessions one sync may take: a Band 11 grants each about 25 seconds. */
        const val MAX_ROUNDS = 6
        val PAIR_AGAIN = SyncFailure.Described(R.string.huawei_sync_pair_again)
    }
}
