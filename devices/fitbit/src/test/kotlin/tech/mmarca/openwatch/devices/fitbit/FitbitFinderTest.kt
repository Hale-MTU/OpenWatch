package tech.mmarca.openwatch.devices.fitbit

import java.time.Instant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import tech.mmarca.openwatch.core.security.testSeal
import tech.mmarca.openwatch.data.repository.contract.FakeDeviceRegistry
import tech.mmarca.openwatch.data.repository.contract.FakeDeviceStateRepository
import tech.mmarca.openwatch.devices.core.ble.GattLinkException
import tech.mmarca.openwatch.domain.model.BleDeviceKind

/** A tracker that is to be found, in the test's own time: it is sent a notification again and again, and left with none. */
@OptIn(ExperimentalCoroutinesApi::class)
class FitbitFinderTest {

    private val registry = FakeDeviceRegistry()
    private val store = FitbitStore(FakeDeviceStateRepository(), testSeal())
    private val tracker = FakeTracker()
    private val radio = FakeFitbitRadio { tracker }
    private val began = Instant.parse("2026-12-28T09:00:00Z")
    private val device = registry.addDevice("My tracker", "D3:C7:69:F4:1B:21", "Charge 6", emptySet(), null, BleDeviceKind.WATCH, FitbitTrackers.INTEGRATION)
        .also { store.putKey(it.id, FakeTracker.KEY) }
    private val stop = CompletableDeferred<Unit>()

    private fun TestScope.finder(): FitbitFinder {
        val now = { began.plusMillis(currentTime) }
        return FitbitFinder(FitbitSessions(radio, store, registry, backgroundScope), FakeFitbitWakes(), FakeFitbitTexts, FitbitRecordIds { now().epochSecond }, now)
    }

    private fun buzzes() = tracker.asked.count { it == "sb/records" }

    @Test
    fun `it buzzes again and again with one notification at a time, until the phone stops it`() = runTest {
        val finder = finder()
        val finding = async { finder.find(device, stop) }
        advanceTimeBy(14_000)
        assertTrue("${buzzes()}", buzzes() in 3..4)
        assertEquals(listOf("Here I am"), tracker.records.values.map { it.title })
        stop.complete(Unit)
        assertTrue(finding.await())
        assertTrue(tracker.records.isEmpty())
        assertEquals(0, radio.up)
    }

    @Test
    fun `the button on the tracker stops it`() = runTest {
        val finder = finder()
        val finding = async { finder.find(device, stop) }
        advanceTimeBy(10_000)
        tracker.press("Here I am", "Found it")
        assertTrue(finding.await())
        val sent = buzzes()
        advanceTimeBy(20_000)
        assertEquals(sent, buzzes())
        assertTrue(tracker.records.isEmpty())
    }

    @Test
    fun `it ends by itself after a minute`() = runTest {
        val finder = finder()
        val finding = async { finder.find(device, stop) }
        assertTrue(finding.await())
        assertTrue("$currentTime", currentTime in 60_000..70_000)
        assertTrue(tracker.records.isEmpty())
    }

    @Test
    fun `cancelled, it leaves nothing on the tracker`() = runTest {
        val finder = finder()
        val finding = async { finder.find(device, stop) }
        advanceTimeBy(10_000)
        assertEquals(1, tracker.records.size)
        finding.cancel()
        advanceTimeBy(5_000)
        assertTrue(tracker.records.isEmpty())
        assertEquals(0, radio.up)
    }

    @Test
    fun `a tracker out of reach, one that takes none, and one that goes meanwhile are not found`() = runTest {
        val finder = finder()
        radio.failure = GattLinkException("Could not connect")
        assertFalse(finder.find(device, stop))
        radio.failure = null
        tracker.takesRecords = false
        assertFalse(finder.find(device, stop))
        tracker.takesRecords = true
        val finding = async { finder.find(device, stop) }
        advanceTimeBy(10_000)
        tracker.hangUp(GattLinkException("link dropped"))
        runCurrent()
        assertFalse(finding.await())
    }
}
