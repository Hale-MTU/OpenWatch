package tech.mmarca.openwatch.devices.fitbit

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * What the wearer did with a notification on the tracker. The phone writes it as the notification
 * is sent, one for each button, and the tracker hands back the one that was pressed, unread.
 */
public data class FitbitAnswer(
    /** The record it was on. */
    val record: Int,
    val does: Does,
    /** For [Does.ACT], which of the notification's actions. */
    val action: Int = 0,
    /** For an action that takes a text, that. */
    val text: String? = null,
) {
    /** As its vendor's app numbers them. */
    public enum class Does(internal val number: Int) { CLEAR(1), ACT(2), ANSWER_CALL(3), DECLINE_CALL(4) }

    internal fun encode(): ByteArray {
        val said = text.orEmpty().encodeToByteArray()
        return ByteBuffer.allocate(SIZE + said.size).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(record).putLong(action.toLong()).putInt(does.number).put(said).array()
    }

    internal companion object {
        /** All but the text. */
        private const val SIZE = 16

        /** How far into a post it is looked for. Seen on no tracker yet: it may come in a wrapping. */
        private const val DEEPEST = 16

        /** The answer in what a tracker posts, or null where there is none. */
        fun parse(payload: ByteArray): FitbitAnswer? = (0..minOf(DEEPEST, payload.size - SIZE)).firstNotNullOfOrNull { at ->
            val read = ByteBuffer.wrap(payload, at, payload.size - at).order(ByteOrder.LITTLE_ENDIAN)
            val record = read.getInt()
            val action = read.getLong()
            val number = read.getInt()
            val does = Does.entries.firstOrNull { it.number == number }
            if (does == null || !FitbitRecordIds.isOne(record) || action !in 0..MOST_ACTIONS) return@firstNotNullOfOrNull null
            FitbitAnswer(record, does, action.toInt(), payload.decodeToString(at + SIZE).ifEmpty { null })
        }

        /** Android's own limit is far under it. */
        private const val MOST_ACTIONS = 100L
    }
}
