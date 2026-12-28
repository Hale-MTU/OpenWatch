package tech.mmarca.openwatch.features.watches.fitbit

import android.app.Application
import io.mockk.every
import io.mockk.mockk
import kotlin.time.Duration
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tech.mmarca.openwatch.comaps.CoMapsGuidanceFeed
import tech.mmarca.openwatch.comaps.CoMapsNavigationRepository
import tech.mmarca.openwatch.core.security.testSeal
import tech.mmarca.openwatch.data.repository.WatchNotificationPrefsStore
import tech.mmarca.openwatch.data.repository.contract.FakeDeviceRegistry
import tech.mmarca.openwatch.data.repository.contract.FakeDeviceStateRepository
import tech.mmarca.openwatch.devices.FakeSharedPreferences
import tech.mmarca.openwatch.devices.core.location.FakePhoneGps
import tech.mmarca.openwatch.devices.core.measure.MeasurementOutcome
import tech.mmarca.openwatch.devices.core.measure.MeasurementSink
import tech.mmarca.openwatch.devices.core.measure.PushedMeasurement
import tech.mmarca.openwatch.devices.core.pairing.FakeWatchPairing
import tech.mmarca.openwatch.devices.fitbit.FakeTracker
import tech.mmarca.openwatch.devices.fitbit.FitbitDeviceFamily
import tech.mmarca.openwatch.devices.fitbit.FitbitDirectionsRelay
import tech.mmarca.openwatch.devices.fitbit.FitbitFinder
import tech.mmarca.openwatch.devices.fitbit.FitbitGpsRelay
import tech.mmarca.openwatch.devices.fitbit.FitbitHold
import tech.mmarca.openwatch.devices.fitbit.FitbitKey
import tech.mmarca.openwatch.devices.fitbit.FitbitLiveStream
import tech.mmarca.openwatch.devices.fitbit.FitbitNights
import tech.mmarca.openwatch.devices.fitbit.FitbitNotificationRelay
import tech.mmarca.openwatch.devices.fitbit.FitbitNotificationTexts
import tech.mmarca.openwatch.devices.fitbit.FitbitRadio
import tech.mmarca.openwatch.devices.fitbit.FitbitReadings
import tech.mmarca.openwatch.devices.fitbit.FitbitRecordIds
import tech.mmarca.openwatch.devices.fitbit.FitbitRecorder
import tech.mmarca.openwatch.devices.fitbit.FitbitSessions
import tech.mmarca.openwatch.devices.fitbit.FitbitStore
import tech.mmarca.openwatch.devices.fitbit.FitbitTrackers
import tech.mmarca.openwatch.devices.fitbit.FitbitTransport
import tech.mmarca.openwatch.devices.fitbit.FitbitWakes
import tech.mmarca.openwatch.domain.model.BleDeviceKind
import tech.mmarca.openwatch.domain.model.BleSensorDevice
import tech.mmarca.openwatch.domain.model.CoMapsNavigationState
import tech.mmarca.openwatch.navigation.DeviceDetail
import tech.mmarca.openwatch.navigation.routeHandle
import tech.mmarca.openwatch.util.MainDispatcherRule

