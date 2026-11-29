package tech.mmarca.openwatch.wear.sources

import android.os.Handler
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import tech.mmarca.openwatch.wear.MeasurementSource
import tech.mmarca.openwatch.wearlink.HeartRateInterval

/** How two vendors' sources join: for each part the first to offer it wins, and what neither offers stays absent. */
class VendorSourcesTest {

    private class FakeHeartRate : HeartRateSource {
        override val isAvailable = true

        override fun start(interval: HeartRateInterval, handler: Handler, sink: HeartRateSource.Sink, live: Boolean) = true

        override fun stop() = Unit
    }

    private class FakeWindows : HrvWindowSource {
        override val isAvailable = true

        override fun begin(handler: Handler, startMillis: Long) = true

        override fun finish(endMillis: Long, onResult: (NightWindowResult) -> Unit) = onResult(NightWindowResult(null))

        override fun cancel() = Unit
    }

    private fun skin(watchSensor: Boolean) = SkinSource(SpotSource.absent(), holdLastMillis = if (watchSensor) 90L else 0L, isWatchSensor = watchSensor)

    private fun option(id: MeasurementSource, name: String) = HrvOption(id, name, night = FakeWindows(), spot = null)

    @Test
    fun `a watch's own sensor comes before a platform's tracker when it is asked first`() {
        val sensor = VendorSources(skin = skin(watchSensor = true))
        val platform = VendorSources(skin = skin(watchSensor = false), nightSpo2 = SpotSource.absent())

        val joined = sensor.or(platform)

        assertSame(sensor.skin, joined.skin)
        // What only the second offers is taken from it.
        assertSame(platform.nightSpo2, joined.nightSpo2)
    }

    @Test
    fun `a vendor that offers nothing leaves the other's sources as they are`() {
        val platform = VendorSources(
            heartRate = mapOf(MeasurementSource.SAMSUNG_PLATFORM to FakeHeartRate()),
            hrv = listOf(option(MeasurementSource.RAW_SENSOR, "default"), option(MeasurementSource.SAMSUNG_PLATFORM, "platform")),
            skin = skin(watchSensor = false),
            statusNotes = { listOf(7) },
            facts = { listOf("platform" to true) },
        )

        val joined = VendorSources().or(platform)

        assertEquals(platform.heartRate, joined.heartRate)
        assertEquals(listOf("default", "platform"), joined.hrv.map { it.name })
        assertSame(platform.skin, joined.skin)
        assertEquals(listOf(7), joined.statusNotes())
        assertEquals(listOf("platform" to true), joined.facts())
    }

    @Test
    fun `each source id is offered once, by the first vendor that has it, and the notes and facts of both are kept`() {
        val first = VendorSources(
            heartRate = mapOf(MeasurementSource.SAMSUNG_PLATFORM to FakeHeartRate()),
            hrv = listOf(option(MeasurementSource.RAW_SENSOR, "first")),
            statusNotes = { listOf(1) },
            facts = { listOf("a" to 1) },
        )
        val second = VendorSources(
            heartRate = mapOf(MeasurementSource.SAMSUNG_PLATFORM to FakeHeartRate()),
            hrv = listOf(option(MeasurementSource.RAW_SENSOR, "second"), option(MeasurementSource.SAMSUNG_PPG, "extra")),
            statusNotes = { listOf(2) },
            facts = { listOf("b" to 2) },
        )

        val joined = first.or(second)

        assertSame(first.heartRate.getValue(MeasurementSource.SAMSUNG_PLATFORM), joined.heartRate.getValue(MeasurementSource.SAMSUNG_PLATFORM))
        assertEquals(listOf("first", "extra"), joined.hrv.map { it.name })
        assertEquals(listOf(1, 2), joined.statusNotes())
        assertEquals(listOf("a" to 1, "b" to 2), joined.facts())
    }

    @Test
    fun `a watch of no known vendor has no extra source, and its absent source refuses every start`() {
        val none = VendorSources().or(VendorSources())

        assertTrue(none.heartRate.isEmpty() && none.hrv.isEmpty())
        assertNull(none.skin)
        assertNull(none.nightSpo2)
        assertNull(none.platformSpots)
        assertNull(none.choices)
        assertNull(none.bedtime)

        val absent = SpotSource.absent<SkinReading>()
        assertEquals(false, absent.isAvailable)
    }
}
