package tech.mmarca.openwatch.devices.fitbit

import kotlin.math.abs

/** What a tracker says of itself. A field it left out is null. */
public data class FitbitDeviceInfo(
    val batteryPercent: Int?,
    val charging: Boolean,
    /** Its firmware, as its build names it or by its numbers. */
    val firmware: String?,
    val productId: Int?,
    /** What its own clock says, in seconds since 1970. */
    val clock: Int? = null,
) {
    /**
     * Whether its clock is wrong by more than a minute at [now], in seconds since 1970. One that was
     * reset has lost it, and only its vendor's app is known to set it. The zone it shows its time in it
     * does not say, so one that missed a journey or summer time is not told from one that is right.
     */
    public fun isClockWrong(now: Long): Boolean = clock != null && abs(clock - now) > CLOCK_SLACK

    /** How its clock stands to [now], in words that tell no time. */
    internal fun clockAgainst(now: Long): String {
        val off = abs((clock ?: return "not told") - now)
        return when {
            off <= CLOCK_SLACK -> "right"
            off <= LONGEST_ZONE && (off + CLOCK_SLACK) % QUARTER <= 2 * CLOCK_SLACK -> "off by a time zone"
            off <= DAY -> "off by less than a day"
            else -> "not set"
        }
    }

    public companion object {
        internal fun parse(payload: ByteArray): FitbitDeviceInfo? {
            val fields = ProtobufFields.read(payload) ?: return null
            val numbers = listOf(SYSTEM_MAJOR, SYSTEM_MINOR, SYSTEM_DEBUG).map { fields.number(it) }
            return FitbitDeviceInfo(
                batteryPercent = fields.number(BATTERY_LEVEL)?.takeIf { it in 0..100 },
                charging = fields.number(ON_CHARGER) ?: 0 != 0,
                firmware = fields.text(GIT_DESCRIBE)?.takeIf { it.isNotBlank() }
                    ?: numbers.takeWhile { it != null }.takeIf { it.size >= 2 }?.joinToString("."),
                productId = fields.number(PRODUCT_ID),
                clock = fields.number(DEVICE_TIME),
            )
        }

        private const val SYSTEM_MAJOR = 3
        private const val SYSTEM_MINOR = 4
        private const val SYSTEM_DEBUG = 5
        private const val ON_CHARGER = 10
        private const val BATTERY_LEVEL = 13
        private const val DEVICE_TIME = 14
        private const val GIT_DESCRIBE = 15
        private const val PRODUCT_ID = 17

        /** In seconds: how far a right clock may be off, and what time zones differ by. */
        private const val CLOCK_SLACK = 60L
        private const val QUARTER = 900L
        private const val LONGEST_ZONE = 14 * 3_600L + CLOCK_SLACK
        private const val DAY = 86_400L
    }
}

/**
 * What a tracker measures now, and what it has counted since its own midnight. A field it left
 * out is null; so is a heart rate no heart has, as while the tracker is off the wrist.
 */
public data class FitbitLiveActivity(
    val stepsToday: Int?,
    val distanceTodayMillimetres: Int?,
    val heartRateBpm: Int?,
    /** All it reckons the body burned, at rest too: it grows by the minute with nobody moving. */
    val caloriesToday: Int? = null,
    /** Whether the tracker stands by [heartRateBpm]. One that does not say is taken at its word. */
    val isHeartRateSure: Boolean = true,
) {
    public companion object {
        internal fun parse(payload: ByteArray): FitbitLiveActivity? {
            val fields = ProtobufFields.read(payload) ?: return null
            return FitbitLiveActivity(
                stepsToday = fields.number(STEPS),
                distanceTodayMillimetres = fields.number(DISTANCE),
                heartRateBpm = fields.number(HEART_RATE)?.takeIf { it in HEART_RATES },
                caloriesToday = fields.number(CALORIES),
                isHeartRateSure = (fields.number(HEART_RATE_CONFIDENCE) ?: SURE) >= SURE,
            )
        }

        private const val STEPS = 2
        private const val DISTANCE = 3
        private const val CALORIES = 4
        private const val HEART_RATE = 7
        private const val HEART_RATE_CONFIDENCE = 8

        /** Of 0 invalid, 1 tentative, 2 good and 3 good with the wearer still. */
        private const val SURE = 2
        private val HEART_RATES = 25..250
    }
}

/** The fields of one protobuf message, flat: every number and text the app reads is at the top level. */
internal class ProtobufFields private constructor(private val numbers: Map<Int, List<Long>>, private val bytes: Map<Int, ByteArray>) {

    /** The number in [field], or null when it is absent or larger than any count is. */
    fun number(field: Int): Int? = numbers[field]?.last()?.takeIf { it in 0..Int.MAX_VALUE }?.toInt()

    /** Every number given for [field], in order. */
    fun numbers(field: Int): List<Long> = numbers[field].orEmpty()

    fun text(field: Int): String? = bytes[field]?.decodeToString()

    companion object {
        private const val VARINT = 0
        private const val FIXED_64 = 1
        private const val BYTES = 2
        private const val FIXED_32 = 5

        /** The fields of [message], or null when it is no protobuf message. A field given twice keeps its last value. */
        fun read(message: ByteArray): ProtobufFields? {
            val numbers = mutableMapOf<Int, MutableList<Long>>()
            val bytes = mutableMapOf<Int, ByteArray>()
            var at = 0

            fun varint(): Long? {
                var value = 0L
                for (shift in 0 until 64 step 7) {
                    if (at >= message.size) return null
                    val next = message.u8(at++)
                    value = value or ((next and 0x7F).toLong() shl shift)
                    if (next and 0x80 == 0) return value
                }
                return null
            }

            while (at < message.size) {
                val key = varint() ?: return null
                val field = (key ushr 3).toInt()
                val size = when ((key and 7).toInt()) {
                    VARINT -> {
                        numbers.getOrPut(field) { mutableListOf() } += varint() ?: return null
                        0
                    }
                    FIXED_64 -> 8
                    BYTES -> varint()?.takeIf { it in 0..message.size - at }?.toInt() ?: return null
                    FIXED_32 -> 4
                    else -> return null
                }
                if (at + size > message.size) return null
                if ((key and 7).toInt() == BYTES) bytes[field] = message.copyOfRange(at, at + size)
                at += size
            }
            return ProtobufFields(numbers, bytes)
        }
    }
}
