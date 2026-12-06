package tech.mmarca.openwatch.devices.wearos

import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.ExerciseLap
import androidx.health.connect.client.records.ExerciseSegment
import androidx.health.connect.client.records.Vo2MaxRecord
import androidx.health.connect.client.records.metadata.Device
import androidx.health.connect.client.records.metadata.Metadata
import androidx.health.connect.client.units.Length
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import kotlin.math.roundToInt
import tech.mmarca.healthcalculations.insights.HeartRateRecoveryQuality
import tech.mmarca.openwatch.devices.core.saltedRecordId
import tech.mmarca.openwatch.wearlink.WearLinkWorkout
import tech.mmarca.openwatch.wearlink.WorkoutMetrics

/**
 * What a workout's figures ([WorkoutMetrics.Summary], the ones the watch shows)
 * add in Health Connect: the kilometre splits as the session's laps, a line of
 * the session's notes with the heart rate figures, and a VO2max estimate as a
 * record of its own, which needs its own grant and is left out without it.
 * The record's id follows the workout's start, so a re-pull upserts.
 *
 * Pure, so it is testable without a device.
 */
internal object WearOsWorkoutMetrics {

    const val VO2_PREFIX = "wearos_workout_vo2_"

    val vo2Permission: String = HealthPermission.getWritePermission(Vo2MaxRecord::class)

    /** Health Connect's own range for VO2max. */
    private val VO2_RANGE = 0.0..100.0

    private const val METRES_PER_KM = 1000.0

    /** The workout as the shared figures read it: the link's shape, which the phone pulled it in. */
    fun linkWorkout(workout: WearOsWorkout): WearLinkWorkout = WearLinkWorkout(
        startMillis = workout.start.toEpochMilli(),
        endMillis = workout.end.toEpochMilli(),
        exerciseType = workout.exerciseType,
        steps = workout.steps,
        distanceMetres = workout.distanceMetres,
        ascentDecimetres = workout.ascentMetres?.let { (it * DECIMETRES_PER_METRE).roundToInt() },
        pauses = workout.pauses.map { WearLinkWorkout.Pause(it.start.toEpochMilli(), it.endInclusive.toEpochMilli()) },
        route = workout.route.map {
            WearLinkWorkout.RoutePoint(
                epochMillis = it.time.toEpochMilli(),
                latitudeE7 = (it.latitude * E7).roundToInt(),
                longitudeE7 = (it.longitude * E7).roundToInt(),
                altitudeDecimetres = it.altitudeMetres?.let { metres -> (metres * DECIMETRES_PER_METRE).roundToInt() },
                accuracyDecimetres = it.accuracyMetres?.let { metres -> (metres * DECIMETRES_PER_METRE).roundToInt() },
            )
        },
        sweatLossMl = workout.sweatLossMl,
    )

    /**
     * The laps: a pool swim's lengths, each of the pool's length (its distance over its lengths), or
     * else the splits as laps of a kilometre each; every one inside the session as Health Connect requires.
     */
    fun laps(workout: WearOsWorkout, summary: WorkoutMetrics.Summary?): List<ExerciseLap> {
        val lengths = WearOsWorkoutImport.swimLengths(workout)
        val laps = if (lengths.isNotEmpty()) {
            val pool = workout.distanceMetres?.takeIf { it > 0 }?.let { it.toDouble() / workout.lengths.size }
            lengths.map { ExerciseLap(it.start, it.end, pool?.let(Length::meters)) }
        } else {
            summary?.splits.orEmpty().map { ExerciseLap(Instant.ofEpochMilli(it.startMillis), Instant.ofEpochMilli(it.endMillis), Length.meters(METRES_PER_KM)) }
        }
        return laps.filter { !it.startTime.isBefore(workout.start) && !it.endTime.isAfter(workout.end) && it.startTime.isBefore(it.endTime) }
    }

    /**
     * A pool swim's line for the notes: its lengths, distance, strokes, the mean SWOLF (a length's
     * seconds plus its strokes) and its main stroke. Null for any other workout.
     */
    fun swimNote(workout: WearOsWorkout): String? {
        val lengths = WearOsWorkoutImport.swimLengths(workout).takeIf { it.isNotEmpty() } ?: return null
        val strokes = lengths.sumOf { it.strokes }
        val swolf = lengths.map { Duration.between(it.start, it.end).seconds + it.strokes }.average().roundToInt()
        val main = lengths.groupingBy { it.segmentType }.eachCount().maxBy { it.value }.key
        return buildList {
            add("${lengths.size} lengths")
            workout.distanceMetres?.takeIf { it > 0 }?.let { add("$it m") }
            add("$strokes strokes")
            add("SWOLF $swolf")
            STROKE_NAMES[main]?.let { add("mostly $it") }
        }.joinToString(", ")
    }

