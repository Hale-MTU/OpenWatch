package tech.mmarca.openwatch.devices.huawei

import java.time.Instant
import java.time.ZoneId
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
import tech.mmarca.openwatch.devices.core.sync.SyncFailure
import tech.mmarca.openwatch.devices.core.sync.SyncTrigger
import tech.mmarca.openwatch.domain.model.BleSensorDevice
import tech.mmarca.openwatch.healthconnect.HealthConnectSyncDisabledException
import tech.mmarca.openwatch.healthconnect.isHealthConnectRateLimit

/**
 * A band's sync: a session under the key its pairing left, the band's clock set, its battery
 * and what it is read, and what it can do asked again when its software changed.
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
    private val now: () -> Instant,
    private val zone: () -> ZoneId,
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
    ) : this(registry, store, sessions, day, sleep, stress, dictionary, workouts, Instant::now, ZoneId::systemDefault)

    private val log = DeviceLog("Huawei")

    override fun canSync(device: BleSensorDevice): Boolean = device.integration == HuaweiWatches.INTEGRATION

    override suspend fun sync(
        device: BleSensorDevice,
        trigger: SyncTrigger,
        onProgress: ((DeviceSyncProgress) -> Unit)?,
    ): DeviceSyncResult = try {
        onProgress?.invoke(DeviceSyncProgress(DeviceSyncPhase.HANDSHAKE))
        sessions.open(device, RadioLeaseOwner.SYNC) { link -> run(device, link, onProgress) }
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

    private suspend fun run(device: BleSensorDevice, link: HuaweiLink, onProgress: ((DeviceSyncProgress) -> Unit)?): DeviceSyncResult {
        val config = HuaweiDeviceConfig(link)
        val at = now()
        config.setClock(at.epochSecond, zone().rules.getOffset(at))
        val battery = config.battery()
        battery.percent?.let { registry.updateBatteryLevel(device.id, it) }
        store.putCharging(device.id, battery.charging)
        val info = config.bandInfo()
        store.putBandInfo(device.id, info)
        if (store.capabilitiesSoftware(device.id) != info.softwareVersion) {
            store.putCapabilities(device.id, config.capabilities(), info.softwareVersion)
            log.log("capabilities asked again for new software")
        }
        // A band that has the command, or one not asked yet what it has (asked at its pairing, so rarely).
        val capabilities = store.capabilities(device.id)
        val dayData = if (capabilities.supports(HuaweiFitnessData.SERVICE, HuaweiFitnessData.STEP_COUNT) || !capabilities.hasService(HuaweiFitnessData.SERVICE)) {
            day.sync(device, link) { done, total ->
                onProgress?.invoke(DeviceSyncProgress(DeviceSyncPhase.DOWNLOADING, total = total, done = done, unit = ProgressUnit.PAGES))
            }
        } else {
            HuaweiDayOutcome(emptyMap(), emptySet())
        }
        val nights = if (sleep.applies(capabilities)) sleep.sync(device, link, capabilities) else HuaweiDayOutcome(emptyMap(), emptySet())
        if (stress.applies(capabilities)) stress.sync(device, link)
        val series = dictionary.sync(device, link, dictionary.classes(capabilities))
        val recorded = if (workouts.applies(capabilities)) workouts.sync(device, link, capabilities) else HuaweiDayOutcome(emptyMap(), emptySet())
        registry.markSynced(device.id, now())
        return DeviceSyncResult.Succeeded(
            written = dayData.written + nights.written + recorded.written,
            skipped = dayData.skipped + nights.skipped + series + recorded.skipped,
        )
    }

    private companion object {
        val PAIR_AGAIN = SyncFailure.Described(R.string.huawei_sync_pair_again)
    }
}
