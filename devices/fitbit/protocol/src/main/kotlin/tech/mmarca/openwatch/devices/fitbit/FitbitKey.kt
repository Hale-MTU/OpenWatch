package tech.mmarca.openwatch.devices.fitbit

/**
 * A tracker's mobile-data key: the secret its vendor's app and the tracker share since the tracker
 * was set up, which opens a session with it. The tracker never hands it over; the wearer brings it.
 *
 * [id] is the key's number, eight hexadecimal digits: the tracker names its key by it at the start
 * of every session.
 */
public class FitbitKey(id: String, public val secret: ByteArray) {

    public val id: String = id.uppercase()

    init {
        require(this.id.length == ID_LENGTH && this.id.all { it in HEX }) { "a key's number is $ID_LENGTH hexadecimal digits" }
        require(secret.size == SECRET_SIZE) { "a key is $SECRET_SIZE bytes" }
    }

    /** The key as text, in the form [parse] reads: a secret, never to be logged. */
    public fun encode(): String = "$IDENTITY_PREFIX${id}-$NO_EXPIRY:${secret.toHexString()}"

    /** Its number alone, so a key that ends up in a message does not take its secret there. */
    override fun toString(): String = "FitbitKey($id)"

    public companion object {
        public const val SECRET_SIZE: Int = 16
        private const val ID_LENGTH = 8
        private const val HEX = "0123456789ABCDEF"
        private const val IDENTITY_PREFIX = "MD-"

        /** What follows a key's number in an identity. It plays no part in finding the key. */
        private const val NO_EXPIRY = "00000000"

        /** `MD-<number>-<expiry>:<key>`; the prefix and the expiry may be left out, and `=`, a comma or a space may stand for the colon. */
        private val Entry = Regex(
            """(?<![0-9a-z-])(?:MD-)?([0-9A-F]{8})(?:-[0-9A-F]{8})?\s*[:=,\s]\s*(?:0x)?([0-9A-F]{32})(?![0-9A-F])""",
            RegexOption.IGNORE_CASE,
        )

        private val Identity = Regex("""MD-([0-9A-F]{8})-[0-9A-F]{8}""", RegexOption.IGNORE_CASE)

        /**
         * Every key written in [text], in order: one, or the several an account's trackers have,
         * one after another with whatever stands between them. Empty when it holds none.
         */
        public fun parse(text: String): List<FitbitKey> =
            Entry.findAll(text).map { FitbitKey(it.groupValues[1], it.groupValues[2].hexToByteArray()) }.toList()

        /** The number of the key [identity] names, or null for an identity that is no mobile-data key's. */
        internal fun idOf(identity: String): String? = Identity.matchEntire(identity)?.groupValues?.get(1)?.uppercase()
    }
}
