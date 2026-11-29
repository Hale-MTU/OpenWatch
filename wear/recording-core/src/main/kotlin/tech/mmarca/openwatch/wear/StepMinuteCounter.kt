package tech.mmarca.openwatch.wear

import java.util.TreeMap
import tech.mmarca.openwatch.wearlink.WearLinkProtocol

/**
 * Turns the step counter's total since boot into steps per clock minute.
 *
 * A difference between two readings at most [TIMED_SPAN_MILLIS] apart is
 * spread over the minutes between them in proportion to time, at once: its
 * minutes are known to a minute or so, and the screens count it live. A
 * longer one tells how many steps, not when: a counter without a buffer
 * reports only when something else wakes the watch, at times hours apart
 * (the OnePlus Watch 2R's). It waits as [pending] until the sleep minutes of
 * its span are stored, and [settle] puts it on the minutes the arm moved in,
 * in proportion to the square of their movement, so the minutes of a walk,
 * where the arm swings all minute, take most of it and a still minute takes
 * none. A minute takes at most [MAX_SPREAD_STEPS_PER_MINUTE] that way.
 *
 * What the movement cannot place (no minute of the span moved, or the moving
 * minutes are full) is spread in proportion to time, but at most over the
 * [MAX_SPREAD_MILLIS] before the newer reading: a gap of days with no
 * movement known (the recorders stopped while another app kept the counter
 * running) would otherwise put steps into every night. Of a longer gap only
 * that window's share is kept, at the gap's average pace; the rest has no
 * known minute and is dropped.
 *
 * Pure, so it is testable off the watch. [StepRecorder] is the Android side.
 */
