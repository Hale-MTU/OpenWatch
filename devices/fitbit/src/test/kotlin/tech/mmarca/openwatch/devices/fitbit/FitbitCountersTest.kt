package tech.mmarca.openwatch.devices.fitbit

import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What was walked between two readings of a count that starts again at a midnight nobody says. */
class FitbitCountersTest {

    private val zone = ZoneId.of("Europe/Madrid")

    private fun at(text: String): Instant = LocalDateTime.parse(text).atZone(zone).toInstant()

    private fun read(time: String, steps: Int, metres: Int? = steps) = FitbitCounters(at(time), steps, metres?.times(1_000))

    private fun walked(from: String, to: String, steps: Int, metres: Int? = steps) = FitbitWalked(at(from), at(to), steps, metres?.times(1_000))

    @Test
    fun `within a day it is the difference`() {
        assertEquals(
            walked("2026-12-26T09:00", "2026-12-26T12:00", 1_500, 1_200),
            walkedSince(read("2026-12-26T09:00", 2_000, 1_600), read("2026-12-26T12:00", 3_500, 2_800), zone),
        )
        assertEquals(0, walkedSince(read("2026-12-26T09:00", 2_000), read("2026-12-26T12:00", 2_000), zone)?.steps)
    }

    @Test
    fun `the first reading is the day so far, unless it may still be the day before's`() {
        assertEquals(walked("2026-12-26T00:00", "2026-12-26T09:00", 2_000), walkedSince(null, read("2026-12-26T09:00", 2_000), zone))
        assertNull(walkedSince(null, read("2026-12-26T01:30", 9_000), zone))
    }

    @Test
    fun `a new day's count is all its own, lower than before or higher`() {
        for (steps in listOf(300, 9_000)) {
            assertEquals(
                walked("2026-12-26T00:00", "2026-12-26T09:00", steps),
                walkedSince(read("2026-12-25T22:00", 8_000), read("2026-12-26T09:00", steps), zone),
            )
        }
        // Days without a sync: only today's count is there to read.
        assertEquals(
            walked("2026-12-26T00:00", "2026-12-26T09:00", 9_000),
            walkedSince(read("2026-12-22T22:00", 8_000), read("2026-12-26T09:00", 9_000), zone),
        )
    }

    @Test
    fun `just after midnight a higher count goes on, and starts again when the tracker says so`() {
        assertEquals(
            walked("2026-12-25T23:30", "2026-12-26T00:30", 100),
            walkedSince(read("2026-12-25T23:30", 8_000), read("2026-12-26T00:30", 8_100), zone),
        )
        // Its midnight came an hour late, between these two.
        assertEquals(
            walked("2026-12-26T00:30", "2026-12-26T01:30", 40),
            walkedSince(read("2026-12-26T00:30", 8_100), read("2026-12-26T01:30", 40), zone),
        )
        assertEquals(
            walked("2026-12-26T00:00", "2026-12-26T00:30", 40),
            walkedSince(read("2026-12-25T23:30", 8_000), read("2026-12-26T00:30", 40), zone),
        )
    }

    @Test
    fun `a new day nobody has walked in yet is told by its calories`() {
        val before = read("2026-12-25T23:58", 0).copy(calories = 1_640)
        val after = read("2026-12-26T00:02", 0).copy(calories = 2)
        assertTrue(after.startedAgainAfter(before))
        assertEquals(walked("2026-12-26T00:00", "2026-12-26T00:02", 0).copy(calories = 2), walkedSince(before, after, zone))
        assertFalse(before.copy(calories = 1_641).startedAgainAfter(before))
        // One that says no calories is told by its steps alone.
        assertFalse(read("2026-12-26T00:02", 0).startedAgainAfter(before))
    }

    @Test
    fun `a distance the tracker left out is none, not zero`() {
        assertEquals(
            walked("2026-12-26T09:00", "2026-12-26T12:00", 1_500, null),
            walkedSince(read("2026-12-26T09:00", 2_000), read("2026-12-26T12:00", 3_500, null), zone),
        )
    }

    @Test
    fun `a clock set back tells nothing`() {
        assertNull(walkedSince(read("2026-12-26T12:00", 2_000), read("2026-12-26T11:00", 2_100), zone))
    }
}
