package tech.mmarca.openwatch.wear

import android.app.Notification
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import tech.mmarca.openwatch.wearlink.RelayedAction
import tech.mmarca.openwatch.wearlink.RelayedNotification
import tech.mmarca.openwatch.wearlink.WearLinkWrist
import tech.mmarca.openwatch.wearlink.WearLinkWristClient

/**
 * The wrist's actions on a phone's notification ([WearLinkWrist]), as the watch offers them: each
 * action the phone sent a button, a reply with a [RemoteInput] (the system's voice, keyboard and
 * smart replies), a call's answer and decline buttons of their own in the watch's words, and the
 * delete intent the wearer's swipe fires. Only for a phone that announced it listens
 * ([PhoneNotifications.phoneCapabilities]).
 *
 * Every intent goes to [PhoneNotificationActionReceiver], which is not exported, with the
 * delivering phone's address, the notification's id and the action's index in its extras; nothing
 * of the notification's text. A delete intent is sent only when the wearer clears the
 * notification: the system's own cancel, as for the phone's `NT_DEL` or the reconcile, sends none
 * (NotificationManagerService passes `sendDelete = false` for an app's cancel).
 *
 * A ringing call ([PhoneCalls]) has no delete intent: a swipe, where the system allows one, takes it
 * off the watch only. Posted with CallStyle, its answer and decline are CallStyle's own buttons,
 * from [act], and are not added again.
 */
internal object PhoneNotificationActions {

    const val ACTION_DISMISS = "tech.mmarca.openwatch.wear.PHONE_NOTIFICATION_DISMISS"
    const val ACTION_ACT = "tech.mmarca.openwatch.wear.PHONE_NOTIFICATION_ACT"
    const val ACTION_REPLY = "tech.mmarca.openwatch.wear.PHONE_NOTIFICATION_REPLY"
    const val EXTRA_ID = "tech.mmarca.openwatch.wear.PHONE_NOTIFICATION_ID"
    const val EXTRA_INDEX = "tech.mmarca.openwatch.wear.PHONE_NOTIFICATION_ACTION"

    /** The [RemoteInput] key a reply's text comes under. */
    const val KEY_REPLY = "tech.mmarca.openwatch.wear.PHONE_NOTIFICATION_REPLY_TEXT"

    /** Adds [notification]'s actions, in the phone's order, and the dismissal to [builder]. */
    fun attach(context: Context, builder: Notification.Builder, phone: String, notification: RelayedNotification) {
        for (action in notification.actions) {
            build(context, phone, notification.id, action)?.let(builder::addAction)
        }
        builder.setDeleteIntent(pending(context, ACTION_DISMISS, phone, notification.id, index = -1, mutable = false))
    }

    /**
     * Adds a ringing call's actions to [builder], in the phone's order, without its answer and
     * decline when [callStyle] has them as its own, and no dismissal.
     */
    fun attachToCall(context: Context, builder: Notification.Builder, phone: String, notification: RelayedNotification, callStyle: Boolean) {
        for (action in notification.actions) {
            if (callStyle && (action.kind == RelayedAction.Kind.ANSWER || action.kind == RelayedAction.Kind.DECLINE)) continue
            build(context, phone, notification.id, action)?.let(builder::addAction)
        }
    }

    /** The intent that sends action [index] of notification [id] to the phone at [phone]: a button's, CallStyle's and the call screen's. */
    fun act(context: Context, phone: String, id: Int, index: Int): PendingIntent =
        pending(context, ACTION_ACT, phone, id, index, mutable = false)

    private fun build(context: Context, phone: String, id: Int, action: RelayedAction): Notification.Action? {
        val noIcon: Icon? = null
        return when (action.kind) {
            RelayedAction.Kind.ANSWER, RelayedAction.Kind.DECLINE -> {
                val label = context.getString(if (action.kind == RelayedAction.Kind.ANSWER) R.string.phone_notification_answer else R.string.phone_notification_decline)
                Notification.Action.Builder(noIcon, label, act(context, phone, id, action.index)).build()
            }
            RelayedAction.Kind.PLAIN -> {
                val title = action.title ?: return null
                Notification.Action.Builder(noIcon, title, act(context, phone, id, action.index)).build()
            }
            RelayedAction.Kind.REPLY -> {
                val label = action.title ?: context.getString(R.string.phone_notification_reply)
                // Mutable: the system fills the reply's text in.
                Notification.Action.Builder(noIcon, label, pending(context, ACTION_REPLY, phone, id, action.index, mutable = true))
                    .addRemoteInput(RemoteInput.Builder(KEY_REPLY).setLabel(label).build())
                    .setAllowGeneratedReplies(true)
                    .setSemanticAction(Notification.Action.SEMANTIC_ACTION_REPLY)
                    .build()
            }
        }
    }

    /**
     * One intent per notification, action and phone, told apart by its identifier, so each keeps its
     * own extras. Explicit, so a mutable one is allowed, and delivered in the foreground queue, so
     * the receiver has its 10 seconds.
     */
    private fun pending(context: Context, action: String, phone: String, id: Int, index: Int, mutable: Boolean): PendingIntent {
        val intent = Intent(context, PhoneNotificationActionReceiver::class.java)
            .setAction(action)
            .setIdentifier("$phone/$id/$index")
            .addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
            .putExtra(PhoneNotifications.EXTRA_PHONE, phone)
            .putExtra(EXTRA_ID, id)
            .putExtra(EXTRA_INDEX, index)
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or if (mutable) PendingIntent.FLAG_MUTABLE else PendingIntent.FLAG_IMMUTABLE
        return PendingIntent.getBroadcast(context, 0, intent, flags)
    }

