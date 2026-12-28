package tech.mmarca.openwatch.devices.fitbit

import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.DistanceRecord
import androidx.health.connect.client.records.HeartRateRecord
import androidx.health.connect.client.records.SleepSessionRecord
import androidx.health.connect.client.records.StepsRecord
import androidx.health.connect.client.records.TotalCaloriesBurnedRecord
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tech.mmarca.openwatch.core.security.testSeal
import tech.mmarca.openwatch.data.repository.FakeHealthRecordStore
import tech.mmarca.openwatch.data.repository.contract.FakeDeviceRegistry
import tech.mmarca.openwatch.data.repository.contract.FakeDeviceStateRepository
import tech.mmarca.openwatch.devices.core.ble.GattLinkException
import tech.mmarca.openwatch.devices.core.measure.DeviceMeasurementSink
import tech.mmarca.openwatch.domain.model.BleDeviceKind

/** A tracker recorded all day, over the simulated one and the real measurement sink, in the test's own time. */
@OptIn(ExperimentalCoroutinesApi::class)
class FitbitRecorderTest {

    private val registry = FakeDeviceRegistry()
    private val state = FakeDeviceStateRepository()
    private val store = FitbitStore(state, testSeal())
    private var tracker = FakeTracker()
    private val radio = FakeFitbitRadio { tracker }
    private val records = FakeHealthRecordStore()
    private var granted = setOf(StepsRecord::class, DistanceRecord::class, HeartRateRecord::class, TotalCaloriesBurnedRecord::class)
        .map { HealthPermission.getWritePermission(it) }.toSet()
    private val reads = healthReads(records) { granted }
    private val zone = ZoneId.of("Europe/Madrid")
    private var began = Instant.parse("2026-12-26T09:00:00Z")
    private val device = registry.addDevice("My tracker", "D3:C7:69:F4:1B:21", "Charge 6", emptySet(), null, BleDeviceKind.WATCH, FitbitTrackers.INTEGRATION)
        .also { store.putKey(it.id, FakeTracker.KEY) }

    private fun TestScope.now(): Instant = began.plusMillis(currentTime)

    private inner class Recording(val sessions: FitbitSessions, val readings: FitbitReadings, val nights: FitbitNights, val hold: FitbitHold, val recorder: FitbitRecorder)

    private fun TestScope.recording(): Recording {
        val sessions = FitbitSessions(radio, store, registry, backgroundScope)
        val sink = DeviceMeasurementSink(registry, state, records, reads, mapOf(FitbitTrackers.FAMILY_ID to FitbitMeasurementRecords())) { now() }
        val readings = FitbitReadings(store, sink) { zone }
        val nights = FitbitNights(reads, records, { zone }) { now() }
        val hold = FitbitHold(registry, store, sessions, FakeFitbitWakes(), backgroundScope) { now() }
        val recorder = FitbitRecorder(store, sessions, readings, nights, FakeFitbitWakes(), hold) { now() }
        recorder.start()
        runCurrent()
        return Recording(sessions, readings, nights, hold, recorder)
    }

    private fun says(steps: Int, calories: Int, heartRate: Int? = 60, confidence: Int? = 2) {
        tracker.liveActivity = FakeTracker.live(steps, steps * 800, heartRate, calories, confidence)
    }

    private inline fun <reified T : Any> written(): List<T> = records.stored.values.filterIsInstance<T>()

    @Test
    fun `it is off until switched on, and then writes a heart rate a minute and what was counted`() = runTest {
        says(steps = 1_000, calories = 600)
        val recorder = recording().recorder
        advanceTimeBy(600_000)
        assertTrue(radio.links.isEmpty())

        recorder.setRecorded(device.id, true)
        advanceTimeBy(150_000)
        assertEquals(1, radio.up)
        says(steps = 1_200, calories = 606)
        advanceTimeBy(200_000)

        val beats = written<HeartRateRecord>().single()
        assertEquals(9, beats.samples.size)
        assertEquals(setOf(60L), beats.samples.map { it.beatsPerMinute }.toSet())
        assertEquals(beats.startTime.plusSeconds(320), beats.endTime)
        assertEquals(1_200L, written<StepsRecord>().single().count)
        assertEquals(606.0, written<TotalCaloriesBurnedRecord>().single().energy.inKilocalories, 0.001)

        // Switched off, its link goes, and what was read since is written.
        says(steps = 1_250, calories = 608)
        advanceTimeBy(120_000)
        recorder.setRecorded(device.id, false)
        runCurrent()
        assertEquals(0, radio.up)
        assertEquals(listOf(1_200L, 50L), written<StepsRecord>().sortedBy { it.startTime }.map { it.count })
        assertEquals(2, written<HeartRateRecord>().size)
        advanceTimeBy(600_000)
        assertEquals(1, radio.links.size)
    }

