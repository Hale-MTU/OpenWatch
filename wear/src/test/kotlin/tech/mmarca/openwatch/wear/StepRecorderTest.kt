package tech.mmarca.openwatch.wear

import android.app.Application
import android.hardware.Sensor
import android.hardware.SensorManager
import android.os.SystemClock
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.time.Duration
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.shadows.ShadowSystemClock
import tech.mmarca.openwatch.wearlink.WearLinkProtocol
import tech.mmarca.openwatch.wearlink.WearLinkProtocol.SleepMinute
import tech.mmarca.openwatch.wearlink.WearLinkProtocol.StepMinute

/**
 * The step recorder on its own thread, over a watch's sensors as facts: which
 * variant of the counter it registers and how, and what reaches the store
 * from a counter that reports at once and from one that reports late.
 */
@RunWith(AndroidJUnit4::class)
class StepRecorderTest {

    private val app: Application = ApplicationProvider.getApplicationContext()
    private val store = MetricStore(app, name = null)
    private var dense = true
    private var movementRecorded = true

    /** The sensors the recorder reads, as a watch lists them. */
    private fun hardware(vararg stepCounters: Boolean) = WatchHardware(
        stepCounters.mapIndexed { index, wakeUp -> SensorFacts(index, WatchHardware.STEP_COUNTER, wakeUp, name = if (wakeUp) "waking" else "non-waking") },
    )

    private lateinit var port: FakeSensorPort
    private lateinit var recorder: StepRecorder

    private fun recorderOn(hardware: WatchHardware): StepRecorder {
        port = FakeSensorPort(hardware)
        recorder = StepRecorder(
            app, store, DebugProtocol.off(), port, BatchingProfile.decide(hardware),
            heartRateDense = { dense }, movementRecorded = { movementRecorded },
            now = ::now, eventTime = { nanos -> nanos / 1_000_000L + clockOffset },
        )
        return recorder
    }

    /**
     * The recorder's wall clock follows the test's own: the platform's elapsed time, which a
     * test moves, set off to a time a watch could show.
     */
    private var clockOffset = 0L

    private fun now(): Long = SystemClock.elapsedRealtime() + clockOffset

    @Before
    fun setClock() {
        clockOffset = START - SystemClock.elapsedRealtime()
    }

    @After
    fun close() {
        if (::recorder.isInitialized) recorder.stop()
        store.close()
    }

    private fun total(value: Int) = port.deliver("steps", Sensor.TYPE_STEP_COUNTER, value.toFloat())

    private fun pass(time: Duration) = ShadowSystemClock.advanceBy(time)

    /** Lets the write a batch ends in happen: a second after its last event. */
    private fun flushed() = port.settle(port.of("steps").handler, after = Duration.ofSeconds(2))

    private fun stored(): List<StepMinute> = store.since(WearMetrics.STEPS, 0L, 10_000)

    private fun minuteOf(epochMillis: Long) = epochMillis - epochMillis % 60_000L

    private fun sleepMinute(start: Long, movement: Int) = SleepMinute(
        epochMillis = start, kind = WearLinkProtocol.MinuteKind.RAW, offsetSeconds = 0, flags = 0, sampleCount = 300,
        movement10 = movement * 10, bpm = null, heartRateSd10 = null, heartRateSamples = 0,
        meanMilliG = intArrayOf(0, 0, 1000), sdMilliG = intArrayOf(0, 0, 0), zAngleMin = null, zAngleMax = null, zAngleDelta10 = null,
    )

    @Test
    fun `the non-waking counter is registered at the shared latency, and the waking one while the heart rate does not wake the watch`() {
        val recorder = recorderOn(hardware(false, true))

        assertTrue(recorder.start())
        assertEquals("non-waking", port.of("steps").sensor.name)
        assertEquals(40_000_000, port.of("steps").latencyMicros)
        assertEquals(SensorManager.SENSOR_DELAY_NORMAL, port.of("steps").sampling)

        // The heart rate rests: nothing of ours wakes the processor, so the counter must.
        recorder.setHeartRateRunning(false)
        assertEquals("waking", port.of("steps").sensor.name)
        assertEquals(1, port.held.size)

        recorder.setHeartRateRunning(true)
        assertEquals("non-waking", port.of("steps").sensor.name)
    }

