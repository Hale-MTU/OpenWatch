package tech.mmarca.openwatch.devices.fitbit

import java.time.Duration
import java.time.Instant
import java.time.ZoneId

/** What a tracker had counted since its midnight, as read [at]. */
data class FitbitCounters(val at: Instant, val steps: Int, val distanceMillimetres: Int?)

/** What was walked between two readings. */
data class FitbitWalked(val from: Instant, val to: Instant, val steps: Int, val distanceMillimetres: Int?)

/**
 * What the tracker counted between [last], the reading before, and [now].
 *
 * A tracker says only what it counted since midnight, and starts again from zero there. So a count
 * is the difference from the reading before; or, once it started again, all of it, since midnight
 * or the reading before, whichever is later. What was counted between a day's last reading and its
 * midnight is gone with that day's count.
 *
 * It started again when it is lower than before. A higher one may have too, when a midnight came
 * between; but the tracker keeps midnight by its own clock, which nobody sets right once its
 * vendor's app is gone, so for [MIDNIGHT_SLACK] after the phone's midnight a higher count is taken
 * for the same one going on. Null when there is nothing to tell: a first reading in that time, or
 * one dated before the last.
 */
fun walkedSince(last: FitbitCounters?, now: FitbitCounters, zone: ZoneId): FitbitWalked? {
    val midnight = now.at.atZone(zone).toLocalDate().atStartOfDay(zone).toInstant()
    val midnightIsPast = now.at >= midnight + MIDNIGHT_SLACK
    if (last == null) return if (midnightIsPast) all(midnight, now) else null
    if (last.at >= now.at) return null
    val lower = now.steps < last.steps ||
        (now.distanceMillimetres != null && last.distanceMillimetres != null && now.distanceMillimetres < last.distanceMillimetres)
    if (lower || (last.at < midnight && midnightIsPast)) return all(maxOf(last.at, midnight), now)
    val distance = if (now.distanceMillimetres != null && last.distanceMillimetres != null) now.distanceMillimetres - last.distanceMillimetres else null
    return FitbitWalked(last.at, now.at, now.steps - last.steps, distance)
}

private fun all(from: Instant, now: FitbitCounters) = FitbitWalked(from, now.at, now.steps, now.distanceMillimetres)

/** How far the tracker's midnight may be behind the phone's: more than a summer time's change, less than a night. */
private val MIDNIGHT_SLACK: Duration = Duration.ofHours(3)
