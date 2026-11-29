package tech.mmarca.openwatch.devices.notifications

import android.app.Notification
import android.app.PendingIntent
import android.os.Build
import android.os.Bundle
import android.content.pm.PackageManager
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.os.BundleCompat
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import tech.mmarca.openwatch.data.repository.WatchNotificationPrefsStore

/**
 * Reads the phone's notifications so they can be mirrored to your paired
 * watches. Bound by the system once the user grants notification access.
 *
 * Does as little as possible: reduce the notification to what a watch is sent,
 * ask [NotificationFilter] whether it is worth anything (the biggest battery
 * decision in the feature), and hand the survivors to every watch family with
 * a watch ([NotificationSink]), each of which queues and forwards its own.
 * Touches no Bluetooth and writes nothing to disk.
 */
@AndroidEntryPoint
class OpenWatchNotificationListenerService : NotificationListenerService() {

    /** Every family that mirrors notifications, each bound `@IntoSet` by its own module. */
    @Inject
    lateinit var sinks: Set<@JvmSuppressWildcards NotificationSink>

    @Inject
    lateinit var settings: WatchNotificationPrefsStore

    companion object {
        private const val TAG = "OVNotifyListener"

        /**
         * The bound instance, or null. Dismissing is an instance method, and
         * the request arrives from a watch, through [NotificationActions].
         */
        @Volatile
        var instance: OpenWatchNotificationListenerService? = null
            private set

        /**
         * Keys `Notification.CallStyle` files its system actions under. Hidden
         * from the SDK but fixed since API 31. Answer and decline are not in
         * the action list, so they have to be read from here.
         */
        private const val EXTRA_CALL_TYPE = "android.callType"
        private const val EXTRA_ANSWER_INTENT = "android.answerIntent"
        private const val EXTRA_DECLINE_INTENT = "android.declineIntent"
        private const val CALL_TYPE_INCOMING = 1

        /**
         * The actions a watch should be offered: the app's own, then a call's
         * answer and decline. Must be the only way actions are enumerated,
         * because the index travels to the watch and back; see [actionsOf].
         */
        fun wristActions(
            notification: Notification,
        ): List<NotificationCompat.Action> =
            ownActions(notification) + callActions(notification).map { it.action }

        /**
         * The app's own actions, wearable ones first. The wearable extender's
         * list is the one built for a remote device, and the only one whose
         * reply reliably works: the phone's is usually an immutable
         * PendingIntent that discards the reply extras.
         */
        private fun ownActions(notification: Notification): List<NotificationCompat.Action> {
            val wearable = NotificationCompat.WearableExtender(notification).actions
            if (wearable.isNotEmpty()) return wearable
            return (0 until NotificationCompat.getActionCount(notification))
                .mapNotNull { NotificationCompat.getAction(notification, it) }
        }

        /** One of CallStyle's system actions and what it does. */
        private class CallAction(
            val role: NotificationActionRole,
            val action: NotificationCompat.Action,
        )

        /** Answer then decline, when the notification carries them. The labels are for the log. */
        private fun callActions(notification: Notification): List<CallAction> {
            val extras = notification.extras ?: return emptyList()
            return listOfNotNull(
                callAction(extras, EXTRA_ANSWER_INTENT, NotificationActionRole.ANSWER_CALL, "Answer"),
                callAction(extras, EXTRA_DECLINE_INTENT, NotificationActionRole.DECLINE_CALL, "Decline"),
            )
        }

        private fun callAction(
            extras: Bundle,
            key: String,
            role: NotificationActionRole,
            label: String,
        ): CallAction? {
            val intent = BundleCompat.getParcelable(extras, key, PendingIntent::class.java)
                ?: return null
            return CallAction(role, NotificationCompat.Action.Builder(0, label, intent).build())
        }

        /**
         * The mark Android's CallStyle, and AndroidX's, put in the extras of
         * the answer and decline they build into the action list. Private to
         * the platform, and the same in both.
         */
        private const val EXTRA_CALL_STYLE_ACTION = "key_action_priority"

        /**
         * The posting app's actions as a watch is sent them, in [wristActions]
         * order, the index of each its place there. The index travels to the
         * watch and back, so capture and execution must both use [wristActions].
         * An action with a `RemoteInput` expects text; one without a title or
         * an intent is left out.
         */
        fun wristActionMessages(notification: Notification): List<NotificationActionMsg> {
            // The call actions sit past the app's own, in [callActions] order.
            val own = ownActions(notification)
            val calls = callActions(notification)
            return (own + calls.map { it.action }).mapIndexedNotNull { index, action ->
                val title = action.title?.toString()
                if (title.isNullOrBlank()) return@mapIndexedNotNull null
                // No intent means a button that does nothing.
                val intent = action.actionIntent ?: return@mapIndexedNotNull null
                NotificationActionMsg(
                    index = index,
                    title = title,
                    isReply = !action.remoteInputs.isNullOrEmpty(),
                    // An activity intent cannot be fired from here. Reported, not filtered.
                    fireableFromBackground = intent.isFireableFromBackground(),
                    role = calls.getOrNull(index - own.size)?.role ?: NotificationActionRole.NONE,
                    repeats = if (index < own.size) repeatedCallAction(action, index, calls) else NotificationActionRole.NONE,
                )
            }
        }

        /**
         * The call action [action], the app's own at [index], repeats, or
         * NONE. CallStyle puts the answer and decline it is given into the
         * action list too, with the same intents: the same `PendingIntent`
         * (its `equals` compares the system's token, so it holds across
         * apps) is the surest sign. An action CallStyle built, marked as
         * such, is one even with another intent: its decline is always the
         * first. On a ringing call an action the app marked as a call
         * ([NotificationCompat.Action.SEMANTIC_ACTION_CALL]) is its answer.
         */
        private fun repeatedCallAction(
            action: NotificationCompat.Action,
            index: Int,
            calls: List<CallAction>,
        ): NotificationActionRole {
            if (calls.isEmpty()) return NotificationActionRole.NONE
            calls.firstOrNull { it.action.actionIntent == action.actionIntent }?.let { return it.role }
            if (action.extras.getBoolean(EXTRA_CALL_STYLE_ACTION)) {
                return if (index == 0) NotificationActionRole.DECLINE_CALL else NotificationActionRole.ANSWER_CALL
            }
            if (action.semanticAction == NotificationCompat.Action.SEMANTIC_ACTION_CALL) return NotificationActionRole.ANSWER_CALL
            return NotificationActionRole.NONE
        }

        /**
         * Whether a call notification is ringing. CallStyle says so. An older
         * dialer is read as ringing unless it shows a call timer, which only
         * a connected call does.
         */
        fun isRingingCall(notification: Notification): Boolean {
            val extras = notification.extras ?: return true
            val type = extras.getInt(EXTRA_CALL_TYPE, 0)
            if (type != 0) return type == CALL_TYPE_INCOMING
            return !extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER, false)
        }
    }

    private var connected = false

    private val handOff by lazy {
        NotificationHandOff(sinks) { error ->
            Log.w(TAG, "a watch family could not take a notification", error)
        }
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        connected = true
        instance = this
        Diagnostics.i(TAG, "notification listener connected")
    }

    override fun onListenerDisconnected() {
        connected = false
        if (instance === this) instance = null
        Diagnostics.i(TAG, "notification listener disconnected")
        super.onListenerDisconnected()
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        super.onDestroy()
    }

    /** Clears a notification from the phone. False when not bound. */
    fun dismiss(key: String): Boolean = try {
        cancelNotification(key)
        true
    } catch (error: Throwable) {
        Log.w(TAG, "could not dismiss", error)
        false
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        handle(sbn, removed = false)
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        handle(sbn, removed = true)
    }

    private fun handle(sbn: StatusBarNotification?, removed: Boolean) {
        val notification = sbn?.notification ?: return
        try {
            val targets = handOff.targets()
            val config = NotificationFilter.Config(
                enabled = settings.enabled,
                blockedPackages = settings.blockedPackages,
                hasWatch = targets.isNotEmpty(),
                onlyAllowed = settings.onlyAllowed,
                allowedPackages = settings.allowedPackages,
                hideSensitiveContent = settings.hideSensitiveContent,
            )
            val ranking = rankingOf(sbn)
            val public = notification.publicVersion
            val extras = notification.extras

            // A call that was answered, or placed, leaves the wrist: only a ringing one shows.
            val call = notification.category == Notification.CATEGORY_CALL
            val gone = removed || (call && !isRingingCall(notification))

            val candidate = NotificationFilter.Candidate(
                packageName = sbn.packageName,
                title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString(),
                body = bodyOf(notification),
                ongoing = notification.flags and Notification.FLAG_ONGOING_EVENT != 0,
                foregroundService =
                    notification.flags and Notification.FLAG_FOREGROUND_SERVICE != 0,
                groupSummary = notification.flags and Notification.FLAG_GROUP_SUMMARY != 0,
                localOnly = notification.flags and Notification.FLAG_LOCAL_ONLY != 0,
                channelImportance = ranking?.importance ?: NotificationFilter.IMPORTANCE_UNSPECIFIED,
                category = notification.category,
                visibility = notification.visibility,
                // Android 12 made the channel's lock-screen setting readable; before it, only the app's mark counts.
                lockscreenOverride = if (ranking != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    ranking.lockscreenVisibilityOverride
                } else {
                    NotificationFilter.VISIBILITY_NO_OVERRIDE
                },
                publicTitle = public?.extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString(),
                publicBody = public?.let(::bodyOf),
            )

            // Same rules minus the content ones, so blocked apps do not leak.
            val verdict = NotificationFilter.verdict(
                candidate = if (gone) candidate.copy(title = "-", body = "-") else candidate,
                config = config,
                ownPackage = packageName,
                interruptionFilter = interruptionFilterOrUnknown(),
            )
            if (verdict != NotificationFilter.Verdict.KEEP) {
                // Debug only, and never the content or the app: the published debug APK logs this.
                Diagnostics.d(TAG, "dropped: $verdict")
                return
            }

            val id = stableId(sbn)
            val content = NotificationFilter.content(candidate, config)
            handOff.handOff(
                message = NotificationMsg(
                    id = id,
                    packageName = sbn.packageName,
                    appLabel = appLabel(sbn.packageName),
                    title = content.title,
                    subtitle = if (content.redacted) null else extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString(),
                    body = content.body,
                    whenEpochMillis = if (notification.`when` != 0L) {
                        notification.`when`
                    } else {
                        sbn.postTime
                    },
                    categoryOrdinal = NotificationFilter.categoryOrdinal(notification.category),
                    removed = gone,
                    // An action's title can carry what was held back ("Copy 482913").
                    actions = if (gone || content.redacted) emptyList() else actionsOf(notification),
                    dismissable = sbn.isClearable,
                ),
                sbn = sbn,
                // Single process: each family's forwarder is right there.
                targets = targets,
            )
        } catch (error: Throwable) {
            // A listener that throws is unbound, and the user must re-grant access.
            Log.w(TAG, "failed to handle a notification", error)
        }
    }

    /** The posting app's actions, in its own order ([wristActionMessages]), their structure logged at debug level. */
    private fun actionsOf(notification: Notification): List<NotificationActionMsg> {
        describeActions(notification)
        return wristActionMessages(notification)
    }

    /** Logs a notification's action structure, never its text. Debug level. */
    private fun describeActions(notification: Notification) {
        if (!Diagnostics.isEnabled) return
        val wearable = NotificationCompat.WearableExtender(notification).actions
        val standard = NotificationCompat.getActionCount(notification)
        Log.d(
            TAG,
            "actions: ${wearable.size} wearable, $standard standard " +
                "(using ${if (wearable.isNotEmpty()) "wearable" else "standard"})",
        )
        wristActions(notification).forEachIndexed { index, action ->
            val keys = action.remoteInputs?.size ?: 0
            val intent = action.actionIntent
            val mutability = when {
                intent == null -> "no-intent"
                android.os.Build.VERSION.SDK_INT >= 31 ->
                    if (intent.isImmutable) "IMMUTABLE" else "mutable"
                else -> "unknown"
            }
            // An Activity PendingIntent fired from a background service is silently
            // blocked, which looks exactly like a reply that vanished.
            val kind = when {
                intent == null -> "none"
                Build.VERSION.SDK_INT < Build.VERSION_CODES.S -> "unreportable<31"
                intent.isActivity -> "ACTIVITY"
                intent.isBroadcast -> "broadcast"
                intent.isService -> "service"
                intent.isForegroundService -> "fgservice"
                else -> "unknown"
            }
            Log.d(
                TAG,
                // The title and the reply keys are the posting app's words: not logged.
                "  [$index] reply=${!action.remoteInputs.isNullOrEmpty()} " +
                    "keys=$keys intent=$mutability kind=$kind " +
                    "allowFreeForm=${action.allowGeneratedReplies} " +
                    "semantic=${action.semanticAction}",
            )
        }
    }

    /** The notification's text, preferring the expanded form the user sees. */
    private fun bodyOf(notification: Notification): String? {
        val extras = notification.extras
        val big = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()
        if (!big.isNullOrBlank()) return big
        return extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()
    }

    /**
     * A stable 32-bit id, from the system key, so an edited message redraws
     * one card. Masked to 31 bits: GNCS carries it unsigned.
     */
    private fun stableId(sbn: StatusBarNotification): Long =
        (sbn.key.hashCode().toLong() and 0x7FFFFFFFL)

    /**
     * The channel importance, read off the ranking, which works from API 24.
     * Unreadable is UNSPECIFIED, which the filter allows.
     */
    /** The system's ranking of [sbn]: its channel's importance, lock-screen setting and sensitivity. Null when unknown. */
    private fun rankingOf(sbn: StatusBarNotification): Ranking? = try {
        Ranking().takeIf { currentRanking?.getRanking(sbn.key, it) == true }
    } catch (error: Throwable) {
        null
    }

    private fun interruptionFilterOrUnknown(): Int = try {
        if (connected) currentInterruptionFilter else NotificationFilter.INTERRUPTION_FILTER_UNKNOWN
    } catch (error: Throwable) {
        // Throws when the listener is not connected yet.
        NotificationFilter.INTERRUPTION_FILTER_UNKNOWN
    }

    /** The posting app's display name, via the manifest `<queries>`, never QUERY_ALL_PACKAGES. */
    private fun appLabel(packageName: String): String? = try {
        val manager: PackageManager = packageManager
        manager.getApplicationLabel(manager.getApplicationInfo(packageName, 0)).toString()
    } catch (error: Throwable) {
        null
    }
}

/**
 * Whether this intent can be fired from a background service. An activity
 * intent is silently dropped. Below API 31 the kind cannot be asked, and the
 * restriction did not apply, so every action is fireable.
 */
private fun PendingIntent.isFireableFromBackground(): Boolean =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) !isActivity else true
