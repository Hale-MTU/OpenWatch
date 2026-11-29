package tech.mmarca.openwatch.wearlink

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.util.Base64

/**
 * One of the phone's notifications as the watch shows it: the phone's id for it (31 bits, stable
 * while it is on the phone), the posting app's name, the title, the text, the time the phone
 * gives it, and the actions the wrist may take on it. Null is none. On the way the text is
 * clipped to [WearLinkNotifications.MAX_APP_LABEL], [WearLinkNotifications.MAX_TITLE] and
 * [WearLinkNotifications.MAX_BODY] characters, and the actions to [WearLinkNotifications.MAX_ACTIONS].
 */
data class RelayedNotification(
    val id: Int,
    val appLabel: String? = null,
    val title: String? = null,
    val body: String? = null,
    val whenEpochMillis: Long = 0L,
    val actions: List<RelayedAction> = emptyList(),
)

/**
 * One action the wrist may take on a relayed notification: the phone's index for it (the one
 * the phone fires it by, `wristActions()`), what kind it is, and its title, clipped to
 * [WearLinkNotifications.MAX_ACTION_TITLE] characters. A call's answer and decline carry no title:
 * the phone has only fixed English words for them, and the watch has its own.
 */
data class RelayedAction(val index: Int, val kind: Kind, val title: String? = null) {

    /** What the action does, as the watch draws it. The code is what goes on the wire. */
    enum class Kind(val code: String) {
        /** A button. */
        PLAIN("p"),

        /** It takes text: the watch offers voice, the keyboard and smart replies. */
        REPLY("r"),

        /** A call's answer. */
        ANSWER("a"),

        /** A call's decline. */
        DECLINE("d"),
        ;

        companion object {
            fun fromCode(code: String): Kind? = entries.firstOrNull { it.code == code }
        }
    }
}

/**
 * The phone's notifications on the watch. Only a watch that announces
 * [WearLinkProtocol.CAP_NOTIFICATIONS] (`nt`) is sent them; added without a version bump. Each
 * line is one request, answered `END 0 0`, or `ERROR bad_request` for a line the watch does not
 * take, and the connection goes on either way.
 *
 * - `NT_PUT <id> <seq> <last> <field> <chunk>`: one line of the notification `<id>`. Its lines are
 *   numbered from 0 (`<seq>`, at most [MAX_LINES]); a line numbered 0 starts the notification over,
 *   any other must follow the one before. `<last>` is `1` on its last line, and then the watch posts
 *   it, or replaces the one it shows under that id. `<field>` names what `<chunk>` is part of:
 *   [FIELD_APP], [FIELD_TITLE] and [FIELD_BODY] are text, the UTF-8 bytes in base64url without
 *   padding, split over as many lines as they take ([CHUNK_LENGTH] characters a line) and joined
 *   again in order; [FIELD_ACTIONS] is the notification's actions, sent as text the same way;
 *   [FIELD_WHEN] is the time in epoch milliseconds, in decimal, always the last. A field the phone
 *   has no value for is not sent. The watch takes a line of a field it does not know and keeps
 *   nothing of it, so a later phone can send more fields without a format change: a watch from
 *   before the actions drops them. A notification whose last line has not come within
 *   [PARTIAL_TIMEOUT_MILLIS] of the line before is dropped.
 *
 *   The actions' text is one line per action, `<index> <kind> <title>`: the phone's index for it,
 *   its [RelayedAction.Kind] code (`p` a button, `r` a reply, `a` a call's answer, `d` its decline)
 *   and its title, which a call's actions leave out. At most [MAX_ACTIONS], titles clipped to
 *   [MAX_ACTION_TITLE] characters with every run of whitespace one space. The watch skips a line it
 *   cannot read, a kind it does not know included, and keeps the rest.
 * - `NT_DEL <id>`: the notification `<id>` is gone from the phone; the watch takes it down. An id
 *   the watch does not show is answered all the same.
 * - `NT_KEEP <seq> <last> <ids>`: the reconcile. `<ids>` are the notifications of this phone the
 *   watch should still show, comma-separated, or `-` for none; a list longer than a line holds
 *   ([KEEP_IDS_PER_LINE]) goes over several, numbered like a notification's lines. On the last the
 *   watch takes down every notification it shows from this phone that the list does not name. The
 *   phone sends it after a link that failed, so a removal that never arrived is made up for, and
 *   with no ids when the wearer switches the notifications off for the watch.
 *
 * Every line stays well under [WearLinkProtocol.MAX_LINE_LENGTH]: the header of the longest
 * `NT_PUT` is under 50 bytes, and a chunk is [CHUNK_LENGTH] ASCII characters.
 */
