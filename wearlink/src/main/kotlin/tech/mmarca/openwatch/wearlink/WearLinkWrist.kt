package tech.mmarca.openwatch.wearlink

import java.util.Base64

/**
 * The wrist's way back: what the wearer did on one of the phone's notifications, carried from the
 * watch to the phone on a connection of the watch's own. The phone listens on
 * [WearLinkProtocol.PHONE_SERVICE_UUID] while it relays notifications to a Wear OS watch, and says
 * so in its hello ([WearLinkProtocol.CAP_WRIST_ACTIONS], `nb`); only for such a phone does the watch
 * offer a notification's actions and tell it of a dismissal. Same framing as the link: UTF-8 lines
 * of at most [WearLinkProtocol.MAX_LINE_LENGTH] bytes, one request a line.
 *
 * The watch speaks first, with the link's hello (`HELLO <version> <caps> <token> <name...>`,
 * [WearLinkProtocol.formatHello]) and the token the phone presents to it, which the watch keeps
 * since it allowed the phone. The phone answers:
 * - `OK <version>`: the hello came from a bonded device that is a Wear OS watch the phone has
 *   registered, enabled and switched on for notifications, with the token the phone holds for it
 *   (compared in constant time). `<version>` is the highest both speak; requests follow.
 * - `UNAUTHORIZED`: anything else, whatever the reason, and the phone closes.
 * - `VERSION <min> <max>`, `ERROR bad_hello`, `ERROR busy`: as on the link.
 *
 * Requests, each answered `END 0 0` once done, `ERROR gone` when the phone no longer has the
 * notification or never relayed it to this watch, and `ERROR bad_request` for anything else:
 * - `NT_DISMISS <id>`: the wearer swiped the notification away; the phone clears its own.
 * - `NT_ACT <id> <index>`: the wearer tapped the action the phone sent under `<index>`
 *   ([RelayedAction]). A reply's index is refused here: a reply carries text.
 * - `NT_REPLY <id> <index> <seq> <last> <chunk>`: the wearer's reply to the reply action
 *   `<index>`: the text's UTF-8 in base64url without padding, at most [MAX_REPLY] characters, over
 *   as many lines as it takes ([CHUNK_LENGTH] characters a line), numbered from 0. A line before the
 *   last is answered `END 0 0` once taken; on the last the phone puts the text together and fires
 *   the action, and the answer is the action's.
 *
 * The watch sends one request a connection and closes once it has the answer. Nothing is written
 * down on either side: a reply's text lives in memory until the posting app has it.
 */
object WearLinkWrist {

    const val DISMISS: String = "NT_DISMISS"
    const val ACT: String = "NT_ACT"
    const val REPLY: String = "NT_REPLY"

    /** The longest reply sent, in characters (code points). */
    const val MAX_REPLY: Int = 500

    /** The base64url characters a reply line carries: 300 bytes of text. */
    const val CHUNK_LENGTH: Int = 400

    /** The most lines one reply may take: 500 four-byte characters are 2667 base64url characters, seven lines. */
    const val MAX_REPLY_LINES: Int = 8

    /** The base64url characters a reply may hold at most. */
    private const val MAX_REPLY_ENCODED = (MAX_REPLY * 4 + 2) / 3 * 4
    private const val MAX_CHUNK_LENGTH = 460

    /** What the wearer did, as the watch sends it. */
    sealed class Request {
        abstract val id: Int

        data class Dismiss(override val id: Int) : Request()
        data class Act(override val id: Int, val index: Int) : Request()
        data class Reply(override val id: Int, val index: Int, val text: String) : Request()
    }

    /** One request line, as the phone reads it. */
    sealed class Line {
        data class Dismiss(val id: Int) : Line()
        data class Act(val id: Int, val index: Int) : Line()
        data class ReplyPart(val id: Int, val index: Int, val seq: Int, val last: Boolean, val chunk: String) : Line()
    }

    /** What the phone made of a request: `END 0 0`, `ERROR gone` or `ERROR bad_request`. */
    enum class Result { DONE, GONE, BAD_REQUEST }

    /** The phone's answer to the watch's hello. */
    sealed class HelloReply {
        data class Ok(val version: Int) : HelloReply()
        data object Unauthorized : HelloReply()
        data class VersionMismatch(val min: Int, val max: Int) : HelloReply()
        data class Error(val code: WearLinkProtocol.ErrorCode) : HelloReply()
    }

    /** The lines [request] goes as, in order: one, or a reply's chunks. A reply is clipped to [MAX_REPLY] characters. */
    fun lines(request: Request): List<String> = when (request) {
        is Request.Dismiss -> listOf("$DISMISS ${request.id}")
        is Request.Act -> listOf("$ACT ${request.id} ${request.index}")
        is Request.Reply -> {
            val chunks = encode(WearLinkNotifications.clip(request.text, MAX_REPLY)).chunked(CHUNK_LENGTH).ifEmpty { listOf("") }
            chunks.mapIndexed { seq, chunk -> "$REPLY ${request.id} ${request.index} $seq ${if (seq == chunks.lastIndex) 1 else 0} $chunk" }
        }
    }

