package tech.mmarca.openwatch.devices.wearos

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import tech.mmarca.openwatch.wearlink.WearLinkHardware

/** The watch's hardware report as the text a wearer copies: readable first, then as the watch sent it. */
class WearOsHardwareReportTextTest {

    private val report = WearLinkHardware.Report(
        device = WearLinkHardware.Device(35, 2_000_000_019, "hub-40s", "maker", "A watch", "codename", "0.5.1"),
        sensors = listOf(
            WearLinkHardware.Sensor("android.sensor.step_counter", false, 0, 0, 0, 0, 1, 1, "Step counter", "A vendor"),
            WearLinkHardware.Sensor("android.sensor.heart_rate", true, 600, 600, 1_000_000, 1_000_000, 0, 1, "Heart rate", "A vendor"),
        ),
        registrations = listOf(WearLinkHardware.Registration("steps", "android.sensor.step_counter", false, 200_000, 40_000_000)),
        facts = listOf(WearLinkHardware.Fact("platform", "false")),
    )

    @Test
    fun `the text reads for a person first, then holds the report as the watch sent it`() {
        val text = WearOsHardwareReportText.of(report)
        val (readable, raw) = text.split(WearOsHardwareReportText.RAW_HEADER).map { it.trim().lines() }

        assertEquals("maker A watch (codename), Android API 35", readable.first())
        assertTrue(readable.any { it.startsWith("android.sensor.step_counter: no buffer") })
        assertTrue(readable.any { it == "steps: android.sensor.step_counter every 200000 us, held up to 40000000 us" })
        // The second half is the watch's own lines: whoever answers the report reads the watch back from them.
        assertEquals(report, WearLinkHardware.parse(raw))
        assertEquals(report, WearLinkHardware.parse(text.lines()))
    }

    @Test
    fun `it is what the watch said and nothing of the phone's`() {
        val text = WearOsHardwareReportText.of(report)

        // No address, no name the wearer gave the watch, no time: the report has no field for one.
        assertFalse(Regex("""([0-9A-Fa-f]{2}:){5}[0-9A-Fa-f]{2}""").containsMatchIn(text))
        assertFalse(Regex("""\b1[6-9]\d{11}\b""").containsMatchIn(text))
    }
}