    private val STROKE_NAMES = mapOf(
        ExerciseSegment.EXERCISE_SEGMENT_TYPE_SWIMMING_FREESTYLE to "freestyle",
        ExerciseSegment.EXERCISE_SEGMENT_TYPE_SWIMMING_BREASTSTROKE to "breaststroke",
        ExerciseSegment.EXERCISE_SEGMENT_TYPE_SWIMMING_BACKSTROKE to "backstroke",
        ExerciseSegment.EXERCISE_SEGMENT_TYPE_SWIMMING_BUTTERFLY to "butterfly",
    )

    /**
     * One line of plain figures for the session's notes, the way another app shows a session's
     * text: the mean and highest heart rate, the minutes per zone (zone 1 first), the TRIMP and
     * the heart rate's fall after the stop, with the reading's verdict where it is less than
     * clean, as the watch's summary says it, then the sweat loss the watch estimated ([sweatLossMl]),
     * which comes without figures too, and a pool swim's line ([swimNote]) first. Null with nothing to say.
     */
    fun notes(summary: WorkoutMetrics.Summary?, sweatLossMl: Int? = null, swim: String? = null): String? {
        val parts = buildList {
            swim?.let(::add)
            if (summary != null) addAll(figureNotes(summary))
            sweatLossMl?.takeIf { it > 0 }?.let { add("Sweat loss $it ml") }
        }
        return parts.takeIf { it.isNotEmpty() }?.joinToString(". ")
    }

    private fun figureNotes(summary: WorkoutMetrics.Summary): List<String> =
        buildList {
            if (summary.averageBpm != null && summary.maxBpm != null) add("Heart rate avg ${summary.averageBpm}, max ${summary.maxBpm} bpm")
            if (summary.zoneSeconds.any { it > 0 }) add("Zones (min) " + summary.zoneSeconds.joinToString("/") { (it / SECONDS_PER_MINUTE).toString() })
            summary.trimp?.let { add("TRIMP ${it.roundToInt()}") }
            recoveryNote(summary.recovery)?.let(::add)
        }

    private fun recoveryNote(recovery: WorkoutMetrics.Recovery?): String? {
        val one = recovery?.oneMinuteBpm ?: return null
        val two = recovery.twoMinutesBpm
        val falls = if (two == null) "Recovery 1 min $one bpm" else "Recovery 1 min $one, 2 min $two bpm"
        return when (recovery.quality) {
            HeartRateRecoveryQuality.NOT_COMPARABLE -> "$falls (effort not near-maximal)"
            HeartRateRecoveryQuality.APPROXIMATE -> "$falls (approximate)"
            // An invalid reading carries no fall, and nothing is said of one without data.
            HeartRateRecoveryQuality.CLEAN, HeartRateRecoveryQuality.INVALID, HeartRateRecoveryQuality.NO_DATA -> falls
        }
    }

    /** The workout's VO2max at its end, when the figures hold one in Health Connect's range; [granted] must hold its write grant. */
    fun vo2Record(workout: WearOsWorkout, summary: WorkoutMetrics.Summary, zone: ZoneId, granted: Set<String>, salt: String = ""): Vo2MaxRecord? {
        val vo2 = summary.vo2Max?.takeIf { it in VO2_RANGE && vo2Permission in granted } ?: return null
        return Vo2MaxRecord(
            time = workout.end,
            zoneOffset = zone.rules.getOffset(workout.end),
            vo2MillilitersPerMinuteKilogram = vo2,
            // An estimate from speed and heart rate reserve: none of the tests Health Connect names.
            measurementMethod = Vo2MaxRecord.MEASUREMENT_METHOD_OTHER,
            metadata = Metadata.autoRecorded(
                device = Device(type = Device.TYPE_WATCH),
                clientRecordId = saltedRecordId("$VO2_PREFIX${workout.start.toEpochMilli()}", salt),
            ),
        )
    }

    private const val E7 = 1e7
    private const val DECIMETRES_PER_METRE = 10.0
    private const val SECONDS_PER_MINUTE = 60L
}