    @Test
    fun `a watch without a waking counter keeps the one it has, and one without a counter records nothing`() {
        val recorder = recorderOn(hardware(false))
        recorder.setHeartRateRunning(false)
        assertTrue(recorder.start())
        assertEquals("non-waking", port.of("steps").sensor.name)
        recorder.stop()
        assertTrue(port.held.isEmpty())

        val none = recorderOn(WatchHardware.NONE)
        assertFalse(none.hasSensor)
        assertFalse(none.start())
        assertFalse(none.isRunning)
    }

    @Test
    fun `readings that come at once are written by the minute, a second after the last`() {
        recorderOn(hardware(false)).start()
        val minute = minuteOf(now()) + 60_000L
        pass(Duration.ofMillis(minute - now()))

        total(1_000)
        pass(Duration.ofSeconds(20))
        total(1_030)
        assertEquals(emptyList<StepMinute>(), stored())

        flushed()

        assertEquals(listOf(StepMinute(minute, 30)), stored())
    }

    @Test
    fun `a reading that comes late waits for the sleep minutes, and its steps land on the minutes that moved`() {
        recorderOn(hardware(false)).start()
        val first = minuteOf(now()) + 60_000L
        pass(Duration.ofMillis(first - now()))
        total(1_000)
        flushed()

        // Twenty minutes without a reading, as from a counter with no buffer; a three-minute walk in them.
        val walk = listOf(first + 10 * 60_000L, first + 11 * 60_000L, first + 12 * 60_000L)
        pass(Duration.ofMinutes(20))
        val reading = now()
        total(1_330)
        flushed()
        assertEquals("nothing is written before the movement is known", emptyList<StepMinute>(), stored())

        // The minutes close and are stored; the recorder is told up to which.
        store.putAll(WearMetrics.SLEEP_MINUTES, (0L until 21L).map { sleepMinute(first + it * 60_000L, movement = if (first + it * 60_000L in walk) 30 else 0) })
        recorder.noteMovementStored(minuteOf(reading))
        flushed()

        assertEquals(walk.map { StepMinute(it, 110) }, stored())
    }

    @Test
    fun `while no sleep minutes are recorded a late reading is spread by time at once`() {
        movementRecorded = false
        recorderOn(hardware(false)).start()
        val first = minuteOf(now()) + 60_000L
        pass(Duration.ofMillis(first - now()))
        total(0)
        pass(Duration.ofMinutes(5))
        total(250)

        flushed()

        assertEquals(250, stored().sumOf { it.steps })
        assertEquals(5, stored().size)
    }

    @Test
    fun `a late reading still waiting is kept over a restart, and settled by the next run`() {
        recorderOn(hardware(false)).start()
        val first = minuteOf(now()) + 60_000L
        pass(Duration.ofMillis(first - now()))
        total(1_000)
        pass(Duration.ofMinutes(10))
        total(1_100)
        flushed()
        recorder.stop()
        assertEquals(emptyList<StepMinute>(), stored())

        // The minutes were stored while the recorder was away: the next run finds them and settles at its start.
        store.putAll(WearMetrics.SLEEP_MINUTES, listOf(sleepMinute(first + 4 * 60_000L, movement = 30), sleepMinute(first + 10 * 60_000L, movement = 0)))
        recorder.start()
        flushed()

        assertEquals(listOf(StepMinute(first + 4 * 60_000L, 100)), stored())
    }

    private companion object {
        /** 2026-11-29 12:00:30 UTC, a time a watch could show. */
        const val START = 1_795_953_630_000L
    }
}
