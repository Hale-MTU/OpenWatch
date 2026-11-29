package tech.mmarca.openwatch.wear

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Bundle
import android.os.SystemClock
import tech.mmarca.openwatch.wearlink.RelayedNotification
import tech.mmarca.openwatch.wearlink.WearLinkNotifications

/**
 * The phone's notifications on the watch, as the phone relays them (`NT_PUT`, `NT_DEL`,
 * `NT_KEEP`, [WearLinkNotifications]): each one the watch's own notification on the
 * [CHANNEL_ID] channel, which buzzes, tagged [TAG] under the phone's id for it, so an update
 * replaces it and the watch's own notifications (ids 1 to 5, untagged) are never touched. The app's
 * name is the sub text and the notifications of one app are one group, under a summary of its own
 * (tagged [SUMMARY_TAG]) once it holds two. The phone that delivered each is kept with it, in its extras
 * ([EXTRA_PHONE]) and here: a reconcile takes down only that phone's, and a later build answers
 * the wrist's actions to it. A tap opens nothing yet, and a swipe clears it on the watch only.
 *
 * Nothing is written down: the lines are put together in memory ([WearLinkNotifications.Assembler]),
 * and the notifications live in the system's memory until they are taken down. One per process,
 * held by [WearGraph]; called on the link's threads, two at once at most.
 */
