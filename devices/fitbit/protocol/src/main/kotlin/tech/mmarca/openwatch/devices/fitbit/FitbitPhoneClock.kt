package tech.mmarca.openwatch.devices.fitbit

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.Instant
import java.time.ZoneId
import kotlin.math.abs

/**
 * The phone's time as Bluetooth's own Current Time Service tells it, for a tracker that sets its
 * clock by its phone. The vendor's app names no such thing but a flag, so whether a tracker reads
 * it is for its log to show.
 *
 * It notices too when the phone's time is changed under it ([moved]): Android tells no app that
 * summer time began.
 */
public class FitbitPhoneClock(
    private val sinceStart: () -> Long,
    private val zone: () -> ZoneId = ZoneId::systemDefault,
    private val now: () -> Instant = Instant::now,
) {
    private var offset = offsets()
    private var began = now().toEpochMilli() - sinceStart()

    /** The local time, in ten bytes, with why it is told ([moved]'s answer, 0 for a tracker that asked). */
    public fun time(why: Int = 0): ByteArray {
        val at = now().atZone(zone())
        return ByteBuffer.allocate(TIME_SIZE).order(ByteOrder.LITTLE_ENDIAN)
            .putShort(at.year.toShort())
            .put(at.monthValue.toByte()).put(at.dayOfMonth.toByte())
            .put(at.hour.toByte()).put(at.minute.toByte()).put(at.second.toByte())
            .put(at.dayOfWeek.value.toByte())
            .put((at.nano * PARTS / NANOS).toByte())
            .put(why.toByte())
            .array()
    }

    /** The time zone and what summer time adds to it, in quarters of an hour, a byte each. */
    public fun timeZone(): ByteArray = offsets().let { (standard, summer) -> byteArrayOf(standard.toByte(), summer.toByte()) }

    /** Why the phone's time is not what it was running to when this was asked last, as the service numbers it; 0 when it is. */
    @Synchronized
    public fun moved(): Int {
        val (standard, summer) = offset
        val beganNow = now().toEpochMilli() - sinceStart()
        var why = 0
        if (abs(beganNow - began) > SLACK) why = why or SET
        offset = offsets()
        began = beganNow
        if (offset.first != standard) why = why or OTHER_ZONE
        if (offset.second != summer) why = why or SUMMER_TIME
        return why
    }

    private fun offsets(): Pair<Int, Int> {
        val rules = zone().rules
        val at = now()
        val whole = rules.getOffset(at).totalSeconds / QUARTER
        val summer = (rules.getDaylightSavings(at).seconds / QUARTER).toInt()
        // The service knows half an hour, one and two of summer time; any other goes with the zone.
        return if (summer in SUMMERS) whole - summer to summer else whole to 0
    }

    private companion object {
        const val TIME_SIZE = 10
        const val PARTS = 256L
        const val NANOS = 1_000_000_000L
        const val QUARTER = 900
        val SUMMERS = setOf(0, 2, 4, 8)

        /** In milliseconds: the network puts the phone's clock right by less, again and again. */
        const val SLACK = 2_000L

        const val SET = 1
        const val OTHER_ZONE = 4
        const val SUMMER_TIME = 8
    }
}
