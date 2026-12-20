package tech.mmarca.openwatch.devices.huawei

import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HuaweiHeartRateZonesTest {

    private val reserve = HuaweiZones(listOf(60, 99, 112, 138, 177), maxBpm = 190, restingBpm = 60)
    private val maximum = HuaweiZones(listOf(1, 109, 122, 147, 183), maxBpm = 190, restingBpm = null)

    @Test
    fun `an older band takes the zones in a fitness setting, by the reserve where it has the extended one`() {
        val extended = HuaweiCapabilities(mapOf(0x07 to setOf(0x13, 0x21)), ByteArray(0), 0)
        val setting = HuaweiHeartRateZones.setting(reserve, extended)
        val body = setting.body.child(0x81)!!

        assertTrue(setting.isOf(0x07, 0x21))
        assertEquals(listOf(60, 99, 112, 138, 177), (0x02..0x06).map { body.byte(it) })
        assertEquals(190, body.byte(0x07))
        assertEquals(1, body.byte(0x0A))
        assertEquals(60, body.byte(0x0C))
        assertEquals(listOf(60, 99, 112, 138, 177), (0x0D..0x11).map { body.byte(it) })

        val simple = HuaweiHeartRateZones.setting(reserve, HuaweiCapabilities(mapOf(0x07 to setOf(0x13)), ByteArray(0), 0))
        assertTrue(simple.isOf(0x07, 0x13))
        assertNull(simple.body.child(0x81)!!.byte(0x0C))
        assertEquals(0, simple.body.child(0x81)!!.byte(0x0A))
    }

    @Test
    fun `a band with the track ability takes them as a P2P sub-message, its header little-endian`() {
        val message = HuaweiHeartRateZones.trackMessage(maximum, messageId = 7)
        val header = ByteBuffer.wrap(message, 0, 36).order(ByteOrder.LITTLE_ENDIAN)

        assertEquals(2, header.int)
        assertEquals(1, header.int)
        assertEquals(message.size, header.int)
        assertEquals(0, header.int)
        assertEquals(7, header.int)
        val body = HuaweiTlv.parse(message.copyOfRange(36, message.size))
        assertEquals(1, body.byte(0x02))
        assertEquals(0, body.byte(0x0A))
        assertNull(body.byte(0x0C))
    }

    @Test
    fun `which way a band takes zones, if any`() {
        assertTrue(HuaweiHeartRateZones.overTrack(Band11.CAPABILITIES))
        assertTrue(HuaweiHeartRateZones.available(Band11.CAPABILITIES))
        assertFalse(HuaweiHeartRateZones.available(HuaweiCapabilities.NONE))
    }
}
