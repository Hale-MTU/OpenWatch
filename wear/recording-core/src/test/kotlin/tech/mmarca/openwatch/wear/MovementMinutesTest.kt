package tech.mmarca.openwatch.wear

import kotlin.math.PI
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import tech.mmarca.healthcalculations.signal.MovementRhythm

class MovementMinutesTest {

    private val t0 = 1_700_000_040_000L
    private val step = 1000L / MovementRhythm.HZ

    /** A minute of a walk's swing, a step a second, from [start]. */
    private fun MovementMinutes.walk(start: Long, seconds: Int = 60): MovementMinute? {
        var closed: MovementMinute? = null
        for (i in 0 until seconds * MovementRhythm.HZ) {
            closed = add(start + i * step, 0.0, 0.0, 1.0 + 0.4 * sin(2 * PI * i / MovementRhythm.HZ)) ?: closed
        }
        return closed
    }

    @Test fun `a minute closes with the first reading of the next and is told from its rhythm`() {
        val minutes = MovementMinutes()
        assertNull(minutes.walk(t0))
        val closed = minutes.add(t0 + 60_000L, 0.0, 0.0, 1.0)!!
        assertEquals(t0, closed.epochMillis)
        assertEquals(MovementRhythm.Kind.WALK, closed.kind)
    }

    @Test fun `a minute with too few readings, or one cut by a reset, is no minute`() {
        val minutes = MovementMinutes()
        minutes.walk(t0, seconds = MovementRhythm.MIN_SECONDS - 1)
        assertNull(minutes.add(t0 + 60_000L, 0.0, 0.0, 1.0))

        minutes.walk(t0 + 120_000L)
        minutes.reset()
        assertNull(minutes.add(t0 + 180_000L, 0.0, 0.0, 1.0))
    }

    @Test fun `the line keeps the minute`() {
        val m = MovementMinute(t0, MovementRhythm.Kind.RIDE, rhythm = 0.123, sdG = 0.2, shakeG = 0.45)
        assertEquals(m, MovementMinute.parse(MovementMinute.format(m)))
        assertNull(MovementMinute.parse("MV 1 DIVE 0 0 0"))
    }
}
