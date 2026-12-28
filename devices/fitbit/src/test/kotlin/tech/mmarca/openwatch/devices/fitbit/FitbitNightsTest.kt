package tech.mmarca.openwatch.devices.fitbit

import androidx.health.connect.client.records.HeartRateRecord
import androidx.health.connect.client.records.Record
import androidx.health.connect.client.records.RestingHeartRateRecord
import androidx.health.connect.client.records.SleepSessionRecord
import androidx.health.connect.client.records.StepsRecord
import androidx.health.connect.client.records.metadata.Metadata
import java.time.Duration
import java.time.Instant
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import tech.mmarca.healthcalculations.insights.PhoneUse
import tech.mmarca.openwatch.data.repository.FakeHealthRecordStore
import tech.mmarca.openwatch.data.repository.contract.FakeDeviceRegistry
import tech.mmarca.openwatch.devices.core.measure.PushedMeasurement
import tech.mmarca.openwatch.domain.model.BleDeviceKind
import tech.mmarca.openwatch.domain.model.BleSensorDevice

/** The night of a tracker recorded all day, out of the records the recording wrote. */
class FitbitNightsTest {

    private val zone = ZoneId.of("Europe/Madrid")
    private val registry = FakeDeviceRegistry()
    private val device = tracker("D3:C7:69:F4:1B:21")
    private val records = FakeHealthRecordStore()
    private val recording = writeGrants(HeartRateRecord::class, StepsRecord::class)
    private val sleeping = readGrants(SleepSessionRecord::class) + writeGrants(SleepSessionRecord::class)
    private val resting = readGrants(RestingHeartRateRecord::class) + writeGrants(RestingHeartRateRecord::class)
    private var granted = recording + sleeping + resting
    private var seesOthers = true
    private var reads = 0
    private var now = at("2026-12-27T10:00")
    private var used = emptyList<PhoneUse.Use>()
    private val nights = FitbitNights(healthReads(records, { seesOthers }) { granted.also { reads++ } }, records, { zone }, { _, _ -> used }) { now }

    private fun tracker(address: String): BleSensorDevice =
        registry.addDevice("My tracker", address, "Charge 6", emptySet(), null, BleDeviceKind.WATCH, FitbitTrackers.INTEGRATION)

    private fun at(local: String): Instant = LocalDateTime.parse(local).atZone(zone).toInstant()

    /** What the recording writes from [from] to [to]: every five minutes the heart rates of a reading each 70 seconds, [swing] around [bpm]. */
    private suspend fun recorded(from: String, to: String, bpm: Int, of: BleSensorDevice = device, swing: Int = 6) {
        val beats = generateSequence(at(from)) { it.plusSeconds(70) }.takeWhile { it < at(to) }
            .mapIndexed { index, time -> FitbitBeat(time, bpm + (swing * sin(index / 12.0)).roundToInt()) }
        write(of, beats.chunked(5).map { FitbitMeasurementRecords.heartRates(it, zone) }.toList())
    }

    private suspend fun write(of: BleSensorDevice, measurements: List<PushedMeasurement>) =
        records.insertImportedRecords(measurements.flatMap { FitbitMeasurementRecords().records(of, it) })

    /** A day, an evening on the sofa, a night from 23:30 to 07:30 and the morning after. */
    private suspend fun aDayAndANight(of: BleSensorDevice = device) {
        recorded("2026-12-26T09:00", "2026-12-26T20:30", bpm = 76, of)
        recorded("2026-12-26T20:30", "2026-12-26T23:30", bpm = 66, of)
        recorded("2026-12-26T23:30", "2026-12-27T07:30", bpm = 52, of, swing = 2)
        recorded("2026-12-27T07:30", "2026-12-27T10:00", bpm = 76, of)
    }

    private suspend fun elsewhere(record: Record) = records.insertImportedRecords(listOf(record))

    private fun session(from: String, to: String, id: String) =
        SleepSessionRecord(at(from), ZoneOffset.ofHours(1), at(to), ZoneOffset.ofHours(1), Metadata.manualEntry(clientRecordId = id))

    private fun sleep() = records.stored["fitbit_sleep_est_2026-12-27"] as SleepSessionRecord?

    private fun rate() = records.stored["fitbit_rhr_est_2026-12-27"] as RestingHeartRateRecord?

    /** In minutes. A wearer's pulse does not drop at once as it does here, so the model has this night begin too late (health-calculations' `PulseNightTest`). */
    private val fallingAsleep = 30L

    private fun assertNear(local: String, time: Instant, minutes: Long = 20) =
        assertTrue("$time is not near $local", abs(Duration.between(at(local), time).toMinutes()) <= minutes)

    @Test
    fun `the recorded night becomes one sleep session and its resting heart rate, again and again the same two`() = runTest {
        aDayAndANight()

        assertEquals(FitbitNight(written = true), nights.estimate(device))

        val sleep = sleep()!!
        assertNear("2026-12-26T23:30", sleep.startTime, fallingAsleep)
        assertNear("2026-12-27T07:30", sleep.endTime)
        assertEquals(ZoneOffset.ofHours(1), sleep.startZoneOffset)
        assertTrue(sleep.notes!!.contains("the stages are an estimate"))
        assertTrue("${rate()!!.beatsPerMinute}", rate()!!.beatsPerMinute in 49..51)
        assertEquals(sleep.endTime, rate()!!.time)

        now = at("2026-12-27T11:00")
        nights.estimate(device)
        assertEquals(1, records.stored.values.count { it is SleepSessionRecord })
        assertEquals(1, records.stored.values.count { it is RestingHeartRateRecord })
        assertEquals(now.toEpochMilli(), sleep()!!.metadata.clientRecordVersion)
    }