    @Test
    fun `a heart rate the tracker doubts is left out`() = runTest {
        store.putRecorded(device.id, true)
        says(steps = 0, calories = 600, confidence = 1)
        recording()
        advanceTimeBy(150_000)
        says(steps = 0, calories = 601, heartRate = 71, confidence = 3)
        advanceTimeBy(200_000)
        assertEquals(setOf(71L), written<HeartRateRecord>().single().samples.map { it.beatsPerMinute }.toSet())
        assertTrue(written<StepsRecord>().isEmpty())
    }

    @Test
    fun `off the wrist its heart rate is left out and its counts are kept`() = runTest {
        store.putRecorded(device.id, true)
        says(steps = 1_000, calories = 600)
        recording()
        advanceTimeBy(100_000)
        // On the table it sees a pulse, and is sure of it.
        tracker.says("wrs-")
        says(steps = 1_040, calories = 601, heartRate = 118, confidence = 3)
        advanceTimeBy(100_000)
        tracker.says("wrs+")
        says(steps = 1_040, calories = 602, heartRate = 61)
        advanceTimeBy(150_000)

        assertEquals(setOf(60L, 61L), written<HeartRateRecord>().flatMap { it.samples }.map { it.beatsPerMinute }.toSet())
        assertEquals(1_040L, written<StepsRecord>().sumOf { it.count })
    }

    @Test
    fun `in a workout the heart rate is read every few seconds, and once a minute again after it`() = runTest {
        store.putRecorded(device.id, true)
        says(steps = 1_000, calories = 600)
        recording()
        advanceTimeBy(100_000)
        val before = tracker.asked.count { it == "liveactivity" }
        assertTrue("$before", before in 2..4)

        // It asks for the phone's position: a workout, whatever the heart does.
        tracker.asksForPosition(true)
        advanceTimeBy(340_000)
        val beats = written<HeartRateRecord>().flatMap { it.samples }.sortedBy { it.time }
        assertTrue("${beats.size}", beats.size >= 40)
        val apart = beats.zipWithNext { a, b -> java.time.Duration.between(a.time, b.time).seconds }
        assertTrue("$apart", apart.takeLast(30).all { it in 5..6 })

        tracker.asksForPosition(false)
        advanceTimeBy(60_000)
        val after = tracker.asked.count { it == "liveactivity" }
        advanceTimeBy(400_000)
        assertTrue("${tracker.asked.count { it == "liveactivity" } - after}", tracker.asked.count { it == "liveactivity" } - after in 8..11)
    }

    @Test
    fun `a heart rate that stays high is a workout too`() = runTest {
        store.putRecorded(device.id, true)
        says(steps = 1_000, calories = 600, heartRate = 132)
        recording()
        advanceTimeBy(150_000)
        val before = tracker.asked.count { it == "liveactivity" }
        advanceTimeBy(60_000)
        assertTrue(tracker.asked.count { it == "liveactivity" } - before >= 9)
    }

    @Test
    fun `the day before is written up to its last minute, and the new one from midnight`() = runTest {
        began = Instant.parse("2026-12-26T22:51:00Z")
        store.putRecorded(device.id, true)
        store.putCounters(device.id, FitbitCounters(began.minusSeconds(600), 7_900, 7_900 * 800, 1_590))
        says(steps = 8_000, calories = 1_600)
        recording()
        // 23:58:30, past the reading that kept what there was at 23:56:20.
        advanceTimeBy(450_000)
        says(steps = 8_040, calories = 1_603)
        // The tracker's midnight, half a minute behind the phone's.
        advanceTimeBy(120_000)
        says(steps = 5, calories = 1)
        advanceTimeBy(360_000)

        val stretches = written<StepsRecord>().sortedBy { it.startTime }
        assertEquals(listOf(100L, 40L, 5L), stretches.map { it.count })
        assertTrue(stretches.zipWithNext().all { (before, after) -> before.endTime <= after.startTime })
        assertTrue(stretches.last().startTime >= Instant.parse("2026-12-26T23:00:00Z"))
        assertEquals(14.0, written<TotalCaloriesBurnedRecord>().sumOf { it.energy.inKilocalories }, 0.001)
    }

