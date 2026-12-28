package tech.mmarca.openwatch.devices.fitbit

import java.time.Instant
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import tech.mmarca.openwatch.data.repository.contract.DeviceRegistry
import tech.mmarca.openwatch.devices.core.RadioLeaseBusyException
import tech.mmarca.openwatch.devices.core.RadioLeaseOwner
import tech.mmarca.openwatch.devices.core.ble.GattLinkException
import tech.mmarca.openwatch.devices.core.measure.MeasurementOutcome
import tech.mmarca.openwatch.devices.core.sync.DeviceSyncPhase
import tech.mmarca.openwatch.devices.core.sync.DeviceSyncPort
import tech.mmarca.openwatch.devices.core.sync.DeviceSyncProgress
import tech.mmarca.openwatch.devices.core.sync.DeviceSyncResult
import tech.mmarca.openwatch.devices.core.sync.HealthSeries
import tech.mmarca.openwatch.devices.core.sync.SkipReason
import tech.mmarca.openwatch.devices.core.sync.SkippedSeries
import tech.mmarca.openwatch.devices.core.sync.SyncFailure
import tech.mmarca.openwatch.devices.core.sync.SyncTally
import tech.mmarca.openwatch.devices.core.sync.SyncTrigger
import tech.mmarca.openwatch.domain.model.BleSensorDevice

/**
 * A tracker's sync: its battery and firmware, the steps, the distance and the calories it counted
 * since the sync before, and its heart rate now, handed on ([FitbitReadings]). What a tracker
 * records over the day (sleep, its heart rate minute by minute, workouts) it hands over in a form
 * only its vendor's servers read; the [FitbitRecorder] asks it as it goes instead. Of a tracker
 * recorded so, a sync also estimates last night ([FitbitNights]).
 */
@Singleton
class FitbitSyncService(
    private val registry: DeviceRegistry,
    private val sessions: FitbitSessions,
    private val readings: FitbitReadings,
    private val nights: FitbitNights,
    private val now: () -> Instant,
) : DeviceSyncPort {

    @Inject
    constructor(registry: DeviceRegistry, sessions: FitbitSessions, readings: FitbitReadings, nights: FitbitNights) :
        this(registry, sessions, readings, nights, Instant::now)

    override fun canSync(device: BleSensorDevice): Boolean = device.integration == FitbitTrackers.INTEGRATION

    override suspend fun sync(
        device: BleSensorDevice,
        trigger: SyncTrigger,
        onProgress: ((DeviceSyncProgress) -> Unit)?,
    ): DeviceSyncResult {
        onProgress?.invoke(DeviceSyncProgress(DeviceSyncPhase.HANDSHAKE))
        return try {
            val (activity, at) = sessions.use(device, RadioLeaseOwner.SYNC) { session ->
                onProgress?.invoke(DeviceSyncProgress(DeviceSyncPhase.DOWNLOADING))
                sessions.readInfo(device.id, session)
                activity(device.id, session) to now()
            }
            keep(device, activity, at)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            FitbitLog.log("sync ended: ${error::class.simpleName}")
            DeviceSyncResult.Failed(error.asSyncFailure())
        }
    }

    /** What the tracker measures now, asked again for a while when it has no heart rate it stands by yet: its sensor may have been resting. */
    private suspend fun activity(deviceId: String, session: FitbitSession): FitbitLiveActivity {
        repeat(HEART_RATE_TRIES) {
            val activity = sessions.measured(deviceId, session)
            if (activity.heartRateBpm != null && activity.isHeartRateSure) return activity
            delay(HEART_RATE_PAUSE)
        }
        return sessions.measured(deviceId, session)
    }

    private suspend fun keep(device: BleSensorDevice, activity: FitbitLiveActivity, at: Instant): DeviceSyncResult {
        val beat = activity.heartRateBpm?.takeIf { activity.isHeartRateSure }?.let { FitbitBeat(at, it) }
        val outcome = readings.keepSync(device, activity.countersAt(at), beat)
        val failure = outcome.failure
        if (failure != null) return DeviceSyncResult.Failed(failure, partial = outcome.asSyncResult(FitbitNight()))
        registry.markSynced(device.id, at)
        return outcome.asSyncResult(nights.estimate(device))
    }

    private companion object {
        const val HEART_RATE_TRIES = 4
        val HEART_RATE_PAUSE = 1.seconds
    }
}

/** Why no session came up, or one ended early, as the sync's screen words it. */
internal fun Exception.asSyncFailure(): SyncFailure = when (this) {
    is RadioLeaseBusyException -> SyncFailure.RadioBusy
    is FitbitKeyMissingException, is FitbitKeyRefusedException, is FitbitNoKeyException -> SyncFailure.Described(R.string.fitbit_sync_key_refused)
    is FitbitRefusalException -> SyncFailure.Described(R.string.fitbit_sync_unmeasured)
    is GattLinkException, is FitbitTimeoutException -> SyncFailure.Unreachable
    is FitbitException -> SyncFailure.Interrupted
    is SecurityException -> SyncFailure.BluetoothPermission
    else -> SyncFailure.Unknown(this)
}

/** What the sink made of a sync's measurements, and what became of last [night]: the counts written and the grants the rest waits for. */
private fun MeasurementOutcome.asSyncResult(night: FitbitNight): DeviceSyncResult.Succeeded {
    val waitsFor = withheld + night.withheld
    return DeviceSyncResult.Succeeded(
        written = mapOf(SyncTally.READINGS to written) + if (night.written) mapOf(SyncTally.SLEEP_NIGHTS to 1) else emptyMap(),
        skipped = if (waitsFor.isEmpty()) emptySet() else setOf(SkippedSeries(HealthSeries.RECORDS, SkipReason.PERMISSION, waitsFor)),
    )
}
