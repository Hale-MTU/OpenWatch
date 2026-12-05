package tech.mmarca.openwatch.wear

import android.app.Application
import android.hardware.Sensor
import android.os.Handler
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.time.Duration
import java.time.LocalDate
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import tech.mmarca.openwatch.wear.sources.BedtimeSignal
import tech.mmarca.openwatch.wear.sources.MotionSource
import tech.mmarca.openwatch.wearlink.HeartRateInterval
import tech.mmarca.openwatch.wearlink.WearLinkProtocol

/**
 * A sleep hold on a watch whose hub hands nothing over by itself: the heart
 * rate sensor cannot wake the watch and no batch arrives at its latency, as
 * reported of a OnePlus Watch 2R (issue #115). Under the lasting lock the
 * recorder asks for every buffer on a timer and closes the minutes itself.
 */
@RunWith(AndroidJUnit4::class)
class SleepHoldFlushTest {

    private val app: Application = ApplicationProvider.getApplicationContext()
    private val store = MetricStore(app, name = null)

    /** The sensors of the report, as far as the hold reads them: nothing that wakes, a 76-second accelerometer buffer. */
    private val silentHub = WatchHardware(
        listOf(
            SensorFacts(0, WatchHardware.ACCELEROMETER, wakeUp = false, fifoMax = 950, maxDelayMicros = 80_000, name = "accelerometer"),
            SensorFacts(1, WatchHardware.HEART_RATE, wakeUp = false, fifoMax = 40_960, mode = 1, name = "heart rate"),
        ),
    )
    private val port = FakeSensorPort(silentHub)

    private class Bedtime(var on: Boolean) : BedtimeSignal {
        var changed: () -> Unit = {}

        override fun read(): Boolean = on

        override fun observe(handler: Handler, onChange: () -> Unit): AutoCloseable {
            changed = { handler.post(onChange) }
            return AutoCloseable { changed = {} }
        }
    }

    private val bedtime = Bedtime(on = true)
    private var heartRateFlushes = 0

    /** A vendor's collector: accepts or refuses the start, and hands over what a test gives it. */
    private class FakeMotion(var accepts: Boolean = true) : MotionSource {
        var sink: MotionSource.Sink? = null
        var starts = 0

        override fun start(handler: Handler, sink: MotionSource.Sink): Boolean {
            starts++
            if (accepts) this.sink = sink
            return accepts
        }

        override fun stop() {
            sink = null
        }
    }

    private val motion = FakeMotion()

    private fun plan(platformMotion: Boolean) = RecorderPlan.Plan(
        heartRate = HeartRateInterval.EVERY_10_SECONDS,
        heartRateSource = MeasurementSource.SAMSUNG_PLATFORM,
        heartRateLive = false,
        steps = true,
        sleepMinutes = true,
        platformMotion = platformMotion,
        ascent = true,
        nightHrv = true,
        skinTemperature = false,
        spo2 = false,
    )

    private fun recorder(synced: Boolean = false) = SleepMinuteRecorder(
        app, store, WearLinkState(), DebugProtocol.off(), port, BatchingProfile.decide(silentHub),
        isHeartRateRecording = { true },
        syncedHold = { synced },
        flushHeartRate = { heartRateFlushes++ },
        bedtimeSignal = bedtime,
        motion = motion,
    )

    private val threads = ArrayList<SleepMinuteRecorder>()

    private fun started(recorder: SleepMinuteRecorder): Handler {
        threads += recorder
        assertTrue(recorder.start())
        return port.of("sleepMinutes").handler.also { port.settle(it) }
    }

    @After
    fun close() {
        threads.forEach { it.stop() }
        store.close()
    }

    @Test
    fun `under the lasting lock every buffer is asked for twice a minute, with no reading arriving`() {
        val recorder = recorder()
        val handler = started(recorder)
        assertTrue(recorder.holdsLastingLock)
        assertEquals("nothing is asked before the first tick", 0, port.flushed.size)

        port.settle(handler, after = Duration.ofSeconds(31))
        assertEquals(listOf(recorder), port.flushed.toList())
        assertEquals(1, heartRateFlushes)

        port.settle(handler, after = Duration.ofSeconds(60))
        assertEquals(3, port.flushed.size)
        assertEquals(3, heartRateFlushes)
        assertTrue("the tick renews the lock", recorder.holdsLastingLock)
    }

