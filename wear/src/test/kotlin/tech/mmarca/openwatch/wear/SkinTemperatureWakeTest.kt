package tech.mmarca.openwatch.wear

import android.os.Handler
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import tech.mmarca.openwatch.wear.sources.SkinReading
import tech.mmarca.openwatch.wear.sources.SpotSource

/**
 * The held minutes of an on-change source are written at the heart rate's wake-ups. In doze a
 * `Handler` delay counts only the processor's awake time, a few dozen milliseconds every 40 s,
 * so a minute timer alone wrote a 38 min silence only when the next point came (Pixel Watch 5,
 * 2026-11-29): a phone syncing inside it saw the night end and imported it in two runs.
 */
@RunWith(AndroidJUnit4::class)
class SkinTemperatureWakeTest {

    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val store = MetricStore(context, name = null)
    private val wakeSync = SensorWakeSync(context, DebugProtocol.off(), FakeSensorPort(WatchHardware(emptyList())))
    private val minute = 60_000L

    /** Delivers one point, a while ago, when started; then stays silent. */
    private class OnePoint(private val atMillis: Long) : SpotSource<SkinReading> {
        override val isAvailable = true
        override fun start(handler: Handler, sink: SpotSource.Sink<SkinReading>): Boolean {
            handler.post { sink.onReadings(listOf(SkinReading(atMillis, 34.0f, Float.NaN, measured = true))) }
            return true
        }
        override fun stop() = Unit
    }

    private val now = System.currentTimeMillis()
    private val pointAt = now - now % minute - 10 * minute + 1_000

    private val recorder = SkinTemperatureRecorder(
        store,
        OnePoint(pointAt),
        DebugProtocol.off(),
        holdLastMillis = 90 * minute,
        wakeSync = wakeSync,
    )

    @After
    fun tearDown() {
        recorder.stop()
        wakeSync.release()
        store.close()
    }

    private fun rows() = store.since(WearMetrics.SKIN_TEMPERATURE, 0L, 1_000)

    /** The recorder writes on its own thread: wait for it, briefly. */
    private fun awaitRows(count: Int): Int {
        val until = System.currentTimeMillis() + 5_000
        while (rows().size < count && System.currentTimeMillis() < until) Thread.sleep(20)
        return rows().size
    }

    @Test
    fun `a heart rate wake-up writes the held minutes up to now`() {
        recorder.setEnabled(true)
        // The point's own minute is still open: nothing yet, and the minute timer is a minute away.
        Thread.sleep(200)
        assertEquals(0, rows().size)
        wakeSync.onWake()
        // The point's minute and the nine silent ones after it, up to the current minute.
        assertEquals(10, awaitRows(10))
    }

    @Test
    fun `a stopped recorder no longer ticks at a wake-up`() {
        recorder.setEnabled(true)
        Thread.sleep(200)
        recorder.stop()
        val flushed = awaitRows(11)
        wakeSync.onWake()
        Thread.sleep(200)
        assertEquals(flushed, rows().size)
    }
}
