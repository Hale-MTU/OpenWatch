package tech.mmarca.openwatch.devices.fitbit

import java.time.Duration as Span
import java.time.Instant
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.toKotlinDuration
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import tech.mmarca.openwatch.devices.core.RadioLeaseOwner
import tech.mmarca.openwatch.domain.model.BleSensorDevice

/**
 * Records a tracker all day, for a wearer who switched it on: a tracker hands its day over only
 * in a form its vendor's servers read, but says what it measures now to whoever asks. So its link
 * is held ([FitbitHold]), and it is asked about once a minute, or every few seconds while a workout
 * seems to be on ([FitbitEffort]); every five minutes the heart rates it stood by and what it
 * counted go to the [FitbitReadings]. A new day of the tracker's is seen at the first
 * reading after its midnight, and the day before is kept up to the last one.
 *
 * What it measures while it is out of reach is not recorded, but for the day's counts, which the
 * next reading has.
 *
 * From what it recorded overnight the [FitbitNights] make the night, in the morning.
 */
@Singleton
class FitbitRecorder(
    private val store: FitbitStore,
    private val sessions: FitbitSessions,
    private val readings: FitbitReadings,
    private val nights: FitbitNights,
    private val wakes: FitbitWakes,
    hold: FitbitHold,
    private val now: () -> Instant,
) {

    @Inject
    constructor(
        store: FitbitStore,
        sessions: FitbitSessions,
        readings: FitbitReadings,
        nights: FitbitNights,
        wakes: FitbitWakes,
        hold: FitbitHold,
    ) : this(store, sessions, readings, nights, wakes, hold, Instant::now)

    // A tracker left at home in the morning still has its night on the phone.
    private val recording = hold.Purpose(RadioLeaseOwner.LIVE, wanted = { store.isRecorded(it.id) }, lost = nights::estimateWhenDue, held = ::record)

    /** Records the trackers that are to be, from now on. */
    fun start() = recording.start()

    fun setRecorded(deviceId: String, recorded: Boolean) {
        store.putRecorded(deviceId, recorded)
        recording.lookAgain()
    }

    /** Ends the recording of a tracker that is removed, before what is kept of it goes. */
    suspend fun forget(deviceId: String) = recording.forget(deviceId)

    /** Records [device] over one session, until it is lost. */
    private suspend fun record(device: BleSensorDevice, session: FitbitSession, settled: suspend () -> Unit): Nothing = coroutineScope {
        val effort = FitbitEffort()
        val stretch = Stretch(device, effort)
        launch { session.positionAsks.collect { effort.usesGps = it } }
        try {
            stretch.read(session)
            settled()
            FitbitLog.log("recording")
            var often = false
            while (true) {
                if (effort.isOn(now()) != often) {
                    often = !often
                    FitbitLog.log(if (often) "recording: a workout seems to be on, read more often" else "recording: the workout seems to be over")
                }
                if (often) stretch.readOften(session) else wakes.after(EVERY) { stretch.read(session) }
            }
            @Suppress("UNREACHABLE_CODE")
            error("recorded until the session is lost")
        } finally {
            withContext(NonCancellable) { stretch.keep() }
        }
    }

    /** What was read since it was last handed on. */
    private inner class Stretch(private val device: BleSensorDevice, private val effort: FitbitEffort) {
        private var counters: FitbitCounters? = null
        private var beats = mutableListOf<FitbitBeat>()
        private var keptAt = now()
        private var askedAt: Instant? = null

        /** Reads every few seconds for most of a minute, the longest the phone is kept awake at once: no alarm comes that often. */
        suspend fun readOften(session: FitbitSession) = wakes.awake {
            repeat(AT_ONCE) {
                delay(OFTEN)
                read(session)
            }
        }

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
            activity.heartRateBpm?.takeIf { activity.isHeartRateSure }?.let {
                beats += FitbitBeat(at, it)
                effort.heard(at, it)
            }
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

        /** In a workout: how often, and how many times with the phone kept awake. */
        val OFTEN = 5.seconds
        const val AT_ONCE = 9

        /** How often its battery is read. */
        val ASK_ABOUT_ITSELF = 15.minutes

        /** About three days of measurements no grant lets through. */
        const val MOST_WAITING = 3_000
    }
}
