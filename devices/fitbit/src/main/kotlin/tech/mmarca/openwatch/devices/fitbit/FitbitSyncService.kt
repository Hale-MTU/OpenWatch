package tech.mmarca.openwatch.devices.fitbit

import java.time.Instant
import java.time.ZoneId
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
import tech.mmarca.openwatch.devices.core.measure.MeasurementSink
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
 * A tracker's sync: its battery and firmware, the steps and the distance it counted since the sync
 * before ([walkedSince]), and its heart rate now, handed to the [MeasurementSink], which keeps
 * them before Health Connect has them. What a tracker records over the day (sleep, its heart rate
 * minute by minute, workouts) it hands over in a form only its vendor's servers read.
 */
@Singleton
class FitbitSyncService(
    private val registry: DeviceRegistry,
    private val store: FitbitStore,
    private val sessions: FitbitSessions,
    private val sink: MeasurementSink,
    private val now: () -> Instant,
    private val zone: () -> ZoneId,
) : DeviceSyncPort {

    @Inject
    constructor(registry: DeviceRegistry, store: FitbitStore, sessions: FitbitSessions, sink: MeasurementSink) :
        this(registry, store, sessions, sink, Instant::now, ZoneId::systemDefault)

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

    /** What the tracker measures now, asked again for a while when it has no heart rate yet: its sensor may have been resting. */
    private suspend fun activity(deviceId: String, session: FitbitSession): FitbitLiveActivity {
        repeat(HEART_RATE_TRIES) {
            val activity = sessions.measured(deviceId, session)
            if (activity.heartRateBpm != null) return activity
            delay(HEART_RATE_PAUSE)
        }
        return sessions.measured(deviceId, session)
    }

    private suspend fun keep(device: BleSensorDevice, activity: FitbitLiveActivity, at: Instant): DeviceSyncResult {
        val counters = activity.stepsToday?.let { FitbitCounters(at, it, activity.distanceTodayMillimetres) }
        val walked = counters?.let { walkedSince(store.counters(device.id), it, zone()) }
        val measurements = FitbitMeasurementRecords.measurements(walked, activity.heartRateBpm, at, zone())
        val outcome = sink.accept(device, measurements)
        // After the sink has them: a stop between the two hands the same stretch over again, under the same key.
        counters?.let { store.putCounters(device.id, it) }
        FitbitLog.log("${measurements.size} measurement(s), ${outcome.written} written")
        val result = outcome.asSyncResult()
        if (result is DeviceSyncResult.Succeeded) registry.markSynced(device.id, at)
        return result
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

/** What the sink made of a sync's measurements: the count written, the grants the rest wait for, its failure. */
private fun MeasurementOutcome.asSyncResult(): DeviceSyncResult {
    val written = DeviceSyncResult.Succeeded(
        written = mapOf(SyncTally.READINGS to written),
        skipped = if (withheld.isEmpty()) emptySet() else setOf(SkippedSeries(HealthSeries.RECORDS, SkipReason.PERMISSION, withheld)),
    )
    return failure?.let { DeviceSyncResult.Failed(it, partial = written) } ?: written
}