class StepMinuteCounter(
    /** The last reading on this boot, or null when there is none to diff against. */
    last: Reading?,
    /**
     * The stored minutes a spread may add to, so a restart inside a minute adds to it instead
     * of replacing it: the newest, and with a [pending] difference those of its span.
     */
    stored: List<WearLinkProtocol.StepMinute>,
    /** The difference stored with [last] that was not spread yet. */
    pending: Pending? = null,
) {
    /** A total of the step counter and when it was read. */
    data class Reading(val epochMillis: Long, val total: Long)

    /** Steps counted between two times, waiting for the movement of the minutes between them. */
    data class Pending(val fromMillis: Long, val toMillis: Long, val steps: Long)

    /**
     * What the recorder keeps beside the minutes, written with them: the boot
     * the counter counts on, the last reading and the difference that waits.
     * The text is `boot,total,time`, and `,from,to,steps` while a difference
     * waits; builds before the wait wrote the first three alone.
     */
    data class Stored(val boot: Long, val last: Reading, val pending: Pending?) {
        fun format(): String = buildString {
            append(boot).append(',').append(last.total).append(',').append(last.epochMillis)
            pending?.let { append(',').append(it.fromMillis).append(',').append(it.toMillis).append(',').append(it.steps) }
        }

        companion object {
            /** Null unless [text] is a state [format] wrote. A waiting difference without steps is none. */
            fun parse(text: String?): Stored? {
                val fields = text?.split(',')?.map { it.toLongOrNull() ?: return null } ?: return null
                if (fields.size != 3 && fields.size != 6) return null
                val pending = if (fields.size == 6) {
                    Pending(fields[3], fields[4], fields[5]).takeIf { it.steps > 0 && it.toMillis >= it.fromMillis }
                } else {
                    null
                }
                return Stored(fields[0], Reading(fields[2], fields[1]), pending)
            }
        }
    }

    var last: Reading? = last
        private set

    /** The difference that waits for its minutes' movement, or null when every step counted is spread. */
    var pending: Pending? = pending
        private set

    /** Minute start to its stored count, for the minutes a spread may still add to. */
    private val counts = TreeMap<Long, Int>().apply { for (row in stored) put(row.epochMillis, row.steps) }

    /** Minute start to steps, for the rows changed since the last [drain]. */
    private val changed = TreeMap<Long, Int>()

    /**
     * Takes a reading. The first one, and one below the last, only set the
     * baseline. A time before the last reading or the newest minute counts
     * as that time: a clock set back must not overwrite a stored minute. A
     * difference over more than [TIMED_SPAN_MILLIS] joins [pending].
     */
    fun onTotal(epochMillis: Long, total: Long) {
        val previous = last
        val newest = counts.lastEntry()?.key ?: Long.MIN_VALUE
        val at = maxOf(epochMillis, previous?.epochMillis ?: Long.MIN_VALUE, newest)
        last = Reading(at, total)
        if (previous == null || total <= previous.total) return
        val start = maxOf(previous.epochMillis, newest)
        val steps = total - previous.total
        val waiting = pending
        when {
            at - start <= TIMED_SPAN_MILLIS -> spreadByTime(start, at, steps)
            // The short differences since were spread already; this one widens the span to its reading.
            waiting != null -> pending = Pending(waiting.fromMillis, at, waiting.steps + steps)
            else -> pending = Pending(start, at, steps)
        }
        trim()
    }

    /**
     * Whether [pending] can be spread now: the sleep minutes are stored
     * through the minute of its reading ([movementUpTo], the newest stored
     * minute's start), or [MAX_WAIT_MILLIS] passed since that reading and
     * they will not be.
     */
    fun canSettle(movementUpTo: Long?, nowEpochMillis: Long): Boolean {
        val waiting = pending ?: return false
        if (movementUpTo != null && movementUpTo >= minuteOf(waiting.toMillis)) return true
        return nowEpochMillis - waiting.toMillis >= MAX_WAIT_MILLIS
    }

    /**
     * Spreads [pending] over its minutes by their [movement], the sleep
     * minutes stored over its span (rows outside it are ignored), and returns
     * how many of its steps the movement placed. The rest is spread in
     * proportion to time.
     */
    fun settle(movement: List<WearLinkProtocol.SleepMinute>): Long {
        val waiting = pending ?: return 0L
        pending = null
        val left = spreadByMovement(waiting.fromMillis, waiting.toMillis, waiting.steps, movement)
        if (left > 0L) spreadByTime(waiting.fromMillis, waiting.toMillis, left)
        trim()
        return waiting.steps - left
    }

    /** The rows changed since the last call, oldest first. */
    fun drain(): List<WearLinkProtocol.StepMinute> =
        changed.map { (start, steps) -> WearLinkProtocol.StepMinute(start, steps) }.also { changed.clear() }

    /**
     * Gives the minutes of the span that moved their share, by the square of
     * the movement and the part of the minute inside the span. A minute off
     * the wrist or on the charger takes none, and a minute whose share passes
     * its room is filled and the rest shared again. Returns what is left.
     */
    private fun spreadByMovement(from: Long, to: Long, steps: Long, movement: List<WearLinkProtocol.SleepMinute>): Long {
        val weights = TreeMap<Long, Double>()
        for (row in movement) {
            val minute = row.epochMillis
            if (row.movement10 <= 0 || row.hasFlag(WearLinkProtocol.FLAG_OFF_BODY) || row.hasFlag(WearLinkProtocol.FLAG_CHARGING)) continue
            val inside = minOf(minute + MINUTE_MILLIS, to) - maxOf(minute, from)
            if (inside <= 0L) continue
            weights[minute] = row.movement10.toDouble() * row.movement10 * inside
        }
        var left = steps
        val open = weights.keys.filterTo(ArrayList()) { roomOf(it) > 0 }
        while (left > 0L && open.isNotEmpty()) {
            val sum = open.sumOf { weights.getValue(it) }
            val full = open.filter { left * weights.getValue(it) / sum >= roomOf(it) }
            if (full.isEmpty()) {
                // Rounded on the running sum, so the parts add up to what is left.
                var running = 0.0
                var given = 0L
                for (minute in open) {
                    running += weights.getValue(minute)
                    val upTo = Math.round(left * running / sum)
                    add(minute, upTo - given)
                    given = upTo
                }
                return 0L
            }
            for (minute in full) {
                val room = roomOf(minute).toLong()
                add(minute, room)
                left -= room
            }
            open.removeAll(full.toSet())
        }
        return left
    }

    private fun roomOf(minute: Long): Int = MAX_SPREAD_STEPS_PER_MINUTE - (counts[minute] ?: 0)

    private fun spreadByTime(start: Long, to: Long, total: Long) {
        if (to - start <= 0L) {
            add(minuteOf(to), total)
            return
        }
        val from = maxOf(start, to - MAX_SPREAD_MILLIS)
        val span = to - from
        val steps = total * span / (to - start)
        // Rounded on the running sum, so the parts add up to [steps].
        var given = 0L
        var minute = minuteOf(from)
        while (minute <= to) {
            val covered = minOf(minute + MINUTE_MILLIS, to) - from
            val upTo = steps * covered / span
            if (upTo > given) add(minute, upTo - given)
            given = upTo
            minute += MINUTE_MILLIS
        }
    }

    /** More than a sprint in one minute is not possible; the excess has no known minute and is dropped. */
    private fun add(minute: Long, steps: Long) {
        if (steps <= 0L) return
        val total = ((counts[minute] ?: 0) + steps).coerceAtMost(WearLinkProtocol.MAX_STEPS_PER_MINUTE.toLong()).toInt()
        counts[minute] = total
        changed[minute] = total
    }

    /** Forgets the counts no spread can add to any more: those before [pending]'s first minute, else all but the newest. */
    private fun trim() {
        val keepFrom = pending?.let { minuteOf(it.fromMillis) } ?: counts.lastEntry()?.key ?: return
        counts.headMap(keepFrom).clear()
    }

    private fun minuteOf(epochMillis: Long): Long = epochMillis - Math.floorMod(epochMillis, MINUTE_MILLIS)

    companion object {
        private const val MINUTE_MILLIS = 60_000L

        /** The widest window a difference is spread over by time. App heuristic, no published source. */
        const val MAX_SPREAD_MILLIS = 60 * MINUTE_MILLIS

        /**
         * The longest gap between two readings that is spread by time at once: its minutes are
         * known to a minute or so. A batched counter's readings and the live ones are this close.
         */
        const val TIMED_SPAN_MILLIS = 2 * MINUTE_MILLIS

        /**
         * How long a difference waits for the sleep minutes of its span. They are stored 90
         * seconds after a minute starts (`MinuteAggregator`), so this is a recorder that stopped.
         */
        const val MAX_WAIT_MILLIS = 10 * MINUTE_MILLIS

        /** A fast runner's cadence: a spread by movement puts no more into a minute. App heuristic, no published source. */
        const val MAX_SPREAD_STEPS_PER_MINUTE = 200
    }
}
