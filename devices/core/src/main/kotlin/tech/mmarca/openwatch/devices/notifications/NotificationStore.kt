package tech.mmarca.openwatch.devices.notifications

import android.service.notification.StatusBarNotification

/**
 * The live notifications a wrist action can still reach, shared by the listener service, which
 * keeps them, and [NotificationActions], which acts on them: memory only and bounded, never
 * persisted. What is on its way to a watch is each family's own ([PendingNotifications]); the
 * setting of what to forward is `WatchNotificationPrefsStore`'s.
 */
object NotificationStore {

    /**
     * Notifications that stay actionable. A `PendingIntent` cannot be rebuilt from an id.
     * Matches the 64 the Garmin watch's notification handler keeps answerable, since the watch
     * acts by id long after the announcement.
     */
    internal const val MAX_ACTIONABLE = 64

    /** Our stable id → the live notification, oldest first. */
    private val actionable = LinkedHashMap<Long, StatusBarNotification>()

    /** Remembers [sbn] under [id] so its actions can be fired later. */
    @Synchronized
    fun retain(id: Long, sbn: StatusBarNotification) {
        // Re-inserted, so an edited notification does not age out early.
        actionable.remove(id)
        actionable[id] = sbn
        while (actionable.size > MAX_ACTIONABLE) {
            val oldest = actionable.keys.first()
            actionable.remove(oldest)
        }
    }

    @Synchronized
    fun actionable(id: Long): StatusBarNotification? = actionable[id]

    @Synchronized
    fun forget(id: Long) {
        actionable.remove(id)
    }

    @Synchronized
    fun clearActionable() {
        actionable.clear()
    }
}
