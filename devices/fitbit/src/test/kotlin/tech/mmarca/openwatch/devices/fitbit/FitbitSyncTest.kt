package tech.mmarca.openwatch.devices.fitbit

import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.DistanceRecord
import androidx.health.connect.client.records.HeartRateRecord
import androidx.health.connect.client.records.StepsRecord
import androidx.health.connect.client.records.TotalCaloriesBurnedRecord
import io.mockk.mockk
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tech.mmarca.openwatch.core.security.lostKeySeal
import tech.mmarca.openwatch.core.security.testSeal
import tech.mmarca.openwatch.data.repository.FakeHealthRecordStore
import tech.mmarca.openwatch.data.repository.WatchNotificationPrefsStore
import tech.mmarca.openwatch.data.repository.contract.FakeDeviceRegistry
import tech.mmarca.openwatch.data.repository.contract.FakeDeviceStateRepository
import tech.mmarca.openwatch.devices.FakeSharedPreferences
import tech.mmarca.openwatch.devices.core.LiveReading
import tech.mmarca.openwatch.devices.core.LiveReadingKind
import tech.mmarca.openwatch.devices.core.RadioLeaseBusyException
import tech.mmarca.openwatch.devices.core.ble.GattLinkException
import tech.mmarca.openwatch.devices.core.location.FakePhoneGps
import tech.mmarca.openwatch.devices.core.measure.DeviceMeasurementSink
import tech.mmarca.openwatch.devices.core.pairing.FakeWatchPairing
import tech.mmarca.openwatch.devices.core.sync.DeviceSyncResult
import tech.mmarca.openwatch.devices.core.sync.HealthSeries
import tech.mmarca.openwatch.devices.core.sync.SkipReason
import tech.mmarca.openwatch.devices.core.sync.SkippedSeries
import tech.mmarca.openwatch.devices.core.sync.SyncFailure
import tech.mmarca.openwatch.devices.core.sync.SyncTally
import tech.mmarca.openwatch.domain.model.BleDeviceKind
import tech.mmarca.openwatch.domain.model.BleSensorDevice

/** A paired tracker's sync and its live stream, over the simulated tracker and the real measurement sink. */
@OptIn(ExperimentalCoroutinesApi::class)
class FitbitSyncTest {

    private val registry = FakeDeviceRegistry()
    private val state = FakeDeviceStateRepository()
    private val store = FitbitStore(state, testSeal())
    private var steps = 2_000
    private var millimetres = 1_600_000
    private var heartRate: Int? = 64
    private var makeTracker: () -> FakeTracker = { FakeTracker().apply { liveActivity = FakeTracker.live(steps, millimetres, heartRate) } }
    private val radio = FakeFitbitRadio { makeTracker() }
    private val records = FakeHealthRecordStore()
    private var granted = setOf(StepsRecord::class, DistanceRecord::class, HeartRateRecord::class).map { HealthPermission.getWritePermission(it) }.toSet()
    private val reads = healthReads(records) { granted }
    private val zone = ZoneId.of("Europe/Madrid")
    private var now = Instant.parse("2026-12-26T09:00:00Z")
    private val sink = DeviceMeasurementSink(registry, state, records, reads, mapOf(FitbitTrackers.FAMILY_ID to FitbitMeasurementRecords())) { now }
    private val nights = FitbitNights(reads, records, { zone }) { now }
    private val midnight = Instant.parse("2026-12-25T23:00:00Z").toEpochMilli()

    private fun added(): BleSensorDevice = registry.addDevice(
        displayName = "My tracker",
        address = "D3:C7:69:F4:1B:21",
        bluetoothName = "Charge 6",
        capabilities = emptySet(),
        wheelCircumferenceMm = null,
        kind = BleDeviceKind.WATCH,
        integration = FitbitTrackers.INTEGRATION,
    ).also { store.putKey(it.id, FakeTracker.KEY) }

    private fun TestScope.sessions() = FitbitSessions(radio, store, registry, backgroundScope)

    private fun service(sessions: FitbitSessions) = FitbitSyncService(registry, sessions, FitbitReadings(store, sink) { zone }, nights) { now }

    private fun synced(count: Int) = DeviceSyncResult.Succeeded(written = mapOf(SyncTally.READINGS to count))

