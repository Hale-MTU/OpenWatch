package tech.mmarca.openwatch.wear

import android.app.Application
import android.os.Handler
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import tech.mmarca.openwatch.wear.sources.BedtimeSignal

/**
 * The accelerometer's own rate, loose while [SleepMinuteRecorder] sees no
 * hold and tightened once one actually holds, following [BatchingProfile]'s
 * two sampling constants. Driven through a fake of the watch's own bedtime
 * switch ([BedtimeSignal]), the simplest lever that reaches [BedtimeHold]
 * without needing a full, organic [SleepHold] to run.
 */
@RunWith(AndroidJUnit4::class)
class SleepMinuteRecorderTest {

    private val app: Application = ApplicationProvider.getApplicationContext()
    private val store = MetricStore(app, name = null)

    private val galaxy = WatchHardware(
        listOf(
            SensorFacts(0, WatchHardware.ACCELEROMETER, wakeUp = false, fifoMax = 300, name = "accelerometer"),
            SensorFacts(1, WatchHardware.HEART_RATE, wakeUp = true, fifoMax = 600, name = "heart rate, batched"),
        ),
    )

    /** The watch's own bedtime switch, under the test's control; `observe`'s callback is posted onto the recorder's own handler, as a real one would. */
    private class FakeBedtimeSignal(initial: Boolean?) : BedtimeSignal {
        @Volatile private var value: Boolean? = initial
        private var handler: Handler? = null
        private var onChange: (() -> Unit)? = null

        override fun read(): Boolean? = value

        override fun observe(handler: Handler, onChange: () -> Unit): AutoCloseable {
            this.handler = handler
            this.onChange = onChange
            return AutoCloseable { this.handler = null; this.onChange = null }
        }

        fun set(value: Boolean?) {
            this.value = value
            handler?.post { onChange?.invoke() }
        }
    }

    @After
    fun close() = store.close()

    @Test
    fun `the accelerometer runs loose while idle and tightens for as long as a hold holds`() {
        val port = FakeSensorPort(galaxy)
        val signal = FakeBedtimeSignal(initial = false)
        val recorder = SleepMinuteRecorder(
            app, store, WearLinkState(), DebugProtocol.off(), port, BatchingProfile.decide(galaxy),
            isHeartRateRecording = { true }, bedtimeSignal = signal,
        )

        assertTrue(recorder.start())
        port.settle(port.of("sleepMinutes").handler)
        with(port.of("sleepMinutes")) {
            assertEquals(BatchingProfile.ACCELEROMETER_IDLE_SAMPLING_MICROS, sampling)
            assertEquals(40_000_000, latencyMicros)
        }
        assertFalse(recorder.isSleepHolding)

        signal.set(true)
        port.settle(port.of("sleepMinutes").handler)
        with(port.of("sleepMinutes")) {
            assertEquals(BatchingProfile.ACCELEROMETER_SAMPLING_MICROS, sampling)
            assertEquals(40_000_000, latencyMicros)
        }
        assertTrue(recorder.isSleepHolding)

        signal.set(false)
        port.settle(port.of("sleepMinutes").handler)
        assertEquals(BatchingProfile.ACCELEROMETER_IDLE_SAMPLING_MICROS, port.of("sleepMinutes").sampling)
        assertFalse(recorder.isSleepHolding)

        recorder.stop()
        assertTrue(port.held.isEmpty())
    }

    @Test
    fun `applyHold run again with the same holding does not register a second time`() {
        val port = FakeSensorPort(galaxy)
        val signal = FakeBedtimeSignal(initial = false)
        val recorder = SleepMinuteRecorder(
            app, store, WearLinkState(), DebugProtocol.off(), port, BatchingProfile.decide(galaxy),
            isHeartRateRecording = { true }, bedtimeSignal = signal,
        )

        recorder.start()
        port.settle(port.of("sleepMinutes").handler)

        signal.set(true)
        port.settle(port.of("sleepMinutes").handler)
        val afterFirstHold = port.history.count { it.tag == "sleepMinutes" }

        // noteWorn calls applyHold() unconditionally, every time; bedtime stays on, so holding is unchanged.
        recorder.noteWorn(System.currentTimeMillis(), worn = true)
        port.settle(port.of("sleepMinutes").handler)
        assertEquals("the same holding again registers no further", afterFirstHold, port.history.count { it.tag == "sleepMinutes" })

        recorder.stop()
    }
}
