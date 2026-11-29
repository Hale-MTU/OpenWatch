package tech.mmarca.openwatch.devices.notifications

import android.app.Application
import android.app.Notification
import android.app.PendingIntent
import android.app.Person
import android.content.Intent
import android.os.Bundle
import androidx.core.app.NotificationCompat
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A notification's actions as the listener captures them for a watch, from notifications built the
 * way the apps build them: CallStyle puts a call's answer and decline among the actions and under
 * its own keys, and the copy among the actions is marked as a repeat of the other. The calls are
 * built with Android's CallStyle, which AndroidX's hands over to from Android 12 (this module's
 * tests have no AndroidX resources, which its own buttons read).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WristActionMessagesTest {

    private val context: Application = ApplicationProvider.getApplicationContext()
    private val caller = Person.Builder().setName("Ana").build()

    private fun broadcast(action: String): PendingIntent =
        PendingIntent.getBroadcast(context, action.hashCode(), Intent(action).setPackage(context.packageName), PendingIntent.FLAG_IMMUTABLE)

    private fun activity(action: String): PendingIntent =
        PendingIntent.getActivity(context, action.hashCode(), Intent(action).setPackage(context.packageName), PendingIntent.FLAG_IMMUTABLE)

    private fun ringing(decline: PendingIntent, answer: PendingIntent, vararg extra: Notification.Action): Notification =
        Notification.Builder(context, "calls")
            .setSmallIcon(android.R.drawable.sym_def_app_icon)
            .setCategory(Notification.CATEGORY_CALL)
            .setStyle(Notification.CallStyle.forIncomingCall(caller, decline, answer))
            .apply { extra.forEach(::addAction) }
            .build()

    private data class Shape(val fireable: Boolean, val role: NotificationActionRole, val repeats: NotificationActionRole)

    private fun shapes(notification: Notification) =
        OpenWatchNotificationListenerService.wristActionMessages(notification).map { Shape(it.fireableFromBackground, it.role, it.repeats) }

    private val none = NotificationActionRole.NONE
    private val answer = NotificationActionRole.ANSWER_CALL
    private val decline = NotificationActionRole.DECLINE_CALL

    @Test
    fun `a dialer's call, both broadcasts, has CallStyle's own pair repeat the pair from its keys`() {
        val notification = ringing(broadcast("decline"), broadcast("answer"))

        assertThat(shapes(notification)).containsExactly(
            Shape(true, none, decline),
            Shape(true, none, answer),
            Shape(true, answer, none),
            Shape(true, decline, none),
        ).inOrder()
    }

    @Test
    fun `a Signal call, the answer an activity and the decline a broadcast, is the same with the answer not fireable`() {
        val notification = ringing(broadcast("decline"), activity("answer"))

        assertThat(shapes(notification)).containsExactly(
            Shape(true, none, decline),
            Shape(false, none, answer),
            Shape(false, answer, none),
            Shape(true, decline, none),
        ).inOrder()
    }

    @Test
    fun `a call's other button is the app's own, between CallStyle's pair, and repeats nothing`() {
        val message = Notification.Action.Builder(null, "Message", broadcast("message")).build()
        val actions = OpenWatchNotificationListenerService.wristActionMessages(ringing(broadcast("decline"), broadcast("answer"), message))

        assertThat(actions.map { it.title to it.repeats }).containsExactly(
            "Decline" to decline,
            "Message" to none,
            "Answer" to answer,
            "Answer" to none,
            "Decline" to none,
        ).inOrder()
    }

    @Test
    fun `with another intent, CallStyle's mark or the app's call mark still names the repeat, and without a call's keys nothing repeats`() {
        val keys = Bundle().apply {
            putParcelable(Notification.EXTRA_ANSWER_INTENT, broadcast("answer"))
            putParcelable(Notification.EXTRA_DECLINE_INTENT, broadcast("decline"))
        }
        val marked = Bundle().apply { putBoolean("key_action_priority", true) }
        fun call(withKeys: Boolean) = NotificationCompat.Builder(context, "calls")
            .setSmallIcon(android.R.drawable.sym_def_app_icon)
            .addAction(NotificationCompat.Action.Builder(0, "Decline", broadcast("other-decline")).addExtras(marked).build())
            .addAction(
                NotificationCompat.Action.Builder(0, "Pick up", broadcast("pick-up"))
                    .setSemanticAction(NotificationCompat.Action.SEMANTIC_ACTION_CALL)
                    .build(),
            )
            .addAction(NotificationCompat.Action.Builder(0, "Mute", broadcast("mute")).build())
            .apply { if (withKeys) addExtras(keys) }
            .build()

        assertThat(OpenWatchNotificationListenerService.wristActionMessages(call(withKeys = true)).map { it.repeats })
            .containsExactly(decline, answer, none, none, none).inOrder()
        assertThat(OpenWatchNotificationListenerService.wristActionMessages(call(withKeys = false)).map { it.repeats })
            .containsExactly(none, none, none).inOrder()
    }
}
