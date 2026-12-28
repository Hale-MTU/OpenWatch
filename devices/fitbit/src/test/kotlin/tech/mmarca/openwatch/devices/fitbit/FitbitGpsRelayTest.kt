package tech.mmarca.openwatch.devices.fitbit

import java.time.Instant
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tech.mmarca.openwatch.core.security.testSeal
import tech.mmarca.openwatch.data.repository.contract.FakeDeviceRegistry
import tech.mmarca.openwatch.data.repository.contract.FakeDeviceStateRepository
import tech.mmarca.openwatch.devices.core.ble.GattLinkException
import tech.mmarca.openwatch.devices.core.location.FakePhoneGps
import tech.mmarca.openwatch.devices.core.location.PhoneFix
import tech.mmarca.openwatch.devices.core.location.PhoneGpsStanding
import tech.mmarca.openwatch.domain.model.BleDeviceKind

/** The phone's GPS for a simulated tracker's workout, over a link held for it, in the test's own time. */
@OptIn(ExperimentalCoroutinesApi::class)
class FitbitGpsRelayTest {

    private val registry = FakeDeviceRegistry()
    private val store = FitbitStore(FakeDeviceStateRepository(), testSeal())
    private var tracker = FakeTracker()
    private val radio = FakeFitbitRadio { tracker }
    private val gps = FakePhoneGps()
    private val began = Instant.parse("2026-12-28T09:00:00Z")
    private val device = registry.addDevice("My tracker", "D3:C7:69:F4:1B:21", "Charge 6", emptySet(), null, BleDeviceKind.WATCH, FitbitTrackers.INTEGRATION)
        .also { store.putKey(it.id, FakeTracker.KEY) }

    private fun TestScope.relay(lent: Boolean = true): FitbitGpsRelay {
        store.putLendsGps(device.id, lent)
        val hold = FitbitHold(registry, store, FitbitSessions(radio, store, registry, backgroundScope), FakeFitbitWakes(), backgroundScope) { began.plusMillis(currentTime) }
        return FitbitGpsRelay(store, gps, hold).also {
            it.start()
            advanceTimeBy(5_000)
        }
    }

    private fun fix(second: Int) = PhoneFix(began.toEpochMilli() + second * 1_000L, 40.5, -3.25, accuracy = 4f)

    /** Drops the link under the tracker, and has another reached at the next dial. */
    private fun TestScope.linkDrops() {
        val before = tracker
        tracker = FakeTracker()
        before.hangUp(GattLinkException("link dropped"))
        runCurrent()
    }

    @Test
    fun `off until switched on, the link is then held at rest, and the phone's GPS left alone`() = runTest {
        val relay = relay(lent = false)
        assertTrue(radio.links.isEmpty())

        relay.setLent(device.id, true)
        advanceTimeBy(60_000)
        assertEquals(1, radio.up)
        assertTrue(tracker.resting)
        assertEquals(0, gps.starts)
        assertArrayEquals(FitbitPosition.NotFound.encode(), tracker.position)

        relay.setLent(device.id, false)
        runCurrent()
        assertEquals(0, radio.up)
        assertNull(tracker.position)
    }

    @Test
    fun `a workout that asks gets each fix until it no longer asks`() = runTest {
        relay()
        tracker.asksForPosition(true)
        runCurrent()
        assertEquals(1, gps.uses.size)
        gps.finds(fix(1))
        gps.finds(fix(2))
        assertEquals(2, tracker.positions.size)
        assertArrayEquals(FitbitPosition.At(began.toEpochMilli() + 2_000, 40.5, -3.25, accuracy = 4f).encode(), tracker.positions.last())

        // Asked twice, it is one workout.
        tracker.asksForPosition(true)
        runCurrent()
        assertEquals(1, gps.starts)

        tracker.asksForPosition(false)
        runCurrent()
        assertTrue(gps.uses.isEmpty())
        tracker.asksForPosition(true)
        runCurrent()
        assertEquals(2, gps.starts)
    }

    @Test
    fun `switched off, or the tracker removed, a workout under way gets no more`() = runTest {
        val relay = relay()
        tracker.asksForPosition(true)
        runCurrent()
        relay.setLent(device.id, false)
        runCurrent()
        assertTrue(gps.uses.isEmpty())

        relay.setLent(device.id, true)
        advanceTimeBy(5_000)
        tracker.asksForPosition(true)
        runCurrent()
        assertEquals(1, gps.uses.size)
        relay.forget(device.id)
        assertTrue(gps.uses.isEmpty())
    }

    @Test
    fun `without the permission nothing is read, and the tracker finds nothing`() = runTest {
        gps.stands = PhoneGpsStanding.NOT_PERMITTED
        relay()
        tracker.asksForPosition(true)
        runCurrent()
        assertEquals(0, gps.starts)
        assertEquals(0, tracker.position!!.size)
        assertTrue(tracker.positions.isEmpty())
    }

    @Test
    fun `a dropped link lets the GPS go, and the workout has it again if the tracker says it still wants it`() = runTest {
        relay()
        tracker.asksForPosition(true)
        runCurrent()
        linkDrops()
        assertTrue(gps.uses.isEmpty())

        advanceTimeBy(60_000)
        assertEquals(1, radio.up)
        assertTrue(gps.uses.isEmpty())
        tracker.says("cgps")
        advanceTimeBy(1_000)
        assertEquals(1, gps.uses.size)
        gps.finds(fix(70))
        assertEquals(1, tracker.positions.size)
        tracker.asksForPosition(false)
        runCurrent()
        assertTrue(gps.uses.isEmpty())
    }

    @Test
    fun `the tracker is told where the phone was last, again when that changed, and the phone's GPS is left alone`() = runTest {
        relay()
        assertTrue(tracker.hints.isEmpty())

        gps.known = fix(0)
        advanceTimeBy(3_600_000)
        assertEquals(1, tracker.hints.size)
        advanceTimeBy(3_600_000)
        assertEquals(1, tracker.hints.size)
        gps.known = fix(5_000)
        advanceTimeBy(3_600_000)
        assertEquals(2, tracker.hints.size)
        assertEquals(0, gps.starts)
    }

    @Test
    fun `a tracker that will have no hint gets its workout's position all the same`() = runTest {
        tracker.takesHints = false
        gps.known = fix(0)
        relay()
        advanceTimeBy(7_200_000)
        assertEquals(1, tracker.asked.count { it == "location/hint" })
        tracker.asksForPosition(true)
        runCurrent()
        assertEquals(1, gps.uses.size)
        assertEquals(1, radio.links.size)
    }

    @Test
    fun `the word that a position is wanted starts nothing by itself, nor once the tracker called for a sync instead`() = runTest {
        relay()
        tracker.says("cgps")
        advanceTimeBy(1_000)
        assertEquals(0, gps.starts)

        tracker.asksForPosition(true)
        runCurrent()
        linkDrops()
        advanceTimeBy(60_000)
        tracker.says("bsnc", "cgps")
        advanceTimeBy(1_000)
        assertEquals(1, gps.starts)
        assertTrue(gps.uses.isEmpty())
    }
}
