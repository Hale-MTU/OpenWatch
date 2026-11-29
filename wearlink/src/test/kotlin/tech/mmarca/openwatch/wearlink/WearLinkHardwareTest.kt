package tech.mmarca.openwatch.wearlink

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tech.mmarca.openwatch.wearlink.WearLinkHardware.Device
import tech.mmarca.openwatch.wearlink.WearLinkHardware.Fact
import tech.mmarca.openwatch.wearlink.WearLinkHardware.Registration
import tech.mmarca.openwatch.wearlink.WearLinkHardware.Report
import tech.mmarca.openwatch.wearlink.WearLinkHardware.Sensor

/** What a watch says it is built of (`GET_HW`): its lines, read back, and over the link. */
class WearLinkHardwareTest {

    private fun sensor(type: String, wakeUp: Boolean = false, name: String = "A sensor", fifoMax: Int = 300) =
        Sensor(type, wakeUp, fifoReserved = 0, fifoMax = fifoMax, minDelayMicros = 10_000, maxDelayMicros = 200_000, mode = 0, version = 1, name = name, vendor = "A vendor")

    private val report = Report(
        device = Device(sdk = 35, appVersionCode = 2_000_000_019, profile = "hub-40s", manufacturer = "maker", model = "Watch 8 (44 mm)", device = "fresh8", appVersionName = "0.5.1"),
        sensors = listOf(
            sensor("android.sensor.accelerometer"),
            sensor("android.sensor.heart_rate", wakeUp = true, name = "HR Batch Sensor", fifoMax = 600),
            sensor("com.vendor.sensor.raw", name = ""),
        ),
        registrations = listOf(Registration("heartRate", "android.sensor.heart_rate", wakeUp = true, samplingMicros = 1_000_000, latencyMicros = 40_000_000)),
        facts = listOf(Fact("platform", "true"), Fact("platformVersion", "6.30.5")),
    )

    @Test
    fun `a report reads back as it was sent, with its sensors in the watch's order`() {
        val lines = WearLinkHardware.lines(report)

        assertEquals(report, WearLinkHardware.parse(lines))
        assertEquals("END ${lines.size - 1} 0", lines.last())
        assertTrue(lines.dropLast(1).all(WearLinkHardware::isLine))
    }

    @Test
    fun `every line stays well under the link's line limit, however long a name is`() {
        val long = report.copy(
            device = report.device!!.copy(manufacturer = "m".repeat(400), model = "ö".repeat(400)),
            sensors = listOf(sensor("t".repeat(400), name = "名".repeat(400))),
            facts = listOf(Fact("k".repeat(400), "v".repeat(400))),
        )

        val lines = WearLinkHardware.lines(long)

        assertTrue(lines.all { it.toByteArray(Charsets.UTF_8).size <= 400 })
        val read = WearLinkHardware.parse(lines)!!
        // Clipped at a character's edge: what arrives is a prefix, never half a character.
        assertTrue(read.sensors.single().name.all { it == '名' })
        assertEquals(WearLinkHardware.MAX_NAME_BYTES / 3, read.sensors.single().name.length)
        assertEquals(WearLinkHardware.MAX_TEXT_BYTES / 2, read.device!!.model.length)
    }

    @Test
    fun `a name with spaces or odd characters is carried whole, and a token's are replaced`() {
        val odd = report.copy(sensors = listOf(sensor("a type/with spaces", name = "LSM6DSO  Accel\t(wake-up) 🙂")), facts = emptyList(), registrations = emptyList())

        val read = WearLinkHardware.parse(WearLinkHardware.lines(odd))!!

        assertEquals("LSM6DSO  Accel\t(wake-up) 🙂", read.sensors.single().name)
        assertEquals("a_type_with_spaces", read.sensors.single().type)
    }

    @Test
    fun `more sensors than a reply carries are left out, and the reply says there were more`() {
        val many = report.copy(sensors = List(WearLinkHardware.MAX_SENSORS + 3) { sensor("android.sensor.s$it") })

        val read = WearLinkHardware.parse(WearLinkHardware.lines(many))!!

        assertEquals(WearLinkHardware.MAX_SENSORS, read.sensors.size)
        assertTrue(read.more)
        assertFalse(WearLinkHardware.parse(WearLinkHardware.lines(report))!!.more)
    }

    @Test
    fun `a kind this build does not know, a broken line and extra fields are skipped`() {
        val lines = listOf(
            "# Galaxy Watch8, 2026-11",
            "",
            "HW X something new",
            "HW S android.sensor.pressure 0 0 0 x 0 0 1 - -",
            "HW S android.sensor.pressure 0 0 300 1000 200000 0 1 - - and more later",
            "HW F raw 1",
            "END 9 0",
        )

        val read = WearLinkHardware.parse(lines)!!

        assertNull(read.device)
        assertEquals(listOf("android.sensor.pressure"), read.sensors.map { it.type })
        assertEquals(300, read.sensors.single().fifoMax)
        assertEquals("", read.sensors.single().name)
        // "1" is not base64url of UTF-8 text: the fact is dropped, not guessed.
        assertTrue(read.facts.isEmpty())
        assertNull(WearLinkHardware.parse(listOf("PONG", "END 0 0")))
    }

    @Test
    fun `the report reads as lines a person can send, the watch first, then each sensor in order, what is registered and the vendor's facts`() {
        val text = WearLinkHardware.describe(report)

        assertEquals(
            listOf(
                "maker Watch 8 (44 mm) (fresh8), Android API 35",
                "OpenWatch 0.5.1 (2000000019), batching hub-40s",
                "Sensors: 3",
                "android.sensor.accelerometer: buffer 0/300, 10000-200000 us, mode 0, A sensor, A vendor, v1",
                "android.sensor.heart_rate (wake-up): buffer 0/600, 10000-200000 us, mode 0, HR Batch Sensor, A vendor, v1",
                "com.vendor.sensor.raw: buffer 0/300, 10000-200000 us, mode 0, , A vendor, v1",
                "Registered: 1",
                "heartRate: android.sensor.heart_rate (wake-up) every 1000000 us, held up to 40000000 us",
                "platform: true",
                "platformVersion: 6.30.5",
            ),
            text,
        )
        // A sensor that cannot batch says so.
        assertTrue(WearLinkHardware.describe(Report(null, listOf(sensor("android.sensor.step_counter", fifoMax = 0)))).last().contains("no buffer"))
    }

    @Test
    fun `the request is a word of its own, and the link serves it to a phone that asks`() {
        assertEquals(WearLinkProtocol.Request.GetHardware, WearLinkProtocol.parseRequest("GET_HW"))
        assertEquals("GET_HW", WearLinkProtocol.formatRequest(WearLinkProtocol.Request.GetHardware))
        assertNull(WearLinkProtocol.parseRequest("GET_HW now"))
    }
}
