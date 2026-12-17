package tech.mmarca.openwatch.wear

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Person
import android.content.ComponentName
import android.content.Intent
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.time.Duration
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
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import tech.mmarca.openwatch.wearlink.RelayedAction
import tech.mmarca.openwatch.wearlink.RelayedNotification
import tech.mmarca.openwatch.wearlink.WearLinkNotifications
import tech.mmarca.openwatch.wearlink.WearLinkProtocol
import tech.mmarca.openwatch.wearlink.WearLinkToken
import tech.mmarca.openwatch.wearlink.WearLinkWrist
import tech.mmarca.openwatch.wearlink.WearLinkWristClient

/**
 * A ringing call of the phone's on the watch, on Robolectric's notification manager: posted with
 * CallStyle on the call channel, ringing again and again, with its call screen full screen; posted
 * as a phone notification where CallStyle cannot be or is refused; taken down by the phone, by the
 * wearer's answer or decline and by the call screen sent away; and its answer and decline sent to
 * the phone through a fake dialer.
 */
@RunWith(AndroidJUnit4::class)
@Config(application = OpenWatchWearApplication::class)
class PhoneCallsTest {

    private val app: OpenWatchWearApplication = ApplicationProvider.getApplicationContext()
    private val manager = app.getSystemService(NotificationManager::class.java)
    private var now = 0L
    private var fullScreen = true
    private val counted = mutableListOf<String>()

    /** Set, a CallStyle is refused as Android refuses one it will not take: `notify` throws. */
    private var refuseCallStyle = false

    private val notifications = PhoneNotifications(
        app,
        clock = { now },
        count = { counted += it },
        fullScreenAllowed = { fullScreen },
        post = { manager, tag, id, notification ->
            require(!(refuseCallStyle && notification.isCallStyle)) { "CallStyle notifications must be for a foreground service or use a fullScreenIntent." }
            manager.notify(tag, id, notification)
        },
    )
    private val token = WearLinkToken.generate()
    private val dialer = FakeDialer()
    private val sender = PhoneWristSender(
        tokenFor = { phone -> token.takeIf { phone == PHONE } },
        dialer = { dialer },
        notifications = notifications,
        count = {},
        clock = { now },
    )

    private val call = RelayedNotification(
        42, "Signal", "Ana", "Incoming voice call", 1L,
        listOf(RelayedAction(2, RelayedAction.Kind.ANSWER), RelayedAction(3, RelayedAction.Kind.DECLINE)),
    )

    private val Notification.isCallStyle: Boolean
        get() = extras.getString(Notification.EXTRA_TEMPLATE) == Notification.CallStyle::class.java.name

    private fun send(notification: RelayedNotification, into: PhoneNotifications = notifications) =
        assertTrue(WearLinkNotifications.putLines(notification).all { into.put(PHONE, it) })

    private fun listens(into: PhoneNotifications = notifications) = into.phoneCapabilities(PHONE, setOf(WearLinkProtocol.CAP_WRIST_ACTIONS))

    private fun shown(id: Int): Notification? = shadowOf(manager).getNotification(PhoneNotifications.TAG, id)

    private fun intentOf(pending: PendingIntent): Intent = shadowOf(pending).savedIntent

    @Suppress("DEPRECATION")
    private fun Notification.intent(key: String): PendingIntent = extras.getParcelable<PendingIntent>(key)!!

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    /** The call screen as the notification's full-screen intent opens it. */
    private fun screenOf(id: Int): ActivityController<PhoneCallActivity> =
        Robolectric.buildActivity(PhoneCallActivity::class.java, intentOf(shown(id)!!.fullScreenIntent)).setup()

