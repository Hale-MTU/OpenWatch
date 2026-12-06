package tech.mmarca.openwatch.wear

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch

/**
 * Reminds the wearer to move after sitting ([MoveReminder]): a notification, which vibrates as the
 * watch's notifications do and which Do Not Disturb and bedtime mode silence. It looks each time the
 * sleep minute recorder writes its minutes, at most once a minute of wall time, on the IO dispatcher:
 * it runs no timer and wakes nothing. Not while sleep is held, nor while a workout runs, and the
 * sitting is counted again from the end of either (a night or a ride is no sitting); off with the
 * `move_reminder` setting. Notification id 6, channel `move_reminder`. One per process, held by
 * `WearGraph`; the service starts and stops it.
 */
internal class MoveReminderMonitor(
    private val context: Context,
    private val store: MetricStore,
    private val debug: DebugProtocol,
    private val settings: () -> WatchPreferences,
    private val sleepHolding: () -> Boolean,
    private val workoutRunning: () -> Boolean,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private var scope: CoroutineScope? = null

    /**
     * The last reminder's time, or the last time sleep was held or a workout ran: the sitting counts from
     * after it. A restart may remind once more, never more than that. IO dispatcher.
     */
    @Volatile
    private var lastReminded = 0L

    /** When the last look was, on the wall clock: a coroutine's delay stops while the processor sleeps. */
    @Volatile
    private var lastCheck = 0L

    /** Looks at each write of the minutes. Main thread. */
    fun start() {
        if (scope != null) return
        val looking = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        scope = looking
        looking.launch {
            store.updates(WearMetrics.SLEEP_MINUTES).drop(1).conflate().collect {
                val now = clock()
                if (now - lastCheck < CHECK_MILLIS) return@collect
                lastCheck = now
                check()
            }
        }
    }

    fun stop() {
        scope?.cancel()
        scope = null
    }

    internal fun check() {
        if (!settings().moveReminder) return
        val now = clock()
        if (sleepHolding() || workoutRunning()) {
            lastReminded = now
            return
        }
        // The window ends a minute before a row up to FRESH_MILLIS old.
        val from = now - (MoveReminder.SITTING_MINUTES + 1) * 60_000L - MoveReminder.FRESH_MILLIS
        val minutes = store.since(WearMetrics.SLEEP_MINUTES, from, ROWS)
        val steps = store.since(WearMetrics.STEPS, from, ROWS)
        if (!MoveReminder.due(minutes, steps, now, lastReminded)) return
        lastReminded = now
        debug.event("MoveReminder", "due")
        val notifications = context.getSystemService(NotificationManager::class.java) ?: return
        if (!notifications.areNotificationsEnabled()) return
        notifications.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, context.getString(R.string.move_reminder_channel), NotificationManager.IMPORTANCE_DEFAULT),
        )
        val open = PendingIntent.getActivity(context, NOTIFICATION_ID, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        notifications.notify(
            NOTIFICATION_ID,
            Notification.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_launcher_monochrome)
                .setContentTitle(context.getString(R.string.move_reminder_title))
                .setContentText(context.getString(R.string.move_reminder_body, MoveReminder.SITTING_MINUTES))
                .setContentIntent(open)
                .setAutoCancel(true)
                .setTimeoutAfter(TIMEOUT_MILLIS)
                .build(),
        )
    }

    private companion object {
        const val CHANNEL_ID = "move_reminder"

        // 1 is the link's, 2 WearPhoneRequests', 3 the workout's, 4 SyncReminder's, 5 ActivityDetectionMonitor's.
        const val NOTIFICATION_ID = 6
        const val CHECK_MILLIS = 60_000L
        const val ROWS = 120

        /** A reminder left unread is gone before the next one could come. */
        const val TIMEOUT_MILLIS = 30 * 60_000L
    }
}
