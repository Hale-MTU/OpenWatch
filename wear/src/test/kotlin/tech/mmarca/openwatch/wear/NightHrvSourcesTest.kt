package tech.mmarca.openwatch.wear

import android.os.Handler
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tech.mmarca.openwatch.wear.sources.HrvWindowSource
import tech.mmarca.openwatch.wear.sources.NightWindowResult

/** Which source a night window reads: the wearer's choice where the watch has it, else the default. */
class NightHrvSourcesTest {

    private class FakeSource(override var isAvailable: Boolean = true) : HrvWindowSource {
        override var lastWindowFailed = false
        var cancels = 0

        override fun begin(handler: Handler, startMillis: Long): Boolean = true

        override fun finish(endMillis: Long, onResult: (NightWindowResult) -> Unit) = onResult(NightWindowResult(null))

        override fun cancel() {
            cancels++
        }
    }

    private val default = FakeSource()
    private val platform = FakeSource()
    private val granted = FakeSource()
    private var grant = true
    private val sources = NightHrvSources(
        listOf(
            HrvChoice(MeasurementSource.RAW_SENSOR, "default", default),
            HrvChoice(MeasurementSource.SAMSUNG_PLATFORM, "platform", platform),
            HrvChoice(MeasurementSource.SAMSUNG_PPG, "granted", granted) { grant },
        ),
    )

    private fun chosen(wanted: MeasurementSource) = sources.choose(wanted)?.name

    @Test
    fun `the wearer's choice is used where the watch has it, else the default`() {
        assertEquals("default", chosen(MeasurementSource.RAW_SENSOR))
        assertEquals("platform", chosen(MeasurementSource.SAMSUNG_PLATFORM))

        platform.isAvailable = false
        assertEquals("default", chosen(MeasurementSource.SAMSUNG_PLATFORM))
    }

    @Test
    fun `a source behind a grant of its own is used only while the grant is in`() {
        assertEquals("granted", chosen(MeasurementSource.SAMSUNG_PPG))

        grant = false
        assertEquals("default", chosen(MeasurementSource.SAMSUNG_PPG))
    }

    @Test
    fun `a chosen source that failed leaves the windows to the default until a setting changes`() {
        val choice = sources.choose(MeasurementSource.SAMSUNG_PLATFORM)!!
        platform.lastWindowFailed = true

        assertTrue(sources.onFinished(choice))
        assertEquals("default", chosen(MeasurementSource.SAMSUNG_PLATFORM))
        // Told once: the second window that ends is no news.
        assertFalse(sources.onFinished(choice))

        sources.resetFallBack()
        assertEquals("platform", chosen(MeasurementSource.SAMSUNG_PLATFORM))
    }

    @Test
    fun `a default whose window failed is no reason to fall back`() {
        default.lastWindowFailed = true

        assertFalse(sources.onFinished(sources.choose(MeasurementSource.RAW_SENSOR)!!))
        assertEquals("platform", chosen(MeasurementSource.SAMSUNG_PLATFORM))
    }

    @Test
    fun `a watch without the default measures only while another source is chosen`() {
        default.isAvailable = false

        assertTrue(sources.hasSource)
        assertNull(sources.choose(MeasurementSource.RAW_SENSOR))
        assertEquals("platform", chosen(MeasurementSource.SAMSUNG_PLATFORM))

        // After a failure there is no default to stand in.
        platform.lastWindowFailed = true
        sources.onFinished(sources.choose(MeasurementSource.SAMSUNG_PLATFORM)!!)
        assertNull(sources.choose(MeasurementSource.SAMSUNG_PLATFORM))
    }

    @Test
    fun `a watch with no source has none, and every source is told to drop its window`() {
        default.isAvailable = false
        platform.isAvailable = false
        granted.isAvailable = false
        assertFalse(sources.hasSource)
        assertNull(sources.choose(MeasurementSource.SAMSUNG_PLATFORM))

        sources.cancelAll()
        assertEquals(listOf(1, 1, 1), listOf(default.cancels, platform.cancels, granted.cancels))
    }
}
