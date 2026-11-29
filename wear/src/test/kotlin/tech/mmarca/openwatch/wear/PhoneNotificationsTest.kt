package tech.mmarca.openwatch.wear

import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowNotificationManager
import tech.mmarca.openwatch.wearlink.RelayedNotification
import tech.mmarca.openwatch.wearlink.WearLinkNotifications

/** The phone's notifications as the watch shows them, from the lines the link hands it, on Robolectric's notification manager. */
@RunWith(AndroidJUnit4::class)
class PhoneNotificationsTest {

    private val app: Application = ApplicationProvider.getApplicationContext()
    private val manager = app.getSystemService(NotificationManager::class.java)
    private val shadow: ShadowNotificationManager = shadowOf(manager)
    private var now = 0L
    private val notifications = PhoneNotifications(app, clock = { now })

    private fun send(notification: RelayedNotification, phone: String = PHONE): Boolean =
        WearLinkNotifications.putLines(notification).all { notifications.put(phone, it) }

    private fun keep(vararg ids: Int, phone: String = PHONE) =
        WearLinkNotifications.keepLines(ids.toList()).forEach { notifications.keep(phone, it) }

    private fun shown(id: Int): Notification? = shadow.getNotification(PhoneNotifications.TAG, id)

    private fun phoneIds(): Set<Int> = manager.activeNotifications.filter { it.tag == PhoneNotifications.TAG }.mapTo(HashSet()) { it.id }

    @Test
    fun `a notification is posted on its last line, tagged, on its own channel, with the app as sub text`() {
        val signal = RelayedNotification(42, "Signal", "Ana", "On my way", 1_764_400_000_000L)
        val lines = WearLinkNotifications.putLines(signal)
        lines.dropLast(1).forEach { assertTrue(notifications.put(PHONE, it)) }
        assertNull(shown(42))

        assertTrue(notifications.put(PHONE, lines.last()))

        val posted = shown(42)!!
        assertEquals(PhoneNotifications.CHANNEL_ID, posted.channelId)
        assertEquals("Ana", posted.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
        assertEquals("On my way", posted.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
        assertEquals("Signal", posted.extras.getCharSequence(Notification.EXTRA_SUB_TEXT).toString())
        assertEquals(1_764_400_000_000L, posted.`when`)
        assertEquals(PHONE, posted.extras.getString(PhoneNotifications.EXTRA_PHONE))
        assertTrue(posted.flags and Notification.FLAG_LOCAL_ONLY != 0)
        assertNull(posted.contentIntent)
        assertEquals(NotificationManager.IMPORTANCE_HIGH, manager.getNotificationChannel(PhoneNotifications.CHANNEL_ID).importance)
        // It buzzes: a channel made without vibration only played the sound, and cannot be changed after.
        assertTrue(manager.getNotificationChannel(PhoneNotifications.CHANNEL_ID).shouldVibrate())
        // The watch's own ids are untagged: id 1 under no tag is not this one.
        assertNull(shadow.getNotification(null, 42))
    }

    @Test
    fun `an update replaces the notification under its id, and a delete takes it down`() {
        send(RelayedNotification(7, "Mail", "Report", "Draft", 1L))
        send(RelayedNotification(7, "Mail", "Report", "Final", 2L))

        assertEquals(setOf(7), phoneIds())
        assertEquals("Final", shown(7)!!.extras.getCharSequence(Notification.EXTRA_TEXT).toString())

        notifications.delete(PHONE, 7)
        assertEquals(emptySet<Int>(), phoneIds())
        // An id the watch does not show is answered all the same.
        notifications.delete(PHONE, 99)
    }

    @Test
    fun `the reconcile takes down every notification of the phone it does not name, and no other phone's`() {
        send(RelayedNotification(1, "Mail", "One", null, 1L))
        send(RelayedNotification(2, "Mail", "Two", null, 1L))
        send(RelayedNotification(3, "Chat", "Three", null, 1L))
        send(RelayedNotification(4, "Chat", "Other phone", null, 1L), phone = OTHER)

        keep(2)
        assertEquals(setOf(2, 4), phoneIds())

        keep()
        assertEquals(setOf(4), phoneIds())
        // Another phone's removal of an id it did not deliver changes nothing.
        notifications.delete(PHONE, 4)
        assertEquals(setOf(4), phoneIds())
    }

    @Test
    fun `the reconcile also takes down what an earlier run of the app showed`() {
        send(RelayedNotification(5, "Mail", "Before the restart", null, 1L))
        // A new process: what the system shows is all it knows.
        val restarted = PhoneNotifications(app, clock = { now })

        WearLinkNotifications.keepLines(emptyList()).forEach { restarted.keep(PHONE, it) }

        assertEquals(emptySet<Int>(), phoneIds())
    }

    @Test
    fun `a notification whose last line comes more than 30 seconds after the one before is dropped`() {
        val lines = WearLinkNotifications.putLines(RelayedNotification(8, "Mail", "Late", "Text", 1L))
        lines.dropLast(1).forEach { notifications.put(PHONE, it) }
        now += WearLinkNotifications.PARTIAL_TIMEOUT_MILLIS + 1

        assertFalse(notifications.put(PHONE, lines.last()))
        assertNull(shown(8))
    }

    @Test
    fun `a field the watch does not know is ignored, and the notification still shows`() {
        val lines = listOf(
            WearLinkNotifications.PutLine(9, 0, false, "title", "SGk"),
            WearLinkNotifications.PutLine(9, 1, false, "actions", "MDpyZXBseQ"),
            WearLinkNotifications.PutLine(9, 2, true, "when", "12"),
        )

        assertTrue(lines.all { notifications.put(PHONE, it) })
        assertEquals("Hi", shown(9)!!.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
    }

    @Test
    fun `the same notification sent again after a failed link is not posted twice`() {
        val mail = RelayedNotification(10, "Mail", "Once", null, 1L)
        send(mail)
        val first = shown(10)

        send(mail)

        assertTrue(first === shown(10))
    }

    @Test
    fun `an app's notifications are one group, under a summary once there are two, kept until the group is empty`() {
        send(RelayedNotification(11, "Chat", "Ana", null, 1L))
        assertEquals("phone:Chat", shown(11)!!.group)
        assertTrue(manager.activeNotifications.none { it.tag == PhoneNotifications.SUMMARY_TAG })

        send(RelayedNotification(12, "Chat", "Bo", null, 2L))
        val summary = manager.activeNotifications.single { it.tag == PhoneNotifications.SUMMARY_TAG }.notification
        assertEquals("phone:Chat", summary.group)
        assertTrue(summary.flags and Notification.FLAG_GROUP_SUMMARY != 0)

        // The system takes a summary's notifications down with it: one left alone keeps it.
        notifications.delete(PHONE, 12)
        assertEquals(1, manager.activeNotifications.count { it.tag == PhoneNotifications.SUMMARY_TAG })
        notifications.delete(PHONE, 11)
        assertTrue(manager.activeNotifications.none { it.tag == PhoneNotifications.SUMMARY_TAG })
    }

    private companion object {
        const val PHONE = "AA:BB:CC:DD:EE:01"
        const val OTHER = "AA:BB:CC:DD:EE:02"
    }
}
