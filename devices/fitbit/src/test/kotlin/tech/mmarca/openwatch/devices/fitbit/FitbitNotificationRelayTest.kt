package tech.mmarca.openwatch.devices.fitbit

import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import java.time.Instant
import kotlinx.coroutines.ExperimentalCoroutinesApi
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
import tech.mmarca.openwatch.data.repository.WatchNotificationPrefsStore
import tech.mmarca.openwatch.data.repository.contract.FakeDeviceRegistry
import tech.mmarca.openwatch.data.repository.contract.FakeDeviceStateRepository
import tech.mmarca.openwatch.devices.FakeSharedPreferences
import tech.mmarca.openwatch.devices.core.ble.GattLinkException
import tech.mmarca.openwatch.devices.core.pairing.FakeWatchPairing
import tech.mmarca.openwatch.devices.notifications.NotificationActionMsg
import tech.mmarca.openwatch.devices.notifications.NotificationActionRole
import tech.mmarca.openwatch.devices.notifications.NotificationActions
import tech.mmarca.openwatch.devices.notifications.NotificationFilter
import tech.mmarca.openwatch.devices.notifications.NotificationMsg
import tech.mmarca.openwatch.domain.model.BleDeviceKind

/** The phone's notifications on a simulated tracker, over a link held for them, in the test's own time. */
@OptIn(ExperimentalCoroutinesApi::class)
class FitbitNotificationRelayTest {

    private val registry = FakeDeviceRegistry()
    private val store = FitbitStore(FakeDeviceStateRepository(), testSeal())
    private val tracker = FakeTracker()
    private val radio = FakeFitbitRadio { tracker }
    private val settings = WatchNotificationPrefsStore(FakeSharedPreferences()).apply { enabled = true }
    private val actions = mockk<NotificationActions> {
        every { dismiss(any()) } returns true
        every { perform(any(), any(), any()) } returns true
    }
    private val pairing = FakeWatchPairing()
    private val began = Instant.parse("2026-12-28T09:00:00Z")
    private val device = registry.addDevice("My tracker", "D3:C7:69:F4:1B:21", "Charge 6", emptySet(), null, BleDeviceKind.WATCH, FitbitTrackers.INTEGRATION)
        .also { store.putKey(it.id, FakeTracker.KEY) }

    private fun TestScope.relay(shown: Boolean = true): FitbitNotificationRelay {
        store.putShowsNotifications(device.id, shown)
        val hold = FitbitHold(registry, store, FitbitSessions(radio, store, registry, backgroundScope), FakeFitbitWakes(), backgroundScope) { began.plusMillis(currentTime) }
        val now = { began.plusMillis(currentTime) }
        return FitbitNotificationRelay(settings, registry, store, FakeFitbitWakes(), FakeFitbitTexts, actions, pairing, hold, FitbitRecordIds { now().epochSecond }, now).also {
            it.start()
            advanceTimeBy(5_000)
        }
    }

    private fun message(id: Long, body: String = "See you at eight", removed: Boolean = false, category: Int = NotificationFilter.Category.SMS, app: String = "org.example.sms") =
        NotificationMsg(id, app, "Messages", "Alex", null, body, began.toEpochMilli(), category, removed)

    private fun TestScope.shown(): List<String?> {
        advanceTimeBy(2_000)
        return tracker.records.values.map { it.text }
    }

    @Test
    fun `off until switched on, it then shows what comes and takes down what goes, over a link at rest`() = runTest {
        val relay = relay(shown = false)
        assertFalse(relay.hasTarget())
        relay.onNotification(message(1))
        advanceTimeBy(60_000)
        assertTrue(radio.links.isEmpty())

        relay.setShown(device.id, true)
        assertTrue(relay.hasTarget())
        advanceTimeBy(5_000)
        assertEquals(1, radio.up)
        assertTrue(tracker.resting)
        relay.onNotification(message(2, "first"))
        relay.onNotification(message(3, "second"))
        assertEquals(listOf("first", "second"), shown())
        relay.onNotification(message(2, removed = true))
        assertEquals(listOf("second"), shown())

        relay.setShown(device.id, false)
        runCurrent()
        assertEquals(0, radio.up)
    }

    @Test
    fun `one that says something new is shown anew, one that says the same is left alone`() = runTest {
        val relay = relay()
        relay.onNotification(message(1, "one new message"))
        assertEquals(listOf("one new message"), shown())
        relay.onNotification(message(1, "one new message").copy(whenEpochMillis = began.toEpochMilli() + 900))
        relay.onNotification(message(1, "one new message"))
        shown()
        assertEquals(1, tracker.asked.count { it == "sb/records" })
        relay.onNotification(message(1, "two new messages"))
        assertEquals(listOf("two new messages"), shown())
    }