    @Test
    fun `the first sync writes the day so far and the heart rate, the next what came after`() = runTest {
        val tracker = added()
        val sync = service(sessions())
        val first = now

        assertEquals(synced(3), sync.sync(tracker))

        val day = records.stored.getValue("fitbit_steps_$midnight") as StepsRecord
        assertEquals(2_000L, day.count)
        assertEquals(Instant.ofEpochMilli(midnight), day.startTime)
        assertEquals(first, day.endTime)
        assertEquals(ZoneOffset.ofHours(1), day.startZoneOffset)
        assertEquals("Fitbit", day.metadata.device?.manufacturer)
        assertEquals("Charge 6", day.metadata.device?.model)
        assertEquals(1_600.0, (records.stored.getValue("fitbit_distance_$midnight") as DistanceRecord).distance.inMeters, 0.001)
        assertEquals(64L, (records.stored.getValue("fitbit_hr_${first.toEpochMilli()}") as HeartRateRecord).samples.single().beatsPerMinute)
        assertEquals(first, registry.devices.single().lastSyncedAt)
        assertEquals(81, registry.devices.single().batteryPercent)
        assertEquals("70.8.1", store.firmware(tracker.id))

        now = now.plusSeconds(3_600)
        steps = 2_750
        millimetres = 2_200_000
        assertEquals(synced(3), sync.sync(tracker))

        val hour = records.stored.getValue("fitbit_steps_${first.toEpochMilli()}") as StepsRecord
        assertEquals(750L, hour.count)
        assertEquals(now, hour.endTime)
        assertEquals(600.0, (records.stored.getValue("fitbit_distance_${first.toEpochMilli()}") as DistanceRecord).distance.inMeters, 0.001)
        // The link goes with its last user.
        runCurrent()
        assertEquals(0, radio.up)
    }

    @Test
    fun `nobody walking and nobody wearing it is a sync that writes nothing`() = runTest {
        val tracker = added()
        val sync = service(sessions())
        sync.sync(tracker)
        val before = records.stored.size
        now = now.plusSeconds(600)
        heartRate = null
        assertEquals(synced(0), sync.sync(tracker))
        assertEquals(before, records.stored.size)
        assertEquals(now, registry.devices.single().lastSyncedAt)
    }

    @Test
    fun `a heart rate the sensor does not have at once is waited for`() = runTest {
        val tracker = added()
        heartRate = null
        val sync = service(sessions())
        backgroundScope.launch {
            while (radio.links.isEmpty() || radio.links.single().third.asked.count { it == "liveactivity" } < 2) kotlinx.coroutines.delay(10)
            radio.links.single().third.liveActivity = FakeTracker.live(steps, millimetres, 71)
        }
        assertEquals(synced(3), sync.sync(tracker))
        assertEquals(71L, (records.stored.getValue("fitbit_hr_${now.toEpochMilli()}") as HeartRateRecord).samples.single().beatsPerMinute)
    }

    @Test
    fun `the calories are written as all that was burned, and a heart rate the tracker doubts is not`() = runTest {
        val tracker = added()
        granted = granted + HealthPermission.getWritePermission(TotalCaloriesBurnedRecord::class)
        val sync = service(sessions())
        makeTracker = { FakeTracker().apply { liveActivity = FakeTracker.live(steps, millimetres, heartRate, calories = 700) } }
        assertEquals(synced(4), sync.sync(tracker))
        val first = now
        now = now.plusSeconds(3_600)
        makeTracker = { FakeTracker().apply { liveActivity = FakeTracker.live(steps, millimetres, heartRate, calories = 771, confidence = 1) } }
        assertEquals(synced(1), sync.sync(tracker))
        val hour = records.stored.getValue("fitbit_calories_${first.toEpochMilli()}") as TotalCaloriesBurnedRecord
        assertEquals(71.0, hour.energy.inKilocalories, 0.001)
        assertEquals(now, hour.endTime)
    }

    @Test
    fun `a grant missing holds back only its own records`() = runTest {
        val tracker = added()
        val steps = HealthPermission.getWritePermission(StepsRecord::class)
        granted = granted - steps
        val result = service(sessions()).sync(tracker)
        assertEquals(
            DeviceSyncResult.Succeeded(
                written = mapOf(SyncTally.READINGS to 2),
                skipped = setOf(SkippedSeries(HealthSeries.RECORDS, SkipReason.PERMISSION, setOf(steps))),
            ),
            result,
        )
        assertFalse("fitbit_steps_$midnight" in records.stored)

        granted = granted + steps
        sink.retryPending(tracker)
        assertTrue("fitbit_steps_$midnight" in records.stored)
    }