object WearLinkNotifications {

    const val PUT: String = "NT_PUT"
    const val DELETE: String = "NT_DEL"
    const val KEEP: String = "NT_KEEP"

    const val FIELD_APP: String = "app"
    const val FIELD_TITLE: String = "title"
    const val FIELD_BODY: String = "body"
    const val FIELD_ACTIONS: String = "actions"
    const val FIELD_WHEN: String = "when"

    /** The longest app name sent, in characters (code points): a device name's length. */
    const val MAX_APP_LABEL: Int = 48

    /** The longest title sent, in characters. */
    const val MAX_TITLE: Int = 100

    /** The longest text sent, in characters. */
    const val MAX_BODY: Int = 1000

    /** The most actions sent for one notification: a call's two, a reply and five buttons, as Garmin's slots. */
    const val MAX_ACTIONS: Int = 8

    /** The longest action title sent, in characters: what a watch's button shows. */
    const val MAX_ACTION_TITLE: Int = 40

    /** The highest action index sent: two digits. */
    const val MAX_ACTION_INDEX: Int = 99

    /** The base64url characters a line carries: 300 bytes of text. */
    const val CHUNK_LENGTH: Int = 400

    /** The ids one `NT_KEEP` line carries: forty of ten digits and a comma is 440 bytes. */
    const val KEEP_IDS_PER_LINE: Int = 40

    /**
     * The most lines one notification may take, every field counted: the longest the phone sends
     * (a 1000-character text and eight actions of 40-character titles, all of four-byte
     * characters) takes 23, and the rest is room for fields a later phone adds.
     */
    const val MAX_LINES: Int = 48

    /** A notification whose next line has not come this long after the one before is dropped. */
    const val PARTIAL_TIMEOUT_MILLIS: Long = 30_000L

    /** The most notifications the watch assembles at once for one phone; the oldest goes first. */
    const val MAX_PARTIALS: Int = 16

    /** The actions' text at its longest, in characters: an index, a kind, two spaces and a title a line. */
    private const val MAX_ACTIONS_TEXT = MAX_ACTIONS * (MAX_ACTION_TITLE + 6)

    private const val MAX_FIELD_NAME_LENGTH = 16
    private const val MAX_CHUNK_LENGTH = 460
    private const val NO_IDS = "-"

    /** One `NT_PUT` line. */
    data class PutLine(val id: Int, val seq: Int, val last: Boolean, val field: String, val chunk: String)

    /** One `NT_KEEP` line: a part of the list of ids to keep. */
    data class KeepLine(val seq: Int, val last: Boolean, val ids: List<Int>)

    /** The lines of [notification], in order, its text clipped and encoded. Never empty: the time always goes. */
    fun putLines(notification: RelayedNotification): List<PutLine> {
        val chunks = ArrayList<Pair<String, String>>()
        fun text(field: String, value: String?, max: Int) {
            val clipped = value?.let { clip(it, max) }?.takeIf { it.isNotBlank() } ?: return
            encode(clipped).chunked(CHUNK_LENGTH).forEach { chunks += field to it }
        }
        text(FIELD_APP, notification.appLabel, MAX_APP_LABEL)
        text(FIELD_TITLE, notification.title, MAX_TITLE)
        text(FIELD_BODY, notification.body, MAX_BODY)
        text(FIELD_ACTIONS, formatActions(notification.actions), MAX_ACTIONS_TEXT)
        chunks += FIELD_WHEN to notification.whenEpochMillis.coerceAtLeast(0).toString()
        return chunks.mapIndexed { seq, (field, chunk) -> PutLine(notification.id, seq, seq == chunks.lastIndex, field, chunk) }
    }

