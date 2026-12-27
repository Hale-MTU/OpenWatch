package tech.mmarca.openwatch.devices.fitbit

import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

/** The phone's time in the bytes of Bluetooth's Current Time Service, and when it is told anew. */
class FitbitPhoneClockTest {

    private var now = Instant.parse("2027-03-28T00:59:58.500Z")
    private var started = 0L
    private var zone = ZoneId.of("Europe/Madrid")
    private val clock = FitbitPhoneClock({ started }, { zone }) { now }

    private fun pass(time: Duration) {
        now += time
        started += time.toMillis()
    }

    private fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }

    @Test
    fun `it is the local time, with the day of the week and the reason last`() {
        // A Sunday, 01:59:58 and a half in Madrid; 2027 is 0x07EB.
        assertArrayEquals(bytes(0xEB, 0x07, 3, 28, 1, 59, 58, 7, 128, 0), clock.time())
        assertArrayEquals(bytes(4, 0), clock.timeZone())
        assertEquals(5, clock.time(5).last().toInt())
    }

    @Test
    fun `summer time is noticed as it begins, once`() {
        assertEquals(0, clock.moved())
        pass(Duration.ofSeconds(2))
        assertEquals(8, clock.moved())
        assertEquals(0, clock.moved())
        assertEquals(3, clock.time()[4].toInt())
        assertArrayEquals(bytes(4, 4), clock.timeZone())
    }

    @Test
    fun `another zone and a clock set by hand are noticed, time that passes and a small correction are not`() {
        pass(Duration.ofHours(-5))
        assertEquals(0, clock.moved())
        now += Duration.ofMillis(900)
        assertEquals(0, clock.moved())
        zone = ZoneId.of("America/New_York")
        // In winter time in Madrid, in summer time in New York already.
        assertEquals(4 or 8, clock.moved())
        assertArrayEquals(bytes(-20, 4), clock.timeZone())
        now += Duration.ofMinutes(-3)
        assertEquals(1, clock.moved())
    }

    @Test
    fun `a zone of quarters is told whole, and a summer time the service does not know goes with it`() {
        zone = ZoneId.of("Asia/Kathmandu")
        assertArrayEquals(bytes(23, 0), clock.timeZone())
        // Antarctica's Troll keeps two hours of summer time, which the service knows.
        zone = ZoneId.of("Antarctica/Troll")
        now = Instant.parse("2027-07-01T12:00:00Z")
        assertArrayEquals(bytes(0, 8), clock.timeZone())
    }
}
