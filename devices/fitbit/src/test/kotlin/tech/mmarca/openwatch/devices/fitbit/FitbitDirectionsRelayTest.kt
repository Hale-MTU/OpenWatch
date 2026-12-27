package tech.mmarca.openwatch.devices.fitbit

import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import java.time.Instant
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import tech.mmarca.openwatch.comaps.CoMapsGuidanceFeed
import tech.mmarca.openwatch.comaps.CoMapsNavigationRepository
import tech.mmarca.openwatch.core.performance.DispatcherProvider
import tech.mmarca.openwatch.core.security.testSeal
import tech.mmarca.openwatch.data.repository.contract.FakeDeviceRegistry
import tech.mmarca.openwatch.data.repository.contract.FakeDeviceStateRepository
import tech.mmarca.openwatch.devices.core.ble.GattLinkException
import tech.mmarca.openwatch.domain.model.BleDeviceKind
import tech.mmarca.openwatch.domain.model.CoMapsNavigationSnapshot
import tech.mmarca.openwatch.domain.model.CoMapsNavigationState

/** CoMaps' directions on a simulated tracker, over a link held while it guides, in the test's own time. */
@OptIn(ExperimentalCoroutinesApi::class)
class FitbitDirectionsRelayTest {

    private val registry = FakeDeviceRegistry()
    private val store = FitbitStore(FakeDeviceStateRepository(), testSeal())
    private var tracker = FakeTracker()
    private val radio = FakeFitbitRadio { tracker }
    private val says = MutableStateFlow<CoMapsNavigationState>(CoMapsNavigationState.NotNavigating)
    private val coMaps = mockk<CoMapsNavigationRepository> {
        every { watchLive() } returns says
        coEvery { readLive() } answers { says.value }
    }
    private val began = Instant.parse("2026-12-28T09:00:00Z")
    private val device = registry.addDevice("My tracker", "D3:C7:69:F4:1B:21", "Charge 6", emptySet(), null, BleDeviceKind.WATCH, FitbitTrackers.INTEGRATION)
        .also { store.putKey(it.id, FakeTracker.KEY) }

    private fun TestScope.relay(shown: Boolean = true): FitbitDirectionsRelay {
        store.putShowsDirections(device.id, shown)
        val now = { began.plusMillis(currentTime) }
        val dispatcher = StandardTestDispatcher(testScheduler)
        val feed = CoMapsGuidanceFeed(
            coMaps,
            backgroundScope,
            object : DispatcherProvider {
                override val main = dispatcher
                override val mainImmediate = dispatcher
                override val io = dispatcher
                override val default = dispatcher
            },
        )
        val hold = FitbitHold(registry, store, FitbitSessions(radio, store, registry, backgroundScope), FakeFitbitWakes(), backgroundScope, now)
        return FitbitDirectionsRelay(feed, coMaps, registry, store, FitbitRecordIds { now().epochSecond }, FakeFitbitWakes(), hold, backgroundScope, now).also {
            it.start()
            advanceTimeBy(5_000)
        }
    }

    private fun guides(turn: String, distance: String, street: String = "Calle Mayor") {
        says.value = CoMapsNavigationState.Active(
            CoMapsNavigationSnapshot(sampledAt = began, sessionState = "OnRoute", nextStreet = street, distanceToTurn = distance, carDirection = turn),
        )
    }

    private fun sent() = tracker.asked.count { it == "sb/records" }

    @Test
    fun `no link is held until CoMaps guides, and it goes with the guidance`() = runTest {
        relay()
        advanceTimeBy(60_000)
        assertTrue(radio.links.isEmpty())

        guides("TURN_LEFT", "450 m")
        advanceTimeBy(5_000)
        assertEquals(1, radio.up)
        val shown = tracker.records.values.single()
        assertEquals("Turn left", shown.title)
        assertEquals("450 m\nCalle Mayor", shown.text)

        says.value = CoMapsNavigationState.NotNavigating
        advanceTimeBy(5_000)
        assertTrue(tracker.records.isEmpty())
        assertEquals(0, radio.up)
    }

    @Test
    fun `a new turn pops up, a distance goes into the one that is there now and then`() = runTest {
        relay()
        guides("TURN_LEFT", "450 m")
        advanceTimeBy(5_000)
        val first = tracker.records.values.single()
        assertTrue(first.popsUp)

        for (metres in 440 downTo 330 step 10) {
            guides("TURN_LEFT", "$metres m")
            advanceTimeBy(1_000)
        }
        val quiet = tracker.records.values.single()
        assertFalse(quiet.popsUp)
        assertEquals(first.id, quiet.id)
        assertEquals(2, sent())

        guides("TURN_RIGHT", "1.2 km", "Gran Vía")
        advanceTimeBy(1_000)
        val second = tracker.records.values.single()
        assertTrue(second.popsUp)
        assertTrue(second.id != first.id)
        assertEquals("Turn right", second.title)
    }

    @Test
    fun `off, nothing is read from CoMaps and nothing sent, and switched off it is taken down`() = runTest {
        val relay = relay(shown = false)
        guides("TURN_LEFT", "450 m")
        advanceTimeBy(30_000)
        assertTrue(radio.links.isEmpty())

        relay.setShown(device.id, true)
        advanceTimeBy(5_000)
        assertEquals(1, tracker.records.size)
        relay.setShown(device.id, false)
        advanceTimeBy(5_000)
        assertTrue(tracker.records.isEmpty())
        assertEquals(0, radio.up)
    }

    @Test
    fun `after a dropped link the turn is shown once, in place of the one from before`() = runTest {
        relay()
        guides("TURN_LEFT", "450 m")
        advanceTimeBy(5_000)
        val before = tracker
        tracker = FakeTracker().also { it.records += before.records }
        before.hangUp(GattLinkException("link dropped"))
        guides("TURN_RIGHT", "80 m", "Gran Vía")
        advanceTimeBy(60_000)
        assertEquals(2, radio.links.size)
        assertEquals(listOf("Turn right"), tracker.records.values.map { it.title })
    }
}
