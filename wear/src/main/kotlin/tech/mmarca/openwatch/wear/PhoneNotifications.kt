package tech.mmarca.openwatch.wear

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Bundle
import android.os.SystemClock
import java.util.concurrent.ConcurrentHashMap
import tech.mmarca.openwatch.wearlink.RelayedAction
import tech.mmarca.openwatch.wearlink.RelayedNotification
import tech.mmarca.openwatch.wearlink.WearLinkNotifications
import tech.mmarca.openwatch.wearlink.WearLinkProtocol

/**
 * The phone's notifications on the watch, as the phone relays them (`NT_PUT`, `NT_DEL`,
 * `NT_KEEP`, [WearLinkNotifications]): each one the watch's own notification on the
 * [CHANNEL_ID] channel, which buzzes, tagged [TAG] under the phone's id for it, so an update
 * replaces it and the watch's own notifications (ids 1 to 5, untagged) are never touched. The app's
 * name is the sub text and the notifications of one app are one group, under a summary of its own
 * (tagged [SUMMARY_TAG]) once it holds two, kept until the group is empty: the system takes a
 * summary's notifications down with it. The phone that delivered each is kept with it, in its
 * extras ([EXTRA_PHONE]) and here: a reconcile takes down only that phone's, and the wrist's
 * actions go back to it.
 *
 * A phone that said in its last hello that it listens for them ([WearLinkProtocol.CAP_WRIST_ACTIONS])
 * gets its notifications with their actions and a delete intent ([PhoneNotificationActions]): the
 * buttons, the reply, a call's answer and decline, and the swipe go back to it. Any other phone's
 * have none, and a swipe clears one on the watch only. A tap opens nothing.
 *
 * A ringing call from a phone that listens rings as a call ([PhoneCalls]): on its own channel, again
 * and again until it is taken down, with a call screen ([PhoneCallActivity]) that follows it
 * ([watchCall]). The phone's `NT_DEL` and the reconcile take it down, and so does the wearer's answer
 * or decline ([acted]) or a swipe of the call screen ([silence]) at once, on the watch only: the
 * phone's removal follows.
 *
 * Nothing is written down: the lines are put together in memory ([WearLinkNotifications.Assembler]),
 * and the notifications live in the system's memory until they are taken down. One per process,
 * held by [WearGraph]; called on the link's threads, two at once at most.
 */
