package tech.mmarca.openwatch.wear

import java.time.Instant
import java.time.ZoneId
import tech.mmarca.openwatch.wearlink.WearLinkProtocol

/**
 * Whether the wearer has sat long enough to be reminded to move: the last [SITTING_MINUTES] closed
 * minutes each have a minute row of the watch ([WearLinkProtocol.SleepMinute]) that was worn and off
 * the charger, and fewer than [ACTIVE_STEPS] steps; the newest of them lies by day
 * ([DAY_START_HOUR] to [DAY_END_HOUR], local time); and no reminder fell inside them, so a wearer who
 * stays seated is reminded again only after as long once more. A minute without its row is not
 * proof of sitting: the reminder waits. A few steps to the printer, under [ACTIVE_STEPS] a minute, do
 * not count as moving; a minute of walking does, and starts the count again.
 *
 * App heuristic: the fifty minutes and the hours are those Samsung's own inactivity alert uses on a
 * Galaxy Watch; that alert's sensor is Samsung's alone. The reading is of rows the watch keeps
 * anyway, so it costs no sensor and no wake-up. Pure.
 */
object MoveReminder {

    const val SITTING_MINUTES = 50
    const val ACTIVE_STEPS = 30
    const val DAY_START_HOUR = 8
    const val DAY_END_HOUR = 21

    private const val MINUTE_MILLIS = 60_000L

    /** True when a reminder is due at [nowMillis]; [lastRemindedMillis] is the last one's time, 0 for none. */
    fun due(
        minutes: List<WearLinkProtocol.SleepMinute>,
        steps: List<WearLinkProtocol.StepMinute>,
        nowMillis: Long,
        lastRemindedMillis: Long,
        zone: ZoneId = ZoneId.systemDefault(),
    ): Boolean {
        val newest = nowMillis - Math.floorMod(nowMillis, MINUTE_MILLIS) - MINUTE_MILLIS
        val first = newest - (SITTING_MINUTES - 1) * MINUTE_MILLIS
        // A reminder comes while the minute after the run is open: that minute may start the next run.
        if (lastRemindedMillis >= first + MINUTE_MILLIS) return false
        val hour = Instant.ofEpochMilli(newest).atZone(zone).hour
        if (hour !in DAY_START_HOUR until DAY_END_HOUR) return false
        val rows = minutes.associateBy { it.epochMillis }
        val stepsBy = steps.groupBy { it.epochMillis - Math.floorMod(it.epochMillis, MINUTE_MILLIS) }
            .mapValues { (_, list) -> list.sumOf { it.steps } }
        return (0 until SITTING_MINUTES).all { i ->
            val minute = first + i * MINUTE_MILLIS
            val row = rows[minute] ?: return@all false
            val worn = !row.hasFlag(WearLinkProtocol.FLAG_OFF_BODY) && !row.hasFlag(WearLinkProtocol.FLAG_CHARGING)
            worn && (stepsBy[minute] ?: 0) < ACTIVE_STEPS
        }
    }
}
