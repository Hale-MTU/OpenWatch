package tech.mmarca.openwatch.devices.fitbit

import org.junit.Assert.assertEquals
import org.junit.Test

/** The phone's position as the tracker reads it. The bytes were worked out apart from the code, from the layout its vendor's app has. */
@OptIn(ExperimentalStdlibApi::class)
class FitbitPositionTest {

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
