package tech.mmarca.openwatch.wear

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import tech.mmarca.openwatch.wear.sources.SpotSource
import tech.mmarca.openwatch.wearlink.WearLinkProtocol.SkinMinute

/**
 * A sleep hold starts only after a quiet run (10 minutes by night, 20 by day), so sleep began
 * before it. An all-day source has already written those minutes to the watch-only day series;
 * the hold's start moves them into the night series the phone pulls, which cuts the night to its
 * sleep session. Without this the first minutes of a night without bedtime mode were never synced.
 */
@RunWith(AndroidJUnit4::class)
class SkinTemperatureReachBackTest {

    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val store = MetricStore(context, name = null)
    private val minute = 60_000L

    /** A whole minute, so nothing here depends on when the test runs. */
    private val holdAt = 1_795_953_300_000L

    @After
    fun tearDown() = store.close()

    private fun recorder(allDay: Boolean) =
        SkinTemperatureRecorder(store, SpotSource.absent(), DebugProtocol.off(), allDay = allDay, now = { holdAt })

    /** The day series' minutes from 40 minutes before the hold to the one before it. */
    private fun seedDay() = store.putAll(
        WearMetrics.SKIN_TEMPERATURE_DAY,
        (40 downTo 1).map { SkinMinute(holdAt - it * minute, 3400 + it, 2300) },
    )

    private fun times(metric: WearMetric<SkinMinute>) = store.since(metric, 0, 1_000).map { (holdAt - it.epochMillis) / minute }

    @Test
    fun `a hold's start moves the last half hour of an all-day source into the night`() {
        seedDay()
        val skin = recorder(allDay = true)

        skin.onHoldChange(holding = true, atMillis = holdAt)

        assertEquals((30L downTo 1L).toList(), times(WearMetrics.SKIN_TEMPERATURE))
        assertEquals((40L downTo 31L).toList(), times(WearMetrics.SKIN_TEMPERATURE_DAY))
        // Each minute keeps its own value.
        assertEquals(3430, store.since(WearMetrics.SKIN_TEMPERATURE, 0, 1).single().skin100)
    }

    @Test
    fun `a minute written after the start but from the reach-back goes to the night`() {
        val skin = recorder(allDay = true)
        skin.onHoldChange(holding = true, atMillis = holdAt)
        assertEquals(WearMetrics.SKIN_TEMPERATURE, SkinTemperatureRecorder.metricFor(holdAt - 20 * minute, allDay = true, holdsOf(skin)))
        assertEquals(WearMetrics.SKIN_TEMPERATURE_DAY, SkinTemperatureRecorder.metricFor(holdAt - 31 * minute, allDay = true, holdsOf(skin)))
    }

    @Test
    fun `a hold's end reaches back nothing`() {
        val skin = recorder(allDay = true)
        skin.onHoldChange(holding = true, atMillis = holdAt - 120 * minute)
        skin.onHoldChange(holding = false, atMillis = holdAt)
        assertEquals(WearMetrics.SKIN_TEMPERATURE_DAY, SkinTemperatureRecorder.metricFor(holdAt, allDay = true, holdsOf(skin)))
        assertEquals(WearMetrics.SKIN_TEMPERATURE, SkinTemperatureRecorder.metricFor(holdAt - minute, allDay = true, holdsOf(skin)))
    }

    @Test
    fun `a night-only source moves nothing`() {
        seedDay()
        recorder(allDay = false).onHoldChange(holding = true, atMillis = holdAt)
        assertEquals(emptyList<Long>(), times(WearMetrics.SKIN_TEMPERATURE))
        assertEquals(40, times(WearMetrics.SKIN_TEMPERATURE_DAY).size)
    }

    @Test
    fun `the reach-back covers the longest quiet run a hold waits for`() {
        assertTrue(SkinTemperatureRecorder.REACH_BACK_MILLIS >= SleepHold.Config().quietMinutesByDay * minute)
    }

    private fun holdsOf(recorder: SkinTemperatureRecorder): SkinHoldWindows = recorder.holdWindows
}