    @Test
    fun `a minute with a heart rate and no accelerometer reading is still stored during the hold`() {
        val recorder = recorder()
        val handler = started(recorder)

        // The wall clock is not the test's to move: a reading of three minutes ago is a minute old enough to close.
        recorder.noteHeartRate(System.currentTimeMillis() - 3 * 60_000L, 52)
        port.settle(handler)
        assertEquals("no accelerometer reading arrives to close it", 0L, store.count(WearMetrics.SLEEP_MINUTES))

        port.settle(handler, after = Duration.ofSeconds(31))
        assertEquals(1L, store.count(WearMetrics.SLEEP_MINUTES))
    }

    @Test
    fun `the timer ends with the hold, and a synced hold has none`() {
        val recorder = recorder()
        val handler = started(recorder)
        bedtime.on = false
        bedtime.changed()
        port.settle(handler)
        assertFalse(recorder.holdsLastingLock)
        port.settle(handler, after = Duration.ofMinutes(2))
        assertEquals(0, port.flushed.size)
        recorder.stop()

        val syncedHandler = started(recorder(synced = true))
        port.settle(syncedHandler, after = Duration.ofMinutes(2))
        assertEquals(0, port.flushed.size)
        assertEquals(0, heartRateFlushes)
    }

    @Test
    fun `on the vendor's movement a hold takes no lock, reads its batches, and the accelerometer rests`() {
        val recorder = recorder()
        val handler = started(recorder)
        assertTrue(recorder.holdsLastingLock)

        recorder.apply(plan(platformMotion = true))
        port.settle(handler)
        assertTrue(recorder.motionFromPlatform)
        assertFalse("the accelerometer is not read beside it", port.held.any { it.tag == "sleepMinutes" })
        assertFalse("no lasting lock", recorder.holdsLastingLock)

        val minuteAgo = System.currentTimeMillis() - 3 * 60_000L
        recorder.noteHeartRate(minuteAgo, 52)
        // The collector delivers on the recorder's thread, after the pulse the minute already holds.
        handler.post {
            motion.sink!!.onAcceleration(minuteAgo, 0.0, 0.0, 1.0)
            motion.sink!!.onBatch()
        }
        port.settle(handler)
        assertEquals("the batch closes the minute", 1L, store.count(WearMetrics.SLEEP_MINUTES))
        assertEquals("and asks for the heart rate's batch", 1, heartRateFlushes)

        recorder.apply(plan(platformMotion = false))
        port.settle(handler)
        assertFalse(recorder.motionFromPlatform)
        assertTrue(port.held.any { it.tag == "sleepMinutes" })
        assertTrue(recorder.holdsLastingLock)
    }

    @Test
    fun `a collector that fails hands back to the accelerometer until the plan asks again`() {
        val recorder = recorder()
        val handler = started(recorder)
        recorder.apply(plan(platformMotion = true))
        port.settle(handler)

        // The sink is called on the handler's thread, as the source delivers.
        handler.post { motion.sink!!.onFailed("other") }
        port.settle(handler)
        assertFalse(recorder.motionFromPlatform)
        assertTrue(port.held.any { it.tag == "sleepMinutes" })

        recorder.apply(plan(platformMotion = true))
        port.settle(handler)
        assertEquals("not asked again while it failed", 1, motion.starts)

        recorder.apply(plan(platformMotion = false))
        recorder.apply(plan(platformMotion = true))
        port.settle(handler)
        assertEquals(2, motion.starts)
        assertTrue(recorder.motionFromPlatform)
    }

    @Test
    fun `a collector that refuses at once leaves the accelerometer in place`() {
        motion.accepts = false
        val recorder = recorder()
        val handler = started(recorder)
        recorder.apply(plan(platformMotion = true))
        port.settle(handler)

        assertFalse(recorder.motionFromPlatform)
        assertTrue(port.held.any { it.tag == "sleepMinutes" })
        assertTrue(recorder.holdsLastingLock)
    }

