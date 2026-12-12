package tech.mmarca.openwatch.wearlink

/**
 * One workout the watch recorded, as `WO_SINCE` carries it: a `WO` header,
 * then its `WP` pauses and `WR` route points, oldest first. Every number is
 * an integer so a value reads back the same on both sides, and `-` is none.
 *
 * - `WO <startMillis> <endMillis> <exerciseType> <steps|-> <distanceMetres|-> <ascentDecimetres|-> [<sweatLossMl|-> [<goal>]]`
 *   `goal`, the goal the wearer set before the start (`time:1800`, `distance:5000`, `calories:400`,
 *   `zone:2`, `pace:5000:1500`, `interval:60:60:8`), with a trailing `!` once it was met (a zone goal
 *   never is: it has no verdict); written only for a workout that had one, so an older side reads the
 *   eight fields it knows and ignores it.
 *   `exerciseType` is the Health Connect `EXERCISE_TYPE_*` value. `steps`
 *   and `ascentDecimetres` are what the watch counted over the session,
 *   `distanceMetres` is from GPS, or for a pool swim its lengths times the pool's, and `-` for a
 *   sport without either.
 *   `sweatLossMl`, the estimate the watch's service gave a run or a walk,
 *   is written only when there is one: a watch before it wrote seven
 *   fields, and a phone before it reads only the first seven, so either
 *   side may be older.
 * - `WP <startMillis> <endMillis>` — one pause inside the session.
 * - `WR <millis> <latE7> <lonE7> <altitudeDecimetres|-> <accuracyDecimetres|->`
 *   — one GPS fix: degrees times 10^7, the altitude above sea level and the
 *   horizontal accuracy, both in decimetres.
 *
 * - `WL <startMillis> <endMillis> <segmentType> <strokes|->` — one length of a pool swim, from the
 *   wrist's movement: its Health Connect `EXERCISE_SEGMENT_TYPE_SWIMMING_*` stroke and the strokes
 *   of the arm that wears the watch, `-` when the length showed no stroke rhythm to count by (a
 *   count past [WearLinkWorkoutLines.MAX_STROKES] reads as none too). Sent only to a phone that announced
 *   [WearLinkProtocol.CAP_SWIM_LENGTHS], so an older phone never reads one.
 *
 * A workout is keyed on its start. Its lines never exceed
 * [WearLinkProtocol.MAX_LINE_LENGTH].
 */
data class WearLinkWorkout(
    val startMillis: Long,
    val endMillis: Long,
    val exerciseType: Int,
    val steps: Int?,
    val distanceMetres: Int?,
    val ascentDecimetres: Int?,
    val pauses: List<Pause> = emptyList(),
    val route: List<RoutePoint> = emptyList(),
    val sweatLossMl: Int? = null,
    val lengths: List<SwimLength> = emptyList(),
    /** The goal the wearer set, as the watch names it ([WearLinkWorkoutLines] describes it), `!` after it when reached. */
    val goal: String? = null,
) {
    data class Pause(val startMillis: Long, val endMillis: Long)

    /** One length of a pool swim: [segmentType] is Health Connect's segment for its stroke; [strokes] null when not counted. */
    data class SwimLength(val startMillis: Long, val endMillis: Long, val segmentType: Int, val strokes: Int?)

    data class RoutePoint(
        val epochMillis: Long,
        val latitudeE7: Int,
        val longitudeE7: Int,
        val altitudeDecimetres: Int?,
        val accuracyDecimetres: Int?,
    )
}

/** The lines of a [WearLinkWorkout]. Each parser is null for a line that is not well formed. */
object WearLinkWorkoutLines {

    const val WORKOUT: String = "WO"
    const val PAUSE: String = "WP"
    const val POINT: String = "WR"
    const val LENGTH: String = "WL"

    /** No workout is longer than a day; a longer one is a clock that jumped. */
    const val MAX_DURATION_MILLIS: Long = 24L * 60 * 60 * 1000

    /** The most route points one workout carries: a day at one fix every ten seconds. */
    const val MAX_POINTS: Int = 9000

    /** The most pauses one workout carries. */
    const val MAX_PAUSES: Int = 200

    /** The most pool lengths one workout carries: a day of 25-metre lengths at a fast pace. */
    const val MAX_LENGTHS: Int = 4000

    /** The most strokes a length has; a count past it reads as none. */
    const val MAX_STROKES: Int = 1000

    const val MAX_STEPS: Int = 1_000_000
    const val MAX_DISTANCE_METRES: Int = 1_000_000
    const val MAX_ASCENT_DECIMETRES: Int = 10_000_000
    const val MAX_SWEAT_LOSS_ML: Int = 20_000

    private const val MAX_LATITUDE_E7 = 900_000_000
    private const val MAX_LONGITUDE_E7 = 1_800_000_000
    private const val MAX_ALTITUDE_DECIMETRES = 100_000
    private const val MAX_ACCURACY_DECIMETRES = 100_000
    private const val MAX_EXERCISE_TYPE = 1000
    private const val NO_VALUE = "-"
    private val GOAL_PATTERN = Regex("[a-z]{1,12}(:[0-9]{1,6}){0,3}!?")

    /** Whether [text] is a goal as a header names it: a name, up to three numbers, `!` once it was met. */
    fun isGoal(text: String): Boolean = GOAL_PATTERN.matches(text)

