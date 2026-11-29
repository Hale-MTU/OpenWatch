package tech.mmarca.openwatch.devices.notifications

import android.annotation.SuppressLint
import android.app.ActivityOptions
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.util.Log
import androidx.core.app.RemoteInput
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject

/**
 * What a wearer chose on a relayed notification, carried out on the phone, for every watch family:
 * a dismissal as the phone's own swipe, an action by the index the watch was given, a reply as
 * the posting app reads one. A notification is reached by its id in [NotificationStore]; one the
 * phone let go of is gone, and its action is refused, never guessed.
 *
 * An action that opens an activity (a call's answer, which a Wear OS watch is offered only where
 * this holds) is started with the phone's own right to start one from the background, lent to the
 * posting app's intent ([backgroundStartOptions]). Android grants that right to an app with a
 * companion device association, so it can act on what the user does on that device; without one
 * Android refuses the start as before.
 *
 * Warnings only, and never the notification's text or id: the posting app's words stay on the phone.
 */
class NotificationActions internal constructor(
    private val context: Context,
    /** Clears a notification from the phone by its key: false when refused, null when the listener is not bound. */
    private val cancel: (key: String) -> Boolean?,
) {

    @Inject
    constructor(@ApplicationContext context: Context) : this(
        context,
        { key -> OpenWatchNotificationListenerService.instance?.dismiss(key) },
    )

    private companion object {
        const val TAG = "OVNotifyActions"
    }

    /** Clears notification [id] from the phone, as a dismissal on the wrist asks. False when it could not be. */
    fun dismiss(id: Long): Boolean {
        val sbn = NotificationStore.actionable(id)
        if (sbn == null) {
            Log.w(TAG, "no notification left to dismiss")
            return false
        }
        val dismissed = cancel(sbn.key)
        if (dismissed == null) {
            // Only when the OS has unbound us, so notification access is off anyway.
            Log.w(TAG, "not bound; cannot dismiss")
            return false
        }
        if (dismissed) NotificationStore.forget(id)
        return dismissed
    }

    /**
     * Fires action [actionIndex] of notification [id], the index [OpenWatchNotificationListenerService.wristActions]
     * gave it, with [replyText] for an action that takes text. False when it could not be.
     */
    fun perform(id: Long, actionIndex: Int, replyText: String?): Boolean {
        val sbn = NotificationStore.actionable(id)
        if (sbn == null) {
            Log.w(TAG, "no notification left to act on")
            return false
        }
        val notification = sbn.notification
        if (notification == null) {
            Log.w(TAG, "the notification has no payload")
            return false
        }
        // The same enumeration the actions were captured from.
        val action = OpenWatchNotificationListenerService
            .wristActions(notification)
            .getOrNull(actionIndex)
        val actionIntent = action?.actionIntent
        if (actionIntent == null) {
            Log.w(TAG, "the notification has no action at that index")
            return false
        }
        return try {
            val remoteInputs = action.remoteInputs
            if (remoteInputs.isNullOrEmpty()) {
                // A plain button: fire its PendingIntent; an activity with the phone's right to start one.
                val options = backgroundStartOptions(actionIntent)
                if (options == null) actionIntent.send() else actionIntent.send(context, 0, null, null, null, null, options)
            } else {
                // A reply must be delivered through RemoteInput's results bundle,
                // or most apps post an empty message.
                val results = Bundle()
                for (remoteInput in remoteInputs) {
                    results.putCharSequence(remoteInput.resultKey, replyText ?: "")
                }
                // Filled in from a service with no task of its own.
                val intent = Intent().addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                RemoteInput.addResultsToIntent(remoteInputs, intent, results)
                // Some apps read the reply as free-form text only.
                RemoteInput.setResultsSource(intent, RemoteInput.SOURCE_FREE_FORM_INPUT)
                val options = backgroundStartOptions(actionIntent)
                if (options == null) actionIntent.send(context, 0, intent) else actionIntent.send(context, 0, intent, null, null, null, options)
            }
            true
        } catch (error: Throwable) {
            // Normal for a notification the app has already torn down.
            Log.w(TAG, "could not perform the action", error)
            false
        }
    }
}

/**
 * The options that lend the phone's right to start an activity from the background to [intent]
 * when it opens one; null for any other intent, and below Android 14, where a sender's right went
 * with its intent unasked. Android 14 made the sender opt in; the right itself, for an app in the
 * background, is the companion device association's.
 */
private fun backgroundStartOptions(intent: PendingIntent): Bundle? {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE || !intent.isActivity) return null
    val mode = backgroundStartMode(Build.VERSION.SDK_INT) ?: return null
    return ActivityOptions.makeBasic().setPendingIntentBackgroundActivityStartMode(mode).toBundle()
}

/**
 * The background activity start mode the phone lends at SDK level [sdk], or null below Android 14.
 * Android 16 deprecated `ALLOWED` for `ALLOW_ALWAYS`, the one that also counts a companion app's
 * right while the app is not visible (`ALLOW_IF_VISIBLE` would not); on 14 and 15 `ALLOWED` is that
 * mode.
 */
// Ints the compiler copies in, used only from the level each names.
@SuppressLint("InlinedApi")
@Suppress("DEPRECATION")
internal fun backgroundStartMode(sdk: Int): Int? = when {
    sdk >= Build.VERSION_CODES.BAKLAVA -> ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOW_ALWAYS
    sdk >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE -> ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED
    else -> null
}
