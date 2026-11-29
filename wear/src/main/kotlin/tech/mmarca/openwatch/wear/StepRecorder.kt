package tech.mmarca.openwatch.wear

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorEventListener2
import android.hardware.SensorManager
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import java.util.TreeMap
import tech.mmarca.openwatch.wearlink.WearLinkProtocol

/**
 * Writes the step counter's (`TYPE_STEP_COUNTER`) steps to the [MetricStore],
 * one row per clock minute. [StepMinuteCounter] does the arithmetic. Runs in
 * `WearAppService`, so it outlives the activity.
 *
 * The counter is the non-waking variant: it counts while the processor
 * sleeps. Every reading carries the running total, so a dropped batch loses
 * resolution, not steps. It reports with the heart rate's latency, so both
 * arrive in one wake-up. Without the heart rate nothing of ours wakes the
 * processor, and a reading could come hours late; so while the heart rate is
 * not running ([setHeartRateRunning]) the counter's waking variant is used,
 * where the watch has one.
 *
 * A counter without a buffer (the OnePlus Watch 2R's) reports only when the
 * processor wakes for something else, minutes to hours apart. Such a
 * difference waits ([StepMinuteCounter.pending]) until the sleep minutes of
 * its span are stored ([noteMovementStored]), and is spread by their
 * movement. While they are not recorded ([movementRecorded]) it is spread by
 * time at once.
 *
 * While the watch app is on screen the plan asks for the steps live
 * ([RecorderPlan.Plan.stepsLive]): the counter registers again without
 * batching, so each step reaches the store within a second or two, and the
 * screens, which follow the store's writes, count it as it happens.
 *
 * A batch is written once, a second after its last event, in one
 * transaction with the last reading and the difference still waiting. So a
 * restart neither loses nor double-counts steps: what was not written is in
 * the next difference, or waits again.
 */
