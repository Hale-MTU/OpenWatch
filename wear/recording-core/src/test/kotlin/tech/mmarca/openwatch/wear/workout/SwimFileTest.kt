package tech.mmarca.openwatch.wear.workout

import kotlin.math.PI
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import tech.mmarca.healthcalculations.insights.SwimStyle

class SwimFileTest {

    private val t0 = 1_800_000_000_000L

    /** [seconds] of the accelerometer at 50 Hz from [from]: strokes along the forearm, or a still wrist. */
    private fun stretch(from: Long, seconds: Int, stroking: Boolean): List<String> = (0 until seconds * 50).map { i ->
        val at = from + i * 20L
        val swing = if (stroking) 0.8 * sin(2 * PI * (i / 50.0) / 1.6) else 0.0
        "$at,a,${9.80665 * (1 + swing)},0.3,0.5"
    }

    @Test fun `two lengths with a rest between are two lengths of freestyle, fifty metres in a 25 m pool`() {
        val lines = stretch(t0, 30, true) + stretch(t0 + 30_000, 10, false) + stretch(t0 + 40_000, 30, true) +
            listOf("${t0 + 1},g,0.1,0.1,0.1", "not a line")

        val swim = SwimFile.analyze(lines.asSequence(), poolLengthMetres = 25)

        assertEquals(2, swim.lengths.size)
        assertEquals(50, swim.distanceMetres)
        assertTrue(swim.lengths.all { it.segmentType == SwimStyle.FREESTYLE.segmentType })
        assertTrue(swim.lengths[0].endMillis <= swim.lengths[1].startMillis)
        assertTrue(swim.lengths.all { it.strokes in 15..22 })
    }

    @Test fun `a length in a pause or after the end is no length of the workout, nor of its distance`() {
        val lines = stretch(t0, 30, true) + stretch(t0 + 30_000, 10, false) + stretch(t0 + 40_000, 30, true) +
            stretch(t0 + 70_000, 10, false) + stretch(t0 + 80_000, 30, true)

        // Paused over the second length, ended before the third: the file ran on through both.
        val swim = SwimFile.analyze(lines.asSequence(), 25, workout = t0..t0 + 75_000, pauses = listOf(t0 + 35_000..t0 + 72_000))

        assertEquals(1, swim.lengths.size)
        assertEquals(25, swim.distanceMetres)
    }

    @Test fun `a file with no accelerometer reading is no swim`() {
        val swim = SwimFile.analyze(sequenceOf("${t0},g,0.1,0.1,0.1"), poolLengthMetres = 25)
        assertTrue(swim.lengths.isEmpty())
        assertEquals(null, swim.distanceMetres)
    }
}