    @Test
    fun `a ringing call rings with CallStyle on the call channel, again and again, ongoing, with its screen full screen`() {
        listens()
        send(call)

        val posted = shown(42)!!
        assertTrue(posted.isCallStyle)
        assertEquals(PhoneCalls.CHANNEL_ID, posted.channelId)
        assertEquals(Notification.CATEGORY_CALL, posted.category)
        assertTrue(posted.flags and Notification.FLAG_INSISTENT != 0)
        assertTrue(posted.flags and Notification.FLAG_ONGOING_EVENT != 0)
        assertEquals(PhoneCalls.RING_TIMEOUT_MILLIS, posted.timeoutAfter)
        @Suppress("DEPRECATION")
        assertEquals("Ana", posted.extras.getParcelable<Person>(Notification.EXTRA_CALL_PERSON)!!.name)
        assertEquals(ComponentName(app, PhoneCallActivity::class.java), intentOf(posted.fullScreenIntent).component)
        assertEquals(ComponentName(app, PhoneCallActivity::class.java), intentOf(posted.contentIntent).component)
        // CallStyle's answer and decline are the phone's, each once; a swipe sends nothing to the phone.
        assertEquals(PHONE to WearLinkWrist.Request.Act(42, 2), PhoneNotificationActions.requestOf(intentOf(posted.intent(Notification.EXTRA_ANSWER_INTENT))))
        assertEquals(PHONE to WearLinkWrist.Request.Act(42, 3), PhoneNotificationActions.requestOf(intentOf(posted.intent(Notification.EXTRA_DECLINE_INTENT))))
        assertEquals(2, posted.actions.size)
        assertNull(posted.deleteIntent)
        assertNull(posted.group)
        val channel = manager.getNotificationChannel(PhoneCalls.CHANNEL_ID)
        assertEquals(NotificationManager.IMPORTANCE_HIGH, channel.importance)
        assertTrue(channel.shouldVibrate())
        assertNotNull(channel.vibrationPattern)
        assertEquals(listOf("notifications.call.call_style"), counted)
    }

    @Test
    fun `without the full-screen grant the call still rings with CallStyle, and a tap opens its screen`() {
        fullScreen = false
        listens()
        send(call)

        val posted = shown(42)!!
        // Android takes the full-screen intent off itself and shows a heads-up that stays; CallStyle counts the request.
        assertTrue(posted.isCallStyle)
        assertTrue(posted.flags and Notification.FLAG_INSISTENT != 0)
        assertEquals(ComponentName(app, PhoneCallActivity::class.java), intentOf(posted.contentIntent).component)
        assertEquals(listOf("notifications.call.full_screen_denied", "notifications.call.call_style"), counted)
    }

    @Test
    fun `a CallStyle Android refuses still rings, as a phone notification on the call channel with the buttons in the watch's words`() {
        refuseCallStyle = true
        listens()
        send(call)

        val posted = shown(42)!!
        assertFalse(posted.isCallStyle)
        assertEquals(PhoneCalls.CHANNEL_ID, posted.channelId)
        assertTrue(posted.flags and Notification.FLAG_INSISTENT != 0)
        assertTrue(posted.flags and Notification.FLAG_ONGOING_EVENT != 0)
        assertEquals(listOf("Answer", "Decline"), posted.actions.map { it.title.toString() })
        assertEquals("Incoming voice call", posted.extras.getCharSequence(Notification.EXTRA_BIG_TEXT).toString())
        assertNull(posted.deleteIntent)
        assertEquals(listOf("notifications.call.plain"), counted)
    }

    @Test
    fun `a call with only its decline, or with no caller's name, rings without CallStyle`() {
        listens()
        send(call.copy(actions = listOf(RelayedAction(3, RelayedAction.Kind.DECLINE))))
        send(call.copy(id = 43, title = null, appLabel = null))

        assertFalse(shown(42)!!.isCallStyle)
        assertEquals(listOf("Decline"), shown(42)!!.actions.map { it.title.toString() })
        assertFalse(shown(43)!!.isCallStyle)
        assertEquals(PhoneCalls.CHANNEL_ID, shown(43)!!.channelId)
        assertTrue(shown(43)!!.flags and Notification.FLAG_INSISTENT != 0)
    }

    @Test
    fun `a call from a phone that does not listen is an ordinary notification, which buzzes once`() {
        send(call)

        val posted = shown(42)!!
        assertFalse(posted.isCallStyle)
        assertEquals(PhoneNotifications.CHANNEL_ID, posted.channelId)
        assertEquals(0, posted.flags and Notification.FLAG_INSISTENT)
        assertNull(posted.actions)
    }

