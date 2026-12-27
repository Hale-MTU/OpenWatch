package tech.mmarca.openwatch.devices.fitbit

import java.time.Duration as Span
import java.time.Instant
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.toKotlinDuration
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import tech.mmarca.openwatch.core.performance.ApplicationScope
import tech.mmarca.openwatch.data.repository.contract.DeviceRegistry
import tech.mmarca.openwatch.devices.core.RadioLeaseOwner
import tech.mmarca.openwatch.devices.core.pairing.CompanionPresenceObserver
import tech.mmarca.openwatch.domain.model.BleSensorDevice

/**
 * Records a tracker all day, for a wearer who switched it on: a tracker hands its day over only
 * in a form its vendor's servers read, but says what it measures now to whoever asks. So its link
 * is held, at rest, and it is asked about once a minute; every five the heart rates it stood by
 * and what it counted go to the [FitbitReadings]. A new day of the tracker's is seen at the first
 * reading after its midnight, and the day before is kept up to the last one.
 *
 * A link that drops is dialled again: soon after one that lasted, less and less often while dials
 * fail, and at once when Android says the tracker is near. One whose key is refused is left alone
 * until it is paired again. What it measures while it is out of reach is not recorded, but for
 * the day's counts, which the next reading has.
 *
 * From what it recorded overnight the [FitbitNights] make the night, in the morning.
 */
@Singleton
class FitbitRecorder(
    private val registry: DeviceRegistry,
    private val store: FitbitStore,
    private val sessions: FitbitSessions,
    private val readings: FitbitReadings,
    private val nights: FitbitNights,
    private val wakes: FitbitWakes,
    private val scope: CoroutineScope,
    private val now: () -> Instant,
) : CompanionPresenceObserver {

    @Inject
    constructor(
        registry: DeviceRegistry,
        store: FitbitStore,
        sessions: FitbitSessions,
        readings: FitbitReadings,
        nights: FitbitNights,
        wakes: FitbitWakes,
        @ApplicationScope scope: CoroutineScope,
    ) : this(registry, store, sessions, readings, nights, wakes, scope, Instant::now)

    private val recordings = mutableMapOf<String, Job>()
    private val near = MutableSharedFlow<String>(extraBufferCapacity = 8)

    /** Counts the times a switch was turned, so that the trackers are looked through again. */
    private val switched = MutableStateFlow(0)

    /** Follows the registry and the switches: a tracker added, or recorded from now on, is; one removed or switched off no longer. */
    fun start() {
        scope.launch {
            combine(registry.devicesFlow, switched) { devices, _ -> devices }.collect(::follow)
        }
    }

    fun setRecorded(deviceId: String, recorded: Boolean) {
        store.putRecorded(deviceId, recorded)
        switched.update { it + 1 }
    }

    /** Ends the recording of a tracker that is removed, before what is kept of it goes. */
    suspend fun forget(deviceId: String) {
        synchronized(recordings) { recordings.remove(deviceId) }?.cancelAndJoin()
    }

    override fun onCompanionDeviceAppeared(address: String) {
        near.tryEmit(address.uppercase())
    }

    private fun follow(devices: List<BleSensorDevice>) = synchronized(recordings) {
        val wanted = devices.filter { it.integration == FitbitTrackers.INTEGRATION && it.enabled && store.isRecorded(it.id) }.associateBy { it.id }
        for (id in recordings.keys - wanted.keys) recordings.remove(id)?.cancel()
        for ((id, device) in wanted) {
            if (recordings[id]?.isActive != true) recordings[id] = scope.launch { recordWhileWanted(device) }
        }
    }

    private suspend fun recordWhileWanted(device: BleSensorDevice) {
        var pause = SHORTEST_PAUSE
        while (!store.isRefused(device.id) && store.key(device.id) != null) {
            val began = now()
            try {
                record(device)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                FitbitLog.log("not recorded: ${error::class.simpleName}")
            }
            // A tracker left at home in the morning still has its night on the phone.
            nights.estimateWhenDue(device)
            if (Span.between(began, now()).toKotlinDuration() > LASTED) {
                pause = SHORTEST_PAUSE
                // The tracker was here a moment ago, so it is worth waking the phone for.
                awaitNear(device, SHORTEST_PAUSE, wake = true)
            } else {
                awaitNear(device, pause, wake = false)
                pause = minOf(pause * 2, LONGEST_PAUSE)
            }
        }
    }

    /** Returns after [pause], in the phone's sleep too with [wake], or once Android says [device] is near. */
    private suspend fun awaitNear(device: BleSensorDevice, pause: Duration, wake: Boolean) {
        val address = device.address.uppercase()
        if (!wake) {
            withTimeoutOrNull(pause) { near.first { it == address } }
            return
        }
        coroutineScope {
            val appeared = launch { near.first { it == address } }
            val passed = launch { wakes.after(pause) {} }
            select {
                appeared.onJoin {}
                passed.onJoin {}
            }
            coroutineContext.cancelChildren()
        }
    }

    /** Records [device] over one session, until it is lost. */
    private suspend fun record(device: BleSensorDevice): Nothing = coroutineScope {
        val opened = CompletableDeferred<Unit>()
        val opening = launch { wakes.awake { opened.await() } }
        sessions.use(device, RadioLeaseOwner.LIVE, resting = true) { session ->
            val stretch = Stretch(device)
            try {
                stretch.read(session)
                opened.complete(Unit)
                opening.join()
                FitbitLog.log("recording")
                while (true) wakes.after(EVERY) { stretch.read(session) }
                @Suppress("UNREACHABLE_CODE")
                error("recorded until the session is lost")
            } finally {
                withContext(NonCancellable) { stretch.keep() }
            }
        }
    }

    /** What was read since it was last handed on. */
    private inner class Stretch(private val device: BleSensorDevice) {
        private var counters: FitbitCounters? = null
        private var beats = mutableListOf<FitbitBeat>()
        private var keptAt = now()
        private var askedAt: Instant? = null

        suspend fun read(session: FitbitSession) {
            val at = now()
            if (askedAt?.let { Span.between(it, at).toKotlinDuration() < ASK_ABOUT_ITSELF } != true) {
                sessions.readInfo(device.id, session)
                askedAt = at
            }
            val activity = sessions.measured(device.id, session)
            val next = activity.countersAt(at)
            // The day before ends with the reading before: its counts are gone from the tracker.
            if (next != null && counters?.let(next::startedAgainAfter) == true) keep()
            next?.let { counters = it }
            activity.heartRateBpm?.takeIf { activity.isHeartRateSure }?.let { beats += FitbitBeat(at, it) }
            if (Span.between(keptAt, at).toKotlinDuration() >= KEEP_EVERY) {
                keep()
                nights.estimateWhenDue(device)
            }
        }

        suspend fun keep() {
            keptAt = now()
            val said = beats.also { beats = mutableListOf() }
            if (counters == null && said.isEmpty()) return
            // Nothing takes them: more would only pile up. The counts are not lost, as the kept ones stay as they are.
            if (readings.waiting(device.id) >= MOST_WAITING) return
            readings.keepRecorded(device, counters, said)
        }
    }

    private companion object {
        /** While the phone sleeps Android has the alarm come three quarters later, always: 70 seconds then. */
        val EVERY = 40.seconds
        val KEEP_EVERY = 5.minutes

        /** How often its battery is read. */
        val ASK_ABOUT_ITSELF = 15.minutes

        val SHORTEST_PAUSE = 30.seconds
        val LONGEST_PAUSE = 5.minutes
        val LASTED = 1.minutes

        /** About three days of measurements no grant lets through. */
        const val MOST_WAITING = 3_000
    }
}
