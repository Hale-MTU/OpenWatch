package tech.mmarca.openwatch.devices.notifications

import android.service.notification.StatusBarNotification
import com.google.common.truth.Truth.assertThat
import io.mockk.mockk
import org.junit.After
import org.junit.Before
import org.junit.Test

/**
 * The live notifications a wrist action can still reach: a `PendingIntent` cannot be rebuilt
 * from an id, so an id the store let go of is an action that silently does nothing.
 */
class NotificationStoreTest {

    @Before
    @After
    fun empty() = NotificationStore.clearActionable()

    private fun sbn(): StatusBarNotification = mockk(relaxed = true)

    @Test
    fun `a retained notification is found by its id until it is forgotten`() {
        val posted = sbn()
        NotificationStore.retain(7L, posted)

        assertThat(NotificationStore.actionable(7L)).isSameInstanceAs(posted)

        NotificationStore.forget(7L)
        assertThat(NotificationStore.actionable(7L)).isNull()
    }

    @Test
    fun `an edit replaces the notification under the same id`() {
        val first = sbn()
        val edited = sbn()
        NotificationStore.retain(7L, first)
        NotificationStore.retain(7L, edited)

        assertThat(NotificationStore.actionable(7L)).isSameInstanceAs(edited)
    }

    @Test
    fun `it keeps as many as the watch's notification handler does, the oldest leaving first`() {
        (1L..NotificationStore.MAX_ACTIONABLE + 1L).forEach { NotificationStore.retain(it, sbn()) }

        assertThat(NotificationStore.MAX_ACTIONABLE).isEqualTo(64)
        assertThat(NotificationStore.actionable(1L)).isNull()
        assertThat(NotificationStore.actionable(2L)).isNotNull()
        assertThat(NotificationStore.actionable(NotificationStore.MAX_ACTIONABLE + 1L)).isNotNull()
    }

    @Test
    fun `an edited notification does not age out before newer ones`() {
        (1L..NotificationStore.MAX_ACTIONABLE.toLong()).forEach { NotificationStore.retain(it, sbn()) }
        // The oldest is edited, which makes it the newest.
        NotificationStore.retain(1L, sbn())
        NotificationStore.retain(1_000L, sbn())

        assertThat(NotificationStore.actionable(1L)).isNotNull()
        assertThat(NotificationStore.actionable(2L)).isNull()
    }
}
