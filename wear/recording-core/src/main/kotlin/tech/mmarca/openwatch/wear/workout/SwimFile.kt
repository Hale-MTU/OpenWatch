package tech.mmarca.openwatch.wear.workout

import kotlin.math.roundToInt
import tech.mmarca.healthcalculations.insights.SwimAnalysis
import tech.mmarca.healthcalculations.insights.SwimSummary
import tech.mmarca.healthcalculations.signal.MovementRhythm
import tech.mmarca.openwatch.wearlink.WearLinkWorkout
import tech.mmarca.openwatch.wearlink.WearLinkWorkoutLines

/**
 * A pool swim's lengths from the motion file `MotionLog` wrote (`epochMillis,sensor,x,y,z`, `a`
 * for the accelerometer in m/s²). [SwimAnalysis] reads the accelerometer at [MovementRhythm.HZ] in
 * g, so each slot of that rate takes the mean of the readings in it, and a slot the sensor left
 * empty the one before: a still wrist, which is what a gap looks like to the analysis anyway. At
 * 25 readings a second an hour is 90 000 of each axis; the file is read for [MAX_HOURS] at most, so
 * a swim left recording does not run the watch out of memory.
 *
 * The motion file runs on through pauses and may outlast the workout's end: a length that is not
 * wholly inside the workout and outside its pauses is left out, before the distance is counted.
 */
object SwimFile {

    /** What a swim's file gave: its lengths and, with a pool length, the distance they make. */
    data class Swim(val lengths: List<WearLinkWorkout.SwimLength>, val distanceMetres: Int?)

    /** The longest swim read; the rest of a longer file is left out. */
    const val MAX_HOURS = 4
    private const val MAX_SLOTS = MAX_HOURS * 3600 * MovementRhythm.HZ

    private const val STANDARD_GRAVITY = 9.80665
    private const val FIELDS = 5

    /** The lengths of [lines] inside [workout] (its start to its end, its [pauses] left out). */
    fun analyze(lines: Sequence<String>, poolLengthMetres: Int?, workout: LongRange = Long.MIN_VALUE..Long.MAX_VALUE, pauses: List<LongRange> = emptyList()): Swim {
        val slots = Slots()
        for (line in lines) {
            val f = line.split(',')
            if (f.size < FIELDS || f[1] != "a") continue
            val at = f[0].toLongOrNull() ?: continue
            val x = f[2].toDoubleOrNull() ?: continue
            val y = f[3].toDoubleOrNull() ?: continue
            val z = f[4].toDoubleOrNull() ?: continue
            if (!slots.add(at, x / STANDARD_GRAVITY, y / STANDARD_GRAVITY, z / STANDARD_GRAVITY)) break
        }
        val origin = slots.origin ?: return Swim(emptyList(), null)
        fun millis(seconds: Double) = origin + (seconds * 1000).roundToInt()
        val found = SwimAnalysis.analyse(slots.x(), slots.y(), slots.z()).lengths.filter { length ->
            val from = millis(length.startSeconds)
            val to = millis(length.endSeconds)
            from >= workout.first && to <= workout.last && pauses.none { it.first < to && from < it.last }
        }
        val lengths = found.map {
            WearLinkWorkout.SwimLength(
                startMillis = millis(it.startSeconds),
                endMillis = millis(it.endSeconds),
                segmentType = it.style.segmentType,
                strokes = it.strokes?.takeIf { strokes -> strokes <= WearLinkWorkoutLines.MAX_STROKES },
            )
        }
        return Swim(lengths, SwimSummary.of(found, poolLengthMetres?.toDouble()).distanceMeters?.roundToInt())
    }

    /** The readings in slots of 1/[MovementRhythm.HZ] second from the first one's time. */
    private class Slots {
        var origin: Long? = null
            private set
        private val period = 1000.0 / MovementRhythm.HZ
        private var x = DoubleArray(INITIAL)
        private var y = DoubleArray(INITIAL)
        private var z = DoubleArray(INITIAL)
        private var count = IntArray(INITIAL)
        private var size = 0

        /** False once the file is longer than [MAX_SLOTS]. */
        fun add(at: Long, vx: Double, vy: Double, vz: Double): Boolean {
            val start = origin ?: at.also { origin = it }
            val slot = ((at - start) / period).toInt()
            if (slot < 0) return true
            if (slot >= MAX_SLOTS) return false
            grow(slot + 1)
            x[slot] += vx
            y[slot] += vy
            z[slot] += vz
            count[slot]++
            return true
        }

        fun x() = filled(x)
        fun y() = filled(y)
        fun z() = filled(z)

        private fun filled(sums: DoubleArray): DoubleArray {
            val out = DoubleArray(size)
            var last = 0.0
            for (i in 0 until size) {
                if (count[i] > 0) last = sums[i] / count[i]
                out[i] = last
            }
            return out
        }

        private fun grow(needed: Int) {
            if (needed > x.size) {
                val n = maxOf(needed, x.size * 2)
                x = x.copyOf(n)
                y = y.copyOf(n)
                z = z.copyOf(n)
                count = count.copyOf(n)
            }
            if (needed > size) size = needed
        }
    }

    private const val INITIAL = 64 * 1024
}