    fun formatHeader(workout: WearLinkWorkout): String =
        "$WORKOUT ${workout.startMillis} ${workout.endMillis} ${workout.exerciseType} " +
            "${workout.steps ?: NO_VALUE} ${workout.distanceMetres ?: NO_VALUE} ${workout.ascentDecimetres ?: NO_VALUE}" +
            (if (workout.sweatLossMl != null || workout.goal != null) " ${workout.sweatLossMl ?: NO_VALUE}" else "") +
            (workout.goal?.let { " $it" } ?: "")

    /** A header carries no pauses or points; they follow on their own lines. */
    fun parseHeader(line: String): WearLinkWorkout? {
        val f = fields(line)
        if (f.size < 7 || f[0] != WORKOUT) return null
        val start = f[1].toLongOrNull() ?: return null
        val end = f[2].toLongOrNull() ?: return null
        val type = f[3].toIntOrNull() ?: return null
        val steps = optional(f[4], MAX_STEPS) ?: return null
        val distance = optional(f[5], MAX_DISTANCE_METRES) ?: return null
        val ascent = optional(f[6], MAX_ASCENT_DECIMETRES) ?: return null
        val sweatLoss = f.getOrNull(7)?.let { optional(it, MAX_SWEAT_LOSS_ML) ?: return null }
        val goal = f.getOrNull(8)?.takeIf(::isGoal)
        if (start <= 0 || end <= start || end - start > MAX_DURATION_MILLIS || type !in 0..MAX_EXERCISE_TYPE) return null
        return WearLinkWorkout(start, end, type, steps.value, distance.value, ascent.value, sweatLossMl = sweatLoss?.value, goal = goal)
    }

    fun formatPause(pause: WearLinkWorkout.Pause): String = "$PAUSE ${pause.startMillis} ${pause.endMillis}"

    fun parsePause(line: String): WearLinkWorkout.Pause? {
        val f = fields(line)
        if (f.size < 3 || f[0] != PAUSE) return null
        val start = f[1].toLongOrNull() ?: return null
        val end = f[2].toLongOrNull() ?: return null
        return if (start > 0 && end > start) WearLinkWorkout.Pause(start, end) else null
    }

    fun formatLength(length: WearLinkWorkout.SwimLength): String =
        "$LENGTH ${length.startMillis} ${length.endMillis} ${length.segmentType} ${length.strokes ?: NO_VALUE}"

    fun parseLength(line: String): WearLinkWorkout.SwimLength? {
        val f = fields(line)
        if (f.size < 5 || f[0] != LENGTH) return null
        val start = f[1].toLongOrNull() ?: return null
        val end = f[2].toLongOrNull() ?: return null
        val type = f[3].toIntOrNull() ?: return null
        // A count out of range is unknown, not the end of the length: its time and stroke still hold.
        val strokes = if (f[4] == NO_VALUE) null else (f[4].toIntOrNull() ?: return null).takeIf { it in 0..MAX_STROKES }
        if (start <= 0 || end <= start || type !in 0..MAX_EXERCISE_TYPE) return null
        return WearLinkWorkout.SwimLength(start, end, type, strokes)
    }

    fun formatPoint(point: WearLinkWorkout.RoutePoint): String =
        "$POINT ${point.epochMillis} ${point.latitudeE7} ${point.longitudeE7} " +
            "${point.altitudeDecimetres ?: NO_VALUE} ${point.accuracyDecimetres ?: NO_VALUE}"

    fun parsePoint(line: String): WearLinkWorkout.RoutePoint? {
        val f = fields(line)
        if (f.size < 6 || f[0] != POINT) return null
        val at = f[1].toLongOrNull() ?: return null
        val lat = f[2].toIntOrNull() ?: return null
        val lon = f[3].toIntOrNull() ?: return null
        val altitude = optionalSigned(f[4], MAX_ALTITUDE_DECIMETRES) ?: return null
        val accuracy = optional(f[5], MAX_ACCURACY_DECIMETRES) ?: return null
        if (at <= 0 || lat !in -MAX_LATITUDE_E7..MAX_LATITUDE_E7 || lon !in -MAX_LONGITUDE_E7..MAX_LONGITUDE_E7) return null
        return WearLinkWorkout.RoutePoint(at, lat, lon, altitude.value, accuracy.value)
    }

    /**
     * The header, the pauses, the points and, with [withLengths] (a phone that announced
     * [WearLinkProtocol.CAP_SWIM_LENGTHS]), the pool lengths of [workout] as wire lines, in the order they are sent.
     */
    fun lines(workout: WearLinkWorkout, withLengths: Boolean = false): Sequence<String> = sequence {
        yield(formatHeader(workout))
        for (pause in workout.pauses.take(MAX_PAUSES)) yield(formatPause(pause))
        for (point in workout.route.take(MAX_POINTS)) yield(formatPoint(point))
        if (withLengths) for (length in workout.lengths.take(MAX_LENGTHS)) yield(formatLength(length))
    }

    private class Optional(val value: Int?)

    /** An integer in `0..max` or `-`; null for anything else. */
    private fun optional(field: String, max: Int): Optional? =
        if (field == NO_VALUE) Optional(null) else field.toIntOrNull()?.takeIf { it in 0..max }?.let { Optional(it) }

    private fun optionalSigned(field: String, max: Int): Optional? =
        if (field == NO_VALUE) Optional(null) else field.toIntOrNull()?.takeIf { it in -max..max }?.let { Optional(it) }

    private fun fields(line: String): List<String> = line.trim().split(' ').filter { it.isNotEmpty() }
}