    /** The reconcile's lines for [ids], in order: one line with `-` for none. */
    fun keepLines(ids: Collection<Int>): List<KeepLine> {
        val parts = ids.distinct().chunked(KEEP_IDS_PER_LINE).ifEmpty { listOf(emptyList()) }
        return parts.mapIndexed { seq, part -> KeepLine(seq, seq == parts.lastIndex, part) }
    }

    fun format(line: PutLine): String = "$PUT ${line.id} ${line.seq} ${flag(line.last)} ${line.field} ${line.chunk}"

    fun formatDelete(id: Int): String = "$DELETE $id"

    fun format(line: KeepLine): String =
        "$KEEP ${line.seq} ${flag(line.last)} ${if (line.ids.isEmpty()) NO_IDS else line.ids.joinToString(",")}"

    /** Null unless [line] is a well-formed `NT_PUT`: an id, a line number, a flag, a field name and a chunk of base64url characters. */
    fun parsePut(line: String): PutLine? {
        val fields = fields(line)
        if (fields.size < 6 || fields[0] != PUT) return null
        val id = parseId(fields[1]) ?: return null
        val seq = fields[2].toIntOrNull()?.takeIf { it in 0 until MAX_LINES } ?: return null
        val last = parseFlag(fields[3]) ?: return null
        val field = fields[4].takeIf { name -> name.length <= MAX_FIELD_NAME_LENGTH && name.all { it in 'a'..'z' || it in '0'..'9' || it == '_' } }
            ?: return null
        val chunk = fields[5].takeIf { it.length <= MAX_CHUNK_LENGTH && it.all(::isBase64Url) } ?: return null
        return PutLine(id, seq, last, field, chunk)
    }

    /** The id of a well-formed `NT_DEL`, or null. */
    fun parseDelete(line: String): Int? {
        val fields = fields(line)
        if (fields.size < 2 || fields[0] != DELETE) return null
        return parseId(fields[1])
    }

    /** Null unless [line] is a well-formed `NT_KEEP`: a line number, a flag, and ids (at most a line's) or `-`. */
    fun parseKeep(line: String): KeepLine? {
        val fields = fields(line)
        if (fields.size < 4 || fields[0] != KEEP) return null
        val seq = fields[1].toIntOrNull()?.takeIf { it >= 0 } ?: return null
        val last = parseFlag(fields[2]) ?: return null
        if (fields[3] == NO_IDS) return KeepLine(seq, last, emptyList())
        val ids = fields[3].split(',').map { parseId(it) ?: return null }
        if (ids.size > KEEP_IDS_PER_LINE) return null
        return KeepLine(seq, last, ids)
    }

    /**
     * The actions' text for [actions]: the first [MAX_ACTIONS] with a sendable index, one line each,
     * a title clipped and on one line. Null for none, so no line is sent.
     */
    fun formatActions(actions: List<RelayedAction>): String? =
        actions.filter { it.index in 0..MAX_ACTION_INDEX }.distinctBy { it.index }.take(MAX_ACTIONS).joinToString("\n") { action ->
            val title = action.title?.let { cleanTitle(clip(it, MAX_ACTION_TITLE)) }?.takeIf { it.isNotEmpty() }
            "${action.index} ${action.kind.code}" + (title?.let { " $it" } ?: "")
        }.takeIf { it.isNotEmpty() }

