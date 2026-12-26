package tech.mmarca.openwatch.devices.fitbit

import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.DistanceRecord
import androidx.health.connect.client.records.HeartRateRecord
import androidx.health.connect.client.records.StepsRecord
import androidx.health.connect.client.records.TotalCaloriesBurnedRecord
import io.mockk.coEvery
import io.mockk.mockk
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
import tech.mmarca.openwatch.healthconnect.HealthConnectReads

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
    private val reads = mockk<HealthConnectReads> { coEvery { grantedPermissions() } answers { granted } }
    private val zone = ZoneId.of("Europe/Madrid")
    private var began = Instant.parse("2026-12-26T09:00:00Z")
    private val device = registry.addDevice("My tracker", "D3:C7:69:F4:1B:21", "Charge 6", emptySet(), null, BleDeviceKind.WATCH, FitbitTrackers.INTEGRATION)
        .also { store.putKey(it.id, FakeTracker.KEY) }

    private fun TestScope.now(): Instant = began.plusMillis(currentTime)

    private inner class Recording(val sessions: FitbitSessions, val readings: FitbitReadings, val recorder: FitbitRecorder)

    private fun TestScope.recording(): Recording {
        val sessions = FitbitSessions(radio, store, registry, backgroundScope)
        val sink = DeviceMeasurementSink(registry, state, records, reads, mapOf(FitbitTrackers.FAMILY_ID to FitbitMeasurementRecords())) { now() }
        val readings = FitbitReadings(store, sink) { zone }
        val recorder = FitbitRecorder(registry, store, sessions, readings, FakeFitbitWakes(), backgroundScope) { now() }
        recorder.start()
        runCurrent()
        return Recording(sessions, readings, recorder)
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
        FitbitSyncService(registry, recording.sessions, recording.readings) { now() }.sync(device)
        advanceTimeBy(300_000)
        assertEquals(1, radio.links.size)
        assertEquals(1_300L, written<StepsRecord>().sumOf { it.count })
        assertEquals(610.0, written<TotalCaloriesBurnedRecord>().sumOf { it.energy.inKilocalories }, 0.001)
    }

    @Test
    fun `a link that drops is dialled again, sooner when Android sees the tracker`() = runTest {
        store.putRecorded(device.id, true)
        says(steps = 1_000, calories = 600)
        val recorder = recording().recorder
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
        recorder.onCompanionDeviceAppeared("d3:c7:69:f4:1b:21")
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
}
