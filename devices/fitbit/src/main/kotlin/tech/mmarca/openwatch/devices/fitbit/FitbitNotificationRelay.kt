package tech.mmarca.openwatch.devices.fitbit

import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import tech.mmarca.openwatch.data.repository.WatchNotificationPrefsStore
import tech.mmarca.openwatch.data.repository.contract.DeviceRegistry
import tech.mmarca.openwatch.devices.core.RadioLeaseOwner
import tech.mmarca.openwatch.devices.core.pairing.WatchPairingPort
import tech.mmarca.openwatch.devices.notifications.NotificationActionRole
import tech.mmarca.openwatch.devices.notifications.NotificationActions
import tech.mmarca.openwatch.devices.notifications.NotificationFilter
import tech.mmarca.openwatch.devices.notifications.NotificationMsg
import tech.mmarca.openwatch.devices.notifications.NotificationSink
import tech.mmarca.openwatch.domain.model.BleSensorDevice

/**
 * The phone's notifications on the trackers whose wearer switched them on ([FitbitStore]), over a
 * link held for them ([FitbitHold]): shown as they come, and taken down when the phone takes them
 * down. Which apps send is the shared choice ([WatchNotificationPrefsStore]). What the wearer does
 * with one on the tracker is carried out on the phone ([NotificationActions]).
 *
 * What a tracker is to show is kept apart from what it was sent, and the one made to match the
 * other, one record at a time. So one that comes while the tracker is away is there when it is
 * back, unless the phone has taken it down by then. All of it in memory alone, [MOST] at most.
 */