class PhoneNotifications(
    private val context: Context,
    private val clock: () -> Long = SystemClock::elapsedRealtime,
    /** Counts an outcome in the debug protocol ([DebugProtocol.count]). */
    private val count: (String) -> Unit = {},
    /** Whether Android opens this app's full-screen intents now ([PhoneCalls.fullScreenAllowed]). */
    fullScreenAllowed: (() -> Boolean)? = null,
    /** Posts a notification: the manager's `notify`, which Android can refuse by throwing. A test refuses as Android would. */
    private val post: (NotificationManager, String, Int, Notification) -> Unit = { manager, tag, id, notification -> manager.notify(tag, id, notification) },
) {
    private val manager: NotificationManager? = context.getSystemService(NotificationManager::class.java)
    private val fullScreenAllowed: () -> Boolean = fullScreenAllowed ?: { PhoneCalls.fullScreenAllowed(manager) }
    private val assembler = WearLinkNotifications.Assembler(clock)
    private val lock = Any()

    /** What each shown notification came as and from which phone, so a resend of the same one stays silent. */
    private val shown = HashMap<Int, Shown>()

    /** [ringingSince] is when a ringing call was posted, by [clock]; null for any other notification. */
    private class Shown(val phone: String, val notification: RelayedNotification, val ringingSince: Long? = null) {
        /** A call the wearer answered, declined or silenced: off the watch, kept so the same one sent again stays off. */
        var stopped = false

        val ringing: Boolean get() = ringingSince != null && !stopped
    }

    /** A call ringing on the watch, as its call screen shows it; [ringsForMillis] is how long until the watch stops ringing. */
    data class RingingCall(
        val phone: String,
        val id: Int,
        val caller: String?,
        val appLabel: String?,
        val answer: RelayedAction?,
        val decline: RelayedAction?,
        val ringsForMillis: Long,
    )

    /** Told once a call stops ringing on the watch, by phone and id; see [watchCall]. */
    private class CallWatch(val phone: String, val id: Int, val ended: () -> Unit)

    private val callWatches = ArrayList<CallWatch>()

    /** When the wearer last acted on a notification, by id: the app's update that answers it does not buzz. */
    private val actedAt = HashMap<Int, Long>()

    @Volatile
    private var channelMade = false

    @Volatile
    private var callChannelMade = false

    /** The phones whose last hello announced [WearLinkProtocol.CAP_WRIST_ACTIONS], by address; in memory. */
    private val listening: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** The phone at [phone] said hello with [capabilities]: whether its notifications get their actions from now on. */
    fun phoneCapabilities(phone: String, capabilities: Set<String>) {
        if (WearLinkProtocol.CAP_WRIST_ACTIONS in capabilities) listening += phone else listening -= phone
    }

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
        val ended = synchronized(lock) {
            val from = shown[id]?.phone ?: phoneOf(id)
            if (from != null && from != phone) return
            shown.remove(id)
            actedAt.remove(id)
            runCatching { manager?.cancel(TAG, id) }
            refreshSummaries()
            endedLocked(phone, id)
        }
        ended.forEach { it() }
    }

    /** The wearer cleared notification [id] of the phone at [phone]: the system took it down, and this list follows. */
    fun dismissed(phone: String, id: Int) {
        synchronized(lock) {
            if (shown[id]?.phone != phone) return
            shown.remove(id)
            actedAt.remove(id)
            refreshSummaries()
        }
    }

    /**
     * The wearer tapped a button of notification [id] of the phone at [phone], or replied to it:
     * the update its app posts in answer, within [QUIET_AFTER_ACTION_MILLIS], replaces it without a
     * buzz. A ringing call stops ringing on the watch at once ([silence]).
     */
    fun acted(phone: String, id: Int) {
        val ended = synchronized(lock) {
            val one = shown[id]?.takeIf { it.phone == phone } ?: return
            if (one.ringing) return@synchronized stopLocked(one, id)
            val now = clock()
            actedAt.values.removeAll { now - it > QUIET_AFTER_ACTION_MILLIS }
            actedAt[id] = now
            emptyList()
        }
        ended.forEach { it() }
    }

    /**
     * The wearer sent the call screen of call [id] of the phone at [phone] away: the call stops
     * ringing on the watch and leaves it, and the phone is told nothing, so it rings on there. Sent
     * again unchanged, it stays off.
     */
    fun silence(phone: String, id: Int) {
        val ended = synchronized(lock) {
            val one = shown[id]?.takeIf { it.phone == phone && it.ringing } ?: return
            stopLocked(one, id)
        }
        ended.forEach { it() }
    }

    /** Whether a call of any phone rings on the watch now. */
    val isCallRinging: Boolean
        get() = synchronized(lock) { shown.any { (id, one) -> ringingCallLocked(one.phone, id) != null } }

    /** Call [id] of the phone at [phone] while it rings on the watch, else null. */
    fun ringingCall(phone: String, id: Int): RingingCall? = synchronized(lock) { ringingCallLocked(phone, id) }

    /**
     * Call [id] of the phone at [phone] while it rings on the watch, with [ended] told, on the thread
     * that takes it down, once it stops ringing there; null, and nothing kept, when it does not ring.
     * [unwatchCall] lets it go.
     */
    fun watchCall(phone: String, id: Int, ended: () -> Unit): RingingCall? = synchronized(lock) {
        ringingCallLocked(phone, id)?.also { callWatches += CallWatch(phone, id, ended) }
    }

    fun unwatchCall(ended: () -> Unit) {
        synchronized(lock) { callWatches.removeAll { it.ended === ended } }
    }

    private fun ringingCallLocked(phone: String, id: Int): RingingCall? {
        val one = shown[id]?.takeIf { it.phone == phone && !it.stopped } ?: return null
        val since = one.ringingSince ?: return null
        val left = PhoneCalls.RING_TIMEOUT_MILLIS - (clock() - since)
        if (left <= 0) return null
        val actions = one.notification.actions
        return RingingCall(
            phone = phone,
            id = id,
            caller = PhoneCalls.callerOf(one.notification),
            appLabel = one.notification.appLabel,
            answer = actions.firstOrNull { it.kind == RelayedAction.Kind.ANSWER },
            decline = actions.firstOrNull { it.kind == RelayedAction.Kind.DECLINE },
            ringsForMillis = left,
        )
    }

    /** Takes the ringing call [one], shown under [id], off the watch; what to tell after the lock. Under [lock]. */
    private fun stopLocked(one: Shown, id: Int): List<() -> Unit> {
        one.stopped = true
        runCatching { manager?.cancel(TAG, id) }
        return endedLocked(one.phone, id)
    }

    /** The call screens following call [id] of [phone], let go: they are told after the lock. Under [lock]. */
    private fun endedLocked(phone: String, id: Int): List<() -> Unit> {
        val ended = callWatches.filter { it.phone == phone && it.id == id }
        callWatches.removeAll(ended.toSet())
        return ended.map { it.ended }
    }

    /**
     * The wearer replied to notification [id] of the phone at [phone]: it is posted again, without
     * a buzz, so the system's reply no longer waits on it, with the text under it when [sent], which
     * the phone took. The phone's own update follows as any other.
     */
    fun replied(phone: String, id: Int, sent: String?) {
        val manager = manager ?: return
        synchronized(lock) {
            // A call is not posted again: it rings until it goes.
            val one = shown[id]?.takeIf { it.phone == phone && it.ringingSince == null } ?: return
            runCatching { post(manager, TAG, id, build(phone, one.notification, again = true, sent = sent)) }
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
        val ended = synchronized(lock) {
            val before = shown[notification.id]
            // A batch the phone sent again after a link that failed: shown already, no second buzz.
            if (before != null && before.phone == phone && before.notification == notification) return
            // Without the grant nothing shows; the phone still counts it delivered.
            if (!manager.areNotificationsEnabled()) return
            // A call rings only where the wrist can answer it: a phone that listens.
            if (phone in listening && PhoneCalls.isRinging(notification)) {
                if (postCallLocked(manager, phone, notification, quiet = before?.ringing == true && before.phone == phone)) {
                    shown[notification.id] = Shown(phone, notification, ringingSince = clock())
                    refreshSummaries()
                }
                return
            }
            makeChannel(manager)
            val quiet = actedAt[notification.id]?.let { clock() - it <= QUIET_AFTER_ACTION_MILLIS } == true
            if (runCatching { post(manager, TAG, notification.id, build(phone, notification, again = quiet)) }.isFailure) return
            shown[notification.id] = Shown(phone, notification)
            refreshSummaries()
            // A call that became another notification no longer rings.
            if (before?.ringing == true) endedLocked(before.phone, notification.id) else emptyList()
        }
        ended.forEach { it() }
    }

    /**
     * Posts [notification], a ringing call, with CallStyle, and as any phone notification on the
     * call's channel when it cannot be one or Android refuses it; true once posted. Counted in the
     * debug protocol: how it went, and a full-screen intent Android will not open. Under [lock].
     */
    private fun postCallLocked(manager: NotificationManager, phone: String, notification: RelayedNotification, quiet: Boolean): Boolean {
        if (!callChannelMade) {
            manager.createNotificationChannel(PhoneCalls.channel(context))
            callChannelMade = true
        }
        if (!fullScreenAllowed()) count(COUNT_CALL + "full_screen_denied")
        for (callStyle in listOf(true, false)) {
            val call = runCatching { PhoneCalls.build(context, phone, notification, callStyle, quiet) }.getOrNull() ?: continue
            if (runCatching { post(manager, TAG, notification.id, call) }.isFailure) continue
            count(COUNT_CALL + if (callStyle) "call_style" else "plain")
            return true
        }
        count(COUNT_CALL + "not_posted")
        return false
    }

    private fun reconcile(phone: String, keep: Set<Int>) {
        val ended = synchronized(lock) {
            val ended = ArrayList<() -> Unit>()
            // The system's list too: a restart of this app forgets what it showed, the system does not.
            val ids = shown.keys + activeIds()
            for (id in ids) {
                if (id in keep) continue
                val from = shown[id]?.phone ?: phoneOf(id)
                if (from != null && from != phone) continue
                shown.remove(id)
                actedAt.remove(id)
                runCatching { manager?.cancel(TAG, id) }
                ended += endedLocked(phone, id)
            }
            refreshSummaries()
            ended
        }
        ended.forEach { it() }
    }

    /** The notification as the system shows it; posted [again] it does not buzz, and [sent] is the reply shown under it. */
    private fun build(phone: String, notification: RelayedNotification, again: Boolean = false, sent: String? = null): Notification {
        val builder = Notification.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_monochrome)
            .setContentTitle(notification.title ?: notification.appLabel)
            .setSubText(notification.appLabel)
            .setLocalOnly(true)
            .addExtras(Bundle().apply { putString(EXTRA_PHONE, phone) })
        notification.body?.let { body -> builder.setContentText(body).setStyle(Notification.BigTextStyle().bigText(body)) }
        if (notification.whenEpochMillis > 0) builder.setWhen(notification.whenEpochMillis).setShowWhen(true) else builder.setShowWhen(false)
        groupOf(notification)?.let(builder::setGroup)
        if (phone in listening) PhoneNotificationActions.attach(context, builder, phone, notification)
        if (again) builder.setOnlyAlertOnce(true)
        sent?.let { builder.setRemoteInputHistory(arrayOf(it)) }
        return builder.build()
    }

    /**
     * A summary for each app group once it holds two notifications, taken down once it holds none:
     * the system shows a group's notifications together only under its summary, keeps a summary
     * whose group emptied, and takes every notification of a group down with its summary, so one
     * left alone keeps it. Read from what this process showed, which the system's own list lags behind.
     */
    private fun refreshSummaries() {
        val manager = manager ?: return
        val groups = shown.values
            // A call stands alone, as a heads-up; it is no group's.
            .filter { it.ringingSince == null }
            .mapNotNull { one -> groupOf(one.notification)?.let { it to one.notification.appLabel } }
            .groupBy({ it.first }, { it.second })
        val summaries = runCatching { manager.activeNotifications.filter { it.tag == SUMMARY_TAG } }.getOrDefault(emptyList())
        for (summary in summaries) {
            if (summary.notification.group !in groups) runCatching { manager.cancel(SUMMARY_TAG, summary.id) }
        }
        val posted = summaries.mapTo(HashSet()) { it.notification.group }
        for ((group, labels) in groups) {
            if (group in posted || labels.size < 2) continue
            val summary = Notification.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_launcher_monochrome)
                .setSubText(labels.first())
                .setGroup(group)
                .setGroupSummary(true)
                // The group's own notifications buzz; its summary appearing does not.
                .setGroupAlertBehavior(Notification.GROUP_ALERT_CHILDREN)
                .setLocalOnly(true)
                .build()
            runCatching { post(manager, SUMMARY_TAG, group.hashCode(), summary) }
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
        // A channel's vibration is fixed once it exists, so the first one, made without it, is
        // replaced: on a Galaxy Watch8 it only played the sound (2026-11-29).
        runCatching { manager.deleteNotificationChannel(SILENT_CHANNEL_ID) }
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, context.getString(R.string.phone_notifications_channel_name), NotificationManager.IMPORTANCE_HIGH)
                // A watch tells by the wrist: the system's own pattern, with the sound the watch's sound mode allows.
                .apply { enableVibration(true) },
        )
        channelMade = true
    }

    companion object {
        const val CHANNEL_ID = "phone_alerts"

        /** The channel before [CHANNEL_ID], made without vibration; deleted where a build made it. */
        private const val SILENT_CHANNEL_ID = "phone_notifications"

        /** The tag of every phone notification; their ids are the phone's, so the watch's own (untagged, 1 to 5) never meet them. */
        const val TAG = "phone"

        /** The tag of an app group's summary, under the group's hash. */
        const val SUMMARY_TAG = "phone_group"

        /** The delivering phone's Bluetooth address, in each notification's extras. */
        const val EXTRA_PHONE = "tech.mmarca.openwatch.wear.PHONE"

        private const val GROUP_PREFIX = "phone:"

        /** How long after the wearer's action the app's update to the notification stays quiet. */
        const val QUIET_AFTER_ACTION_MILLIS = 30_000L

        private const val COUNT_CALL = "notifications.call."
    }
}
