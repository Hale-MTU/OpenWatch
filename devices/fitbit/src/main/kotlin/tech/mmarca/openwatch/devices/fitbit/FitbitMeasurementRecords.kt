package tech.mmarca.openwatch.devices.fitbit

import androidx.health.connect.client.records.DistanceRecord
import androidx.health.connect.client.records.HeartRateRecord
import androidx.health.connect.client.records.Record
import androidx.health.connect.client.records.StepsRecord
import androidx.health.connect.client.records.TotalCaloriesBurnedRecord
import androidx.health.connect.client.records.metadata.Device
import androidx.health.connect.client.records.metadata.Metadata
import androidx.health.connect.client.units.Energy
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
 * What was read of a tracker, as measurements for the sink and, read back from what it kept, as
 * Health Connect records: the steps, the distance and all the calories counted since the reading
 * kept before, the heart rate at a sync, and those of a stretch of recording as one record. Each
 * is a measurement of its own, so a grant missing for one holds back only that one.
 *
 * Every id is `fitbit_<kind>_<start in milliseconds>`, salted by the device; its version is its
 * end, so a stretch handed over twice is one record. The payload, `kind;start;end;offset at the
 * start;offset at the end;value`, is stored: do not change it. The value of `beats` is a list,
 * `milliseconds after the start:beats a minute`, with commas between.
 */
@Singleton
class FitbitMeasurementRecords @Inject constructor() : MeasurementRecords {

    override fun records(device: BleSensorDevice, measurement: PushedMeasurement): List<Record> {
        val said = measurement.payload.split(';')
        val kind = Kind.entries.firstOrNull { it.name == said.first() } ?: return emptyList()
        // Several heart rates are one measurement, their list its last part.
        val beats = if (kind == Kind.beats) beatsOf(said.last()) ?: return emptyList() else emptyList()
        val parts = if (kind == Kind.beats) said.dropLast(1) + beats.size.toString() else said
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
            Kind.calories -> TotalCaloriesBurnedRecord(start, startOffset, end, endOffset, energy = Energy.kilocalories(value.toDouble()), metadata = metadata)
            Kind.beats -> HeartRateRecord(
                start,
                startOffset,
                end,
                endOffset,
                samples = beats.map { (after, bpm) -> HeartRateRecord.Sample(start.plusMillis(after), bpm) },
                metadata = metadata,
            )
            Kind.hr -> HeartRateRecord(start, startOffset, end, endOffset, samples = listOf(HeartRateRecord.Sample(start, value)), metadata = metadata)
        }
        return listOf(record)
    }

    /** The heart rates of a [Kind.beats] payload, each with its milliseconds after the start; null when they cannot be read. */
    private fun beatsOf(text: String): List<Pair<Long, Long>>? = text.split(',').map { beat ->
        val after = beat.substringBefore(':').toLongOrNull() ?: return null
        after to (beat.substringAfter(':', "").toLongOrNull() ?: return null)
    }

    /** What a measurement is, by the name its key and its payload have. */
    @Suppress("EnumEntryName")
    private enum class Kind { steps, distance, calories, hr, beats }

    companion object {
        /** What every record id of the family starts with, before the measurement's own key. Stored: do not change it. */
        const val RECORD_ID_PREFIX = "fitbit_"

        private const val NUMBERS = 5
        private const val MANUFACTURER = "Fitbit"
        private const val MILLIMETRES_PER_METRE = 1_000.0

        /** What was [walked] as the sink takes it. Nothing of what did not grow. */
        internal fun counted(walked: FitbitWalked, zone: ZoneId): List<PushedMeasurement> = listOfNotNull(
            walked.steps.takeIf { it > 0 }?.let { measurement(Kind.steps, walked.from, walked.to, zone, it) },
            walked.distanceMillimetres?.takeIf { it > 0 }?.let { measurement(Kind.distance, walked.from, walked.to, zone, it) },
            walked.calories?.takeIf { it > 0 }?.let { measurement(Kind.calories, walked.from, walked.to, zone, it) },
        )

        /** The heart rate a sync read. */
        internal fun heartRate(beat: FitbitBeat, zone: ZoneId): PushedMeasurement = measurement(Kind.hr, beat.at, beat.at, zone, beat.bpm)

        /** The heart rates of a stretch of recording, oldest first. */
        internal fun heartRates(beats: List<FitbitBeat>, zone: ZoneId): PushedMeasurement {
            val start = beats.first().at
            val list = beats.joinToString(",") { "${it.at.toEpochMilli() - start.toEpochMilli()}:${it.bpm}" }
            return measurement(Kind.beats, start, beats.last().at, zone, list)
        }

        private fun measurement(kind: Kind, from: Instant, to: Instant, zone: ZoneId, value: Any): PushedMeasurement {
            val offsets = listOf(from, to).map { zone.rules.getOffset(it).totalSeconds }
            val payload = (listOf(kind.name, from.toEpochMilli(), to.toEpochMilli()) + offsets + value).joinToString(";")
            return PushedMeasurement("${kind.name}_${from.toEpochMilli()}", payload)
        }
    }
}