    @Test
    fun `the link rests while only the recording uses it, and a sync beside it counts nothing twice`() = runTest {
        store.putRecorded(device.id, true)
        says(steps = 1_000, calories = 600)
        val recording = recording()
        advanceTimeBy(90_000)
        assertTrue(tracker.resting)

        val watching = backgroundScope.launch { FitbitLiveStream(recording.sessions, store, backgroundScope) { now() }.readings(device).collect {} }
        runCurrent()
        assertFalse(tracker.resting)
        watching.cancel()
        advanceTimeBy(20_000)
        assertTrue(tracker.resting)

        says(steps = 1_300, calories = 610)
        FitbitSyncService(registry, recording.sessions, recording.readings, recording.nights) { now() }.sync(device)
        advanceTimeBy(300_000)
        assertEquals(1, radio.links.size)
        assertEquals(1_300L, written<StepsRecord>().sumOf { it.count })
        assertEquals(610.0, written<TotalCaloriesBurnedRecord>().sumOf { it.energy.inKilocalories }, 0.001)
    }

    @Test
    fun `a link that drops is dialled again, sooner when Android sees the tracker`() = runTest {
        store.putRecorded(device.id, true)
        says(steps = 1_000, calories = 600)
        val hold = recording().hold
        advanceTimeBy(130_000)
        tracker.hangUp(GattLinkException("link dropped"))
        runCurrent()
        assertEquals(0, radio.up)
        // Seen when it is asked next, and what was read until then is written.
        advanceTimeBy(60_000)
        assertEquals(4, written<HeartRateRecord>().single().samples.size)

        radio.failure = GattLinkException("Could not connect")
        advanceTimeBy(1_200_000)
        assertEquals(1, radio.links.size)
        tracker = FakeTracker()
        radio.failure = null
        hold.onCompanionDeviceAppeared("d3:c7:69:f4:1b:21")
        runCurrent()
        assertEquals(2, radio.links.size)
        assertEquals(1, radio.mostUp)
    }

    @Test
    fun `a refused key ends it until the tracker is paired again`() = runTest {
        store.putRecorded(device.id, true)
        tracker = FakeTracker(FitbitKey(FakeTracker.KEY.id, ByteArray(16) { 9 }))
        recording()
        advanceTimeBy(1_200_000)
        assertEquals(1, radio.links.size)

        tracker = FakeTracker()
        store.putKey(device.id, FakeTracker.KEY)
        registry.updateBatteryLevel(device.id, 80)
        advanceTimeBy(5_000)
        assertEquals(1, radio.up)
    }

    @Test
    fun `removed while it is recorded, a tracker leaves nothing behind`() = runTest {
        store.putRecorded(device.id, true)
        says(steps = 1_000, calories = 600)
        val recorder = recording().recorder
        advanceTimeBy(70_000)
        recorder.forget(device.id)
        assertEquals(0, radio.up)
        state.forget(device.id)
        advanceTimeBy(600_000)
        assertNull(store.counters(device.id))
        assertEquals(emptySet<String>(), state.keys(device.id))
    }

    @Test
    fun `a night it recorded is written in the morning, also with the tracker left at home`() = runTest {
        granted = granted + readGrants(SleepSessionRecord::class) + writeGrants(SleepSessionRecord::class)
        began = Instant.parse("2026-12-26T14:00:00Z")
        store.putRecorded(device.id, true)
        says(steps = 1_000, calories = 600, heartRate = 78)
        recording()
        advanceTimeBy(8 * HOUR)
        // 23:00 to 07:00.
        says(steps = 1_000, calories = 1_200, heartRate = 54)
        advanceTimeBy(8 * HOUR)
        assertTrue(written<SleepSessionRecord>().isEmpty())
        radio.failure = GattLinkException("Could not connect")
        tracker.hangUp(GattLinkException("link dropped"))
        advanceTimeBy(3 * HOUR)

        val night = written<SleepSessionRecord>().single()
        // A pulse that drops at once begins its night late: PulseNight takes the first minutes in bed for awake.
        assertTrue("${night.startTime}", night.startTime in Instant.parse("2026-12-26T21:50:00Z")..Instant.parse("2026-12-26T22:30:00Z"))
        assertTrue("${night.endTime}", night.endTime in Instant.parse("2026-12-27T05:45:00Z")..Instant.parse("2026-12-27T06:10:00Z"))
    }

    private companion object {
        const val HOUR = 3_600_000L
    }
}