    @Test
    fun `a second tracker's records are its own`() = runTest {
        added()
        val second = registry.addDevice("Other", "D3:C7:69:F4:1B:22", "Charge 6", emptySet(), null, BleDeviceKind.WATCH, FitbitTrackers.INTEGRATION)
        store.putKey(second.id, FakeTracker.KEY)
        service(sessions()).sync(second)
        assertTrue(records.stored.keys.all { it.endsWith("@${second.idSalt}") } && second.idSalt.isNotEmpty())
    }

    @Test
    fun `a refused key is told apart from a tracker out of reach, and is taken back when it works`() = runTest {
        val tracker = added()
        val sync = service(sessions())
        val refused = DeviceSyncResult.Failed(SyncFailure.Described(R.string.fitbit_sync_key_refused))
        val works = makeTracker

        makeTracker = { FakeTracker(FitbitKey(FakeTracker.KEY.id, ByteArray(16) { 9 })) }
        assertEquals(refused, sync.sync(tracker))
        assertTrue(store.isRefused(tracker.id))

        makeTracker = works
        radio.failure = GattLinkException("Could not connect")
        assertEquals(DeviceSyncResult.Failed(SyncFailure.Unreachable), sync.sync(tracker))
        radio.failure = RadioLeaseBusyException("settings")
        assertEquals(DeviceSyncResult.Failed(SyncFailure.RadioBusy), sync.sync(tracker))
        assertTrue(store.isRefused(tracker.id))

        radio.failure = null
        assertTrue(sync.sync(tracker) is DeviceSyncResult.Succeeded)
        assertFalse(store.isRefused(tracker.id))
    }

    @Test
    fun `a clock that is wrong is kept as that until it is right, and one not told of is not wrong`() = runTest {
        val tracker = added()
        val sync = service(sessions())
        fun clockSays(epochSeconds: Long?) {
            makeTracker = { FakeTracker().apply { deviceInfo = FakeTracker.fields(*listOfNotNull(13 to 81, epochSeconds?.let { 14 to it.toInt() }).toTypedArray()) } }
        }
        val right = Instant.now().epochSecond
        val wrong = listOf(null, right, right - 200, right, 1_000L, null).map {
            clockSays(it)
            assertTrue(sync.sync(tracker) is DeviceSyncResult.Succeeded)
            store.isClockWrong(tracker.id)
        }
        assertEquals(listOf(false, false, true, false, true, false), wrong)
    }

    @Test
    fun `a tracker still to be set up is said to be, and left alone until it measures`() = runTest {
        val tracker = added()
        val sessions = sessions()
        val works = makeTracker
        makeTracker = { FakeTracker().apply { waitsForSetup = true } }
        assertEquals(DeviceSyncResult.Failed(SyncFailure.Described(R.string.fitbit_sync_unmeasured)), service(sessions).sync(tracker))
        assertTrue(store.isUnmeasured(tracker.id))
        assertEquals(81, registry.devices.single().batteryPercent)

        val watching = backgroundScope.launch { FitbitLiveStream(sessions, store, backgroundScope) { now }.readings(tracker).collect {} }
        advanceTimeBy(60_000)
        assertEquals(2, radio.links.size)
        assertEquals(0, radio.up)

        makeTracker = works
        advanceTimeBy(300_000)
        assertEquals(1, radio.up)
        assertFalse(store.isUnmeasured(tracker.id))
        watching.cancel()
    }

    @Test
    fun `a tracker's setup ends with the answer to its request, and with no other`() = runTest {
        val device = added()
        val reset = FakeTracker().apply {
            waitsForSetup = true
            syncRequest = ByteArray(3_000) { it.toByte() }
            endsSetup = byteArrayOf(4, 2)
        }
        makeTracker = { reset }
        val setup = FitbitSetup(sessions())
        assertArrayEquals(reset.syncRequest, setup.request(device))

        assertFalse(setup.finish(device, byteArrayOf(1)))
        assertTrue(store.isUnmeasured(device.id))
        assertTrue(setup.finish(device, byteArrayOf(4, 2)))
        assertFalse(store.isUnmeasured(device.id))
        runCurrent()
        assertEquals(0, radio.up)
    }