    /** What [intent] asks, and of which phone; null for an intent that is not one of these. A reply's text may be blank. */
    fun requestOf(intent: Intent): Pair<String, WearLinkWrist.Request>? {
        val phone = intent.getStringExtra(PhoneNotifications.EXTRA_PHONE) ?: return null
        val id = intent.getIntExtra(EXTRA_ID, -1).takeIf { it >= 0 } ?: return null
        val index = intent.getIntExtra(EXTRA_INDEX, -1)
        val request = when (intent.action) {
            ACTION_DISMISS -> WearLinkWrist.Request.Dismiss(id)
            ACTION_ACT -> WearLinkWrist.Request.Act(id, index.takeIf { it >= 0 } ?: return null)
            ACTION_REPLY -> {
                val text = RemoteInput.getResultsFromIntent(intent)?.getCharSequence(KEY_REPLY)?.toString().orEmpty()
                WearLinkWrist.Request.Reply(id, index.takeIf { it >= 0 } ?: return null, text)
            }
            else -> return null
        }
        return phone to request
    }
}

/**
 * Takes the wearer's action on a phone notification and has [PhoneWristSender] carry it to the
 * phone on a short thread of its own, the broadcast held open until it is done (`goAsync`, within
 * the 10 seconds the dial is given). Not exported: only this app's own notifications reach it.
 */
class PhoneNotificationActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val sender = context.wearGraph.wristSender
        val pending: PendingResult? = goAsync()
        Thread({
            try {
                sender.send(intent)
            } finally {
                pending?.finish()
            }
        }, "PhoneWristSender").start()
    }
}

/**
 * Carries one of the wearer's actions to the phone that delivered the notification: the token the
 * watch holds for that phone ([WearTrustStore]), one dial ([PhoneDialer]), and the notification
 * tidied after. A dismissal is taken off the watch's list at once; after a button or a reply the
 * app's update does not buzz ([PhoneNotifications.acted]), and a ringing call stops ringing on the
 * watch before the dial; a reply's notification is posted again,
 * the text sent shown under it, so the system's reply does not wait on it; a notification the
 * phone no longer has is taken down. A failed send is dropped and counted in the debug
 * protocol, never queued. Blocking: the receiver's thread.
 */
internal class PhoneWristSender(
    private val tokenFor: (phone: String) -> String?,
    private val dialer: () -> PhoneDialer,
    private val notifications: PhoneNotifications,
    /** Counts an outcome in the debug protocol ([DebugProtocol.count]). */
    private val count: (String) -> Unit,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    /** When each notification's dismissal last went to its phone, by phone and id; seconds-old ones only. */
    private val dismissedAt = HashMap<Pair<String, Int>, Long>()

    fun send(intent: Intent) {
        val (phone, request) = PhoneNotificationActions.requestOf(intent) ?: return count(COUNT_PREFIX + "unreadable")
        // The system can fire a notification's delete intent more than once for one swipe (seen on a
        // Galaxy Watch8, 2026-11-29); the phone already answered the first, so a repeat stays here.
        if (request is WearLinkWrist.Request.Dismiss && isRepeat(phone, request.id)) return count(COUNT_PREFIX + "repeat")
        if (request is WearLinkWrist.Request.Dismiss) notifications.dismissed(phone, request.id) else notifications.acted(phone, request.id)
        if (request is WearLinkWrist.Request.Reply && request.text.isBlank()) {
            notifications.replied(phone, request.id, sent = null)
            return count(COUNT_PREFIX + "empty")
        }
        val token = tokenFor(phone) ?: run {
            count(COUNT_PREFIX + "no_token")
            if (request is WearLinkWrist.Request.Reply) notifications.replied(phone, request.id, sent = null)
            return
        }
        val outcome = dialer().send(phone, token, request)
        count(COUNT_PREFIX + outcome.name.lowercase())
        when {
            // Gone from the phone: what the watch shows of it is stale.
            outcome == WearLinkWristClient.Outcome.GONE && request !is WearLinkWrist.Request.Dismiss -> notifications.delete(phone, request.id)
            request is WearLinkWrist.Request.Reply ->
                notifications.replied(phone, request.id, sent = request.text.takeIf { outcome == WearLinkWristClient.Outcome.DONE })
        }
    }

    /** Whether [id]'s dismissal went to [phone] within [REPEAT_WINDOW_MILLIS]; otherwise it is noted as going now. */
    private fun isRepeat(phone: String, id: Int): Boolean = synchronized(dismissedAt) {
        val now = clock()
        dismissedAt.values.removeAll { now - it > REPEAT_WINDOW_MILLIS }
        val key = phone to id
        if (key in dismissedAt) return true
        dismissedAt[key] = now
        false
    }

    private companion object {
        const val COUNT_PREFIX = "notifications.wrist."

        /** A second dismissal of one notification this soon is the same swipe, not a new one. */
        const val REPEAT_WINDOW_MILLIS = 10_000L
    }
}
