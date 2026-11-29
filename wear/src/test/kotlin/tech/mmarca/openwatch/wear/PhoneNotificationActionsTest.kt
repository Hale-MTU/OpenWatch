package tech.mmarca.openwatch.wear

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.ComponentName
import android.content.Intent
import android.os.Bundle
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import tech.mmarca.openwatch.wearlink.RelayedAction
import tech.mmarca.openwatch.wearlink.RelayedNotification
import tech.mmarca.openwatch.wearlink.WearLinkNotifications
import tech.mmarca.openwatch.wearlink.WearLinkProtocol
import tech.mmarca.openwatch.wearlink.WearLinkToken
import tech.mmarca.openwatch.wearlink.WearLinkWrist
import tech.mmarca.openwatch.wearlink.WearLinkWristClient

/**
 * The wrist's actions on the phone's notifications, on Robolectric's notification manager: what
 * a notification is posted with from an `actions` field, for a phone that listens and one that
 * does not, and what its intents hand a fake dialer, through the sender and through the receiver.
 */
@RunWith(AndroidJUnit4::class)
@Config(application = OpenWatchWearApplication::class)
class PhoneNotificationActionsTest {

    private val app: OpenWatchWearApplication = ApplicationProvider.getApplicationContext()
    private val manager = app.getSystemService(NotificationManager::class.java)
    private var now = 0L
    private val notifications = PhoneNotifications(app, clock = { now })
    private val token = WearLinkToken.generate()
    private val dialer = FakeDialer()
    private val counted = mutableListOf<String>()
    private val sender = PhoneWristSender(
        tokenFor = { phone -> token.takeIf { phone == PHONE } },
        dialer = { dialer },
        notifications = notifications,
        count = { counted += it },
        clock = { now },
    )

    private val ana = RelayedNotification(
        42, "Signal", "Ana", "On my way", 1L,
        listOf(
            RelayedAction(3, RelayedAction.Kind.ANSWER),
            RelayedAction(4, RelayedAction.Kind.DECLINE),
            RelayedAction(0, RelayedAction.Kind.REPLY, "Reply"),
            RelayedAction(1, RelayedAction.Kind.PLAIN, "Mark as read"),
        ),
    )

    private fun send(notification: RelayedNotification, phone: String = PHONE, into: PhoneNotifications = notifications) =
        assertTrue(WearLinkNotifications.putLines(notification).all { into.put(phone, it) })

    private fun shown(id: Int): Notification? = shadowOf(manager).getNotification(PhoneNotifications.TAG, id)

    private fun listens(phone: String = PHONE) = notifications.phoneCapabilities(phone, setOf(WearLinkProtocol.CAP_CLOCK, WearLinkProtocol.CAP_WRIST_ACTIONS))

    private fun intentOf(pending: PendingIntent): Intent = shadowOf(pending).savedIntent

    /** A reply's intent as the system fills it in once the wearer has said or typed [text]. */
    private fun replyIntent(action: Notification.Action, text: String): Intent = Intent(intentOf(action.actionIntent)).also {
        RemoteInput.addResultsToIntent(action.remoteInputs, it, Bundle().apply { putCharSequence(action.remoteInputs.single().resultKey, text) })
    }

    @Test
    fun `a phone that listens has its actions, a reply with the system's input and smart replies, and a call's buttons in the watch's words`() {
        listens()
        send(ana)

        val posted = shown(42)!!
        assertEquals(listOf("Answer", "Decline", "Reply", "Mark as read"), posted.actions.map { it.title.toString() })
        val reply = posted.actions[2]
        assertEquals(PhoneNotificationActions.KEY_REPLY, reply.remoteInputs.single().resultKey)
        assertTrue(reply.allowGeneratedReplies)
        assertEquals(Notification.Action.SEMANTIC_ACTION_REPLY, reply.semanticAction)
        assertFalse(reply.actionIntent.isImmutable)
        assertTrue(posted.actions[3].actionIntent.isImmutable)
        assertNotNull(posted.deleteIntent)
        assertEquals(ComponentName(app, PhoneNotificationActionReceiver::class.java), intentOf(posted.deleteIntent).component)

        // A reply the phone gave no title is the watch's own word.
        send(RelayedNotification(7, title = "Bo", actions = listOf(RelayedAction(2, RelayedAction.Kind.REPLY))))
        assertEquals("Reply", shown(7)!!.actions.single().title.toString())
    }

