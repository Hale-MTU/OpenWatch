package tech.mmarca.openwatch.devices.wearos

import java.time.Instant
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import tech.mmarca.openwatch.data.repository.WatchNotificationPrefsStore
import tech.mmarca.openwatch.data.repository.contract.FakeDeviceRegistry
import tech.mmarca.openwatch.data.repository.contract.FakeDeviceStateRepository
import tech.mmarca.openwatch.devices.FakeSharedPreferences
import tech.mmarca.openwatch.devices.notifications.NotificationActionMsg
import tech.mmarca.openwatch.devices.notifications.NotificationActionRole
import tech.mmarca.openwatch.devices.notifications.NotificationMsg
import tech.mmarca.openwatch.domain.model.BleDeviceKind
import tech.mmarca.openwatch.domain.model.DeviceIntegration
import tech.mmarca.openwatch.wearlink.DaySummary
import tech.mmarca.openwatch.wearlink.RelayedAction

/**
 * The relay on the test's virtual clock, over a port that records each turn: the burst, the
 * removals, the per-watch switch, the reconcile, and a watch out of reach.
 */
class WearOsNotificationRelayTest {

    private val registry = FakeDeviceRegistry()
    private val state = FakeDeviceStateRepository()
    private val forwarding = WatchNotificationPrefsStore(FakeSharedPreferences()).apply { enabled = true }
    private val port = RecordingPort()
    private val watch = registry.addDevice("Galaxy Watch8", "4A:F1:89:49:3C:85", "Galaxy Watch8 (89FZ)", emptySet(), kind = BleDeviceKind.WATCH, integration = DeviceIntegration.WEAROS)

    /** The addresses the phone has a companion association with. */
    private val associations = mutableSetOf<String>()

    private fun TestScope.relay(): WearOsNotificationRelay =
        WearOsNotificationRelay(
            registry,
            WearOsNotificationSwitchStore(state),
            forwarding,
            port,
            backgroundScope,
            clock = { testScheduler.currentTime },
            associated = { it in associations },
        )

    private fun post(id: Long, body: String = "Text $id", app: String = "chat.app") =
        NotificationMsg(id = id, packageName = app, appLabel = "Chat", title = "Title $id", body = body, whenEpochMillis = 1_000L * id, categoryOrdinal = 0, removed = false)

    private fun removal(id: Long, app: String = "chat.app") = post(id, app = app).copy(removed = true)

    private fun ids(batch: WearOsNotificationBatch) = batch.posted.map { it.id }

    @Test
    fun `only an enabled Wear OS watch whose switch is on is a target, and the switch is kept per watch`() = runTest {
        val relay = relay()
        assertFalse(relay.hasTarget())

        relay.setOn(watch.id, true)
        assertTrue(relay.hasTarget())
        assertTrue(relay.isOn(watch.id))
        assertEquals("true", state.get(watch.id, "show_phone_notifications"))
        assertTrue(relay().isOn(watch.id))

        registry.updateDevice(watch.id, enabled = false)
        assertFalse(relay.hasTarget())
        relay.onNotification(post(1))
        advanceTimeBy(60_000)
        assertEquals(emptyList<WearOsNotificationBatch>(), port.batches)
    }

    @Test
    fun `a burst goes in one turn once quiet for a window, after the reconcile the first contact owes`() = runTest {
        val relay = relay().also { it.setOn(watch.id, true) }

        relay.onNotification(post(1))
        advanceTimeBy(500)
        relay.onNotification(post(2))
        advanceTimeBy(500)
        relay.onNotification(post(3))
        advanceTimeBy(1_499)
        assertEquals(0, port.batches.size)
        advanceTimeBy(2)

        val batch = port.batches.single()
        assertEquals(listOf(1, 2, 3), ids(batch))
        // The app started: what an earlier run left on the watch goes, what comes now stays.
        assertEquals(setOf(1, 2, 3), batch.keep)
        assertEquals(watch.address, port.addresses.single())
        assertEquals("Text 2", batch.posted[1].body)
        assertEquals("Chat", batch.posted[1].appLabel)
    }

    @Test
    fun `a steady stream goes by the ceiling, four seconds after its first`() = runTest {
        val relay = relay().also { it.setOn(watch.id, true) }

        // One a second: each within the window of the one before, so only the ceiling ends the wait.
        for (id in 1L..4L) {
            relay.onNotification(post(id))
            advanceTimeBy(1_000)
        }
        assertEquals(0, port.batches.size)
        advanceTimeBy(1)

        assertEquals(listOf(1, 2, 3, 4), ids(port.batches.single()))
    }

    @Test
    fun `an update sends the latest, a removal takes down what the watch shows, and one it never got costs nothing`() = runTest {
        val relay = relay().also { it.setOn(watch.id, true) }
        relay.onNotification(post(1))
        advanceTimeBy(5_000)

        relay.onNotification(post(1, body = "Edited"))
        relay.onNotification(post(2))
        relay.onNotification(removal(2))
        advanceTimeBy(5_000)
        val second = port.batches[1]
        assertEquals(listOf(1), ids(second))
        assertEquals("Edited", second.posted.single().body)
        assertEquals(emptyList<Int>(), second.deleted)
        assertNull(second.keep)

        relay.onNotification(removal(1))
        advanceTimeBy(5_000)
        assertEquals(WearOsNotificationBatch(deleted = listOf(1)), port.batches[2])

        relay.onNotification(removal(99))
        advanceTimeBy(60_000)
        assertEquals(3, port.batches.size)
    }