    /** The actions [text] names, in its order: a line that does not read, or names an index again, is skipped. */
    fun parseActions(text: String): List<RelayedAction> {
        val actions = ArrayList<RelayedAction>()
        for (line in text.split('\n')) {
            if (actions.size == MAX_ACTIONS) break
            val parts = line.split(' ', limit = 3)
            val index = parts[0].takeIf { it.isNotEmpty() && it.length <= 2 && it.all(Char::isDigit) }?.toInt() ?: continue
            val kind = parts.getOrNull(1)?.let(RelayedAction.Kind::fromCode) ?: continue
            if (actions.any { it.index == index }) continue
            val title = parts.getOrNull(2)?.let { cleanTitle(clip(it, MAX_ACTION_TITLE)) }?.takeIf { it.isNotEmpty() }
            actions += RelayedAction(index, kind, title)
        }
        return actions
    }

    /** Every run of whitespace or control characters one space, trimmed: a title stays on its line. */
    private fun cleanTitle(title: String): String =
        title.map { if (it.isWhitespace() || it.code < 0x20 || it.code == 0x7f) ' ' else it }
            .joinToString("")
            .split(' ')
            .filter { it.isNotEmpty() }
            .joinToString(" ")

    /** The first [max] characters of [text], a character being a code point, so a surrogate pair is never cut in two. */
    fun clip(text: String, max: Int): String {
        val count = text.codePointCount(0, text.length)
        return if (count <= max) text else text.substring(0, text.offsetByCodePoints(0, max))
    }

    private fun encode(text: String): String = Base64.getUrlEncoder().withoutPadding().encodeToString(text.toByteArray(Charsets.UTF_8))

