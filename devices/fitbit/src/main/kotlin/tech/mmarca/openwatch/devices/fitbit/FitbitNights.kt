package tech.mmarca.openwatch.devices.fitbit

import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.HeartRateRecord
import androidx.health.connect.client.records.Record
import androidx.health.connect.client.records.RestingHeartRateRecord
import androidx.health.connect.client.records.SleepSessionRecord
import androidx.health.connect.client.records.StepsRecord
import androidx.health.connect.client.records.metadata.Device
import androidx.health.connect.client.records.metadata.Metadata
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.reflect.KClass
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import tech.mmarca.healthcalculations.insights.PhoneUse
import tech.mmarca.healthcalculations.insights.PulseNight
import tech.mmarca.healthcalculations.insights.sleepNightWindow
import tech.mmarca.healthcalculations.model.HeartRateSample
import tech.mmarca.openwatch.data.repository.HealthRecordStore
import tech.mmarca.openwatch.data.repository.replaceImportedRecord
import tech.mmarca.openwatch.devices.core.recordIdSalt
import tech.mmarca.openwatch.devices.core.saltedRecordId
import tech.mmarca.openwatch.devices.core.sync.estimatedSleepSessionRecord
import tech.mmarca.openwatch.devices.phoneuse.PhoneUses
import tech.mmarca.openwatch.domain.model.BleSensorDevice
import tech.mmarca.openwatch.healthconnect.HealthConnectReads

/** What became of a night: whether its sleep was [written], and the grants it or its resting heart rate waits for. */
data class FitbitNight(val written: Boolean = false, val withheld: Set<String> = emptySet())

/**
 * The night of a tracker recorded all day, estimated on the phone ([PulseNight]): one sleep session
 * and one resting heart rate, from the heart rates and the steps this app wrote for that tracker.
 * They are read back from Health Connect, so nothing more is kept of them, and a night recorded
 * before is found too. Both are written again as the morning goes on, under the night's own id.
 * While the phone was in use the wearer was awake ([PhoneUse]), which a pulse alone hardly shows: not
 * in the night, and not in the morning, when a low one would let the night run on.
 *
 * It is the weakest of estimates, so it gives way: a session from anywhere else over the same hours
 * wins, and so does a day's resting heart rate, which apps would average with this one.
 */
