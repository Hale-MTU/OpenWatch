package tech.mmarca.openwatch.wear.workout

import tech.mmarca.openwatch.wearlink.WearLinkProtocol
import tech.mmarca.openwatch.wearlink.WorkoutSport

/**
 * Sees a walk or a run in the step minutes the watch keeps anyway, and a ride in those and the heart rate
 * ([detectRide]), so no sensor has to run for it.
 *
 * A run of minutes with a step rate of at least [WALK_FLOOR] that has lasted
 * [MIN_MINUTES] and is still on is a walk; with a median of [RUN_CADENCE] or
 * more it is a run, offered after [RUN_MINUTES] already. One slower minute inside the run (a crossing) does not
 * break it, if it still has [DIP_FLOOR] steps and a minute above the floor
 * comes before it. The newest minute, still being written, is left out. The
 * numbers are judgement, not fitted to data; they are to be tuned on
 * wearers' own days. Pure.
 */
object ActivityDetector {

    /** [heartRateBpm]: the median of the minutes' heart rates, for a ride. */
    data class Detection(val sport: WorkoutSport, val startMillis: Long, val minutes: Int, val steps: Int, val heartRateBpm: Int? = null)

    /** Steps a minute that make a minute of a walk: a brisk pace. */
    const val WALK_FLOOR = 90

    /** Steps a minute below which the run of minutes breaks. */
    const val DIP_FLOOR = 30

    /** Steps a minute, the median over the run, from which it is a run and not a walk. */
    const val RUN_CADENCE = 140

    /** Minutes the activity must have lasted before the watch offers it; Samsung waits ten as well. */
    const val MIN_MINUTES = 10

    /** Minutes a run must have lasted before the watch offers it: a run is told sooner than a walk, by its cadence. */
    const val RUN_MINUTES = 8

    /** The run must reach this close to now: an activity that ended minutes ago is not offered. */
    const val MAX_IDLE_MINUTES = 2

    private const val MINUTE_MILLIS = 60_000L

    /** The walk or run [rows] end in at [nowMillis], or null. */
    fun detect(rows: List<WearLinkProtocol.StepMinute>, nowMillis: Long): Detection? {
        val newest = nowMillis - Math.floorMod(nowMillis, MINUTE_MILLIS) - MINUTE_MILLIS
        val byMinute = rows.filter { it.epochMillis <= newest }.associate { it.epochMillis to it.steps }
        val last = (0..MAX_IDLE_MINUTES).map { newest - it * MINUTE_MILLIS }.firstOrNull { (byMinute[it] ?: 0) >= WALK_FLOOR } ?: return null

        var first = last
        var minute = last
        val qualifying = arrayListOf(byMinute.getValue(last))
        while (true) {
            val before = minute - MINUTE_MILLIS
            val steps = byMinute[before] ?: 0
            when {
                steps >= WALK_FLOOR -> {
                    qualifying += steps
                    first = before
                }
                // One slower minute is a crossing if a good minute lies before it.
                steps >= DIP_FLOOR && (byMinute[before - MINUTE_MILLIS] ?: 0) >= WALK_FLOOR -> Unit
                else -> break
            }
            minute = before
        }
        val minutes = ((last - first) / MINUTE_MILLIS).toInt() + 1
        val running = qualifying.sorted()[qualifying.size / 2] >= RUN_CADENCE
        if (minutes < if (running) RUN_MINUTES else MIN_MINUTES) return null
        val steps = (first..last step MINUTE_MILLIS).sumOf { byMinute[it] ?: 0 }
        return Detection(if (running) WorkoutSport.RUNNING else WorkoutSport.WALKING, first, minutes, steps)
    }

    /** Minutes at the end of an activity with no sign of it, after which a workout the watch started by itself ends. */
    const val END_MINUTES = 5

