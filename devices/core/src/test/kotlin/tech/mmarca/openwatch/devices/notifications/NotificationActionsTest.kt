package tech.mmarca.openwatch.devices.notifications

import android.app.ActivityOptions
import android.app.Application
import android.app.Notification
import android.app.PendingIntent
import android.content.Intent
import android.service.notification.StatusBarNotification
import androidx.core.app.NotificationCompat
import androidx.core.app.RemoteInput
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import io.mockk.every
import io.mockk.mockk
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * What a wearer chose on the wrist, carried out on the phone: the action at the index the watch
 * was given, a reply as the posting app reads one, and a dismissal as the phone's own swipe.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NotificationActionsTest {

    private val context: Application = ApplicationProvider.getApplicationContext()

    /** The keys the listener was asked to cancel; null from [cancel] is a listener not bound. */
    private val cancelled = mutableListOf<String>()
    private var bound = true
    private var cancels = true

    private val actions = NotificationActions(context) { key ->
        if (!bound) {
            null
        } else {
            if (cancels) cancelled += key
            cancels
        }
    }

    @Before
    @After
    fun empty() = NotificationStore.clearActionable()

    private fun broadcast(action: String, requestCode: Int): PendingIntent = PendingIntent.getBroadcast(
        context,
        requestCode,
        Intent(action).setPackage(context.packageName),
        PendingIntent.FLAG_MUTABLE,
    )

    private fun chat(vararg actions: NotificationCompat.Action): Notification =
        NotificationCompat.Builder(context, "chat")
            .setSmallIcon(android.R.drawable.sym_def_app_icon)
            .setContentTitle("Ada")
            .setContentText("On my way")
            .apply { actions.forEach(::addAction) }
            .build()

    private fun retain(id: Long, notification: Notification?, key: String = "0|com.example.chat|$id|null|10001") {
        val sbn = mockk<StatusBarNotification> {
            every { this@mockk.notification } returns notification
            every { this@mockk.key } returns key
        }
        NotificationStore.retain(id, sbn)
    }

    private fun sent(): List<Intent> = shadowOf(context).broadcastIntents

    @Test
    fun `a plain action fires the button at the index the watch was given`() {
        retain(
            1L,
            chat(
                NotificationCompat.Action.Builder(0, "Mark as read", broadcast("read", 1)).build(),
                NotificationCompat.Action.Builder(0, "Archive", broadcast("archive", 2)).build(),
            ),
        )

        assertThat(actions.perform(1L, actionIndex = 1, replyText = null)).isTrue()

        assertThat(sent().map { it.action }).containsExactly("archive")
    }

    @Test
    fun `a reply reaches the app through RemoteInput, as free-form text`() {
        val reply = NotificationCompat.Action.Builder(0, "Reply", broadcast("reply", 3))
            .addRemoteInput(RemoteInput.Builder("reply_text").setLabel("Reply").build())
            .build()
        retain(2L, chat(reply))

        assertThat(actions.perform(2L, actionIndex = 0, replyText = "On my way too")).isTrue()

        val delivered = sent().single()
        assertThat(delivered.action).isEqualTo("reply")
        assertThat(RemoteInput.getResultsFromIntent(delivered)?.getCharSequence("reply_text")?.toString())
            .isEqualTo("On my way too")
        assertThat(RemoteInput.getResultsSource(delivered)).isEqualTo(RemoteInput.SOURCE_FREE_FORM_INPUT)
    }

    @Test
    fun `an action that opens an activity is started with the phone's own right to start one from the background`() {
        val answer = PendingIntent.getActivity(
            context,
            10,
            Intent("answer").setPackage(context.packageName),
            PendingIntent.FLAG_IMMUTABLE,
        )
        retain(10L, chat(NotificationCompat.Action.Builder(0, "Answer", answer).build()))

        assertThat(actions.perform(10L, actionIndex = 0, replyText = null)).isTrue()

        val started = shadowOf(context).nextStartedActivityForResult
        assertThat(started.intent.action).isEqualTo("answer")
        // Android 14's mode, ALLOWED, which its options keep as a flag; 16 and later lend ALLOW_ALWAYS (below).
        assertThat(started.options?.getBoolean(BACKGROUND_START_KEY)).isTrue()
        assertThat(sent()).isEmpty()
    }

    @Test
    fun `the right is lent in the mode each Android level names for it, and below Android 14 not at all`() {
        assertThat(backgroundStartMode(37)).isEqualTo(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOW_ALWAYS)
        assertThat(backgroundStartMode(36)).isEqualTo(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOW_ALWAYS)
        @Suppress("DEPRECATION")
        assertThat(backgroundStartMode(35)).isEqualTo(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED)
        @Suppress("DEPRECATION")
        assertThat(backgroundStartMode(34)).isEqualTo(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED)
        assertThat(backgroundStartMode(33)).isNull()
    }

    @Test
    fun `an action on a notification the phone let go of does nothing`() {
        assertThat(actions.perform(3L, actionIndex = 0, replyText = null)).isFalse()
        assertThat(sent()).isEmpty()
    }

    @Test
    fun `an index past the notification's actions does nothing`() {
        retain(4L, chat(NotificationCompat.Action.Builder(0, "Mark as read", broadcast("read", 4)).build()))

        assertThat(actions.perform(4L, actionIndex = 1, replyText = null)).isFalse()
        assertThat(sent()).isEmpty()
    }

    @Test
    fun `a notification without its payload has nothing to act on`() {
        retain(5L, notification = null)

        assertThat(actions.perform(5L, actionIndex = 0, replyText = null)).isFalse()
    }

    @Test
    fun `dismissing cancels the notification on the phone by its key, and lets it go`() {
        retain(6L, chat(), key = "the-key")

        assertThat(actions.dismiss(6L)).isTrue()

        assertThat(cancelled).containsExactly("the-key")
        assertThat(NotificationStore.actionable(6L)).isNull()
    }

    @Test
    fun `a dismissal the listener refused keeps the notification actionable`() {
        retain(7L, chat())
        cancels = false

        assertThat(actions.dismiss(7L)).isFalse()
        assertThat(NotificationStore.actionable(7L)).isNotNull()
    }

    @Test
    fun `with the listener not bound nothing is dismissed`() {
        retain(8L, chat())
        bound = false

        assertThat(actions.dismiss(8L)).isFalse()
        assertThat(NotificationStore.actionable(8L)).isNotNull()
    }

    @Test
    fun `a notification the phone let go of cannot be dismissed`() {
        assertThat(actions.dismiss(9L)).isFalse()
        assertThat(cancelled).isEmpty()
    }

    private companion object {
        /** Where ActivityOptions keeps the mode in its bundle (`ComponentOptions`, hidden). */
        const val BACKGROUND_START_KEY = "android.pendingIntent.backgroundActivityAllowed"
    }
}