    @Test
    fun `a phone that did not say it listens, or no longer does, has no actions and no delete intent`() {
        send(ana)
        assertNull(shown(42)!!.actions)
        assertNull(shown(42)!!.deleteIntent)

        listens()
        notifications.phoneCapabilities(PHONE, setOf(WearLinkProtocol.CAP_CLOCK))
        send(ana.copy(body = "Here"))
        assertNull(shown(42)!!.actions)
        assertNull(shown(42)!!.deleteIntent)

        // Another phone's say-so is its own.
        listens(OTHER)
        send(ana.copy(id = 43))
        assertNull(shown(43)!!.deleteIntent)
    }

    @Test
    fun `the swipe's delete intent sends NT_DISMISS to the phone that sent it, with its token, and takes it off the watch's list`() {
        listens()
        send(ana)
        send(ana.copy(id = 43))
        val swiped = intentOf(shown(42)!!.deleteIntent)
        // The system took it down; the wearer's swipe is what fires the intent.
        manager.cancel(PhoneNotifications.TAG, 42)

        sender.send(swiped)

        assertEquals(listOf(Sent(PHONE, token, WearLinkWrist.Request.Dismiss(42))), dialer.sent)
        assertEquals(listOf("notifications.wrist.done"), counted)
        // Off the list: the group's summary stays for the one left, and a resend of 42 posts it again.
        assertEquals(1, manager.activeNotifications.count { it.tag == PhoneNotifications.SUMMARY_TAG })
        send(ana)
        assertNotNull(shown(42))
    }

    @Test
    fun `one swipe's delete intent fired again within seconds dials once, a later dismissal dials again`() {
        listens()
        send(ana)
        val swiped = intentOf(shown(42)!!.deleteIntent)
        manager.cancel(PhoneNotifications.TAG, 42)

        // A Galaxy Watch8 fired the intent three times for one swipe.
        sender.send(swiped)
        now += 500
        sender.send(swiped)
        now += 500
        sender.send(swiped)

        assertEquals(listOf(Sent(PHONE, token, WearLinkWrist.Request.Dismiss(42))), dialer.sent)
        assertEquals(listOf("notifications.wrist.done", "notifications.wrist.repeat", "notifications.wrist.repeat"), counted)

        // Shown again later and swiped again: a dismissal of its own.
        now += 11_000
        send(ana)
        sender.send(intentOf(shown(42)!!.deleteIntent))
        assertEquals(2, dialer.sent.size)
    }

    @Test
    fun `the watch's own removals, an update and the reconcile dial nothing`() {
        listens()
        send(ana)
        send(ana.copy(id = 7))

        send(ana.copy(body = "Here"))
        notifications.delete(PHONE, 42)
        WearLinkNotifications.keepLines(emptyList()).forEach { notifications.keep(PHONE, it) }

        assertNull(shown(42))
        assertNull(shown(7))
        assertEquals(emptyList<Sent>(), dialer.sent)
    }

    @Test
    fun `a button sends NT_ACT by the phone's index, and a reply its text, after which the notification shows it, quietly`() {
        listens()
        send(ana)
        val posted = shown(42)!!

        sender.send(intentOf(posted.actions[3].actionIntent))
        sender.send(intentOf(posted.actions[0].actionIntent))
        sender.send(replyIntent(posted.actions[2], "On my way"))

        assertEquals(
            listOf(
                Sent(PHONE, token, WearLinkWrist.Request.Act(42, 1)),
                Sent(PHONE, token, WearLinkWrist.Request.Act(42, 3)),
                Sent(PHONE, token, WearLinkWrist.Request.Reply(42, 0, "On my way")),
            ),
            dialer.sent,
        )
        val after = shown(42)!!
        assertEquals(listOf("On my way"), after.extras.getCharSequenceArray(Notification.EXTRA_REMOTE_INPUT_HISTORY)!!.map { it.toString() })
        assertTrue(after.flags and Notification.FLAG_ONLY_ALERT_ONCE != 0)
    }

