package tech.mmarca.openwatch.wear

import tech.mmarca.healthcalculations.signal.MovementRhythm

/**
 * A minute of the wrist's movement as the activity detection reads it: [MovementRhythm]'s kind and
 * the figures it was told from. Stored on the watch only (`WearMetrics.MOVEMENT`), never sent.
 */
data class MovementMinute(
    val epochMillis: Long,
    val kind: MovementRhythm.Kind,
    val rhythm: Double,
    val sdG: Double,
    val shakeG: Double,
) {
    companion object {
        const val LINE: String = "MV"

        fun format(m: MovementMinute): String =
            "$LINE ${m.epochMillis} ${m.kind.name} ${"%.3f".format(java.util.Locale.ROOT, m.rhythm)} " +
                "${"%.3f".format(java.util.Locale.ROOT, m.sdG)} ${"%.3f".format(java.util.Locale.ROOT, m.shakeG)}"

        fun parse(line: String): MovementMinute? {
            val f = line.split(' ')
            if (f.size < 6 || f[0] != LINE) return null
            return MovementMinute(
                epochMillis = f[1].toLongOrNull() ?: return null,
                kind = MovementRhythm.Kind.entries.firstOrNull { it.name == f[2] } ?: return null,
                rhythm = f[3].toDoubleOrNull() ?: return null,
                sdG = f[4].toDoubleOrNull() ?: return null,
                shakeG = f[5].toDoubleOrNull() ?: return null,
            )
        }
    }
}

/**
 * Collects the readings of the vendor's continuous accelerometer at [MovementRhythm.HZ] into
 * minutes and tells each from its rhythm. A minute closes when a reading of a later minute comes;
 * one with fewer than [MovementRhythm.MIN_SECONDS] of readings is dropped. Not thread-safe: the
 * recorder's thread only. Pure.
 */
class MovementMinutes {
    private val capacity = 60 * MovementRhythm.HZ + MovementRhythm.HZ
    private val x = DoubleArray(capacity)
    private val y = DoubleArray(capacity)
    private val z = DoubleArray(capacity)
    private var count = 0
    private var minute = Long.MIN_VALUE

    /** Adds one reading in g; returns the minute it closed, if any. */
    fun add(epochMillis: Long, xG: Double, yG: Double, zG: Double): MovementMinute? {
        val start = epochMillis - Math.floorMod(epochMillis, MINUTE_MILLIS)
        var closed: MovementMinute? = null
        if (start != minute) {
            if (start < minute) return null
            closed = close()
            minute = start
        }
        if (count < capacity) {
            x[count] = xG
            y[count] = yG
            z[count] = zG
            count++
        }
        return closed
    }

    /** Drops the open minute: a gap in the readings, or the source stopped. */
    fun reset() {
        count = 0
        minute = Long.MIN_VALUE
    }

    private fun close(): MovementMinute? {
        val n = count
        count = 0
        if (minute == Long.MIN_VALUE || n < MovementRhythm.MIN_SECONDS * MovementRhythm.HZ) return null
        val rhythm = MovementRhythm.of(x.copyOf(n), y.copyOf(n), z.copyOf(n)) ?: return null
        return MovementMinute(minute, MovementRhythm.kindOf(rhythm), rhythm.rhythm, rhythm.sdG, rhythm.shakeG)
    }

    private companion object {
        const val MINUTE_MILLIS = 60_000L
    }
}
