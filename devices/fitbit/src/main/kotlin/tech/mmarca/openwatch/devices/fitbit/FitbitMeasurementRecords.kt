package tech.mmarca.openwatch.devices.fitbit

import androidx.health.connect.client.records.DistanceRecord
import androidx.health.connect.client.records.HeartRateRecord
import androidx.health.connect.client.records.Record
import androidx.health.connect.client.records.StepsRecord
import androidx.health.connect.client.records.metadata.Device
import androidx.health.connect.client.records.metadata.Metadata
import androidx.health.connect.client.units.Length
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import javax.inject.Inject
import javax.inject.Singleton
import tech.mmarca.openwatch.devices.core.measure.MeasurementRecords
import tech.mmarca.openwatch.devices.core.measure.PushedMeasurement
import tech.mmarca.openwatch.devices.core.saltedRecordId
import tech.mmarca.openwatch.domain.model.BleSensorDevice

/**
 * What a sync read, as measurements for the sink and, read back from what it kept, as Health
 * Connect records: the steps and the distance walked since the sync before, and the heart rate at
 * the sync. Each is a measurement of its own, so a grant missing for one holds back only that one.
 *
 * Every id is `fitbit_<kind>_<start in milliseconds>`, salted by the device; its version is its
 * end, so a stretch handed over twice is one record. The payload, `kind;start;end;offset at the
 * start;offset at the end;value`, is stored: do not change it.
 */
@Singleton
class FitbitMeasurementRecords @Inject constructor() : MeasurementRecords {

    override fun records(device: BleSensorDevice, measurement: PushedMeasurement): List<Record> {
        val parts = measurement.payload.split(';')
        val kind = Kind.entries.firstOrNull { it.name == parts.first() } ?: return emptyList()
        val numbers = parts.drop(1).map { it.toLongOrNull() ?: return emptyList() }
        if (numbers.size != NUMBERS) return emptyList()
        val (start, end) = numbers.take(2).map(Instant::ofEpochMilli)
        val (startOffset, endOffset) = numbers.subList(2, 4).map { ZoneOffset.ofTotalSeconds(it.toInt()) }
        val value = numbers.last()
        val metadata = Metadata.autoRecorded(
            device = Device(type = Device.TYPE_FITNESS_BAND, manufacturer = MANUFACTURER, model = device.bluetoothName),
            clientRecordId = saltedRecordId(RECORD_ID_PREFIX + measurement.key, device.idSalt),
            clientRecordVersion = end.toEpochMilli(),
        )
        val record: Record = when (kind) {
            Kind.steps -> StepsRecord(start, startOffset, end, endOffset, count = value, metadata = metadata)
            Kind.distance -> DistanceRecord(start, startOffset, end, endOffset, distance = Length.meters(value / MILLIMETRES_PER_METRE), metadata = metadata)
            Kind.hr -> HeartRateRecord(start, startOffset, end, endOffset, samples = listOf(HeartRateRecord.Sample(start, value)), metadata = metadata)
        }
        return listOf(record)
    }

    /** What a measurement is, by the name its key and its payload have. */
    @Suppress("EnumEntryName")
    private enum class Kind { steps, distance, hr }

    companion object {
        /** What every record id of the family starts with, before the measurement's own key. Stored: do not change it. */
        const val RECORD_ID_PREFIX = "fitbit_"

        private const val NUMBERS = 5
        private const val MANUFACTURER = "Fitbit"
        private const val MILLIMETRES_PER_METRE = 1_000.0

        /** What was [walked], and the heart rate [heartRateBpm] at [at], as the sink takes them. Nothing for a stretch nobody walked. */
        internal fun measurements(walked: FitbitWalked?, heartRateBpm: Int?, at: Instant, zone: ZoneId): List<PushedMeasurement> = buildList {
            fun add(kind: Kind, from: Instant, to: Instant, value: Int) {
                val offsets = listOf(from, to).map { zone.rules.getOffset(it).totalSeconds }
                val payload = (listOf(kind.name, from.toEpochMilli(), to.toEpochMilli()) + offsets + value).joinToString(";")
                add(PushedMeasurement("${kind.name}_${from.toEpochMilli()}", payload))
            }
            if (walked != null && walked.steps > 0) add(Kind.steps, walked.from, walked.to, walked.steps)
            walked?.distanceMillimetres?.takeIf { it > 0 }?.let { add(Kind.distance, walked.from, walked.to, it) }
            heartRateBpm?.let { add(Kind.hr, at, at, it) }
        }
    }
}