    @Test
    fun `what comes within a window of a turn rides the same burst, and so its session`() = runTest {
        val relay = relay().also { it.setOn(watch.id, true) }
        relay.onNotification(post(1))
        advanceTimeBy(1_600)
        relay.onNotification(post(2))
        advanceTimeBy(1_600)
        assertEquals(2, port.batches.size)
        assertSame(port.jobs[0], port.jobs[1])

        advanceTimeBy(10_000)
        relay.onNotification(post(3))
        advanceTimeBy(2_000)
        assertEquals(3, port.batches.size)
        assertNotSame(port.jobs[1], port.jobs[2])
    }

    @Test
    fun `a watch out of reach keeps its queue, is tried again from 15 seconds doubling, and the next contact reconciles`() = runTest {
        val relay = relay().also { it.setOn(watch.id, true) }
        relay.onNotification(post(1))
        advanceTimeBy(5_000)
        port.outcomes += { throw WearOsLinkFailure.NoAnswer() }
        port.outcomes += { throw WearOsLinkFailure.NoAnswer() }

        relay.onNotification(post(2))
        relay.onNotification(removal(1))
        advanceTimeBy(1_501)
        assertEquals(2, port.batches.size)
        // Out of reach: a newer one waits for the retry instead of dialling again.
        relay.onNotification(post(3))
        advanceTimeBy(14_000)
        assertEquals(2, port.batches.size)
        advanceTimeBy(1_000)
        assertEquals(3, port.batches.size)
        advanceTimeBy(29_000)
        assertEquals(3, port.batches.size)
        advanceTimeBy(1_000)

        val back = port.batches[3]
        assertEquals(listOf(2, 3), ids(back))
        // The reconcile names what the phone still shows there; 1 is gone, so the watch takes it down.
        assertEquals(setOf(2, 3), back.keep)
        assertEquals(emptyList<Int>(), back.deleted)

        relay.onNotification(post(4))
        advanceTimeBy(5_000)
        assertNull(port.batches[4].keep)
    }

    @Test
    fun `a missing Bluetooth grant is caught, and the queue waits for the next try`() = runTest {
        val relay = relay().also { it.setOn(watch.id, true) }
        port.outcomes += { throw SecurityException("BLUETOOTH_CONNECT") }

        relay.onNotification(post(1))
        advanceTimeBy(1_501)
        advanceTimeBy(15_000)

        assertEquals(2, port.batches.size)
        assertEquals(listOf(1), ids(port.batches[1]))
    }

    @Test
    fun `a watch whose app takes no notifications drops the turn and rests before the next`() = runTest {
        val relay = relay().also { it.setOn(watch.id, true) }
        port.outcomes += { false }

        relay.onNotification(post(1))
        advanceTimeBy(1_501)
        relay.onNotification(post(2))
        advanceTimeBy(14_000)
        assertEquals(1, port.batches.size)
        advanceTimeBy(1_000)

        assertEquals(listOf(2), ids(port.batches[1]))
    }

    @Test
    fun `switching a watch off drops its queue and takes down everything it shows`() = runTest {
        val relay = relay().also { it.setOn(watch.id, true) }
        relay.onNotification(post(1))
        advanceTimeBy(5_000)
        relay.onNotification(post(2))

        relay.setOn(watch.id, false)
        advanceTimeBy(5_000)

        assertEquals(WearOsNotificationBatch(keep = emptySet()), port.batches.last())
        assertEquals(2, port.batches.size)
        assertFalse(relay.hasTarget())
        assertEquals("false", state.get(watch.id, "show_phone_notifications"))
    }

    @Test
    fun `a watch switched off while out of reach is told a few times, then let be`() = runTest {
        val relay = relay().also { it.setOn(watch.id, true) }
        repeat(10) { port.outcomes += { throw WearOsLinkFailure.NoAnswer() } }

        relay.setOn(watch.id, false)
        advanceTimeBy(3_600_000)

        assertEquals(5, port.batches.size)
        assertTrue(port.batches.all { it == WearOsNotificationBatch(keep = emptySet()) })
    }

    @Test
    fun `an app switched off takes its own down, the global switch off takes them all`() = runTest {
        val relay = relay().also { it.setOn(watch.id, true) }
        relay.onNotification(post(1, app = "chat.app"))
        relay.onNotification(post(2, app = "bank.app"))
        advanceTimeBy(5_000)

        forwarding.setSends("bank.app", false)
        relay.onConfigChanged()
        advanceTimeBy(5_000)
        assertEquals(WearOsNotificationBatch(deleted = listOf(2)), port.batches[1])

        // A screen opened again with nothing changed sends nothing.
        relay.onConfigChanged()
        advanceTimeBy(5_000)
        assertEquals(2, port.batches.size)

        forwarding.enabled = false
        relay.onConfigChanged()
        advanceTimeBy(5_000)
        assertEquals(WearOsNotificationBatch(keep = emptySet()), port.batches[2])
    }

