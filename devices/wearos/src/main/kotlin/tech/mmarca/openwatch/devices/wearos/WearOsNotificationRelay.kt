package tech.mmarca.openwatch.devices.wearos

import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus
import kotlinx.coroutines.withTimeoutOrNull
import tech.mmarca.openwatch.core.performance.ApplicationScope
import tech.mmarca.openwatch.core.performance.DispatcherProvider
import tech.mmarca.openwatch.data.repository.WatchNotificationPrefsStore
import tech.mmarca.openwatch.data.repository.contract.DeviceRegistry
import tech.mmarca.openwatch.devices.core.pairing.WatchPairingPort
import tech.mmarca.openwatch.devices.notifications.NotificationMsg
import tech.mmarca.openwatch.devices.notifications.NotificationSink
import tech.mmarca.openwatch.devices.notifications.PendingNotifications
import tech.mmarca.openwatch.domain.model.BleSensorDevice
import tech.mmarca.openwatch.wearlink.RelayedAction
import tech.mmarca.openwatch.wearlink.RelayedNotification

/**
 * The phone's notifications on the Wear OS watches whose own switch is on
 * ([WearOsNotificationSwitch]), over the watch app's link: posted, changed and gone, as the
 * listener hands them over ([NotificationSink]), with the global switch and the apps chosen
 * applied before they get here.
 *
 * Each watch has its own queue ([PendingNotifications]: twenty, the oldest dropped). A burst of
 * notifications waits for a quiet [Timing.windowMillis], at most [Timing.ceilingMillis] after the
 * first, and then goes in one turn on the watch's link ([WearOsNodePort.pushNotifications]): what
 * was posted or changed (the latest of each), and the removals of what that watch shows. One
 * coroutine carries the burst and what comes within a window of its last turn, so they share one
 * session. A watch out of reach keeps its queue and is tried again after 15 seconds, then twice as
 * long each time up to five minutes ([Timing]); its first turn after a failure, and the first
 * since the app started, begins with the reconcile (`NT_KEEP`) of the notifications the phone
 * still shows there, so a removal that never arrived is made up for. Switching a watch off, or
 * the global switch, sends it a reconcile with none.
 *
 * Each notification goes with the actions the wrist may take on it ([wearOsActionsFor]), a call's
 * answer that opens an activity only to a watch the phone has a companion association with, read
 * at each turn; and the relay keeps, per watch, what it offered there ([WearOsRelayedNotifications]):
 * the phone acts for a watch only on a notification it shows there, and only by an action it was sent.
 *
 * What it keeps is in memory: the queues, the ids each watch shows, their apps and actions. A
 * failure of the link or a missing Bluetooth grant is caught and logged as a count, never a
 * notification's text, title or app.
 */
