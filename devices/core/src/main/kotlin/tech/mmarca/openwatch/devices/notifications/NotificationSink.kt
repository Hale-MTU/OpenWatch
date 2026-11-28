package tech.mmarca.openwatch.devices.notifications

/**
 * A watch family that shows the phone's notifications on its watches. The listener
 * ([OpenWatchNotificationListenerService]) is the platform's and names no watch: what it keeps
 * goes to every sink that has a watch to send to. Each family that mirrors notifications
 * implements this and binds it `@IntoSet` in its own Hilt module.
 */
interface NotificationSink {

    /**
     * A notification the listener kept: posted, edited, or gone from the phone
     * ([NotificationMsg.removed]). Called on the listener's thread, so it returns at once: the
     * sink queues the message ([PendingNotifications]) and sends it from its own scope. Every sink
     * gets every message and keeps its own queue, so none can drain or drop another's.
     */
    fun onNotification(message: NotificationMsg)

    /** Whether this family has a watch to send to. With none in any family, nothing is captured. */
    fun hasTarget(): Boolean

    /**
     * The setting of what to forward (`WatchNotificationPrefsStore`) changed, or the screen that
     * shows it was opened again: let go of what no longer applies, such as a link or a queue.
     */
    fun onConfigChanged() = Unit
}
