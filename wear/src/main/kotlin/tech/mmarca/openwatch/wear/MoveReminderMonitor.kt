package tech.mmarca.openwatch.wear

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.os.PowerManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import tech.mmarca.openwatch.wear.haptics.HapticCue
import tech.mmarca.openwatch.wear.haptics.Haptics

/**
 * Reminds the wearer to move after sitting ([MoveReminder]): the watch buzzes by itself
 * ([HapticCue.MOVE_REMINDER]) and [MoveReminderActivity] opens over the screen, which closes when the
 * wearer walks. Android only opens an activity from the background through a notification's full-screen
 * intent, so there is one, silent and taken down as the screen shows; where full-screen intents are not
 * granted it stays as a heads-up, a tap opens the screen, and it is taken down on the first walking minute
 * the monitor sees, or after [TIMEOUT_MILLIS]. Do Not Disturb, which bedtime mode switches on too, gets the
 * notification alone: no buzz, no screen, and the display stays dark. With the app's notifications or the
 * channel off there is nothing at all. It looks each time the
 * sleep minute recorder writes its minutes, at most once a minute of wall time, on the IO dispatcher:
 * it runs no timer and wakes nothing. Not while sleep is held, nor while a workout runs, nor while no
 * steps are recorded (walking would pass for sitting), and the sitting is counted again from the end of
 * each (a night or a ride is no sitting); while something else needs the screen it waits. Off with the
 * `move_reminder` setting. Notification id 6, channel `move_reminder_screen`. One per process, held by
 * `WearGraph`; the service starts and stops it.
 */
internal class MoveReminderMonitor(
    private val context: Context,
    private val store: MetricStore,
    private val debug: DebugProtocol,
    private val settings: () -> WatchPreferences,
    private val sleepHolding: () -> Boolean,
    private val workoutRunning: () -> Boolean,
    /** Whether the steps are being recorded: without them nothing tells walking from sitting. */
    private val stepsRecorded: () -> Boolean,
    /** Whether a call rings on the watch or a measurement runs: the reminder would close the one and shake the other. */
    private val screenTaken: () -> Boolean,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private var scope: CoroutineScope? = null

    /**
     * The last reminder's time, or the last time sleep was held, a workout ran or no steps were recorded: the
     * sitting counts from after it. A restart may remind once more, never more than that. IO dispatcher.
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
        // Paused for the day on the reminder's screen.
        if (now < WearSettings.moveReminderPausedUntil(context)) return
        if (sleepHolding() || workoutRunning() || !stepsRecorded()) {
            lastReminded = now
            notifications()?.cancel(NOTIFICATION_ID)
            return
        }
        // The window ends a minute before a row up to FRESH_MILLIS old.
        val from = now - (MoveReminder.SITTING_MINUTES + 1) * 60_000L - MoveReminder.FRESH_MILLIS
        val minutes = store.since(WearMetrics.SLEEP_MINUTES, from, ROWS)
        val steps = store.since(WearMetrics.STEPS, from, ROWS)
        // Walking since the reminder takes its notification down: the wearer got up.
        val remindedMinute = lastReminded - Math.floorMod(lastReminded, 60_000L)
        if (steps.any { it.epochMillis >= remindedMinute && it.steps >= MoveReminder.ACTIVE_STEPS }) notifications()?.cancel(NOTIFICATION_ID)
        if (!MoveReminder.due(minutes, steps, now, lastReminded)) return
        // Still due at the next look.
        if (screenTaken()) return
        lastReminded = now
        debug.event("MoveReminder", "due")
        remind()
    }

    /**
     * The buzz and the card: the notification's full-screen intent opens it, with the display off or on, as a
     * background start from here is blocked. The buzz is this class's own, so it asks first what the system
     * would have asked for a notification's: whether the wearer lets it through.
     */
    internal fun remind() {
        val manager = notifications() ?: return
        if (!manager.areNotificationsEnabled() || !makeChannel(manager)) return
        val open = MoveReminderActivity.pendingIntent(context, MoveReminder.SITTING_MINUTES)
        if (manager.isDoNotDisturbOn) {
            manager.notify(NOTIFICATION_ID, notification(open).build())
            return
        }
        Haptics.play(context, HapticCue.MOVE_REMINDER)
        // With the display off Android blocks the full-screen intent's start (a background start); with it on the start
        // is allowed, so the display is woken first, for a few seconds, as the activity's turnScreenOn would.
        if (context.getSystemService(PowerManager::class.java)?.isInteractive != true) wakeDisplay()
        manager.notify(NOTIFICATION_ID, notification(open).setFullScreenIntent(open, true).build())
    }

    /**
     * Makes the reminder's channel; false where the wearer has blocked it. The first version's channel was a
     * default one, and Android keeps a channel's importance, while a full-screen intent needs a high one: so
     * there is a new channel, blocked from the start where the old one was.
     */
    private fun makeChannel(manager: NotificationManager): Boolean {
        val blocked = manager.getNotificationChannel(OLD_CHANNEL_ID)?.importance == NotificationManager.IMPORTANCE_NONE
        val importance = if (blocked) NotificationManager.IMPORTANCE_NONE else NotificationManager.IMPORTANCE_HIGH
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, context.getString(R.string.move_reminder_channel), importance).apply {
                // The buzz is the monitor's own.
                enableVibration(false)
                setSound(null, null)
            },
        )
        manager.deleteNotificationChannel(OLD_CHANNEL_ID)
        return manager.getNotificationChannel(CHANNEL_ID)?.importance != NotificationManager.IMPORTANCE_NONE
    }

    private fun notification(open: PendingIntent): Notification.Builder =
        Notification.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_monochrome)
            .setContentTitle(context.getString(R.string.move_reminder_title))
            .setContentText(context.getString(R.string.move_reminder_body, MoveReminder.SITTING_MINUTES))
            .setCategory(Notification.CATEGORY_REMINDER)
            .setContentIntent(open)
            .setAutoCancel(true)
            .setTimeoutAfter(TIMEOUT_MILLIS)

    @Suppress("DEPRECATION")
    private fun wakeDisplay() {
        val power = context.getSystemService(PowerManager::class.java) ?: return
        power.newWakeLock(PowerManager.SCREEN_DIM_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP, WAKE_LOCK_TAG)
            .acquire(WAKE_MILLIS)
    }

    private fun notifications(): NotificationManager? = context.getSystemService(NotificationManager::class.java)

    companion object {
        private const val CHANNEL_ID = "move_reminder_screen"
        private const val OLD_CHANNEL_ID = "move_reminder"

        // 1 is the link's, 2 WearPhoneRequests', 3 the workout's, 4 SyncReminder's, 5 ActivityDetectionMonitor's.
        const val NOTIFICATION_ID = 6
        private const val WAKE_LOCK_TAG = "openwatch:move-reminder"
        private const val WAKE_MILLIS = 5_000L
        private const val CHECK_MILLIS = 60_000L
        private const val ROWS = 120

        /** A heads-up left unread is gone after this. */
        private const val TIMEOUT_MILLIS = 10 * 60_000L
    }
}