    @Test
    fun `the answer and the decline send NT_ACT by the phone's index, and stop the ring on the watch at once`() {
        listens()
        send(call)
        send(call.copy(id = 43))

        sender.send(intentOf(shown(42)!!.intent(Notification.EXTRA_ANSWER_INTENT)))
        sender.send(intentOf(shown(43)!!.intent(Notification.EXTRA_DECLINE_INTENT)))

        assertEquals(listOf(Sent(PHONE, token, WearLinkWrist.Request.Act(42, 2)), Sent(PHONE, token, WearLinkWrist.Request.Act(43, 3))), dialer.sent)
        assertNull(shown(42))
        assertNull(shown(43))
        // The same call sent again, after a link that failed, stays off; a change from the phone rings again.
        send(call)
        assertNull(shown(42))
        send(call.copy(body = "Incoming video call"))
        assertNotNull(shown(42))
    }

    @Test
    fun `NT_DEL and the reconcile take the call down and close its screen, and so does the ring's time`() {
        val graph = app.wearGraph
        listens(graph.phoneNotifications)
        send(call, into = graph.phoneNotifications)
        send(call.copy(id = 43), into = graph.phoneNotifications)
        send(call.copy(id = 44), into = graph.phoneNotifications)
        val first = screenOf(42)
        val second = screenOf(43)
        val third = screenOf(44)
        assertFalse(first.get().isFinishing)

        graph.phoneNotifications.delete(PHONE, 42)
        idle()
        assertTrue(first.get().isFinishing)
        assertNull(shown(42))

        WearLinkNotifications.keepLines(listOf(44)).forEach { graph.phoneNotifications.keep(PHONE, it) }
        idle()
        assertTrue(second.get().isFinishing)
        assertNull(shown(43))
        assertFalse(third.get().isFinishing)

        // The phone's removal lost: the screen closes when the ring has had its time, as the system's own timeout does.
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(PhoneCalls.RING_TIMEOUT_MILLIS))
        assertTrue(third.get().isFinishing)
        assertNull(graph.phoneNotifications.ringingCall(PHONE, 44))
    }

    @Test
    fun `the screen's answer goes as the notification's, and the screen sent away silences the call on the watch only`() {
        val graph = app.wearGraph
        val latch = FakeDialer(CountDownLatch(1))
        graph.phoneDialer = latch
        graph.trust.trust(PHONE, token, "Pixel 6 Pro")
        listens(graph.phoneNotifications)
        send(call, into = graph.phoneNotifications)
        send(call.copy(id = 43), into = graph.phoneNotifications)
        val answered = screenOf(42)

        answered.get().act(RelayedAction(2, RelayedAction.Kind.ANSWER))
        idle()

        assertTrue(latch.done!!.await(5, TimeUnit.SECONDS))
        assertEquals(listOf(Sent(PHONE, token, WearLinkWrist.Request.Act(42, 2))), latch.sent)
        assertTrue(answered.get().isFinishing)
        assertNull(shown(42))

        val swiped = screenOf(43)
        assertTrue(graph.phoneNotifications.isCallRinging)
        swiped.get().finish()
        swiped.destroy()

        assertNull(shown(43))
        assertFalse(graph.phoneNotifications.isCallRinging)
        assertNull(graph.phoneNotifications.ringingCall(PHONE, 43))
        assertEquals(1, latch.sent.size)
    }

    @Test
    fun `a screen opened for a call that no longer rings closes at once`() {
        val graph = app.wearGraph
        listens(graph.phoneNotifications)
        send(call, into = graph.phoneNotifications)
        val intent = intentOf(shown(42)!!.fullScreenIntent)
        graph.phoneNotifications.delete(PHONE, 42)

        val screen = Robolectric.buildActivity(PhoneCallActivity::class.java, intent).setup()

        assertTrue(screen.get().isFinishing)
    }

    private data class Sent(val phone: String, val token: String, val request: WearLinkWrist.Request)

    private class FakeDialer(val done: CountDownLatch? = null) : PhoneDialer {
        val sent: MutableList<Sent> = Collections.synchronizedList(ArrayList())

        override fun send(phone: String, token: String, request: WearLinkWrist.Request): WearLinkWristClient.Outcome {
            sent += Sent(phone, token, request)
            done?.countDown()
            return WearLinkWristClient.Outcome.DONE
        }
    }

    private companion object {
        const val PHONE = "AA:BB:CC:DD:EE:01"
    }
}