    @Test
    fun `a stop and a start at once take the vendor's movement up again`() {
        val recorder = recorder()
        started(recorder)
        recorder.apply(plan(platformMotion = true))
        port.settle(port.lastOf("sleepMinutes").handler)
        assertTrue(recorder.motionFromPlatform)

        recorder.stop()
        recorder.apply(plan(platformMotion = true))
        port.settle(port.lastOf("sleepMinutes").handler)
        assertEquals(2, motion.starts)
        assertTrue(recorder.motionFromPlatform)
        assertTrue("the new run's collector delivers", motion.sink != null)
    }

    @Test
    fun `the minutes an earlier run held today are carried on, not counted from zero`() {
        app.getSharedPreferences("sleep_hold_budget", 0).edit()
            .putString("date", LocalDate.now().toString())
            .putLong("lock_min", 300)
            .putLong("synced_min", 0)
            .commit()

        val recorder = recorder()
        started(recorder)

        assertEquals(300L, recorder.holdBudget.today(System.currentTimeMillis()).lockMinutes)
        assertEquals(300L, app.getSharedPreferences("sleep_hold_budget", 0).getLong("lock_min", -1))
    }

    /** The same watch with the pair its fusion sensors offer: 40960-reading buffers where the accelerometer holds 950. */
    private val silentHubWithPair = WatchHardware(
        silentHub.sensors +
            listOf(
                SensorFacts(2, WatchHardware.LINEAR_ACCELERATION, wakeUp = false, fifoMax = 40_960, name = "linear acceleration"),
                SensorFacts(3, WatchHardware.GRAVITY, wakeUp = false, fifoMax = 40_960, name = "gravity"),
            ),
    )

    @Test
    fun `where nothing wakes the watch, the pair serves the movement minute and its readings sum to the plain signal`() {
        val plainHub = BatchingProfile.decide(silentHub).motion.single()
        assertEquals("accelerometer", plainHub.name)
        val paired = BatchingProfile.decide(silentHubWithPair).motion.map { it.name }
        assertEquals(listOf("linear acceleration", "gravity"), paired)

        val plain = recordedMinute(FakeSensorPort(silentHub), withPair = false)
        val pair = recordedMinute(FakeSensorPort(silentHubWithPair), withPair = true)
        assertEquals(plain, pair)
        assertTrue("a turn a reading is movement", plain.movement > 0f)
        assertTrue(plain.sampleCount > 0)
    }

    /**
     * Records one minute of a turn a reading — the plain accelerometer's
     * signal, or the pair's two streams whose sum is that signal — and hands
     * the stored row back. The minute closes on a reading 95 seconds later on
     * the recorder's own clock, past the aggregator's close lag; its own
     * bucket stays open and unstored.
     */
    private fun recordedMinute(port: FakeSensorPort, withPair: Boolean): WearLinkProtocol.SleepMinute {
        val store = MetricStore(app, name = null)
        var clock = System.currentTimeMillis()
        val recorder = SleepMinuteRecorder(
            app, store, WearLinkState(), DebugProtocol.off(), port,
            BatchingProfile.decide(if (withPair) silentHubWithPair else silentHub),
            isHeartRateRecording = { true },
            now = { clock },
            eventTime = { clock },
        )
        threads += recorder
        assertTrue(recorder.start())
        // The same movement signal on both paths: on the pair's, the turn rides the linear acceleration and the orientation the gravity.
        val movement = 4f
        for (i in 0 until 12) {
            if (withPair) {
                port.deliver("sleepMinutesGravity", Sensor.TYPE_GRAVITY, 0f, 0f, 9.80665f)
                port.deliver("sleepMinutesLinear", Sensor.TYPE_LINEAR_ACCELERATION, if (i % 2 == 0) movement else 0f, 0f, 0f)
            } else {
                port.deliver("sleepMinutes", Sensor.TYPE_ACCELEROMETER, if (i % 2 == 0) movement else 0f, 0f, 9.80665f)
            }
        }
        val handler = port.of(if (withPair) "sleepMinutesLinear" else "sleepMinutes").handler
        clock += 95_000
        if (withPair) {
            port.deliver("sleepMinutesGravity", Sensor.TYPE_GRAVITY, 0f, 0f, 9.80665f)
            port.deliver("sleepMinutesLinear", Sensor.TYPE_LINEAR_ACCELERATION, 0f, 0f, 0f)
        } else {
            port.deliver("sleepMinutes", Sensor.TYPE_ACCELEROMETER, 0f, 0f, 9.80665f)
        }
        port.settle(handler)
        recorder.stop()
        val minute = store.since(WearMetrics.SLEEP_MINUTES, 0, 10).single()
        store.close()
        return minute
    }

