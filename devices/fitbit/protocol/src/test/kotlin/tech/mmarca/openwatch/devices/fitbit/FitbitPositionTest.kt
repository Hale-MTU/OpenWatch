package tech.mmarca.openwatch.devices.fitbit

import org.junit.Assert.assertEquals
import org.junit.Test

/** The phone's position as the tracker reads it. The bytes were worked out apart from the code, from the layout its vendor's app has. */
@OptIn(ExperimentalStdlibApi::class)
class FitbitPositionTest {

    @Test
    fun `a hint is the position to about a kilometre, with its height, or none as zero`() {
        val hint = FitbitPosition.At(1_798_448_400_999, 40.41678, -3.70379, altitude = 657.0, accuracy = 4f).encodeHint()
        // One point: the degrees as two floats, a kilometre of doubt, the height as a third, and the seconds.
        val point = java.nio.ByteBuffer.wrap(hint, 2, hint.size - 2).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        assertEquals(listOf(0x0A, hint.size - 2), hint.take(2).map { it.toInt() })
        assertEquals(0x0D, point.get().toInt())
        assertEquals(40.42f, point.getFloat(), 0f)
        assertEquals(0x15, point.get().toInt())
        assertEquals(-3.70f, point.getFloat(), 0f)
        assertEquals(listOf(0x18, 0xE8, 0x07, 0x25), List(4) { point.get().toInt() and 0xFF })
        assertEquals(657f, point.getFloat(), 0f)
        assertEquals(0x28, point.get().toInt())
        assertEquals(1_798_448_400L, generateSequence { point.get().toLong() }.take(5).foldIndexed(0L) { i, sum, byte -> sum or ((byte and 0x7F) shl (7 * i)) })
        assertEquals(0, point.remaining())
        assertEquals(listOf(0x25, 0, 0, 0, 0), FitbitPosition.At(0, 1.0, 1.0).encodeHint().drop(15).take(5).map { it.toInt() })
        // One less sure than that says so.
        assertEquals(listOf(0x18, 0xB8, 0x17), FitbitPosition.At(0, 1.0, 1.0, accuracy = 3_000f).encodeHint().drop(12).take(3).map { it.toInt() and 0xFF })
    }

    @Test
    fun `a position found has its place, how sure and how high it is, and when`() {
        assertEquals(
            "40cf2318e01610fec20100001efbff0c262e0001",
            FitbitPosition.At(1_766_000_000_120, 40.5, -3.25, altitude = -12.5, accuracy = 4.5f).encode().toHexString(),
        )
        assertEquals("404e08ec20eb265a0000000000000064262e0001", FitbitPosition.At(1_766_000_001_000, -33.5, 151.25).encode().toHexString())
    }

    @Test
    fun `with none found it is zeros, and says when the location is off, and an app without the permission says nothing`() {
        assertEquals("0000000000000000000000000000000000000001", FitbitPosition.NotFound.encode().toHexString())
        assertEquals("0000000000000000000000000000000000000201", FitbitPosition.SwitchedOff.encode().toHexString())
        assertEquals("", FitbitPosition.NotPermitted.encode().toHexString())
    }
}