    /**
     * Whether the wearer has stopped the [sport] the watch started by itself: for [END_MINUTES] whole minutes up to [nowMillis]
     * no step minute reaches [DIP_FLOOR] steps (a walk or a run), or no minute's median heart rate reaches [ridingBpm]
     * (a ride, which has no steps; without a [ridingBpm] it never ends by itself). A minute without a row is no sign of it. Pure.
     */
    fun ended(
        sport: WorkoutSport,
        steps: List<WearLinkProtocol.StepMinute>,
        heartRate: List<WearLinkProtocol.HeartRateSample>,
        nowMillis: Long,
        ridingBpm: Int?,
    ): Boolean {
        val newest = nowMillis - Math.floorMod(nowMillis, MINUTE_MILLIS) - MINUTE_MILLIS
        val minutes = (0 until END_MINUTES).map { newest - it * MINUTE_MILLIS }
        if (sport == WorkoutSport.BIKING) {
            val threshold = ridingBpm ?: return false
            val bpmBy = medianPerMinute(heartRate, newest)
            return minutes.none { (bpmBy[it] ?: 0) >= threshold }
        }
        val stepsBy = steps.associate { it.epochMillis to it.steps }
        return minutes.none { (stepsBy[it] ?: 0) >= DIP_FLOOR }
    }

    /**
     * Where a workout [ended] at [nowMillis] is cut: the start of the [END_MINUTES] idle minutes it looked
     * at, so the workout does not carry them in its duration, its pace and its heart rate. Pure.
     */
    fun stoppedAt(nowMillis: Long): Long = nowMillis - Math.floorMod(nowMillis, MINUTE_MILLIS) - END_MINUTES * MINUTE_MILLIS

    private fun medianPerMinute(heartRate: List<WearLinkProtocol.HeartRateSample>, newest: Long): Map<Long, Int> = heartRate
        .groupBy { it.epochMillis - Math.floorMod(it.epochMillis, MINUTE_MILLIS) }
        .filterKeys { it <= newest }
        .mapValues { (_, samples) -> samples.map { it.bpm }.sorted()[samples.size / 2] }

    /**
     * A ride, as the proposal has it: the heart rate up while the steps stay low. A minute of a ride has fewer
     * than [DIP_FLOOR] steps and a median heart rate of at least [ridingBpm], the lower bound of zone 2 (the
     * ACSM's light intensity, from the wearer's maximum and resting heart rate), so an easy ride counts too;
     * sitting or a drive stays under it. A minute without a heart rate
     * sample is no minute of a ride, so power save, with a sample every ten minutes, sees none. One minute that
     * misses (a stop at a light, with fewer than [DIP_FLOOR] steps) does not break it if a minute of the ride lies before it. Indoors and outdoors
     * look the same here; the offer is a ride, recorded without GPS.
     */
    fun detectRide(
        steps: List<WearLinkProtocol.StepMinute>,
        heartRate: List<WearLinkProtocol.HeartRateSample>,
        nowMillis: Long,
        ridingBpm: Int,
    ): Detection? {
        val newest = nowMillis - Math.floorMod(nowMillis, MINUTE_MILLIS) - MINUTE_MILLIS
        val stepsBy = steps.filter { it.epochMillis <= newest }.associate { it.epochMillis to it.steps }
        val bpmBy = medianPerMinute(heartRate, newest)
        fun standing(minute: Long) = (stepsBy[minute] ?: 0) < DIP_FLOOR
        fun riding(minute: Long) = (bpmBy[minute] ?: 0) >= ridingBpm && standing(minute)

        val last = (0..MAX_IDLE_MINUTES).map { newest - it * MINUTE_MILLIS }.firstOrNull(::riding) ?: return null
        var first = last
        var minute = last
        while (true) {
            val before = minute - MINUTE_MILLIS
            when {
                riding(before) -> first = before
                // A stop at a light is standing still: the minute that misses has few steps, and a ride lies on both sides of it.
                standing(before) && riding(before - MINUTE_MILLIS) -> Unit
                else -> break
            }
            minute = before
        }
        val minutes = ((last - first) / MINUTE_MILLIS).toInt() + 1
        if (minutes < MIN_MINUTES) return null
        val span = first..last step MINUTE_MILLIS
        val rates = span.filter(::riding).map { bpmBy.getValue(it) }.sorted()
        return Detection(WorkoutSport.BIKING, first, minutes, span.sumOf { stepsBy[it] ?: 0 }, rates[rates.size / 2])
    }
}
