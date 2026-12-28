package tech.mmarca.openwatch.devices.fitbit

import java.time.Instant
import java.time.ZoneId
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import tech.mmarca.openwatch.devices.core.measure.MeasurementOutcome
import tech.mmarca.openwatch.devices.core.measure.MeasurementSink
import tech.mmarca.openwatch.devices.core.measure.PushedMeasurement
import tech.mmarca.openwatch.domain.model.BleSensorDevice

/** A heart rate the tracker stands by, and when it said it. */
data class FitbitBeat(val at: Instant, val bpm: Int)

/**
 * Where what was read of a tracker goes: to the [MeasurementSink], the counts as what was added
 * since those kept before ([walkedSince]). One at a time, as a sync and the recording
 * ([FitbitRecorder]) count on from the same ones: beside each other they would write a stretch twice.
 */
@Singleton
class FitbitReadings(
    private val store: FitbitStore,
    private val sink: MeasurementSink,
    private val zone: () -> ZoneId,
) {
    @Inject
    constructor(store: FitbitStore, sink: MeasurementSink) : this(store, sink, ZoneId::systemDefault)

    private val keeping = Mutex()

    /** Keeps what a sync read [counters] and [beat] are, each where there is one. */
    suspend fun keepSync(device: BleSensorDevice, counters: FitbitCounters?, beat: FitbitBeat?): MeasurementOutcome = keeping.withLock {
        keep(device, counters, listOfNotNull(beat?.let { FitbitMeasurementRecords.heartRate(it, zone()) }))
    }

    /** Keeps a stretch of recording: its last [counters], unless a sync kept later ones meanwhile, and its [beats]. */
    suspend fun keepRecorded(device: BleSensorDevice, counters: FitbitCounters?, beats: List<FitbitBeat>): MeasurementOutcome = keeping.withLock {
        val last = store.counters(device.id)
        val later = counters?.takeIf { last == null || it.at > last.at }
        val inOrder = beats.sortedBy { it.at }.distinctBy { it.at }
        keep(device, later, if (inOrder.isEmpty()) emptyList() else listOf(FitbitMeasurementRecords.heartRates(inOrder, zone())))
    }

    /** How many measurements of [deviceId] wait on the phone, as for a grant. */
    fun waiting(deviceId: String): Int = sink.backlog.value[deviceId]?.pending ?: 0

    private suspend fun keep(device: BleSensorDevice, counters: FitbitCounters?, heartRates: List<PushedMeasurement>): MeasurementOutcome {
        val walked = counters?.let { walkedSince(store.counters(device.id), it, zone()) }
        val measurements = walked?.let { FitbitMeasurementRecords.counted(it, zone()) }.orEmpty() + heartRates
        val outcome = sink.accept(device, measurements)
        // After the sink has them: a stop between the two hands the same stretch over again, under the same key.
        counters?.let { store.putCounters(device.id, it) }
        FitbitLog.log("${measurements.size} measurement(s), ${outcome.written} written")
        return outcome
    }
}