    /** Null unless [line] is a well-formed request line. */
    fun parse(line: String): Line? {
        val fields = line.trim().split(' ').filter { it.isNotEmpty() }
        if (fields.isEmpty()) return null
        return when (fields[0]) {
            DISMISS -> if (fields.size == 2) parseId(fields[1])?.let(Line::Dismiss) else null
            ACT -> {
                if (fields.size != 3) return null
                Line.Act(parseId(fields[1]) ?: return null, parseIndex(fields[2]) ?: return null)
            }
            REPLY -> {
                if (fields.size != 6) return null
                val seq = fields[3].toIntOrNull()?.takeIf { it in 0 until MAX_REPLY_LINES } ?: return null
                val last = when (fields[4]) {
                    "0" -> false
                    "1" -> true
                    else -> return null
                }
                val chunk = fields[5].takeIf { it.length <= MAX_CHUNK_LENGTH && it.all(::isBase64Url) } ?: return null
                Line.ReplyPart(parseId(fields[1]) ?: return null, parseIndex(fields[2]) ?: return null, seq, last, chunk)
            }
            else -> null
        }
    }

    fun formatResult(result: Result): String = when (result) {
        Result.DONE -> WearLinkProtocol.formatEnd(0, false)
        Result.GONE -> WearLinkProtocol.formatError(WearLinkProtocol.ErrorCode.GONE)
        Result.BAD_REQUEST -> WearLinkProtocol.formatError(WearLinkProtocol.ErrorCode.BAD_REQUEST)
    }

    /** Null unless [line] is `END`, `ERROR gone` or `ERROR bad_request`. */
    fun parseResult(line: String): Result? {
        if (WearLinkProtocol.parseEnd(line) != null) return Result.DONE
        return when ((WearLinkProtocol.parseHelloReply(line) as? WearLinkProtocol.HelloReply.Error)?.code) {
            WearLinkProtocol.ErrorCode.GONE -> Result.GONE
            WearLinkProtocol.ErrorCode.BAD_REQUEST -> Result.BAD_REQUEST
            else -> null
        }
    }

    fun formatHelloReply(reply: HelloReply): String = when (reply) {
        is HelloReply.Ok -> "${WearLinkProtocol.OK} ${reply.version}"
        HelloReply.Unauthorized -> WearLinkProtocol.UNAUTHORIZED
        is HelloReply.VersionMismatch -> "${WearLinkProtocol.VERSION_WORD} ${reply.min} ${reply.max}"
        is HelloReply.Error -> WearLinkProtocol.formatError(reply.code)
    }

    /** Null unless [line] is one of the phone's answers to a hello. */
    fun parseHelloReply(line: String): HelloReply? {
        val fields = line.trim().split(' ').filter { it.isNotEmpty() }
        return when (fields.firstOrNull()) {
            WearLinkProtocol.OK -> fields.takeIf { it.size == 2 }?.get(1)?.toIntOrNull()?.takeIf { it >= 1 }?.let(HelloReply::Ok)
            WearLinkProtocol.UNAUTHORIZED -> HelloReply.Unauthorized.takeIf { fields.size == 1 }
            WearLinkProtocol.VERSION_WORD -> {
                if (fields.size != 3) return null
                val min = fields[1].toIntOrNull() ?: return null
                val max = fields[2].toIntOrNull() ?: return null
                if (min < 1 || max < min) null else HelloReply.VersionMismatch(min, max)
            }
            WearLinkProtocol.ERROR -> fields.takeIf { it.size == 2 }?.let { WearLinkProtocol.ErrorCode.fromWord(it[1]) }?.let(HelloReply::Error)
            else -> null
        }
    }

    private fun encode(text: String): String = Base64.getUrlEncoder().withoutPadding().encodeToString(text.toByteArray(Charsets.UTF_8))

    private fun parseId(text: String): Int? = text.takeIf { it.isNotEmpty() && it.length <= 10 && it.all(Char::isDigit) }?.toIntOrNull()

    private fun parseIndex(text: String): Int? =
        text.takeIf { it.isNotEmpty() && it.length <= 2 && it.all(Char::isDigit) }?.toInt()?.takeIf { it <= WearLinkNotifications.MAX_ACTION_INDEX }

    private fun isBase64Url(c: Char): Boolean = c in 'A'..'Z' || c in 'a'..'z' || c in '0'..'9' || c == '-' || c == '_'

    /**
     * One reply put back together from its lines, on the phone: the lines of one connection, in
     * order, all of one notification's one action. In memory only, and one connection's own, so
     * not thread-safe.
     */
    class ReplyAssembler {
        /** What one line came to. */
        sealed class Result {
            /** Taken; the rest is still to come. */
            data object Taken : Result()

            /** The last line: the reply, clipped to [MAX_REPLY] characters. */
            data class Complete(val id: Int, val index: Int, val text: String) : Result()

            /** Out of order, another notification's, too long, empty or not UTF-8: forgotten. */
            data object Refused : Result()
        }

        private var id = 0
        private var index = 0
        private var nextSeq = 0
        private var encoded: StringBuilder? = null

        fun take(part: Line.ReplyPart): Result {
            if (part.seq == 0) {
                id = part.id
                index = part.index
                encoded = StringBuilder()
            } else if (encoded == null || part.id != id || part.index != index || part.seq != nextSeq) {
                encoded = null
                return Result.Refused
            }
            val builder = encoded ?: return Result.Refused
            if (builder.length + part.chunk.length > MAX_REPLY_ENCODED) {
                encoded = null
                return Result.Refused
            }
            builder.append(part.chunk)
            nextSeq = part.seq + 1
            if (!part.last) return Result.Taken
            encoded = null
            val text = WearLinkNotifications.decode(builder.toString())?.let { WearLinkNotifications.clip(it, MAX_REPLY) }
            return if (text.isNullOrBlank()) Result.Refused else Result.Complete(id, index, text)
        }
    }
}
