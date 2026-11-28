package tech.mmarca.openwatch.devices.notifications

import android.content.Context
import android.content.Intent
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
                // A plain button: fire its PendingIntent.
                actionIntent.send()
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
                actionIntent.send(context, 0, intent)
            }
            true
        } catch (error: Throwable) {
            // Normal for a notification the app has already torn down.
            Log.w(TAG, "could not perform the action", error)
            false
        }
    }
}
