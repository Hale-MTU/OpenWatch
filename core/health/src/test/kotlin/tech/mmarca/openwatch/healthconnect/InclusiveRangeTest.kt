package tech.mmarca.openwatch.healthconnect

import androidx.health.connect.client.time.TimeRangeFilter
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Test

/** The read that tells a stored record from a new one covers its end, and never asks for an empty range. */
class InclusiveRangeTest {

    private val t = Instant.parse("2026-11-28T21:44:49.037Z")

    @Test
    fun `a single instant reads as one millisecond, not as the empty range the platform refuses`() {
        // A lone spot SpO2 spans time..time; between(t, t) failed every sync after it.
        assertEquals(TimeRangeFilter.between(t, t.plusMillis(1)), inclusiveRange(t, t))
    }

    @Test
    fun `a span keeps the record that sits at its end`() {
        val end = t.plusSeconds(60)

        assertEquals(TimeRangeFilter.between(t, end.plusMillis(1)), inclusiveRange(t, end))
    }
}
