package tech.mmarca.openwatch.wear

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Person
import android.content.Context
import android.os.Build
import android.os.Bundle
import tech.mmarca.openwatch.wearlink.RelayedAction
import tech.mmarca.openwatch.wearlink.RelayedNotification

/**
 * A ringing call among the phone's notifications, as the watch rings for it ([PhoneNotifications]):
 * one the phone sent with a call's answer or decline, from a phone that listens for the wrist's
 * actions. The phone sends a call only while it rings, and takes it down (`NT_DEL`) once it is
 * answered, declined or missed, on the phone or anywhere else.
 *
 * Its own channel, [CHANNEL_ID], importance high with a ring's vibration, which repeats while it
 * rings (`FLAG_INSISTENT`) and stops when the call is taken down. Category call, ongoing, not in its
 * app's group, and taken down by the system after [RING_TIMEOUT_MILLIS] if the phone's removal never
 * arrives (out of reach as the call ended), so a lost `NT_DEL` cannot ring on forever.
 *
 * Posted with Android's CallStyle (`forIncomingCall`, the caller as the person, the phone's decline
 * and answer as its own buttons) where it can be: from Android 12, with both and a caller's name.
 * Android refuses a CallStyle that neither belongs to a foreground service nor has a full-screen
 * intent (NotificationManagerService throws from `notify`), so each call has one, to
 * [PhoneCallActivity]. Where the wearer or the store has not granted full-screen intents (Android
 * 14 and later, [NotificationManager.canUseFullScreenIntent]) Android removes it itself, marks the
 * notification as having asked for one, which CallStyle still counts, and shows the call as a
 * heads-up that stays; a tap opens the call screen. A call that cannot be CallStyle, or that Android
 * refuses as one, is posted as any phone notification is, with its buttons, on the call's channel
 * all the same: it is never lost.
 *
 * The call's audio is never the watch's: answered, it is on the phone or its headset.
 */
internal object PhoneCalls {

    const val CHANNEL_ID = "phone_calls"

    /** The longest the watch rings for one call: past any calling app's own ring of about a minute. */
    const val RING_TIMEOUT_MILLIS = 90_000L

    /** Buzz, pause, buzz, rest, repeated while the call rings. Fixed once the channel exists. */
    private val RING_PATTERN = longArrayOf(0L, 900L, 400L, 900L, 1_400L)

    /** Whether [notification] is a ringing call: the phone sent it with a call's answer or decline. */
    fun isRinging(notification: RelayedNotification): Boolean = notification.actions.any { it.isCall }

    /** The caller as a call shows them: the title, else the app's name; null when there is neither. */
    fun callerOf(notification: RelayedNotification): String? =
        notification.title?.takeIf { it.isNotBlank() } ?: notification.appLabel?.takeIf { it.isNotBlank() }

    private val RelayedAction.isCall: Boolean
        get() = kind == RelayedAction.Kind.ANSWER || kind == RelayedAction.Kind.DECLINE

    /**
     * [notification], a ringing call of the phone at [phone], as the system shows it: with CallStyle
     * when [callStyle], or null where it cannot be one; otherwise as any phone notification, with its
     * buttons. Posted [quiet], an update of a call that rings, it does not start the ring again.
     */
    fun build(context: Context, phone: String, notification: RelayedNotification, callStyle: Boolean, quiet: Boolean): Notification? {
        val caller = callerOf(notification)
        val screen = PhoneCallActivity.pendingIntent(context, phone, notification.id)
        val builder = Notification.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_monochrome)
            .setContentTitle(caller)
            .setSubText(notification.appLabel)
            .setCategory(Notification.CATEGORY_CALL)
            .setOngoing(true)
            .setLocalOnly(true)
            .setTimeoutAfter(RING_TIMEOUT_MILLIS)
            .setContentIntent(screen)
            .setFullScreenIntent(screen, true)
            .setOnlyAlertOnce(quiet)
            .addExtras(Bundle().apply { putString(PhoneNotifications.EXTRA_PHONE, phone) })
        notification.body?.let(builder::setContentText)
        if (notification.whenEpochMillis > 0) builder.setWhen(notification.whenEpochMillis).setShowWhen(true) else builder.setShowWhen(false)
        if (callStyle) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || caller == null) return null
            val answer = notification.actions.firstOrNull { it.kind == RelayedAction.Kind.ANSWER } ?: return null
            val decline = notification.actions.firstOrNull { it.kind == RelayedAction.Kind.DECLINE } ?: return null
            val person = Person.Builder().setName(caller).setImportant(true).build()
            builder.setStyle(
                Notification.CallStyle.forIncomingCall(
                    person,
                    PhoneNotificationActions.act(context, phone, notification.id, decline.index),
                    PhoneNotificationActions.act(context, phone, notification.id, answer.index),
                ),
            )
        } else {
            notification.body?.let { builder.setStyle(Notification.BigTextStyle().bigText(it)) }
        }
        PhoneNotificationActions.attachToCall(context, builder, phone, notification, callStyle)
        // No builder method sets it: the ring repeats until the call is taken down.
        return builder.build().apply { flags = flags or Notification.FLAG_INSISTENT }
    }

    /** Whether Android lets this app's full-screen intents open; always before Android 14, where declaring the permission was enough. */
    fun fullScreenAllowed(manager: NotificationManager?): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE ||
            runCatching { manager?.canUseFullScreenIntent() == true }.getOrDefault(false)

    /** The calls' channel: a ring's vibration, with the sound the watch's sound mode allows. */
    fun channel(context: Context): NotificationChannel =
        NotificationChannel(CHANNEL_ID, context.getString(R.string.phone_calls_channel_name), NotificationManager.IMPORTANCE_HIGH).apply {
            enableVibration(true)
            vibrationPattern = RING_PATTERN
        }
}
