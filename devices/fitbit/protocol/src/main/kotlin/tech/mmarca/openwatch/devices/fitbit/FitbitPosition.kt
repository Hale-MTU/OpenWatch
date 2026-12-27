package tech.mmarca.openwatch.devices.fitbit

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** What the phone says of where it is, to a tracker whose workout uses the phone's GPS. */
public sealed interface FitbitPosition {

    /** The phone's position, found at [timeMillis]; metres where it is known how high and how sure. */
    public class At(
        public val timeMillis: Long,
        public val latitude: Double,
        public val longitude: Double,
        public val altitude: Double? = null,
        public val accuracy: Float? = null,
    ) : FitbitPosition {

        /**
         * About where the phone is, for the tracker's own GPS to begin its search from: to a
         * hundredth of a degree, about a kilometre, which is all it takes. The height is there even
         * when it is not known, as zero, as the vendor's app has it: a Charge 6 refused one without.
         */
        internal fun encodeHint(): ByteArray = protobuf {
            message(HINT_POINT) {
                fixed32(POINT_LATITUDE, rounded(latitude))
                fixed32(POINT_LONGITUDE, rounded(longitude))
                number(POINT_ERROR, maxOf(accuracy ?: 0f, ROUNDED_METRES).toLong())
                fixed32(POINT_ALTITUDE, (altitude ?: 0.0).toFloat().toRawBits())
                number(POINT_TIME, timeMillis / 1_000)
            }
        }
    }

    /** None is found yet. */
    public data object NotFound : FitbitPosition

    /** The phone's location is switched off. */
    public data object SwitchedOff : FitbitPosition

    /** The app may not read the phone's location. */
    public data object NotPermitted : FitbitPosition

    /**
     * It as the tracker reads it, 20 bytes, little endian: the two degrees in ten-millionths, the
     * accuracy and the altitude in centimetres, the altitude in three bytes, the time in hundredths
     * of a second, its last three bytes, how the phone's location stands, and a one. An app that may
     * not read the location answers with nothing.
     */
    public fun encode(): ByteArray {
        if (this is NotPermitted) return ByteArray(0)
        val at = this as? At
        return ByteBuffer.allocate(SIZE).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(((at?.latitude ?: 0.0) * DEGREE).toInt())
            .putInt(((at?.longitude ?: 0.0) * DEGREE).toInt())
            .putInt(((at?.accuracy ?: 0f) * CENTIMETRES).toInt())
            .putThree(((at?.altitude ?: 0.0) * CENTIMETRES).toLong())
            .putThree((at?.timeMillis ?: 0) / 10)
            .put(if (this is SwitchedOff) LOCATION_OFF else 0)
            .put(1)
            .array()
    }

    private companion object {
        const val SIZE = 20
        const val DEGREE = 1e7
        const val CENTIMETRES = 100
        const val LOCATION_OFF: Byte = 2

        const val HINT_POINT = 1
        const val POINT_LATITUDE = 1
        const val POINT_LONGITUDE = 2
        const val POINT_ERROR = 3
        const val POINT_ALTITUDE = 4
        const val POINT_TIME = 5
        const val ROUNDED_METRES = 1_000f

        fun rounded(degrees: Double): Int = (Math.round(degrees * 100) / 100f).toRawBits()

        fun ByteBuffer.putThree(value: Long): ByteBuffer = apply { repeat(3) { put((value shr (8 * it)).toByte()) } }
    }
}