@Singleton
class FitbitNights(
    private val reads: HealthConnectReads,
    private val records: HealthRecordStore,
    private val zone: () -> ZoneId,
    private val phone: PhoneUses = PhoneUses.None,
    private val now: () -> Instant,
) {
    @Inject
    constructor(reads: HealthConnectReads, records: HealthRecordStore, phone: PhoneUses) :
        this(reads, records, ZoneId::systemDefault, phone, Instant::now)

    private val estimating = Mutex()
    private val estimatedAt = ConcurrentHashMap<String, Instant>()

    /** Estimates last night while [device] is recorded: from the morning on once in a while, and once more when its hours are over. */
    suspend fun estimateWhenDue(device: BleSensorDevice) {
        val at = now()
        val local = at.atZone(zone())
        if (local.hour < FIRST_HOUR) return
        val last = estimatedAt[device.id]
        if (last != null) {
            val over = sleepNightWindow(local.toLocalDate(), local.offset).second
            if (last >= over || Duration.between(last, at) < EVERY) return
        }
        estimate(device)
    }

    /** Estimates the night that ended today and writes what it gives. A failure is logged: the next estimate makes up for it. */
    suspend fun estimate(device: BleSensorDevice): FitbitNight = estimating.withLock {
        val at = now()
        estimatedAt[device.id] = at
        try {
            estimate(device, at)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            FitbitLog.log("night not estimated: ${error::class.simpleName}")
            FitbitNight()
        }
    }

    private suspend fun estimate(device: BleSensorDevice, at: Instant): FitbitNight {
        val local = at.atZone(zone())
        val night = local.toLocalDate()
        val from = PulseNight.readFrom(night, local.offset)
        val granted = reads.grantedPermissions()
        // Without its write grant there is none of a type to read back, and Health Connect refuses to look.
        if (HEART_RATE_GRANT !in granted) return FitbitNight()
        val pulses = mutableListOf<HeartRateSample>()
        forEachOwn<HeartRateRecord>(device, from, at) { beats ->
            beats.samples.mapTo(pulses) { HeartRateSample(it.time, it.beatsPerMinute, FitbitTrackers.FAMILY_ID) }
        }
        val walked = mutableListOf<PulseNight.Walked>()
        if (STEPS_GRANT in granted) forEachOwn<StepsRecord>(device, from, at) { walked += PulseNight.Walked(it.startTime, it.endTime, it.count) }

        val uses = phone.between(from, at)
        val found = when (val result = PulseNight.estimate(pulses, walked, night, local.offset, at, uses = uses)) {
            is PulseNight.Result.None -> {
                FitbitLog.log("no night in ${pulses.size} heart rates: ${result.reason}")
                return FitbitNight()
            }
            is PulseNight.Result.Found -> result.copy(session = PhoneUse.applied(result.session, uses))
        }
        // Its own grants each: one that is missing keeps the other from nothing.
        val resting = (RESTING_GRANTS - granted).also { if (it.isEmpty()) writeResting(device, night, local.offset, at, found) }
        val sleep = SLEEP_GRANTS - granted
        val written = sleep.isEmpty() && writeSleep(device, night, local.offset, at, found)
        FitbitLog.log("night found, sleep ${if (written) "written" else "not written"}")
        return FitbitNight(written, resting + sleep)
    }

    private suspend fun writeSleep(device: BleSensorDevice, night: LocalDate, offset: ZoneOffset, at: Instant, found: PulseNight.Result.Found): Boolean {
        val session = found.session
        val id = saltedRecordId("$SLEEP_ID_PREFIX$night", device.idSalt)
        val record = estimatedSleepSessionRecord(session, offset, id, version = at.toEpochMilli(), notes = SLEEP_NOTES) ?: return false
        val (from, to) = sleepNightWindow(night, offset)
        val others = idsOf<SleepSessionRecord>(from, to) { it.startTime < session.end && it.endTime > session.onset }
        return writeUnlessElsewhere(record, id, others)
    }

    private suspend fun writeResting(device: BleSensorDevice, night: LocalDate, offset: ZoneOffset, at: Instant, found: PulseNight.Result.Found) {
        val bpm = found.restingHeartRate ?: return
        // Whether the day has one from elsewhere cannot be told now: a second would be averaged with it.
        if (!reads.readsOtherAppsDataNow()) return
        val id = saltedRecordId("$RESTING_ID_PREFIX$night", device.idSalt)
        val record = RestingHeartRateRecord(
            time = found.session.end,
            zoneOffset = offset,
            beatsPerMinute = bpm.toLong(),
            metadata = Metadata.manualEntry(
                device = Device(type = Device.TYPE_PHONE),
                clientRecordId = id,
                clientRecordVersion = at.toEpochMilli(),
            ),
        )
        val dayBegan = night.atStartOfDay(zone()).toInstant()
        val dayEnds = night.plusDays(1).atStartOfDay(zone()).toInstant()
        writeUnlessElsewhere(record, id, idsOf<RestingHeartRateRecord>(dayBegan, dayEnds) { true })
    }

    /** Writes [record] over the one kept as [id]; with any but that among [stored], takes that one back instead. */
    private suspend fun writeUnlessElsewhere(record: Record, id: String, stored: List<String?>): Boolean {
        if (stored.all { it == id }) {
            records.replaceImportedRecord(record)
            return true
        }
        if (id in stored) records.deleteImportedRecordsByClientIds(record::class, listOf(id))
        return false
    }

    /** The ids of the records from any app in `[from, to)` that [counts] says to look at; null for one without. */
    private suspend inline fun <reified T : Record> idsOf(from: Instant, to: Instant, crossinline counts: (T) -> Boolean): List<String?> {
        val ids = mutableListOf<String?>()
        reads.forEachSyncRecordPage(typeOf<T>(), from, to) { page -> page.forEach { if (counts(it as T)) ids += it.metadata.clientRecordId } }
        return ids
    }

    /** Every record of the type this app wrote for [device]'s readings in `[from, to)`. */
    private suspend inline fun <reified T : Record> forEachOwn(device: BleSensorDevice, from: Instant, to: Instant, crossinline action: (T) -> Unit) =
        reads.forEachOwnRecordPage(typeOf<T>(), from, to) { page ->
            for (record in page) {
                val id = record.metadata.clientRecordId ?: continue
                if (id.startsWith(FitbitMeasurementRecords.RECORD_ID_PREFIX) && recordIdSalt(id) == device.idSalt) action(record as T)
            }
        }

    private inline fun <reified T : Record> typeOf(): KClass<out Record> = T::class

    companion object {
        /** What the ids of the two records start with, before the night's date and the device's salt. Stored: do not change them. */
        const val SLEEP_ID_PREFIX = "fitbit_sleep_est_"
        const val RESTING_ID_PREFIX = "fitbit_rhr_est_"

        private const val FIRST_HOUR = 5
        private val EVERY: Duration = Duration.ofHours(1)

        private val HEART_RATE_GRANT = HealthPermission.getWritePermission(HeartRateRecord::class)
        private val STEPS_GRANT = HealthPermission.getWritePermission(StepsRecord::class)

        // The read grants show what is there from elsewhere, which wins.
        private val SLEEP_GRANTS = setOf(
            HealthPermission.getReadPermission(SleepSessionRecord::class),
            HealthPermission.getWritePermission(SleepSessionRecord::class),
        )
        private val RESTING_GRANTS = setOf(
            HealthPermission.getReadPermission(RestingHeartRateRecord::class),
            HealthPermission.getWritePermission(RestingHeartRateRecord::class),
        )

        private const val SLEEP_NOTES =
            "Estimated by OpenWatch from the heart rate, about one reading a minute, and the steps of a Fitbit tracker. " +
                "It has no movement to go by: most of the time awake in bed counts as sleep unless the phone was in use, and the stages are an estimate, deep sleep the least sure."
    }
}