@Singleton
class WearOsNotificationRelay internal constructor(
    private val registry: DeviceRegistry,
    private val switches: WearOsNotificationSwitchStore,
    private val forwarding: WatchNotificationPrefsStore,
    private val port: WearOsNodePort,
    /** Runs the bursts and the retries, one at a time. */
    private val scope: CoroutineScope,
    /** Monotonic milliseconds. */
    private val clock: () -> Long,
    /** Whether the phone has a companion device association with the watch at this address. */
    private val associated: (address: String) -> Boolean = { false },
    private val timing: Timing = Timing(),
) : NotificationSink, WearOsNotificationSwitch, WearOsRelayedNotifications {

    @Inject
    constructor(
        registry: DeviceRegistry,
        switches: WearOsNotificationSwitchStore,
        forwarding: WatchNotificationPrefsStore,
        port: WearOsNodePort,
        @ApplicationScope appScope: CoroutineScope,
        dispatchers: DispatcherProvider,
        pairing: WatchPairingPort,
    ) : this(
        registry,
        switches,
        forwarding,
        port,
        appScope + dispatchers.io.limitedParallelism(1),
        { System.nanoTime() / NANOS_PER_MILLI },
        pairing::isCompanionAssociated,
    )

    /** How long a burst gathers, and how long an unreachable watch waits before the next try. */
    internal data class Timing(
        val windowMillis: Long = 1_500L,
        val ceilingMillis: Long = 4_000L,
        val firstBackoffMillis: Long = 15_000L,
        val maxBackoffMillis: Long = 300_000L,
        /** A watch switched off is told so this many times at most while it stays out of reach. */
        val closingAttempts: Int = 5,
    )

    /** One watch's notifications on their way, and what the phone shows there. */
    private class Watch(val deviceId: String) {
        val queue = PendingNotifications()

        /** What the phone has shown there and not taken down, oldest first. */
        val relayed = LinkedHashSet<Int>()

        /** Shown there and since gone from the phone: the next turn takes them down. */
        val gone = LinkedHashSet<Int>()

        /** The actions each notification of [relayed] went with: the only ones the wrist may take. */
        val offered = HashMap<Int, List<RelayedAction>>()

        /** The next turn begins with the reconcile: since the app started, and after a failure. */
        var reconcile = true

        /** Switched off: one reconcile with no ids is owed, then the watch is forgotten. */
        var closing = false
        var closingAttempts = 0
        var backoffMillis = 0L
        var retryAt = 0L

        fun hasWork(): Boolean = closing || gone.isNotEmpty() || !queue.isEmpty()
    }

    /** One turn's worth for one watch, and what it was made of, to put back when it fails. */
    private class Turn(val taken: List<NotificationMsg>, val batch: WearOsNotificationBatch)

    private val lock = Any()
    private val watches = HashMap<String, Watch>()

    /** The posting app of each id handed over lately, for a narrowed setting to find what it no longer sends. */
    private val packages = object : LinkedHashMap<Int, String>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, String>?): Boolean = size > MAX_PACKAGES
    }

    /** The watches whose switch is on, by device id; read from the store once. */
    @Volatile
    private var switchedOn: Set<String>? = null

    /** [switchedOn] as it changes, for the wrist's listener. */
    private val switchedOnState = MutableStateFlow<Set<String>>(emptySet())

    /** A notification or a retry came: a burst that is gathering or lingering takes it. */
    private val arrivals = Channel<Unit>(Channel.CONFLATED)
    private var burst: Job? = null

    override fun hasTarget(): Boolean = targets().isNotEmpty()

    override fun onNotification(message: NotificationMsg) {
        val targets = targets()
        if (targets.isEmpty()) return
        val id = wireId(message.id)
        synchronized(lock) {
            if (!message.removed) packages[id] = message.packageName
            for (device in targets) {
                val watch = watches.getOrPut(device.id) { Watch(device.id) }
                // Switched on again, or the global switch, before the watch heard it was off: its
                // reconcile now keeps what comes next.
                watch.closing = false
                watch.queue.offer(message)
                if (message.removed && watch.relayed.remove(id)) watch.gone += id
            }
        }
        arrivals.trySend(Unit)
        scope.launch { startBurst(gather = true) }
    }

    override fun onConfigChanged() {
        scope.launch {
            val narrowed = synchronized(lock) { narrowLocked() }
            if (narrowed) startBurst(gather = false)
        }
    }

    override fun isOn(deviceId: String): Boolean = deviceId in on()

    override fun switchedOn(): StateFlow<Set<String>> {
        on()
        return switchedOnState
    }

    override fun offered(deviceId: String, id: Int): List<RelayedAction>? = synchronized(lock) {
        val watch = watches[deviceId]?.takeUnless { it.closing } ?: return null
        if (id !in watch.relayed) return null
        watch.offered[id].orEmpty()
    }

    override fun setOn(deviceId: String, on: Boolean) {
        switches.set(deviceId, on)
        val next = if (on) on() + deviceId else on() - deviceId
        switchedOn = next
        switchedOnState.value = next
        synchronized(lock) {
            if (on) {
                watches[deviceId]?.closing = false
                return
            }
            close(watches.getOrPut(deviceId) { Watch(deviceId) })
        }
        WearOsLog.log("notifications: switched off for a watch; taking its notifications down")
        scope.launch { startBurst(gather = false) }
    }

    /** The registered Wear OS watches that are enabled and switched on. In memory: called for every notification. */
    private fun targets(): List<BleSensorDevice> {
        val on = on()
        if (on.isEmpty()) return emptyList()
        return registry.devices.filter { it.isWearOs && it.enabled && it.id in on }
    }

    private fun on(): Set<String> = switchedOn ?: synchronized(lock) {
        switchedOn ?: registry.devices.filter { it.isWearOs && switches.isOn(it.id) }.mapTo(HashSet()) { it.id }.also {
            switchedOn = it
            switchedOnState.value = it
        }
    }

    /** Owes [watch] a reconcile with none, its queue and what it shows dropped. Under [lock]. */
    private fun close(watch: Watch) {
        watch.queue.clear()
        watch.relayed.clear()
        watch.gone.clear()
        watch.offered.clear()
        watch.closing = true
        watch.closingAttempts = 0
        watch.backoffMillis = 0L
        watch.retryAt = 0L
    }

    /**
     * After a change of the setting: with the global switch off every watch is owed a reconcile
     * with none; otherwise what an app switched off had sent is taken down and what it has queued
     * is dropped. True when a watch now has something to send. Under [lock].
     */
    private fun narrowLocked(): Boolean {
        var narrowed = false
        val enabled = forwarding.enabled
        for (watch in watches.values) {
            if (watch.closing) continue
            if (!enabled) {
                if (watch.relayed.isEmpty() && watch.gone.isEmpty() && watch.queue.isEmpty()) continue
                close(watch)
                narrowed = true
                continue
            }
            val silenced = watch.relayed.filter { id -> packages[id]?.let { !forwarding.sends(it) } ?: false }
            if (silenced.isNotEmpty()) {
                watch.relayed -= silenced.toSet()
                watch.gone += silenced
                narrowed = true
            }
            val queued = watch.queue.takeAll()
            queued.filter { it.removed || forwarding.sends(it.packageName) }.forEach(watch.queue::offer)
        }
        return narrowed
    }

    /** Starts a burst unless one runs; a running one hears of it. On [scope]. */
    private fun startBurst(gather: Boolean) {
        if (burst?.isActive == true) {
            arrivals.trySend(Unit)
            return
        }
        burst = scope.launch { runBurst(gather) }
    }

    /** Gathers, sends what is due, and goes on while more comes within a window of the last turn. */
    private suspend fun runBurst(gather: Boolean) {
        if (gather) gather()
        while (true) {
            sendDue()
            if (!hasDueWork() && withTimeoutOrNull(timing.windowMillis) { arrivals.receive() } == null) return
            gather()
        }
    }

    /** Waits until no notification came for a window, or the ceiling passed. */
    private suspend fun gather() {
        val start = clock()
        while (true) {
            val left = timing.ceilingMillis - (clock() - start)
            if (left <= 0) return
            withTimeoutOrNull(minOf(timing.windowMillis, left)) { arrivals.receive() } ?: return
        }
    }

    private fun hasDueWork(): Boolean {
        val now = clock()
        return synchronized(lock) { watches.values.any { it.hasWork() && now >= it.retryAt } }
    }

    private suspend fun sendDue() {
        val now = clock()
        val due = synchronized(lock) { watches.values.filter { it.hasWork() && now >= it.retryAt } }
        for (watch in due) {
            val device = registry.devices.firstOrNull { it.id == watch.deviceId && it.isWearOs }
            if (device == null) {
                synchronized(lock) { watches.remove(watch.deviceId) }
                continue
            }
            send(watch, device)
        }
    }

    private suspend fun send(watch: Watch, device: BleSensorDevice) {
        // Asked of the system outside the lock: the association can be removed at any time in Android's settings.
        val associated = associated(device.address)
        val turn = synchronized(lock) { turnLocked(watch, associated) } ?: return
        try {
            val delivered = port.pushNotifications(device.address, device.bluetoothName, turn.batch)
            synchronized(lock) { if (delivered) delivered(watch, turn.batch) else notTaken(watch) }
        } catch (cancelled: CancellationException) {
            synchronized(lock) { failed(watch, turn) }
            throw cancelled
        } catch (failure: WearOsLinkFailure) {
            WearOsLog.log("notifications: ${failure::class.java.simpleName}; ${turn.taken.size} kept for the next try")
            synchronized(lock) { failed(watch, turn) }
        } catch (denied: SecurityException) {
            // The Nearby devices grant is gone; the queue waits for it like an absent watch.
            WearOsLog.log("notifications: no Bluetooth grant; ${turn.taken.size} kept for the next try")
            synchronized(lock) { failed(watch, turn) }
        }
    }

    /**
     * What [watch] is sent now: its queue, the latest message of each id, posted ones sent and
     * removed ones taken down where the watch shows them; the reconcile first when one is owed.
     * Null when there is nothing to send. [associated] is the companion association's, which a
     * call's answer may need. Under [lock].
     */
    private fun turnLocked(watch: Watch, associated: Boolean): Turn? {
        val taken = watch.queue.takeAll()
        val latest = LinkedHashMap<Int, NotificationMsg>()
        for (message in taken) {
            val id = wireId(message.id)
            latest.remove(id)
            latest[id] = message
        }
        for ((id, message) in latest) if (message.removed && watch.relayed.remove(id)) watch.gone += id
        val posted = if (watch.closing) emptyList() else latest.values.filter { !it.removed }.map { relayed(it, associated) }
        val postedIds = posted.mapTo(HashSet()) { it.id }
        val keep = when {
            watch.closing -> emptySet()
            // What is being posted stays up while the reconcile runs, so an update does not blink.
            watch.reconcile -> watch.relayed + postedIds
            else -> null
        }
        val deleted = if (keep != null) emptyList() else watch.gone.filter { it !in postedIds }
        val batch = WearOsNotificationBatch(keep, deleted, posted)
        return if (batch.isEmpty) null else Turn(taken, batch)
    }

    private fun delivered(watch: Watch, batch: WearOsNotificationBatch) {
        WearOsLog.log(
            "notifications: ${batch.posted.size} posted, ${batch.deleted.size} taken down" +
                (batch.keep?.let { ", ${it.size} kept in a reconcile" } ?: ""),
        )
        watch.backoffMillis = 0L
        watch.retryAt = 0L
        if (watch.closing) {
            watches.remove(watch.deviceId)
            return
        }
        if (batch.keep != null) {
            // The reconcile took down what was gone when it went; a removal that came during it waits for the next turn.
            watch.relayed.retainAll(batch.keep)
            watch.gone.retainAll(batch.keep)
            watch.reconcile = false
        } else {
            watch.gone -= batch.deleted.toSet()
        }
        for (notification in batch.posted) {
            watch.relayed -= notification.id
            watch.relayed += notification.id
            watch.gone -= notification.id
            watch.offered[notification.id] = notification.actions
        }
        // The oldest beyond what a reconcile line or two carries is taken down on the next turn.
        while (watch.relayed.size > MAX_RELAYED) watch.relayed.first().let { oldest -> watch.relayed -= oldest; watch.gone += oldest }
        watch.offered.keys.retainAll(watch.relayed)
    }

    /** No bonded watch matches, or its app shows no notifications: what was taken is dropped, and the watch rests. */
    private fun notTaken(watch: Watch) {
        WearOsLog.log("notifications: the watch takes none; dropped")
        if (watch.closing) {
            watches.remove(watch.deviceId)
            return
        }
        watch.relayed.clear()
        watch.gone.clear()
        watch.offered.clear()
        watch.reconcile = true
        backOff(watch)
    }

    /** Puts back what [turn] took, ahead of what came since, and tries again later. */
    private fun failed(watch: Watch, turn: Turn) {
        if (watch.closing) {
            watch.closingAttempts++
            if (watch.closingAttempts >= timing.closingAttempts) {
                watches.remove(watch.deviceId)
                return
            }
        } else {
            val newer = watch.queue.takeAll()
            (turn.taken + newer).forEach(watch.queue::offer)
            watch.reconcile = true
        }
        backOff(watch)
    }

    private fun backOff(watch: Watch) {
        watch.backoffMillis = if (watch.backoffMillis == 0L) timing.firstBackoffMillis else (watch.backoffMillis * 2).coerceAtMost(timing.maxBackoffMillis)
        watch.retryAt = clock() + watch.backoffMillis
        val wait = watch.backoffMillis
        scope.launch {
            delay(wait)
            startBurst(gather = false)
        }
    }

    private fun relayed(message: NotificationMsg, associated: Boolean) = RelayedNotification(
        id = wireId(message.id),
        appLabel = message.appLabel,
        title = message.title,
        body = message.body,
        whenEpochMillis = message.whenEpochMillis,
        actions = wearOsActionsFor(message, associated),
    )

    private companion object {
        /** The phone's ids are 31 bits already; the mask only keeps the type honest. */
        fun wireId(id: Long): Int = (id and 0x7FFF_FFFFL).toInt()

        /** The most a watch is kept showing: two reconcile lines. */
        const val MAX_RELAYED = 50

        const val MAX_PACKAGES = 200
        const val NANOS_PER_MILLI = 1_000_000L
    }
}