    @Test
    fun `a key the phone can no longer open is one to bring again`() = runTest {
        val tracker = added()
        val lost = FitbitStore(state, lostKeySeal())
        val sync = FitbitSyncService(registry, FitbitSessions(radio, lost, registry, backgroundScope), FitbitReadings(lost, sink) { zone }, nights) { now }
        assertEquals(DeviceSyncResult.Failed(SyncFailure.Described(R.string.fitbit_sync_key_refused)), sync.sync(tracker))
        assertTrue(radio.links.isEmpty())
    }

    @Test
    fun `a sync while the live stream runs, or is still dialling, shares its session`() = runTest {
        val tracker = added()
        val sessions = sessions()
        val live = FitbitLiveStream(sessions, store, backgroundScope) { now }
        val readings = mutableListOf<LiveReading>()
        val watching = backgroundScope.launch { live.readings(tracker).collect(readings::add) }
        runCurrent()
        assertEquals(1, radio.links.size)

        assertEquals(synced(3), service(sessions).sync(tracker))
        advanceTimeBy(3_000)

        assertEquals(1, radio.links.size)
        assertEquals(mapOf(tracker.id to true), sessions.connections.value)
        assertTrue(LiveReading(LiveReadingKind.HEART_RATE, now.toEpochMilli(), 64.0) in readings)
        assertTrue(LiveReading(LiveReadingKind.STEPS, now.toEpochMilli(), 2_000.0) in readings)

        watching.cancel()
        advanceTimeBy(6_000)
        assertEquals(0, radio.up)
        assertEquals(mapOf(tracker.id to false), sessions.connections.value)

        // The next is a link of its own, and never beside the last.
        service(sessions).sync(tracker)
        assertEquals(2, radio.links.size)
        assertEquals(1, radio.mostUp)
    }

    @Test
    fun `a live link that drops is dialled again, and one whose key is refused is not`() = runTest {
        val tracker = added()
        val live = FitbitLiveStream(sessions(), store, backgroundScope) { now }
        live.readings(tracker).first()
        radio.links.single().third.hangUp(GattLinkException("link dropped"))
        assertEquals(2, live.readings(tracker).take(2).toList().size)
        assertEquals(2, radio.links.size)
        advanceTimeBy(10_000)

        makeTracker = { FakeTracker(FitbitKey(FakeTracker.KEY.id, ByteArray(16) { 9 })) }
        val watching = backgroundScope.launch { live.readings(tracker).collect {} }
        advanceTimeBy(60_000)
        assertEquals(3, radio.links.size)
        assertTrue(store.isRefused(tracker.id))
        watching.cancel()
    }

    @Test
    fun `a tracker removed takes its key, its counts and its session with it`() = runTest {
        val tracker = added()
        val sessions = sessions()
        val live = FitbitLiveStream(sessions, store, backgroundScope) { now }
        val pairing = FakeWatchPairing()
        val hold = FitbitHold(registry, store, sessions, FakeFitbitWakes(), backgroundScope) { now }
        val recorder = FitbitRecorder(store, sessions, FitbitReadings(store, sink) { zone }, nights, FakeFitbitWakes(), hold) { now }
        val relay = FitbitNotificationRelay(WatchNotificationPrefsStore(FakeSharedPreferences()), registry, store, FakeFitbitWakes(), FakeFitbitTexts, mockk(), pairing, hold, FitbitRecordIds { now.epochSecond }) { now }
        val family = FitbitDeviceFamily(state, pairing, sessions, live, recorder, relay, FitbitGpsRelay(store, FakePhoneGps(), hold), mockk(relaxed = true))
        service(sessions).sync(tracker)
        val watching = backgroundScope.launch { live.readings(tracker).collect {} }
        advanceTimeBy(5_000)
        assertEquals(1, radio.up)

        family.forget(tracker, deleteHistory = false)

        assertEquals(0, radio.up)
        assertNull(store.key(tracker.id))
        assertNull(store.counters(tracker.id))
        assertEquals(listOf("disassociate:D3:C7:69:F4:1B:21"), pairing.calls)
        watching.cancel()
    }
}