    @Test
    fun `steps at night are time awake`() = runTest {
        aDayAndANight()
        write(device, FitbitMeasurementRecords.counted(FitbitWalked(at("2026-12-27T03:00"), at("2026-12-27T03:05"), 60, null), zone))

        nights.estimate(device)

        val awake = sleep()!!.stages.filter { it.stage == SleepSessionRecord.STAGE_TYPE_AWAKE }
        assertTrue(awake.any { it.startTime <= at("2026-12-27T03:02") && it.endTime > at("2026-12-27T03:02") })
    }

    @Test
    fun `the phone in use is time awake, and a night begins after it`() = runTest {
        aDayAndANight()
        nights.estimate(device)
        val before = sleep()!!
        used = listOf(
            PhoneUse.Use(before.startTime.plusSeconds(600), before.startTime.plusSeconds(1200)),
            PhoneUse.Use(at("2026-12-27T03:00"), at("2026-12-27T03:06")),
        )

        nights.estimate(device)

        val sleep = sleep()!!
        assertEquals(before.startTime.plusSeconds(1200), sleep.startTime)
        assertEquals(before.endTime, sleep.endTime)
        val awake = sleep.stages.filter { it.stage == SleepSessionRecord.STAGE_TYPE_AWAKE }
        assertTrue(awake.any { it.startTime <= at("2026-12-27T03:00") && it.endTime >= at("2026-12-27T03:06") })
    }

    @Test
    fun `a wearer who is up with the phone has a night, however low the pulse still is`() = runTest {
        recorded("2026-12-26T09:00", "2026-12-26T20:30", bpm = 76)
        recorded("2026-12-26T20:30", "2026-12-26T23:30", bpm = 66)
        recorded("2026-12-26T23:30", "2026-12-27T08:40", bpm = 52, swing = 2)
        now = at("2026-12-27T08:40")
        assertEquals(FitbitNight(), nights.estimate(device))

        used = listOf(PhoneUse.Use(at("2026-12-27T07:32"), at("2026-12-27T07:55")), PhoneUse.Use(at("2026-12-27T08:06"), at("2026-12-27T08:22")))
        assertTrue(nights.estimate(device).written)
        assertNear("2026-12-27T07:32", sleep()!!.endTime)
    }

    @Test
    fun `only the tracker's own heart rates count, and each tracker has a night of its own`() = runTest {
        val other = tracker("D3:C7:69:F4:1B:22").copy(idSalt = "b2")
        aDayAndANight(other)

        assertEquals(FitbitNight(), nights.estimate(device))
        assertTrue(records.stored.values.none { it is SleepSessionRecord })

        assertTrue(nights.estimate(other).written)
        assertTrue("fitbit_sleep_est_2026-12-27@b2" in records.stored)
    }

    @Test
    fun `a night and a resting heart rate from elsewhere win, also when they come later`() = runTest {
        aDayAndANight()
        // A nap in the same hours of the day before is no other night.
        elsewhere(session("2026-12-26T18:30", "2026-12-26T19:00", "a nap"))
        assertTrue(nights.estimate(device).written)

        elsewhere(session("2026-12-26T23:40", "2026-12-27T07:20", "wearos_sleep_est_2026-12-27"))
        elsewhere(RestingHeartRateRecord(at("2026-12-27T07:20"), ZoneOffset.ofHours(1), 50, Metadata.manualEntry(clientRecordId = "another's")))
        assertFalse(nights.estimate(device).written)

        assertEquals(null, sleep())
        assertEquals(null, rate())
        assertEquals(2, records.stored.values.count { it is SleepSessionRecord })
    }

    @Test
    fun `each waits for its own grants, and no resting heart rate is written blind`() = runTest {
        aDayAndANight()
        granted = recording + resting
        seesOthers = false
        assertEquals(FitbitNight(withheld = sleeping), nights.estimate(device))
        assertEquals(null, sleep())
        assertEquals(null, rate())

        seesOthers = true
        nights.estimate(device)
        assertTrue(rate() != null)

        val readsResting = readGrants(RestingHeartRateRecord::class)
        granted = recording + sleeping + resting - readsResting
        assertEquals(FitbitNight(written = true, withheld = readsResting), nights.estimate(device))

        // A sleep session from elsewhere could not be seen, so none is written over it.
        val readsSleep = readGrants(SleepSessionRecord::class)
        granted = recording + sleeping + resting - readsSleep
        assertEquals(FitbitNight(withheld = readsSleep), nights.estimate(device))
    }

    @Test
    fun `without the steps' grant the night is made of the heart rates alone, and without theirs there is none`() = runTest {
        aDayAndANight()
        granted = writeGrants(HeartRateRecord::class) + sleeping + resting
        assertTrue(nights.estimate(device).written)

        granted = writeGrants(StepsRecord::class) + sleeping + resting
        assertEquals(FitbitNight(), nights.estimate(device))
    }

    @Test
    fun `while recorded it is estimated in the morning, once an hour, and once more when the night's hours are over`() = runTest {
        aDayAndANight()
        val estimated = mutableListOf<String>()
        var time = at("2026-12-27T00:00")
        while (time < at("2026-12-28T00:00")) {
            now = time
            val before = reads
            nights.estimateWhenDue(device)
            if (reads > before) estimated += time.atZone(zone).toLocalTime().toString()
            time = time.plusSeconds(300)
        }
        assertEquals((5..14).map { LocalTime.of(it, 0).toString() }, estimated)
    }

    @Test
    fun `a failure is no night, and the next estimate makes up for it`() = runTest {
        aDayAndANight()
        records.failure = { IllegalStateException("refused") }
        assertEquals(FitbitNight(), nights.estimate(device))
        records.failure = { null }
        assertTrue(nights.estimate(device).written)
    }
}
