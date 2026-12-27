package tech.mmarca.openwatch.devices.fitbit

import java.time.Instant
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** When a tracker is taken to be in a workout. */
class FitbitEffortTest {

    private val effort = FitbitEffort()
    private var at = Instant.parse("2026-12-28T09:00:00Z")

    private fun hears(vararg rates: Int, seconds: Long = 60) = rates.forEach {
        at = at.plusSeconds(seconds)
        effort.heard(at, it)
    }

    @Test
    fun `three high heart rates in a row begin it, a staircase does not`() {
        hears(72, 118, 124, 96, 121, 130)
        assertFalse(effort.isOn(at))
        hears(128)
        assertTrue(effort.isOn(at))
    }

    @Test
    fun `it goes on through a short rest, and ends five minutes after the last high one, also with none heard since`() {
        hears(120, 130, 140)
        hears(104, 101, 99, 98)
        assertTrue(effort.isOn(at))
        hears(125)
        assertTrue(effort.isOn(at.plusSeconds(299)))
        assertFalse(effort.isOn(at.plusSeconds(300)))
        // Then it takes three again.
        at = at.plusSeconds(600)
        hears(130)
        assertFalse(effort.isOn(at))
        hears(130, 130)
        assertTrue(effort.isOn(at))
    }

    @Test
    fun `a workout that uses the phone's GPS is one whatever the heart does`() {
        effort.usesGps = true
        hears(80)
        assertTrue(effort.isOn(at))
        effort.usesGps = false
        assertFalse(effort.isOn(at))
    }
}
