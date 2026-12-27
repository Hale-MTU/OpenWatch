package tech.mmarca.openwatch.devices.fitbit

/** What a tracker says happened, as it posts it: a number whose bytes spell four letters. */
public enum class FitbitEvent(private val code: Long) {
    /** `wrs+`: it was put on. */
    ON_WRIST(0x7772732B),

    /** `wrs-`: it was taken off. */
    OFF_WRIST(0x7772732D),

    /** `cgps`: it would have the phone's position, for a workout. */
    POSITION_WANTED(0x63677073),

    /** `bsnc`: it has something for its vendor's servers. */
    SYNC_WANTED(0x62736E63),

    /** `aofl`: it has a file to hand over, which its vendor's app then fetches. For the log alone, as the two below. */
    FILE_WAITING(0x616F666C),

    /** `ping`. */
    PING(0x70696E67),

    /** `rset`: its vendor's app then brings the tracker's sync settings up to date. */
    RESET(0x72736574),
    ;

    internal companion object {
        private const val EVENTS = 1

        /** Those of a post that this app knows, in its order. One that is no list of events has none. */
        fun parse(payload: ByteArray): List<FitbitEvent> =
            ProtobufFields.read(payload)?.numbers(EVENTS).orEmpty().mapNotNull { code -> entries.firstOrNull { it.code == code } }
    }
}