class PhoneNotifications(
    private val context: Context,
    clock: () -> Long = SystemClock::elapsedRealtime,
) {
    private val manager: NotificationManager? = context.getSystemService(NotificationManager::class.java)
    private val assembler = WearLinkNotifications.Assembler(clock)
    private val lock = Any()

    /** What each shown notification came as and from which phone, so a resend of the same one stays silent. */
    private val shown = HashMap<Int, Shown>()

    private class Shown(val phone: String, val notification: RelayedNotification)

    @Volatile
    private var channelMade = false

    /** One `NT_PUT` line from the phone at [phone]; on the last, the notification is shown. False for a line the watch refuses. */
    fun put(phone: String, line: WearLinkNotifications.PutLine): Boolean = when (val result = assembler.put(phone, line)) {
        WearLinkNotifications.Assembler.Result.Taken -> true
        WearLinkNotifications.Assembler.Result.Refused -> false
        is WearLinkNotifications.Assembler.Result.Complete -> {
            show(phone, result.value)
            true
        }
    }

    /** The phone at [phone] took its notification [id] down. One another phone delivered under that id stays. */
    fun delete(phone: String, id: Int) {
        synchronized(lock) {
            val from = shown[id]?.phone ?: phoneOf(id)
            if (from != null && from != phone) return
            shown.remove(id)
            runCatching { manager?.cancel(TAG, id) }
            refreshSummaries()
        }
    }

    /** One `NT_KEEP` line from the phone at [phone]; on the last, every notification of that phone it does not name goes. */
    fun keep(phone: String, line: WearLinkNotifications.KeepLine): Boolean = when (val result = assembler.keep(phone, line)) {
        WearLinkNotifications.Assembler.Result.Taken -> true
        WearLinkNotifications.Assembler.Result.Refused -> false
        is WearLinkNotifications.Assembler.Result.Complete -> {
            reconcile(phone, result.value)
            true
        }
    }

    private fun show(phone: String, notification: RelayedNotification) {
        val manager = manager ?: return
        synchronized(lock) {
            val before = shown[notification.id]
            // A batch the phone sent again after a link that failed: shown already, no second buzz.
            if (before != null && before.phone == phone && before.notification == notification) return
            // Without the grant nothing shows; the phone still counts it delivered.
            if (!manager.areNotificationsEnabled()) return
            makeChannel(manager)
            runCatching { manager.notify(TAG, notification.id, build(phone, notification)) }.onSuccess {
                shown[notification.id] = Shown(phone, notification)
                refreshSummaries()
            }
        }
    }

    private fun reconcile(phone: String, keep: Set<Int>) {
        synchronized(lock) {
            // The system's list too: a restart of this app forgets what it showed, the system does not.
            val ids = shown.keys + activeIds()
            for (id in ids) {
                if (id in keep) continue
                val from = shown[id]?.phone ?: phoneOf(id)
                if (from != null && from != phone) continue
                shown.remove(id)
                runCatching { manager?.cancel(TAG, id) }
            }
            refreshSummaries()
        }
    }

    private fun build(phone: String, notification: RelayedNotification): Notification {
        val builder = Notification.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_monochrome)
            .setContentTitle(notification.title ?: notification.appLabel)
            .setSubText(notification.appLabel)
            .setLocalOnly(true)
            .addExtras(Bundle().apply { putString(EXTRA_PHONE, phone) })
        notification.body?.let { body -> builder.setContentText(body).setStyle(Notification.BigTextStyle().bigText(body)) }
        if (notification.whenEpochMillis > 0) builder.setWhen(notification.whenEpochMillis).setShowWhen(true) else builder.setShowWhen(false)
        groupOf(notification)?.let(builder::setGroup)
        return builder.build()
    }

    /**
     * A summary for each app group of two notifications or more, none for the others: the system
     * shows a group's notifications together only under its summary, and keeps a summary whose
     * group emptied. Read from what this process showed, which the system's own list lags behind.
     */
    private fun refreshSummaries() {
        val manager = manager ?: return
        val wanted = shown.values
            .mapNotNull { one -> groupOf(one.notification)?.let { it to one.notification.appLabel } }
            .groupBy({ it.first }, { it.second })
            .filterValues { it.size >= 2 }
        val summaries = runCatching { manager.activeNotifications.filter { it.tag == SUMMARY_TAG } }.getOrDefault(emptyList())
        for (summary in summaries) {
            if (summary.notification.group !in wanted) runCatching { manager.cancel(SUMMARY_TAG, summary.id) }
        }
        val posted = summaries.mapTo(HashSet()) { it.notification.group }
        for ((group, labels) in wanted) {
            if (group in posted) continue
            val summary = Notification.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_launcher_monochrome)
                .setSubText(labels.first())
                .setGroup(group)
                .setGroupSummary(true)
                // The group's own notifications buzz; its summary appearing does not.
                .setGroupAlertBehavior(Notification.GROUP_ALERT_CHILDREN)
                .setLocalOnly(true)
                .build()
            runCatching { manager.notify(SUMMARY_TAG, group.hashCode(), summary) }
        }
    }

    /** The phone notifications the system shows now, by id; empty when it cannot say. */
    private fun activeIds(): Set<Int> =
        runCatching { manager?.activeNotifications.orEmpty().filter { it.tag == TAG }.mapTo(HashSet()) { it.id } }.getOrDefault(emptySet())

    /** The phone the system's notification [id] came from, from its extras; null when it shows none. */
    private fun phoneOf(id: Int): String? =
        runCatching { manager?.activeNotifications.orEmpty().firstOrNull { it.tag == TAG && it.id == id }?.notification?.extras?.getString(EXTRA_PHONE) }.getOrNull()

    private fun groupOf(notification: RelayedNotification): String? = notification.appLabel?.let { "$GROUP_PREFIX$it" }

    private fun makeChannel(manager: NotificationManager) {
        if (channelMade) return
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, context.getString(R.string.phone_notifications_channel_name), NotificationManager.IMPORTANCE_HIGH),
        )
        channelMade = true
    }

    companion object {
        const val CHANNEL_ID = "phone_notifications"

        /** The tag of every phone notification; their ids are the phone's, so the watch's own (untagged, 1 to 5) never meet them. */
        const val TAG = "phone"

        /** The tag of an app group's summary, under the group's hash. */
        const val SUMMARY_TAG = "phone_group"

        /** The delivering phone's Bluetooth address, in each notification's extras. */
        const val EXTRA_PHONE = "tech.mmarca.openwatch.wear.PHONE"

        private const val GROUP_PREFIX = "phone:"
    }
}