    @Test
    fun `an app that is not to send sends nothing, and the switch for all of them lets the link go`() = runTest {
        val relay = relay()
        settings.setBlocked("org.example.game", true)
        relay.onNotification(message(1, app = "org.example.game"))
        assertTrue(shown().isEmpty())
        settings.enabled = false
        relay.onConfigChanged()
        runCurrent()
        assertFalse(relay.hasTarget())
        assertEquals(0, radio.up)
    }

    @Test
    fun `what comes while the tracker is away waits for it, unless it goes again`() = runTest {
        val relay = relay()
        relay.onNotification(message(1, "before"))
        assertEquals(listOf("before"), shown())
        tracker.hangUp(GattLinkException("link dropped"))
        radio.failure = GattLinkException("Could not connect")
        runCurrent()
        assertEquals(0, radio.up)
        relay.onNotification(message(1, removed = true))
        relay.onNotification(message(2, "a call", category = NotificationFilter.Category.INCOMING_CALL))
        relay.onNotification(message(2, removed = true))
        relay.onNotification(message(3, "meanwhile"))
        advanceTimeBy(60_000)
        assertEquals(1, tracker.records.size)
    }

    @Test
    fun `who calls comes first, and is gone when it stops ringing`() = runTest {
        val relay = relay()
        relay.onNotification(message(1, "first"))
        relay.onNotification(message(2, "+34 600 000 000", category = NotificationFilter.Category.INCOMING_CALL))
        assertEquals(listOf("+34 600 000 000", "first"), shown())
        assertTrue(tracker.records.values.first().isCall)
        relay.onNotification(message(2, removed = true))
        assertEquals(listOf("first"), shown())
    }

    @Test
    fun `what the wearer does with one is carried out on the phone`() = runTest {
        val relay = relay()
        val reply = NotificationActionMsg(index = 1, title = "Reply", isReply = true, fireableFromBackground = true)
        relay.onNotification(message(1).copy(title = "Alex", actions = listOf(NotificationActionMsg(0, "Open", isReply = false, fireableFromBackground = false), reply)))
        relay.onNotification(message(2).copy(title = "Bill", actions = listOf(NotificationActionMsg(0, "Mark as read", isReply = false, fireableFromBackground = true)), dismissable = false))
        shown()
        assertEquals(listOf(setOf("Reply > OK", "Reply > On my way", "Clear"), setOf("Mark as read")), tracker.records.values.map { it.buttons })

        tracker.press("Alex", "Reply > On my way")
        tracker.press("Bill", "Mark as read")
        shown()
        verify(exactly = 1) { actions.perform(1, 1, "On my way") }
        verify(exactly = 1) { actions.perform(2, 0, null) }

        // Cleared there it is gone there, and is not asked to go again when the phone lets go of it.
        tracker.press("Alex", "Clear")
        shown()
        verify(exactly = 1) { actions.dismiss(1) }
        relay.onNotification(message(1, removed = true))
        shown()
        assertEquals(0, tracker.asked.count { it == "sb/delete-records" })
    }

    @Test
    fun `a call is answered or declined there, where the phone lets this app`() = runTest {
        val buttons = listOf(
            NotificationActionMsg(0, "Hang up", isReply = false, fireableFromBackground = true, repeats = NotificationActionRole.DECLINE_CALL),
            NotificationActionMsg(1, "Answer", isReply = false, fireableFromBackground = false, role = NotificationActionRole.ANSWER_CALL),
            NotificationActionMsg(2, "Decline", isReply = false, fireableFromBackground = true, role = NotificationActionRole.DECLINE_CALL),
        )
        val call = message(5, "+34 600 000 000", category = NotificationFilter.Category.INCOMING_CALL).copy(title = "Mum", actions = buttons, dismissable = false)
        val relay = relay()
        relay.onNotification(call)
        shown()
        assertEquals(setOf(FakeRecord.DECLINE), tracker.records.values.single().buttons)
        tracker.press("Mum", FakeRecord.DECLINE)
        shown()
        verify(exactly = 1) { actions.perform(5, 2, null) }

        relay.onNotification(call.copy(removed = true))
        pairing.associated += device.address
        relay.onNotification(call.copy(id = 6))
        shown()
        tracker.press("Mum", FakeRecord.ANSWER)
        shown()
        verify(exactly = 1) { actions.perform(6, 1, null) }
    }

    @Test
    fun `one the wearer cleared on the tracker, or it will not have, holds up no other`() = runTest {
        val relay = relay()
        relay.onNotification(message(1, "first"))
        shown()
        tracker.takesRecords = false
        relay.onNotification(message(2, "refused"))
        relay.onNotification(message(1, removed = true))
        shown()
        tracker.takesRecords = true
        relay.onNotification(message(3, "third"))
        assertEquals(listOf("first", "third"), shown())
        assertEquals(1, radio.links.size)
    }

    @Test
    fun `of very many the newest are kept`() = runTest {
        val relay = relay()
        for (id in 1L..30L) relay.onNotification(message(id, "number $id"))
        advanceTimeBy(20_000)
        assertEquals((11..30).map { "number $it" }.toSet(), shown().toSet())
    }
}