    @Test
    fun `a long buffer of the pair, one sensor's whole buffer then the other's, gives whole minutes`() {
        for (gravityFirst in listOf(true, false)) {
            val rows = recordedBatch(gravityFirst)
            assertEquals("gravity first $gravityFirst", BATCH_MINUTES, rows.size)
            rows.forEachIndexed { minute, row ->
                assertEquals("minute $minute, gravity first $gravityFirst", READINGS_A_MINUTE, row.sampleCount)
                // The wrist turned halfway: each reading carries the gravity of its own time, not the buffer's last.
                val down = if (minute < BATCH_MINUTES / 2) 2 else 0
                assertEquals("minute $minute, gravity first $gravityFirst", 1000, row.meanMilliG[down])
            }
        }
    }

    /**
     * The pair's buffers handed over ten minutes late, as after a silence nothing woke the watch in:
     * one sensor's whole buffer, then the other's. Returns the rows of the buffer's minutes.
     */
    private fun recordedBatch(gravityFirst: Boolean): List<WearLinkProtocol.SleepMinute> {
        val port = FakeSensorPort(silentHubWithPair)
        val store = MetricStore(app, name = null)
        val start = System.currentTimeMillis() / 60_000 * 60_000
        var wall = start
        var event = start
        val recorder = SleepMinuteRecorder(
            app, store, WearLinkState(), DebugProtocol.off(), port, BatchingProfile.decide(silentHubWithPair),
            isHeartRateRecording = { false },
            now = { wall },
            eventTime = { event },
        )
        threads += recorder
        assertTrue(recorder.start())
        val times = (0 until BATCH_MINUTES * READINGS_A_MINUTE).map { start + it * (60_000L / READINGS_A_MINUTE) }
        val gravity = {
            for (at in times) {
                event = at
                val turned = at >= start + BATCH_MINUTES / 2 * 60_000L
                port.deliver("sleepMinutesGravity", Sensor.TYPE_GRAVITY, if (turned) 9.80665f else 0f, 0f, if (turned) 0f else 9.80665f)
            }
        }
        val linear = {
            for (at in times) {
                event = at
                port.deliver("sleepMinutesLinear", Sensor.TYPE_LINEAR_ACCELERATION, 0f, 0f, 0f)
            }
        }
        wall = start + BATCH_MINUTES * 60_000L + 5_000
        if (gravityFirst) { gravity(); linear() } else { linear(); gravity() }
        port.completeFlush("sleepMinutesGravity")
        port.completeFlush("sleepMinutesLinear")
        // The next readings, past the close lag, close the buffer's last minutes.
        wall += 100_000
        event = wall
        port.deliver("sleepMinutesGravity", Sensor.TYPE_GRAVITY, 9.80665f, 0f, 0f)
        port.deliver("sleepMinutesLinear", Sensor.TYPE_LINEAR_ACCELERATION, 0f, 0f, 0f)
        recorder.stop()
        val rows = store.since(WearMetrics.SLEEP_MINUTES, 0, 100).filter { it.epochMillis < start + BATCH_MINUTES * 60_000L }
        store.close()
        return rows
    }

    private companion object {
        const val BATCH_MINUTES = 10
        const val READINGS_A_MINUTE = 30
    }
}