    /** The text of a field's joined chunks, or null when they are not base64url of UTF-8. */
    internal fun decode(encoded: String): String? = try {
        Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(Base64.getUrlDecoder().decode(encoded))).toString()
    } catch (_: IllegalArgumentException) {
        null
    } catch (_: CharacterCodingException) {
        null
    }

    private fun parseId(text: String): Int? = text.takeIf { it.isNotEmpty() && it.length <= 10 && it.all(Char::isDigit) }?.toIntOrNull()

    private fun flag(value: Boolean): String = if (value) "1" else "0"

    private fun parseFlag(text: String): Boolean? = when (text) {
        "0" -> false
        "1" -> true
        else -> null
    }

    private fun isBase64Url(c: Char): Boolean = c in 'A'..'Z' || c in 'a'..'z' || c in '0'..'9' || c == '-' || c == '_'

    private fun fields(line: String): List<String> = line.trim().split(' ').filter { it.isNotEmpty() }

    /**
     * Puts each phone's notifications back together from their lines, on the watch: by phone and
     * id, in the order the lines are numbered, and the reconcile's list by phone. In memory only,
     * so no notification's text is ever written down. Thread-safe: two phones' links may hand it
     * lines at once.
     */
    class Assembler(
        private val clock: () -> Long,
        private val timeoutMillis: Long = PARTIAL_TIMEOUT_MILLIS,
    ) {
        /** What one line came to. */
        sealed class Result<out T> {
            /** Taken; the rest is still to come. */
            data object Taken : Result<Nothing>()

            /** The last line: what the lines say. */
            data class Complete<T>(val value: T) : Result<T>()

            /** Out of order, too long or not decodable: the watch answers `ERROR bad_request` and forgets what it had. */
            data object Refused : Result<Nothing>()
        }

        private class Partial(var updatedAt: Long) {
            var nextSeq = 0
            val fields = LinkedHashMap<String, StringBuilder>()
            val ids = LinkedHashSet<Int>()
        }

        private val notifications = HashMap<Pair<String, Int>, Partial>()
        private val keeps = HashMap<String, Partial>()

        /** Takes one `NT_PUT` line from the phone at [peer]. */
        @Synchronized
        fun put(peer: String, line: PutLine): Result<RelayedNotification> {
            val now = clock()
            expire(now)
            val key = peer to line.id
            val partial = take(notifications, key, line.seq, now) ?: return Result.Refused
            if (!append(partial, line)) {
                notifications.remove(key)
                return Result.Refused
            }
            partial.nextSeq = line.seq + 1
            partial.updatedAt = now
            if (!line.last) {
                // A phone that starts more than it finishes loses its oldest, never the one in hand.
                val others = notifications.entries.filter { it.key.first == peer && it.key != key }
                if (others.size >= MAX_PARTIALS) others.minByOrNull { it.value.updatedAt }?.let { notifications.remove(it.key) }
                return Result.Taken
            }
            notifications.remove(key)
            return complete(line.id, partial)?.let { Result.Complete(it) } ?: Result.Refused
        }

        /** Takes one `NT_KEEP` line from the phone at [peer]; complete, the ids to keep. */
        @Synchronized
        fun keep(peer: String, line: KeepLine): Result<Set<Int>> {
            val now = clock()
            expire(now)
            if (line.seq >= MAX_KEEP_LINES) {
                keeps.remove(peer)
                return Result.Refused
            }
            val partial = take(keeps, peer, line.seq, now) ?: return Result.Refused
            partial.ids += line.ids
            partial.nextSeq = line.seq + 1
            partial.updatedAt = now
            if (!line.last) return Result.Taken
            keeps.remove(peer)
            return Result.Complete(partial.ids.toSet())
        }

        /** How many notifications are half-assembled; for the tests. */
        @Synchronized
        fun partialCount(): Int {
            expire(clock())
            return notifications.size + keeps.size
        }

        /** The partial [seq] continues, or a new one for line 0; null, and the old one forgotten, for a line out of order. */
        private fun <K> take(partials: HashMap<K, Partial>, key: K, seq: Int, now: Long): Partial? {
            if (seq == 0) return Partial(now).also { partials[key] = it }
            val partial = partials[key]
            if (partial == null || partial.nextSeq != seq) {
                partials.remove(key)
                return null
            }
            return partial
        }

        /** Adds [line]'s chunk to its field; false when the field would hold more than it may. */
        private fun append(partial: Partial, line: PutLine): Boolean {
            val limit = when (line.field) {
                FIELD_APP -> encodedLimit(MAX_APP_LABEL)
                FIELD_TITLE -> encodedLimit(MAX_TITLE)
                FIELD_BODY -> encodedLimit(MAX_BODY)
                FIELD_ACTIONS -> encodedLimit(MAX_ACTIONS_TEXT)
                FIELD_WHEN -> if (line.chunk.all(Char::isDigit)) MAX_WHEN_DIGITS else return false
                // Another phone's field: taken, and nothing kept.
                else -> return true
            }
            val builder = partial.fields.getOrPut(line.field) { StringBuilder() }
            if (builder.length + line.chunk.length > limit) return false
            builder.append(line.chunk)
            return true
        }

        /** The notification [partial]'s fields make; null when a text field is not base64url of UTF-8. */
        private fun complete(id: Int, partial: Partial): RelayedNotification? {
            val texts = HashMap<String, String>()
            for ((field, max) in TEXT_FIELDS) {
                val encoded = partial.fields[field] ?: continue
                texts[field] = clip(decode(encoded.toString()) ?: return null, max)
            }
            val whenMillis = partial.fields[FIELD_WHEN]?.let { it.toString().toLongOrNull() ?: return null } ?: 0L
            val actions = partial.fields[FIELD_ACTIONS]?.let { parseActions(decode(it.toString()) ?: return null) }.orEmpty()
            return RelayedNotification(id, texts[FIELD_APP], texts[FIELD_TITLE], texts[FIELD_BODY], whenMillis, actions)
        }

        private fun expire(now: Long) {
            notifications.values.removeAll { now - it.updatedAt > timeoutMillis }
            keeps.values.removeAll { now - it.updatedAt > timeoutMillis }
        }

        private companion object {
            /** Four bytes a character at most, four base64 characters per three bytes. */
            fun encodedLimit(maxCharacters: Int): Int = (maxCharacters * 4 + 2) / 3 * 4

            const val MAX_WHEN_DIGITS = 19

            /** A reconcile of more lines than this names more notifications than a watch shows. */
            const val MAX_KEEP_LINES = 64

            val TEXT_FIELDS = listOf(FIELD_APP to MAX_APP_LABEL, FIELD_TITLE to MAX_TITLE, FIELD_BODY to MAX_BODY)
        }
    }
}