internal class StepRecorder(
    context: Context,
    private val store: MetricStore,
    private val debug: DebugProtocol,
    /** Empties the counter's buffer at each heart rate wake-up; see [SensorWakeSync]. */
    private val wakeSync: SensorWakeSync? = null,
    /** Whether the heart rate's wake-ups bring the readings ([HeartRateRecorder.isDense]); read at each plan. */
    private val heartRateDense: () -> Boolean = { true },
    /** Whether the sleep minutes are being recorded: only then does a long difference wait for their movement. */
    private val movementRecorded: () -> Boolean = { false },
) : Recorder, SensorEventListener2 {

    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val boot: Int = Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1)
    private var thread: HandlerThread? = null
    /** Volatile: written on the caller's thread, read by the listener on the worker. */
    @Volatile
    private var handler: Handler? = null
    private var flushPending = false
    private var counter: StepMinuteCounter? = null
    private var lastPrunedAt = 0L

    /** The start of the newest sleep minute stored. Worker thread. */
    private var movementUpTo: Long? = null

    override val isRunning: Boolean
        get() = thread != null

    /** False on a watch without a step counter: then nothing will ever start. */
    val hasSensor: Boolean = hasStepCounter(context)

    /** True while the heart rate's wake-ups bring the readings; false asks for the waking counter. */
    private var heartRateRunning = true

    /** True while the plan asks for the steps live: the counter unbatched. */
    private var live = false

    /** The heart rate recorder applies its plan first ([WearGraph.recorders]), so its density is the new one. */
    override fun apply(plan: RecorderPlan.Plan) {
        // Without the heart rate's wake-ups the step counter must wake the watch itself.
        setHeartRateRunning(heartRateDense())
        setLive(plan.stepsLive)
        if (plan.steps) start() else stop()
    }

    /** Switches between the batched counter and the live one. A running recorder registers again. */
    private fun setLive(on: Boolean) {
        if (on == live) return
        live = on
        val workerHandler = handler ?: return
        sensorManager.unregisterListener(this)
        if (!register(workerHandler)) Log.w(TAG, "Step listener not registered again")
    }

    /** Switches between the two variants of the counter. A running recorder registers again. */
    fun setHeartRateRunning(running: Boolean) {
        if (running == heartRateRunning) return
        heartRateRunning = running
        val workerHandler = handler ?: return
        sensorManager.unregisterListener(this)
        if (!register(workerHandler)) Log.w(TAG, "Step listener not registered again")
    }

    /** The waking counter while nothing else wakes the processor and the watch has one, else the non-waking one. */
    private fun sensor(): Sensor? =
        sensorManager.getDefaultSensor(Sensor.TYPE_STEP_COUNTER, true)?.takeIf { !heartRateRunning }
            ?: sensorManager.getDefaultSensor(Sensor.TYPE_STEP_COUNTER)

    private fun register(workerHandler: Handler): Boolean {
        val sensor = sensor() ?: return false
        val latency = if (live) 0 else MAX_REPORT_LATENCY_MICROS
        val registered = try {
            sensorManager.registerListener(
                this,
                sensor,
                SensorManager.SENSOR_DELAY_NORMAL,
                latency,
                workerHandler,
            )
        } catch (e: SecurityException) {
            // The grant was revoked between the check and the registration.
            Log.e(TAG, "Step counter refused", e)
            false
        }
        if (registered) {
            debug.registered("steps", sensor, SensorManager.SENSOR_DELAY_NORMAL, latency)
            debug.log(TAG) { "Recording steps from ${sensor.name}${if (sensor.isWakeUpSensor) " (waking)" else ""}${if (live) " live" else ""}" }
        }
        return registered
    }

    /** Starts recording. False when the watch has no step counter or the registration failed. */
    fun start(): Boolean {
        if (thread != null) return true
        if (sensor() == null) {
            Log.w(TAG, "No step counter")
            return false
        }
        val worker = HandlerThread("StepRecorder").apply { start() }
        val workerHandler = Handler(worker.looper)
        // Set before registering: the first event may arrive at once, and it schedules the flush.
        thread = worker
        handler = workerHandler
        workerHandler.post {
            val (reading, pending) = storedState()
            counter = StepMinuteCounter(reading, storedMinutes(pending), pending)
            movementUpTo = store.latest(WearMetrics.SLEEP_MINUTES)?.epochMillis
            if (settleIfReady()) scheduleFlush()
        }
        if (!register(workerHandler)) {
            thread = null
            handler = null
            worker.quitSafely()
            Log.w(TAG, "Step listener not registered")
            return false
        }
        wakeSync?.join(this)
        return true
    }

    override fun stop() {
        val worker = thread ?: return
        wakeSync?.leave(this)
        sensorManager.unregisterListener(this)
        // Runs before the quit: quitSafely still delivers what is due now.
        handler?.post(::flush)
        worker.quitSafely()
        thread = null
        handler = null
        Log.i(TAG, "Stopped recording steps")
    }

    override fun onSensorChanged(event: SensorEvent) {
        if (event.sensor.type != Sensor.TYPE_STEP_COUNTER) return
        debug.arrival("steps")
        val counter = counter ?: return
        val total = event.values.firstOrNull()?.toLong() ?: return
        counter.onTotal(SensorTime.epochMillisOf(event.timestamp), total)
        settleIfReady()
        scheduleFlush()
    }

    /** The sleep minutes up to the one that starts at [minuteStartMillis] are stored. Any thread. */
    fun noteMovementStored(minuteStartMillis: Long) {
        handler?.post {
            movementUpTo = maxOf(movementUpTo ?: Long.MIN_VALUE, minuteStartMillis)
            if (settleIfReady()) scheduleFlush()
        }
    }

    /**
     * Spreads the waiting difference once its minutes' movement is stored, at
     * once while there is none to wait for. True when it did. Worker thread.
     */
    private fun settleIfReady(): Boolean {
        val counter = counter ?: return false
        val waiting = counter.pending ?: return false
        if (movementRecorded() && !counter.canSettle(movementUpTo, System.currentTimeMillis())) return false
        val minutes = movementOver(waiting)
        val byMovement = counter.settle(minutes)
        debug.log(TAG) { "Spread ${waiting.steps} steps since ${java.time.Instant.ofEpochMilli(waiting.fromMillis)}, $byMovement by ${minutes.size} sleep minutes" }
        return true
    }

    /** The sleep minutes stored over [waiting]'s span, oldest first. */
    private fun movementOver(waiting: StepMinuteCounter.Pending): List<WearLinkProtocol.SleepMinute> {
        val first = minuteOf(waiting.fromMillis)
        val minutes = ((waiting.toMillis - first) / MINUTE_MILLIS + 2).coerceAtMost(MAX_MOVEMENT_MINUTES)
        return store.since(WearMetrics.SLEEP_MINUTES, first - 1, minutes.toInt(), untilEpochMillis = waiting.toMillis + 1)
    }

    private fun scheduleFlush() {
        if (flushPending) return
        flushPending = true
        handler?.postDelayed(::flush, FLUSH_DELAY_MILLIS)
    }

    /** Minutes a failed write left unsaved, by their start; the next flush writes them with its own. Worker thread. */
    private val unsaved = TreeMap<Long, WearLinkProtocol.StepMinute>()

    /** Writes the changed minutes and the last reading in one transaction. */
    private fun flush() {
        flushPending = false
        val counter = counter ?: return
        val last = counter.last ?: return
        // A minute's row is its whole count so far: a newer row for a minute replaces an unsaved one.
        for (row in counter.drain()) unsaved[row.epochMillis] = row
        val rows = unsaved.values.toList()
        val state = StepMinuteCounter.Stored(boot.toLong(), last, counter.pending).format()
        if (!store.putAll(WearMetrics.STEPS, rows, STATE_KEY, state)) {
            // Kept for the next flush, a day of minutes at most.
            while (unsaved.size > MAX_UNSAVED_MINUTES) unsaved.remove(unsaved.firstKey())
            return
        }
        unsaved.clear()
        rows.forEach(::logFinishedMinute)
        if (last.epochMillis - lastPrunedAt > PRUNE_EVERY_MILLIS) {
            lastPrunedAt = last.epochMillis
            store.prune(WearMetrics.STEPS, last.epochMillis)
        }
    }

    /**
     * Where to count from, and the difference that still waits. On the same
     * boot, the stored reading. On a new boot the counter restarted at 0, so
     * its first total is every step since the boot; a difference still
     * waiting from before it still waits. With no stored reading at all, the
     * app is new on this watch: the first reading is the baseline, so steps
     * from before the install are not counted.
     */
    private fun storedState(): Pair<StepMinuteCounter.Reading?, StepMinuteCounter.Pending?> {
        val stored = StepMinuteCounter.Stored.parse(store.state(STATE_KEY))
        if (stored == null) {
            Log.i(TAG, "No stored reading: the first reading sets the baseline")
            return null to null
        }
        if (stored.boot == boot.toLong()) {
            debug.log(TAG) { "Continuing from total ${stored.last.total}" }
            return stored.last to stored.pending
        }
        val bootedAt = System.currentTimeMillis() - SystemClock.elapsedRealtime()
        debug.log(TAG) { "New boot: counting from 0 at ${java.time.Instant.ofEpochMilli(bootedAt)}" }
        return StepMinuteCounter.Reading(bootedAt, 0L) to stored.pending
    }

    /** The stored minutes a spread may add to: the newest, and those of [pending]'s span. */
    private fun storedMinutes(pending: StepMinuteCounter.Pending?): List<WearLinkProtocol.StepMinute> = buildList {
        if (pending != null) {
            val first = minuteOf(pending.fromMillis)
            val minutes = ((pending.toMillis - first) / MINUTE_MILLIS + 2).coerceAtMost(MAX_MOVEMENT_MINUTES)
            addAll(store.since(WearMetrics.STEPS, first - 1, minutes.toInt(), untilEpochMillis = pending.toMillis + 1))
        }
        store.latest(WearMetrics.STEPS)?.let(::add)
    }

    private fun minuteOf(epochMillis: Long): Long = epochMillis - Math.floorMod(epochMillis, MINUTE_MILLIS)

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    override fun onFlushCompleted(sensor: Sensor?) {
        wakeSync?.flushed(this)
    }

    private var lastRow: WearLinkProtocol.StepMinute? = null

    /**
     * Logs one line per minute once the next minute starts. The watch has no
     * steps screen yet; testers read `adb logcat -s StepRecorder` on a debuggable build. A late
     * batch may still add to a logged minute.
     */
    private fun logFinishedMinute(row: WearLinkProtocol.StepMinute) {
        val previous = lastRow
        lastRow = row
        if (previous == null || previous.epochMillis == row.epochMillis) return
        debug.log(TAG) { "${java.time.Instant.ofEpochMilli(previous.epochMillis)}: ${previous.steps} steps" }
    }

    companion object {
        private const val TAG = "StepRecorder"
        private const val STATE_KEY = "steps"

        /** A batch arrives within a second; one write after its last event covers it. */
        private const val FLUSH_DELAY_MILLIS = 1_000L

        fun hasStepCounter(context: Context): Boolean =
            (context.getSystemService(Context.SENSOR_SERVICE) as SensorManager).getDefaultSensor(Sensor.TYPE_STEP_COUNTER) != null

        /** The heart rate's latency, so both batches arrive in one wake-up; see `HeartRateRecorder`. */
        private const val MAX_REPORT_LATENCY_MICROS = 40 * 1_000_000

        private const val PRUNE_EVERY_MILLIS = 6L * 60 * 60 * 1000

        private const val MAX_UNSAVED_MINUTES = 24 * 60

        private const val MINUTE_MILLIS = 60_000L

        /** The most minutes a spread reads: the sleep minutes are kept a week. */
        private const val MAX_MOVEMENT_MINUTES = 8L * 24 * 60
    }
}