    @Test
    fun `a watch shows the newest fifty, the oldest taken down on the next turn`() = runTest {
        val relay = relay().also { it.setOn(watch.id, true) }
        for (id in 1L..51L) {
            relay.onNotification(post(id))
            if (id % 10 == 0L) advanceTimeBy(5_000)
        }
        advanceTimeBy(5_000)
        runCurrent()

        assertEquals(WearOsNotificationBatch(deleted = listOf(1)), port.batches.last())
    }

    @Test
    fun `a notification goes with its wrist actions, and only what a watch shows there may be acted on, by what it was sent`() = runTest {
        val relay = relay().also { it.setOn(watch.id, true) }
        val actions = listOf(
            NotificationActionMsg(0, "Reply", isReply = true, fireableFromBackground = true),
            NotificationActionMsg(1, "Open", isReply = false, fireableFromBackground = false),
        )
        assertNull(relay.offered(watch.id, 1))

        relay.onNotification(post(1).copy(actions = actions))
        advanceTimeBy(5_000)

        val sent = listOf(RelayedAction(0, RelayedAction.Kind.REPLY, "Reply"))
        assertEquals(sent, port.batches.single().posted.single().actions)
        assertEquals(sent, relay.offered(watch.id, 1))
        assertNull(relay.offered(watch.id, 2))
        assertNull(relay.offered("another-watch", 1))

        relay.onNotification(removal(1))
        assertNull(relay.offered(watch.id, 1))
        relay.onNotification(post(2))
        advanceTimeBy(5_000)
        assertEquals(emptyList<RelayedAction>(), relay.offered(watch.id, 2))
        relay.setOn(watch.id, false)
        assertNull(relay.offered(watch.id, 2))
    }

    @Test
    fun `a call's answer that opens an activity goes only to a watch the phone is associated with, asked at each turn`() = runTest {
        val relay = relay().also { it.setOn(watch.id, true) }
        val call = post(1).copy(
            actions = listOf(
                NotificationActionMsg(0, "Answer", isReply = false, fireableFromBackground = false, role = NotificationActionRole.ANSWER_CALL),
                NotificationActionMsg(1, "Decline", isReply = false, fireableFromBackground = true, role = NotificationActionRole.DECLINE_CALL),
            ),
        )

        relay.onNotification(call)
        advanceTimeBy(5_000)
        assertEquals(listOf(RelayedAction(1, RelayedAction.Kind.DECLINE)), port.batches.last().posted.single().actions)

        associations += watch.address
        relay.onNotification(call.copy(body = "Ringing"))
        advanceTimeBy(5_000)
        val offered = listOf(RelayedAction(0, RelayedAction.Kind.ANSWER), RelayedAction(1, RelayedAction.Kind.DECLINE))
        assertEquals(offered, port.batches.last().posted.single().actions)
        // What the wrist may now answer with.
        assertEquals(offered, relay.offered(watch.id, 1))
    }

    @Test
    fun `the switched-on watches are a flow, read from the store the first time`() = runTest {
        relay().setOn(watch.id, true)
        val relay = relay()

        assertEquals(setOf(watch.id), relay.switchedOn().value)
        relay.setOn(watch.id, false)
        assertEquals(emptySet<String>(), relay.switchedOn().value)
    }

    /** Records every turn; [outcomes] decide them in order, and past its end every turn is delivered. */
    private class RecordingPort : WearOsNodePort {
        val batches = mutableListOf<WearOsNotificationBatch>()
        val addresses = mutableListOf<String?>()
        val jobs = mutableListOf<Job?>()
        val outcomes = ArrayDeque<() -> Boolean>()

        override suspend fun pushNotifications(targetAddress: String?, targetName: String?, batch: WearOsNotificationBatch): Boolean {
            batches += batch
            addresses += targetAddress
            jobs += currentCoroutineContext()[Job]
            return outcomes.removeFirstOrNull()?.invoke() ?: true
        }

        override suspend fun checkStatus(targetAddress: String?, targetName: String?) = WearOsCompanionStatus()
        override suspend fun <T : Any> pullSeries(targetAddress: String?, targetName: String?, series: WearSeries<T>, cursor: String): WearOsSeriesPage<T>? = null
        override suspend fun liveHeartRate(targetAddress: String?, targetName: String?, onSample: (WearOsHeartRateSample) -> Unit) = false
        override suspend fun pullWatchSettings(targetAddress: String?, targetName: String?): Map<String, String>? = null
        override suspend fun setWatchSetting(targetAddress: String?, targetName: String?, key: String, value: String) = false
        override suspend fun pullWorkouts(targetAddress: String?, targetName: String?, since: Instant): WearOsWorkoutPage? = null
        override suspend fun notifyPhoneActive(targetAddress: String?, targetName: String?, at: Instant) = false
        override suspend fun pushDays(targetAddress: String?, targetName: String?, days: List<DaySummary>) = false
    }
}
