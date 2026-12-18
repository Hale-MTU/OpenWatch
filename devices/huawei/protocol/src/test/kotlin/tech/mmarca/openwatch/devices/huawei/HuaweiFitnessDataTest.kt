package tech.mmarca.openwatch.devices.huawei

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The band's minutes, field by field as Gadgetbridge reads them, and their fetch frame by frame. */
class HuaweiFitnessDataTest {

    @Test
    fun `a minute's fields are named by its bitmaps`() {
        // Steps, calories, distance and heart rate; then oxygen saturation and resting heart rate.
        val data = "CE" + "03" + "0064" + "0BB8" + "004B" + "48" + "61" + "3C"

        val minute = HuaweiFitnessData.minute(1_000, data.huaweiHexBytes())!!

        assertEquals(1_000L, minute.startEpochSecond)
        assertEquals(100, minute.steps)
        assertEquals(3000, minute.calories)
        assertEquals(75, minute.distanceMeters)
        assertEquals(72, minute.heartRate)
        assertEquals(97, minute.oxygenSaturation)
        assertEquals(60, minute.restingHeartRate)
    }

    @Test
    fun `fields not known are stepped over by their size`() {
        // The unknown pair (bit 1), the steps, the unknown pair (bit 16), the unknown byte (bit 32), the heart rate;
        // in the second bitmap an unknown byte (bit 4) after the oxygen saturation.
        val data = "F3" + "05" + "AAAA" + "0010" + "BBBB" + "CC" + "C8" + "62" + "DD"

        val minute = HuaweiFitnessData.minute(0, data.huaweiHexBytes())!!

        assertEquals(16, minute.steps)
        assertEquals(200, minute.heartRate)
        assertEquals(98, minute.oxygenSaturation)
        assertNull(minute.calories)
        assertNull(minute.restingHeartRate)
    }

    @Test
    fun `no reading is no value, and a minute cut short is dropped`() {
        assertNull(HuaweiFitnessData.minute(0, "40FF".huaweiHexBytes())!!.heartRate)
        assertNull(HuaweiFitnessData.minute(0, "4000".huaweiHexBytes())!!.heartRate)
        assertNull(HuaweiFitnessData.minute(0, "8001FF".huaweiHexBytes())!!.oxygenSaturation)
        assertNull(HuaweiFitnessData.minute(0, "02".huaweiHexBytes() + byteArrayOf(1)))
        assertNull(HuaweiFitnessData.minute(0, "80".huaweiHexBytes()))
        assertNull(HuaweiFitnessData.minute(0, ByteArray(0)))
    }

    @Test
    fun `the band's minutes are fetched frame by frame, each minute once, oldest first`() = runTest {
        val band = FakeHuaweiBand()
        band.commands[0x07 to 0x0A] = { huaweiTlv { child(0x81) { short(0x02, 2) } } }
        band.commands[0x07 to 0x0B] = { asked ->
            val index = asked.child(0x81)!!.int(0x02)!!
            huaweiTlv {
                child(0x81) {
                    short(0x02, index)
                    int(0x03, 3600 * (index + 1))
                    child(0x84) {
                        byte(0x05, 0)
                        bytes(0x06, byteArrayOf(0x02, 0, (10 + index).toByte()))
                    }
                    child(0x84) {
                        byte(0x05, 60)
                        bytes(0x06, byteArrayOf(0x02, 0, 30))
                    }
                }
            }
        }
        val frames = mutableListOf<Pair<Int, Int>>()

        val minutes = band.withHuaweiLink { link ->
            HuaweiHandshake(link, HuaweiIdentity("0123456789ABCDEF0123456789ABCDEF", "FF:FF:FF:12:34:56", "Pixel"), band.address, null, true).run()
            HuaweiFitnessData(link).minutes(3000, 9000) { done, total -> frames += done to total }
        }

        // The second frame's first minute is the first's last: the later one is kept.
        assertEquals(listOf(3600L, 7200L, 10800L), minutes.map { it.startEpochSecond })
        assertEquals(listOf(10, 11, 30), minutes.map { it.steps })
        assertEquals(listOf(1 to 2, 2 to 2), frames)
        val asked = band.received.first { it.isOf(0x07, 0x0A) }.tlv()
        assertEquals(3000, asked.int(0x03))
        assertEquals(9000, asked.int(0x04))
    }
}
