package tech.mmarca.openwatch.devices.fitbit

import java.io.ByteArrayOutputStream

/**
 * One CoAP message (RFC 7252): a request for a [path], or what answers one with the same [token].
 * Of its options only the path is kept, and which part of a long content it carries (RFC 7959):
 * [sent], of what a request writes, or [asked], of what an answer holds.
 */
internal class Coap(
    val type: Int,
    val code: Int,
    val id: Int,
    val token: ByteArray,
    val path: String,
    val payload: ByteArray = ByteArray(0),
    val sent: Block? = null,
    val asked: Block? = null,
) {

    /** The part of a content that begins [offset] bytes in, of [size] bytes unless it is the last; [more] follow it. */
    data class Block(val offset: Int, val size: Int, val more: Boolean) {

        val option: ByteArray get() {
            val value = ((offset / size) shl 4) or (if (more) MORE else 0) or (size.countTrailingZeroBits() - SMALLEST)
            return bigEndian(value.toLong(), if (value > 0xFFFF) 3 else if (value > 0xFF) 2 else 1)
        }

        companion object {
            const val LARGEST = 1_024

            /** The sizes are powers of two, from 16, told by how many steps up. */
            private const val SMALLEST = 4
            private const val MORE = 8

            /** The block an option's [value] names, or null for one that names none. */
            fun of(value: ByteArray): Block? {
                if (value.size > 3) return null
                val number = value.fold(0) { sum, byte -> (sum shl 8) or (byte.toInt() and 0xFF) }
                val size = 1 shl ((number and 7) + SMALLEST)
                return if (size > LARGEST) null else Block((number shr 4) * size, size, number and MORE != 0)
            }
        }
    }

    /** A response, by its code's class; neither a request nor an empty message. */
    val isResponse: Boolean get() = code shr 5 != 0

    val isSuccess: Boolean get() = code shr 5 == 2

    /** The code as it is written: `2.05`. */
    val codeName: String get() = "${code shr 5}.${(code and 0x1F).toString().padStart(2, '0')}"

    /** Why the tracker refused, as a refusal's content names it: whose error it is, its number, and its text, if it has one. */
    val reason: String? get() {
        if (isSuccess) return null
        val fields = ProtobufFields.read(payload) ?: return null
        // Signed numbers are written zigzag: 0, -1, 1, -2.
        val number = fields.number(ERROR_NUMBER)?.let { (it ushr 1) xor -(it and 1) }
        return listOfNotNull(fields.text(ERROR_SPACE), number, fields.text(ERROR_TEXT)).joinToString(" ")
            .filter { it in ' '..'~' }.take(REASON_SIZE).ifBlank { null }
    }

    fun encode(): ByteArray {
        val out = ByteArrayOutputStream()
        out.write((VERSION shl 6) or (type shl 4) or token.size)
        out.write(code)
        out.write(u16Bytes(id))
        out.write(token)
        path.split('/').filter { it.isNotEmpty() }.forEachIndexed { index, segment ->
            val value = segment.encodeToByteArray()
            require(value.size < EXTENDED_BYTE + 256) { "a path segment is short" }
            // An option is numbered from the one before it: the path's first segment, then no further.
            val step = if (index == 0) URI_PATH else 0
            out.write((step shl 4) or minOf(value.size, EXTENDED_BYTE))
            if (value.size >= EXTENDED_BYTE) out.write(value.size - EXTENDED_BYTE)
            out.write(value)
        }
        var option = URI_PATH
        for ((number, block) in listOf(BLOCK_ASKED to asked, BLOCK_SENT to sent)) {
            val value = block?.option ?: continue
            val step = number - option
            if (step < EXTENDED_BYTE) {
                out.write((step shl 4) or value.size)
            } else {
                out.write((EXTENDED_BYTE shl 4) or value.size)
                out.write(step - EXTENDED_BYTE)
            }
            out.write(value)
            option = number
        }
        if (payload.isNotEmpty()) {
            out.write(PAYLOAD)
            out.write(payload)
        }
        return out.toByteArray()
    }

    companion object {
        const val CONFIRMABLE = 0
        const val ACKNOWLEDGEMENT = 2
        const val EMPTY = 0
        const val GET = 1
        const val POST = 2
        const val PUT = 3

        /** 2.31, Continue: a part was taken, and the next is wanted. */
        const val CONTINUE = 0x5F

        /** 2.04, Changed: a POST was taken. */
        const val CHANGED = 0x44

        /** The fields of a refusal's content. */
        private const val ERROR_SPACE = 1
        private const val ERROR_NUMBER = 2
        private const val ERROR_TEXT = 3
        private const val REASON_SIZE = 80

        private const val VERSION = 1
        private const val URI_PATH = 11
        private const val BLOCK_ASKED = 23
        private const val BLOCK_SENT = 27
        private const val PAYLOAD = 0xFF
        private const val EXTENDED_BYTE = 13
        private const val EXTENDED_SHORT = 14
        private const val HEADER = 4

        /** The message in [bytes], or null for what is not one. */
        fun parse(bytes: ByteArray): Coap? {
            if (bytes.size < HEADER || bytes.u8(0) shr 6 != VERSION) return null
            var at = HEADER + (bytes.u8(0) and 0x0F)
            if (at > bytes.size || at > HEADER + 8) return null
            val token = bytes.copyOfRange(HEADER, at)
            val path = StringBuilder()
            var option = 0
            var sent: Block? = null
            var asked: Block? = null

            /** A number that [nibble] holds, or says how to read: null when it is cut short or reserved. */
            fun extended(nibble: Int): Int? = when {
                nibble < EXTENDED_BYTE -> nibble
                nibble == EXTENDED_BYTE && at < bytes.size -> EXTENDED_BYTE + bytes.u8(at++)
                nibble == EXTENDED_SHORT && at + 2 <= bytes.size -> 269 + bytes.u16(at).also { at += 2 }
                else -> null
            }

            while (at < bytes.size && bytes.u8(at) != PAYLOAD) {
                val header = bytes.u8(at++)
                option += extended(header shr 4) ?: return null
                val size = extended(header and 0x0F) ?: return null
                if (at + size > bytes.size) return null
                when (option) {
                    URI_PATH -> path.append('/').append(bytes.decodeToString(at, at + size))
                    BLOCK_ASKED -> asked = Block.of(bytes.copyOfRange(at, at + size)) ?: return null
                    BLOCK_SENT -> sent = Block.of(bytes.copyOfRange(at, at + size)) ?: return null
                }
                at += size
            }
            return Coap(
                type = (bytes.u8(0) shr 4) and 3,
                code = bytes.u8(1),
                id = bytes.u16(2),
                token = token,
                path = path.toString(),
                payload = if (at < bytes.size) bytes.copyOfRange(at + 1, bytes.size) else ByteArray(0),
                sent = sent,
                asked = asked,
            )
        }
    }
}