/** The Fitbit panel: what the tracker says while someone looks, its link held no longer than that, and a refused key said. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class FitbitTrackerPanelViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private var tracker = FakeTracker()
    private var up = 0
    private val radio = object : FitbitRadio {
        override suspend fun <T> withTransport(address: String, owner: String, body: suspend (FitbitTransport) -> T): T {
            up++
            try {
                return body(tracker)
            } finally {
                up--
            }
        }
    }
    private val registry = FakeDeviceRegistry()
    private val state = FakeDeviceStateRepository()
    private val store = FitbitStore(state, testSeal())
    private val device = registry.addDevice("My tracker", "D3:C7:69:F4:1B:21", "Charge 6", emptySet(), null, BleDeviceKind.WATCH, FitbitTrackers.INTEGRATION)
        .also { store.putKey(it.id, FakeTracker.KEY) }

    private val settings = WatchNotificationPrefsStore(FakeSharedPreferences()).apply { enabled = true }

    private fun TestScope.model(): FitbitTrackerPanelViewModel {
        val sessions = FitbitSessions(radio, store, registry, backgroundScope)
        val hold = FitbitHold(registry, store, sessions, wakes, backgroundScope)
        val recorder = FitbitRecorder(store, sessions, FitbitReadings(store, sink), nights, wakes, hold)
        recorder.start()
        val relay = FitbitNotificationRelay(settings, registry, store, wakes, mockk(), mockk(), FakeWatchPairing(), hold, records)
        relay.start()
        val gps = FitbitGpsRelay(store, FakePhoneGps(), hold)
        gps.start()
        val directions = FitbitDirectionsRelay(CoMapsGuidanceFeed(coMaps, backgroundScope), coMaps, registry, store, records, wakes, hold, backgroundScope)
        directions.start()
        val family = FitbitDeviceFamily(state, FakeWatchPairing(), sessions, FitbitLiveStream(sessions, store, backgroundScope), recorder, relay, gps, directions)
        return FitbitTrackerPanelViewModel(routeHandle(DeviceDetail(device.id)), registry, family, store, recorder, relay, gps, directions, FitbitFinder(sessions, wakes, texts, records))
    }

    private val guidance = MutableStateFlow<CoMapsNavigationState>(CoMapsNavigationState.NotNavigating)
    private var coMapsAllowed = false
    private val coMaps = mockk<CoMapsNavigationRepository>(relaxed = true) {
        every { watchLive() } returns guidance
        every { permissionName() } returns "app.example.maps.permission.READ_NAVIGATION_DATA"
        every { hasPermission() } answers { coMapsAllowed }
    }

    private val records = FitbitRecordIds { 1_798_448_400 }
    private val texts = mockk<FitbitNotificationTexts> {
        every { findTitle } returns "Here I am"
        every { findBody } returns "Looking"
        every { found } returns "Found it"
    }

    private val nights = FitbitNights(mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true))

    private val sink = object : MeasurementSink {
        override suspend fun accept(device: BleSensorDevice, measurements: List<PushedMeasurement>) = MeasurementOutcome(written = measurements.size)
        override suspend fun retryPending(device: BleSensorDevice?) = MeasurementOutcome()
        override val backlog = MutableStateFlow(emptyMap<String, MeasurementOutcome>())
    }
    private val wakes = object : FitbitWakes {
        override suspend fun <T> awake(body: suspend () -> T): T = body()
        override suspend fun <T> after(pause: Duration, body: suspend () -> T): T {
            delay(pause)
            return body()
        }
    }

    @Test
    fun `recording is off until switched on, and holds the link with no screen open`() = runTest(UnconfinedTestDispatcher()) {
        val model = model()
        assertFalse(model.recorded.value)
        assertEquals(0, up)

        model.setRecorded(true)
        advanceTimeBy(5_000)
        assertTrue(model.recorded.value)
        assertTrue(store.isRecorded(device.id))
        assertEquals(1, up)

        model.setRecorded(false)
        advanceTimeBy(5_000)
        assertFalse(store.isRecorded(device.id))
        assertEquals(0, up)
    }

    @Test
    fun `notifications are off until switched on, and hold the link with no screen open`() = runTest(UnconfinedTestDispatcher()) {
        val model = model()
        assertFalse(model.showsNotifications.value)

        model.setShowsNotifications(true)
        advanceTimeBy(5_000)
        assertTrue(model.showsNotifications.value)
        assertTrue(store.showsNotifications(device.id))
        assertEquals(1, up)

        model.setShowsNotifications(false)
        advanceTimeBy(5_000)
        assertFalse(store.showsNotifications(device.id))
        assertEquals(0, up)
    }

    @Test
    fun `it is known when the switch every watch shares keeps the notifications back, and when that changed on its own screen`() = runTest(UnconfinedTestDispatcher()) {
        settings.enabled = false
        val model = model()
        model.setShowsNotifications(true)
        assertFalse(model.phoneSends.value)
        settings.enabled = true
        model.refresh()
        assertTrue(model.phoneSends.value)
    }

    @Test
    fun `the phone's GPS is not lent until switched on, and holds the link with no screen open`() = runTest(UnconfinedTestDispatcher()) {
        val model = model()
        assertFalse(model.lendsGps.value)

        model.setLendsGps(true)
        advanceTimeBy(5_000)
        assertTrue(model.lendsGps.value)
        assertTrue(store.lendsGps(device.id))
        assertEquals(1, up)

        model.setLendsGps(false)
        advanceTimeBy(5_000)
        assertFalse(store.lendsGps(device.id))
        assertEquals(0, up)
    }

    @Test
    fun `directions are off until switched on, ask for CoMaps' permission, and hold no link while nobody is guided`() = runTest(UnconfinedTestDispatcher()) {
        val model = model()
        assertEquals(FitbitDirectionsState(shown = false, allowed = false), model.directionsShown.value)
        model.setShowsDirections(true)
        assertEquals(FitbitDirectionsState(shown = true, allowed = false), model.directionsShown.value)
        assertEquals("app.example.maps.permission.READ_NAVIGATION_DATA", model.directionsPermission())
        coMapsAllowed = true
        model.onDirectionsPermissionAnswered()
        assertEquals(FitbitDirectionsState(shown = true, allowed = true), model.directionsShown.value)
        assertEquals(null, model.directionsPermission())
        assertTrue(store.showsDirections(device.id))
        advanceTimeBy(5_000)
        assertEquals(0, up)
    }

    @Test
    fun `the tracker buzzes until stopped, and one that cannot be reached is said`() = runTest(UnconfinedTestDispatcher()) {
        val model = model()
        model.toggleFind(device)
        assertEquals(FitbitFindState(buzzing = true), model.find.value)
        advanceTimeBy(3_000)
        assertEquals(1, tracker.records.size)
        model.toggleFind(device)
        advanceTimeBy(3_000)
        assertEquals(FitbitFindState(), model.find.value)
        assertTrue(tracker.records.isEmpty())
        assertEquals(0, up)

        store.putKey(device.id, FitbitKey("99999999", ByteArray(16)))
        model.toggleFind(device)
        advanceTimeBy(60_000)
        assertEquals(FitbitFindState(failed = true), model.find.value)
    }

    @Test
    fun `the tracker's readings show while the screen is open, and its link ends with it`() = runTest(UnconfinedTestDispatcher()) {
        val model = model()
        assertEquals(FitbitLiveState(), model.live.value)

        val screen = launch { model.live.collect {} }
        val header = launch { model.kept.collect {} }
        advanceTimeBy(3_000)
        assertEquals(FitbitLiveState(heartRateBpm = 64, stepsToday = 4_210), model.live.value)
        assertEquals(1, up)

        // Off the wrist it has no heart rate to say; what it said last stays until the screen goes.
        tracker.liveActivity = FakeTracker.live(steps = 4_250)
        advanceTimeBy(2_000)
        assertEquals(4_250, model.live.value.stepsToday)

        screen.cancel()
        header.cancel()
        advanceTimeBy(15_000)
        assertEquals(0, up)
        assertEquals("70.8.1", store.firmware(device.id))
    }

    @Test
    fun `a tracker still to be set up is said to be`() = runTest(UnconfinedTestDispatcher()) {
        tracker = FakeTracker().apply { waitsForSetup = true }
        val model = model()
        assertFalse(model.kept.value.unmeasured)
        val screen = launch { model.live.collect {} }
        val header = launch { model.kept.collect {} }
        advanceTimeBy(5_000)
        assertTrue(model.kept.value.unmeasured)
        assertFalse(model.kept.value.keyRefused)
        screen.cancel()
        header.cancel()
    }

    @Test
    fun `a clock last found wrong is said when the screen opens`() = runTest(UnconfinedTestDispatcher()) {
        assertFalse(model().kept.value.clockWrong)
        store.putClockWrong(device.id, true)
        assertTrue(model().kept.value.clockWrong)
    }

    @Test
    fun `a key the tracker refuses is said`() = runTest(UnconfinedTestDispatcher()) {
        tracker = FakeTracker(FitbitKey(FakeTracker.KEY.id, ByteArray(16) { 9 }))
        val model = model()
        assertFalse(model.kept.value.keyRefused)
        val screen = launch { model.live.collect {} }
        val header = launch { model.kept.collect {} }
        advanceTimeBy(3_000)
        assertTrue(model.kept.value.keyRefused)
        screen.cancel()
        header.cancel()
    }
}
