package tech.mmarca.openwatch.devices.notifications

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** One family's queue: bounded, oldest out first, and drained or cleared only by its owner. */
class PendingNotificationsTest {

    private fun message(id: Long, removed: Boolean = false) = NotificationMsg(
        id = id,
        packageName = "com.example.chat",
        whenEpochMillis = 0L,
        categoryOrdinal = 0,
        removed = removed,
    )

    @Test
    fun `takeAll hands over everything in arrival order and leaves the queue empty`() {
        val queue = PendingNotifications()
        queue.offer(message(1))
        queue.offer(message(2, removed = true))

        assertThat(queue.isEmpty()).isFalse()
        assertThat(queue.takeAll().map { it.id }).containsExactly(1L, 2L).inOrder()
        assertThat(queue.takeAll()).isEmpty()
        assertThat(queue.isEmpty()).isTrue()
    }

    @Test
    fun `a full queue drops the oldest, never the newest`() {
        val queue = PendingNotifications(capacity = 3)
        (1L..5L).forEach { queue.offer(message(it)) }

        assertThat(queue.takeAll().map { it.id }).containsExactly(3L, 4L, 5L).inOrder()
    }

    @Test
    fun `the default capacity is twenty`() {
        val queue = PendingNotifications()
        (1L..25L).forEach { queue.offer(message(it)) }

        assertThat(queue.takeAll().map { it.id }).isEqualTo((6L..25L).toList())
    }

    @Test
    fun `clear drops what is queued`() {
        val queue = PendingNotifications()
        queue.offer(message(1))
        queue.clear()

        assertThat(queue.takeAll()).isEmpty()
    }

    @Test
    fun `two queues are independent, so one family cannot drain or clear another's`() {
        val garmin = PendingNotifications()
        val other = PendingNotifications()
        listOf(garmin, other).forEach { queue ->
            queue.offer(message(1))
            queue.offer(message(2))
        }

        assertThat(garmin.takeAll()).hasSize(2)
        other.offer(message(3))
        garmin.clear()

        assertThat(other.takeAll().map { it.id }).containsExactly(1L, 2L, 3L).inOrder()
    }
}
