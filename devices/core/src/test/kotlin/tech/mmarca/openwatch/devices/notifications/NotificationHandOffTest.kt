package tech.mmarca.openwatch.devices.notifications

import android.service.notification.StatusBarNotification
import com.google.common.truth.Truth.assertThat
import io.mockk.mockk
import org.junit.After
import org.junit.Before
import org.junit.Test

/**
 * What the listener does with a notification the filter kept: it stays actionable while it is
 * on the phone, and every watch family with a watch gets it, each in its own queue.
 */
class NotificationHandOffTest {

    /** A family as the listener sees it, keeping what it is handed in a queue of its own. */
    private class FakeSink(var hasWatch: Boolean = true, val throws: Boolean = false) : NotificationSink {
        val queue = PendingNotifications()
        var configChanges = 0

        override fun onNotification(message: NotificationMsg) {
            if (throws) error("the family's link fell over")
            queue.offer(message)
        }

        override fun hasTarget(): Boolean = hasWatch

        override fun onConfigChanged() {
            configChanges++
            queue.clear()
        }
    }

    private val failures = mutableListOf<Throwable>()

    @Before
    @After
    fun empty() = NotificationStore.clearActionable()

    private fun handOff(vararg sinks: NotificationSink) = NotificationHandOff(sinks.toSet()) { failures += it }

    private fun message(id: Long, removed: Boolean = false) = NotificationMsg(
        id = id,
        packageName = "com.example.chat",
        title = "Ada",
        body = "On my way",
        whenEpochMillis = 0L,
        categoryOrdinal = 0,
        removed = removed,
    )

    private fun sbn(): StatusBarNotification = mockk(relaxed = true)

    @Test
    fun `with no family holding a watch there is no target, so nothing is captured`() {
        val handOff = handOff(FakeSink(hasWatch = false), FakeSink(hasWatch = false))

        assertThat(handOff.targets()).isEmpty()
    }

    @Test
    fun `the targets are the families that hold a watch`() {
        val garmin = FakeSink(hasWatch = true)
        val other = FakeSink(hasWatch = false)

        assertThat(handOff(garmin, other).targets()).containsExactly(garmin)
    }

    @Test
    fun `every target gets every message, and a family without a watch gets none`() {
        val garmin = FakeSink()
        val other = FakeSink()
        val idle = FakeSink(hasWatch = false)
        val handOff = handOff(garmin, other, idle)

        val targets = handOff.targets()
        handOff.handOff(message(1), sbn(), targets)
        handOff.handOff(message(2), sbn(), targets)

        assertThat(garmin.queue.takeAll().map { it.id }).containsExactly(1L, 2L).inOrder()
        assertThat(other.queue.takeAll().map { it.id }).containsExactly(1L, 2L).inOrder()
        assertThat(idle.queue.takeAll()).isEmpty()
    }

    @Test
    fun `one family draining or clearing its queue leaves the other's whole`() {
        val garmin = FakeSink()
        val other = FakeSink()
        val handOff = handOff(garmin, other)
        val targets = handOff.targets()
        handOff.handOff(message(1), sbn(), targets)
        handOff.handOff(message(2), sbn(), targets)

        garmin.queue.takeAll()
        garmin.onConfigChanged()

        assertThat(other.queue.takeAll().map { it.id }).containsExactly(1L, 2L).inOrder()
    }

    @Test
    fun `a posted notification stays actionable, and a removed one is let go`() {
        val sink = FakeSink()
        val handOff = handOff(sink)
        val posted = sbn()

        handOff.handOff(message(5), posted, handOff.targets())
        assertThat(NotificationStore.actionable(5L)).isSameInstanceAs(posted)

        handOff.handOff(message(5, removed = true), posted, handOff.targets())
        assertThat(NotificationStore.actionable(5L)).isNull()
        // The removal still reaches the watch, so it can take the card down.
        assertThat(sink.queue.takeAll().map { it.removed }).containsExactly(false, true).inOrder()
    }

    @Test
    fun `a family that throws keeps none of the others from the message`() {
        val broken = FakeSink(throws = true)
        val garmin = FakeSink()
        val handOff = handOff(broken, garmin)

        handOff.handOff(message(1), sbn(), handOff.targets())

        assertThat(garmin.queue.takeAll().map { it.id }).containsExactly(1L)
        assertThat(failures).hasSize(1)
    }
}
