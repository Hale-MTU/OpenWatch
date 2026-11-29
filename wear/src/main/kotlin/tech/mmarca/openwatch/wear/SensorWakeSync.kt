package tech.mmarca.openwatch.wear

import android.content.Context
import android.hardware.SensorEventListener
import android.os.Handler
import android.os.HandlerThread
import android.os.PowerManager
import android.os.SystemClock
import java.util.concurrent.CopyOnWriteArraySet

/**
 * Lets every sensor ride on the one wake-up the heart rate sensor causes.
 *
 * Only wake-up sensors wake the processor; on the Galaxy Watch7 that is the
 * batched heart rate sensor, every [HeartRateRecorder] latency. The
 * accelerometer, the barometer and the step counter do not wake it: each
 * holds its readings in the hub's buffer and delivers on its own timer, but
 * only while the processor is awake. Their timers drift against the heart
 * rate's, so a buffer may wait for the next wake-up after that, and the
 * accelerometer's holds only 48 seconds: readings were lost even with the
 * heart rate waking the watch every 40 seconds.
 *
 * At each heart rate batch [HeartRateRecorder] calls [onWake]. This class
 * then flushes every member's buffer at once, holds a short wake lock until
 * each member reports its flush done (or [FLUSH_TIMEOUT_MILLIS] passes), and
 * lets the processor sleep again. One wake-up, every buffer emptied, so the
 * pause between two wake-ups is real sleep.
 *
 * Members join with the listener they registered their sensors with and
 * forward `SensorEventListener2.onFlushCompleted` to [flushed]. All calls may
 * come from any thread.
 *
 * One per process, held by [WearGraph]: its thread starts with the first
 * wake-up and stays, and [release] after a service run leaves it ready for
 * the next.
 */
internal class SensorWakeSync(context: Context, private val debug: DebugProtocol, private val port: SensorPort) {

    private val wakeLock = (context.getSystemService(Context.POWER_SERVICE) as PowerManager)
        .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKE_LOCK_TAG)
        .apply { setReferenceCounted(false) }
    private val started = lazy { Handler(HandlerThread("SensorWakeSync").apply { start() }.looper) }
    private val handler: Handler by started
    private val timeout = Runnable { finish(timedOut = true) }

    private val lock = Any()
    private val members = LinkedHashSet<SensorEventListener>()
    private val pending = HashSet<SensorEventListener>()
    private var cycleStartedAt = 0L

    /** Called at every wake-up: work that must keep time while the watch sleeps, where a `Handler` delay stalls. */
    private val wakeListeners = CopyOnWriteArraySet<Runnable>()

    fun join(member: SensorEventListener) = synchronized(lock) { members += member }

    /**
     * Runs [listener] at each heart rate wake-up, on the heart rate's thread: it should only post
     * its work. For time kept while the watch sleeps: a `Handler` delay counts the processor's
     * awake time only, a few dozen milliseconds of each wake-up in doze.
     */
    fun onEachWake(listener: Runnable) {
        wakeListeners += listener
    }

    fun removeWakeListener(listener: Runnable) {
        wakeListeners -= listener
    }

    /** How many listeners [onEachWake] holds: a stopped recorder leaves none behind. */
    internal val wakeListenerCount: Int
        get() = wakeListeners.size

    fun leave(member: SensorEventListener) = synchronized(lock) {
        members -= member
        if (pending.remove(member) && pending.isEmpty()) handler.post { finish(timedOut = false) }
    }

    /** The processor is awake for a heart rate batch: empty every member's buffer now. */
    fun onWake() {
        wakeListeners.forEach { it.run() }
        val asked = synchronized(lock) {
            if (pending.isNotEmpty() || members.isEmpty()) return
            cycleStartedAt = SystemClock.elapsedRealtime()
            wakeLock.acquire(FLUSH_TIMEOUT_MILLIS + WAKE_LOCK_SLACK_MILLIS)
            // flush() is false for a listener with no sensor registered; that one is not waited for.
            members.filter { port.flush(it) }.also { pending += it }
        }
        debug.count("wake.cycles")
        if (asked.isEmpty()) finish(timedOut = false) else handler.postDelayed(timeout, FLUSH_TIMEOUT_MILLIS)
    }

    /** A member's flush completed: its buffered readings were delivered. */
    fun flushed(member: SensorEventListener) {
        val done = synchronized(lock) { pending.remove(member) && pending.isEmpty() }
        if (done) handler.post { finish(timedOut = false) }
    }

    private fun finish(timedOut: Boolean) {
        handler.removeCallbacks(timeout)
        val started = synchronized(lock) {
            if (!timedOut && pending.isNotEmpty()) return
            pending.clear()
            cycleStartedAt
        }
        if (wakeLock.isHeld) wakeLock.release()
        if (started != 0L) debug.count("wake.flushMs", SystemClock.elapsedRealtime() - started)
        if (timedOut) debug.count("wake.timeouts")
    }

    /** The service is going away: no member is left, no cycle runs and the lock is released. The thread stays. */
    fun release() {
        synchronized(lock) {
            members.clear()
            pending.clear()
        }
        if (started.isInitialized()) handler.removeCallbacksAndMessages(null)
        if (wakeLock.isHeld) wakeLock.release()
    }

    private companion object {
        const val WAKE_LOCK_TAG = "OpenWatch:sensorWakeSync"

        /** A flush answers within a few hundred milliseconds; past this the cycle ends anyway. */
        const val FLUSH_TIMEOUT_MILLIS = 3_000L
        const val WAKE_LOCK_SLACK_MILLIS = 1_000L
    }
}