@Singleton
class FitbitNotificationRelay(
    private val settings: WatchNotificationPrefsStore,
    private val registry: DeviceRegistry,
    private val store: FitbitStore,
    private val wakes: FitbitWakes,
    private val texts: FitbitNotificationTexts,
    private val actions: NotificationActions,
    private val pairing: WatchPairingPort,
    hold: FitbitHold,
    private val records: FitbitRecordIds,
    private val now: () -> Instant,
) : NotificationSink {

    @Inject
    constructor(
        settings: WatchNotificationPrefsStore,
        registry: DeviceRegistry,
        store: FitbitStore,
        wakes: FitbitWakes,
        texts: FitbitNotificationTexts,
        actions: NotificationActions,
        pairing: WatchPairingPort,
        hold: FitbitHold,
        records: FitbitRecordIds,
    ) : this(settings, registry, store, wakes, texts, actions, pairing, hold, records, Instant::now)

    private val screens = ConcurrentHashMap<String, Screen>()
    private val showing = hold.Purpose(RadioLeaseOwner.NOTIFICATIONS, wanted = ::shows, held = { device, session, settled -> show(device, session, settled) })

    /** Holds the links of the trackers that show notifications, from now on. */
    fun start() = showing.start()

    /** Whether the phone's notifications go to watches at all: the switch every family shares, off until the wearer has read what it does. */
    val phoneSends: Boolean get() = settings.enabled

    fun setShown(deviceId: String, shown: Boolean) {
        store.putShowsNotifications(deviceId, shown)
        onConfigChanged()
    }

    /** Lets go of a tracker that is removed, and of what it was to show. */
    suspend fun forget(deviceId: String) {
        showing.forget(deviceId)
        screens.remove(deviceId)
    }

    override fun hasTarget(): Boolean = targets().isNotEmpty()

    override fun onNotification(message: NotificationMsg) {
        if (!message.removed && !settings.sends(message.packageName)) return
        for (device in targets()) screenOf(device.id).take(message)
    }

    override fun onConfigChanged() {
        val shown = targets().map { it.id }.toSet()
        screens.keys.removeAll { it !in shown }
        showing.lookAgain()
    }

    private fun targets(): List<BleSensorDevice> = registry.devices.filter { it.integration == FitbitTrackers.INTEGRATION && it.enabled && shows(it) }

    private fun shows(device: BleSensorDevice): Boolean = settings.enabled && store.showsNotifications(device.id)

    private fun screenOf(deviceId: String): Screen = screens.getOrPut(deviceId) { Screen() }

    private suspend fun show(device: BleSensorDevice, session: FitbitSession, settled: suspend () -> Unit): Nothing = coroutineScope {
        launch {
            session.awaitEnd()
            throw FitbitSessionLostException("the session is over")
        }
        val screen = screenOf(device.id)
        launch { session.answers.collect(screen::answered) }
        screen.bringUpToDate(device, session)
        settled()
        while (true) {
            screen.changed.receive()
            wakes.awake { screen.bringUpToDate(device, session) }
        }
        @Suppress("UNREACHABLE_CODE")
        error("shown until the session is lost")
    }

    /** What one tracker is to show, and what it was sent. */
    private inner class Screen {
        private val wanted = LinkedHashMap<Long, NotificationMsg>()

        /** The record each was sent as; null for one the tracker would not have. */
        private val sent = HashMap<Long, Pair<NotificationMsg, Int?>>()
        val changed = Channel<Unit>(Channel.CONFLATED)

        fun take(message: NotificationMsg) {
            synchronized(this) {
                // Out first, so that one posted anew is the newest.
                val before = wanted.remove(message.id)
                if (!message.removed) wanted[message.id] = if (before != null && before.readsLike(message)) before else message
                if (wanted.size > MOST) wanted.remove(wanted.keys.first())
            }
            changed.trySend(Unit)
        }

        suspend fun bringUpToDate(device: BleSensorDevice, session: FitbitSession) {
            while (true) {
                val old = next(sent) { id, (message, _) -> wanted[id] !== message }
                if (old != null) {
                    val (id, shown) = old
                    // One the wearer cleared on the tracker is gone from it already.
                    shown.second?.let { record -> unlessRefused { session.takeDown(listOf(record)) } }
                    synchronized(this) { sent.remove(id) }
                    continue
                }
                // Who calls now does not wait behind what came before.
                val (id, message) = next(wanted) { id, message -> id !in sent && message.isCall }
                    ?: next(wanted) { id, _ -> id !in sent }
                    ?: return
                val record = records.next()
                val taken = unlessRefused { session.show(record, message.forTracker(device)) }
                synchronized(this) { sent[id] = message to record.takeIf { taken } }
            }
        }

        /** Carries out what the wearer did with a notification. One this app did not send, or not since it was started, is not known. */
        fun answered(answer: FitbitAnswer) {
            val (id, message) = synchronized(this) {
                val (id, shown) = sent.entries.firstOrNull { it.value.second == answer.record }?.toPair() ?: return@synchronized null
                // The tracker takes down what is cleared on it by itself.
                if (answer.does == FitbitAnswer.Does.CLEAR) sent[id] = shown.first to null
                id to shown.first
            } ?: return FitbitLog.log("an answer to a notification that is gone")
            val done = when (answer.does) {
                FitbitAnswer.Does.CLEAR -> actions.dismiss(id)
                FitbitAnswer.Does.ACT -> message.actions.any { it.index == answer.action } && actions.perform(id, answer.action, answer.text)
                FitbitAnswer.Does.ANSWER_CALL -> message.callAction(NotificationActionRole.ANSWER_CALL)?.let { actions.perform(id, it.index, null) } == true
                FitbitAnswer.Does.DECLINE_CALL -> message.callAction(NotificationActionRole.DECLINE_CALL)?.let { actions.perform(id, it.index, null) } == true
            }
            FitbitLog.log("the wearer's ${answer.does.name} was ${if (done) "carried out" else "not carried out"}")
        }

        private fun <T> next(of: Map<Long, T>, which: (Long, T) -> Boolean): Pair<Long, T>? =
            synchronized(this) { of.entries.firstOrNull { which(it.key, it.value) }?.toPair() }
    }

    private suspend fun unlessRefused(request: suspend () -> Unit): Boolean = try {
        request()
        true
    } catch (refused: FitbitRefusalException) {
        // Which it was, and why, is in the log already.
        false
    }

    private fun NotificationMsg.callAction(role: NotificationActionRole) = actions.firstOrNull { it.role == role }

    private val NotificationMsg.isCall: Boolean get() = categoryOrdinal == NotificationFilter.Category.INCOMING_CALL

    /** Whether this says the same as [other], but for the time: an app may post one again and again. */
    private fun NotificationMsg.readsLike(other: NotificationMsg): Boolean = copy(whenEpochMillis = other.whenEpochMillis) == other

    private fun NotificationMsg.forTracker(device: BleSensorDevice): FitbitNotification {
        // What repeats a call's own buttons has its place there; what opens a screen on the phone does nothing from here.
        val own = actions.filter { it.role == NotificationActionRole.NONE && it.repeats == NotificationActionRole.NONE && it.fireableFromBackground }
        val reply = own.firstOrNull { it.isReply }
        return FitbitNotification(
            appId = packageName,
            appName = appLabel,
            title = title ?: appLabel,
            subtitle = subtitle,
            text = body,
            postedAt = shownTime(whenEpochMillis / 1_000),
            kind = when (categoryOrdinal) {
                NotificationFilter.Category.INCOMING_CALL -> FitbitNotificationKind.CALL
                NotificationFilter.Category.MISSED_CALL -> FitbitNotificationKind.MISSED_CALL
                NotificationFilter.Category.SMS -> FitbitNotificationKind.MESSAGE
                NotificationFilter.Category.EMAIL -> FitbitNotificationKind.EMAIL
                NotificationFilter.Category.SCHEDULE -> FitbitNotificationKind.CALENDAR
                else -> FitbitNotificationKind.OTHER
            },
            clear = texts.clear.takeIf { dismissable },
            buttons = own.filterNot { it.isReply }.map { it.index to it.title },
            replies = reply?.let { FitbitNotification.Replies(it.index, texts.reply, texts.replies) },
            // Answering mostly opens the phone's call screen, which Android lets an app do from here for a tracker it knows as this app's.
            canAnswer = callAction(NotificationActionRole.ANSWER_CALL)?.let { it.fireableFromBackground || pairing.isCompanionAssociated(device.address) } == true,
            canDecline = callAction(NotificationActionRole.DECLINE_CALL) != null,
        )
    }

    /** What an app says of when is its own to choose: one that is not of the last hours is taken for now. The tracker keeps it from then on. */
    private fun shownTime(said: Long): Long = now().epochSecond.let { if (said in it - HOURS..it) said else it }

    private companion object {
        const val HOURS = 12 * 3_600L

        /** The most a tracker is to show at once; of more, the oldest go. */
        const val MOST = 20
    }
}
