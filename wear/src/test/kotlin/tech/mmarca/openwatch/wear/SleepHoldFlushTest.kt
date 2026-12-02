package tech.mmarca.openwatch.wear

import android.app.Application
import android.os.Handler
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.time.Duration
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import tech.mmarca.openwatch.wear.sources.BedtimeSignal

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

    private fun recorder(synced: Boolean = false) = SleepMinuteRecorder(
        app, store, WearLinkState(), DebugProtocol.off(), port, BatchingProfile.decide(silentHub),
        isHeartRateRecording = { true },
        syncedHold = { synced },
        flushHeartRate = { heartRateFlushes++ },
        bedtimeSignal = bedtime,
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
}