    @Test
    fun `the app's update in answer to a button does not buzz, one after half a minute does`() {
        listens()
        send(ana)
        assertEquals(0, shown(42)!!.flags and Notification.FLAG_ONLY_ALERT_ONCE)

        sender.send(intentOf(shown(42)!!.actions[3].actionIntent))
        now += 10_000
        send(ana.copy(body = "Read"))
        assertTrue(shown(42)!!.flags and Notification.FLAG_ONLY_ALERT_ONCE != 0)

        now += PhoneNotifications.QUIET_AFTER_ACTION_MILLIS
        send(ana.copy(body = "New message"))
        assertEquals(0, shown(42)!!.flags and Notification.FLAG_ONLY_ALERT_ONCE)
    }

    @Test
    fun `a notification the phone no longer has is taken down, a failed send is dropped, and a phone with no token is not dialled`() {
        listens()
        listens(OTHER)
        send(ana)
        send(ana.copy(id = 7))
        send(ana.copy(id = 8), phone = OTHER)

        dialer.outcome = WearLinkWristClient.Outcome.GONE
        sender.send(intentOf(shown(42)!!.actions[3].actionIntent))
        assertNull(shown(42))

        dialer.outcome = WearLinkWristClient.Outcome.CLOSED
        sender.send(replyIntent(shown(7)!!.actions[2], "Later"))
        // Posted again so the reply does not wait, but without the text: the phone never had it.
        assertNull(shown(7)!!.extras.getCharSequenceArray(Notification.EXTRA_REMOTE_INPUT_HISTORY))

        sender.send(intentOf(shown(8)!!.actions[3].actionIntent))
        assertNotNull(shown(8))

        assertEquals(2, dialer.sent.size)
        assertEquals(listOf("notifications.wrist.gone", "notifications.wrist.closed", "notifications.wrist.no_token"), counted)
    }

    @Test
    fun `the receiver is not exported, and the system's broadcast reaches the phone through the graph's dialer`() {
        assertFalse(app.packageManager.getReceiverInfo(ComponentName(app, PhoneNotificationActionReceiver::class.java), 0).exported)
        val graph = app.wearGraph
        val latch = FakeDialer(CountDownLatch(1))
        graph.phoneDialer = latch
        graph.trust.trust(PHONE, token, "Pixel 6 Pro")
        graph.phoneNotifications.phoneCapabilities(PHONE, setOf(WearLinkProtocol.CAP_WRIST_ACTIONS))
        send(ana, into = graph.phoneNotifications)

        shown(42)!!.deleteIntent.send()
        shadowOf(Looper.getMainLooper()).idle()

        assertTrue(latch.done!!.await(5, TimeUnit.SECONDS))
        assertEquals(listOf(Sent(PHONE, token, WearLinkWrist.Request.Dismiss(42))), latch.sent)
    }

    private data class Sent(val phone: String, val token: String, val request: WearLinkWrist.Request)

    private class FakeDialer(val done: CountDownLatch? = null) : PhoneDialer {
        val sent: MutableList<Sent> = Collections.synchronizedList(ArrayList())

        @Volatile
        var outcome = WearLinkWristClient.Outcome.DONE

        override fun send(phone: String, token: String, request: WearLinkWrist.Request): WearLinkWristClient.Outcome {
            sent += Sent(phone, token, request)
            done?.countDown()
            return outcome
        }
    }

    private companion object {
        const val PHONE = "AA:BB:CC:DD:EE:01"
        const val OTHER = "AA:BB:CC:DD:EE:02"
    }
}
