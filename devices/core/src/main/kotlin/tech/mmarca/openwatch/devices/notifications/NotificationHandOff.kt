package tech.mmarca.openwatch.devices.notifications

import android.service.notification.StatusBarNotification

/**
 * What the listener does with a notification the filter kept: it stays actionable in
 * [NotificationStore] while it is on the phone (a removal lets it go), and every watch family
 * that has a watch gets it, each into its own queue. A family that throws keeps none of the others
 * from the message; [onSinkFailure] hears of it, since a listener that throws is unbound.
 */
internal class NotificationHandOff(
    private val sinks: Set<NotificationSink>,
    private val onSinkFailure: (Throwable) -> Unit,
) {

    /** The families with a watch to send to, read once per notification. None: nothing is captured. */
    fun targets(): List<NotificationSink> = sinks.filter { it.hasTarget() }

    /** Keeps [sbn] actionable under [message]'s id, or forgets it once gone, and gives [message] to each of [targets]. */
    fun handOff(message: NotificationMsg, sbn: StatusBarNotification, targets: List<NotificationSink>) {
        if (message.removed) {
            // Gone from the phone, so its actions cannot be fired.
            NotificationStore.forget(message.id)
        } else {
            // Kept so the wrist can act on it: a PendingIntent cannot be rebuilt from an id.
            NotificationStore.retain(message.id, sbn)
        }
        for (sink in targets) {
            try {
                sink.onNotification(message)
            } catch (error: Throwable) {
                onSinkFailure(error)
            }
        }
    }
}
