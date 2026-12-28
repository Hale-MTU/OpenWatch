package tech.mmarca.openwatch.devices.fitbit

/** What a notification is of, for the icon the tracker draws beside it: it has a few of its own, by number. */
public enum class FitbitNotificationKind(internal val icon: Long?) {
    CALL(130),
    MISSED_CALL(130),
    MESSAGE(131),
    EMAIL(129),
    CALENDAR(128),
    OTHER(null),
}

/**
 * A notification as a tracker is sent it. It takes a record: a few parts, each with an id, and what
 * happens to which of them when. This one's text is told once and drawn twice, in what pops up as
 * the record arrives and in the tracker's list. A call that rings has a screen of its own and no
 * place in the list.
 *
 * Read from its vendor's app; written anew, and only what is needed of it.
 */
public data class FitbitNotification(
    /** The app it is from, by its package's name. */
    val appId: String,
    val appName: String?,
    /** For a call, who calls. */
    val title: String?,
    val subtitle: String?,
    /** For a call, the number. */
    val text: String?,
    /** In seconds since 1970. */
    val postedAt: Long,
    val kind: FitbitNotificationKind,
    /** What the button that clears it says; null for one that cannot be cleared. */
    val clear: String? = null,
    /** Its app's own buttons, by their action's number, as far as there is room for them: [MOST_BUTTONS]. */
    val buttons: List<Pair<Int, String>> = emptyList(),
    val replies: Replies? = null,
    /** Whether a call can be answered, or declined, from the tracker. */
    val canAnswer: Boolean = false,
    val canDecline: Boolean = false,
    /** How long the tracker keeps it when nothing takes it down before. */
    val keptSeconds: Long = if (kind == FitbitNotificationKind.CALL) CALL_KEPT else KEPT,
) {
    /** The texts offered under the button [label], [MOST_REPLIES] at most, for the action numbered [action]. */
    public data class Replies(val action: Int, val label: String, val texts: List<String>)

    /**
     * The record, with [record] for its id, in [MOST_BYTES] at most: a text that is too long loses its end.
     * [quietly], it is one the tracker has already, to be brought up to date without popping up.
     */
    internal fun encode(record: Int, quietly: Boolean = false): ByteArray {
        val bare = encode(record, text = null, quietly)
        val whole = text?.takeIf { it.isNotBlank() } ?: return bare
        return encode(record, whole.within(MOST_BYTES - bare.size - TEXT_FRAME), quietly)
    }

    /** A button's text, and the part of the record that sends its answer. */
    private class Button(val label: String, val part: Int, val answer: FitbitAnswer)

    private fun encode(record: Int, text: String?, quietly: Boolean): ByteArray = protobuf {
        val popup = record + POPUP
        val common = record + COMMON
        fixed32(ID, record)
        text(RECORD_VERSION, VERSION)
        if (!quietly) {
            message(RECORD_CONFIGURATION) {
                fixed32(ID, record + SCHEDULE)
                message(CONFIGURATION_SCHEDULE) {
                    number(SCHEDULE_TRIGGER, AT_ONCE)
                    event(SCHEDULE_EVENT, SHOW, popup)
                }
            }
        }
        message(RECORD_CONFIGURATION) {
            fixed32(ID, record + LIFETIME)
            message(CONFIGURATION_LIFETIME) {
                number(LIFETIME_POLICY, UNTIL)
                number(LIFETIME_UNTIL, postedAt + keptSeconds)
            }
        }
        if (kind == FitbitNotificationKind.CALL) {
            message(RECORD_EXPRESSION) {
                fixed32(ID, popup)
                message(EXPRESSION_POPUP) {
                    message(POPUP_CALL) {
                        text(CALL_NAME, (title ?: appName)?.within(LINE))
                        text(CALL_NUMBER, text?.within(LINE))
                        if (canAnswer) event(CALL_ACCEPTED, SEND, record + ANSWERED)
                        if (canDecline) event(CALL_REJECTED, SEND, record + DECLINED)
                    }
                }
            }
            if (canAnswer) sends(record + ANSWERED, FitbitAnswer(record, FitbitAnswer.Does.ANSWER_CALL))
            if (canDecline) sends(record + DECLINED, FitbitAnswer(record, FitbitAnswer.Does.DECLINE_CALL))
            return@protobuf
        }
        message(RECORD_EXPRESSION) {
            fixed32(ID, common)
            message(EXPRESSION_COMMON) {
                text(COMMON_APP_ID, appId)
                number(COMMON_COLOR, 0)
                number(COMMON_ICON, kind.icon)
                text(COMMON_APP_NAME, appName?.within(LINE))
                text(COMMON_TITLE, title?.within(LINE))
                text(COMMON_TEXT, text)
                number(COMMON_TIME, postedAt)
                text(COMMON_SUBTITLE, subtitle?.within(LINE))
            }
        }
        message(RECORD_EXPRESSION) {
            fixed32(ID, record + LISTED)
            message(EXPRESSION_LISTED) {
                number(LISTED_COMMON, common.unsigned())
                event(LISTED_OPENED, SHOW, popup)
                if (clear != null) event(LISTED_DISMISSED, SEND, record + CLEARED)
                event(LISTED_DISMISSED, DELETE, record)
            }
        }
        // An answer takes about as much room as a line of text, so an app's buttons give way to the replies.
        val own = if (replies != null) emptyList() else buttons.take(MOST_BUTTONS).mapIndexed { i, (action, label) ->
            Button(label, record + OTHERS + i, FitbitAnswer(record, FitbitAnswer.Does.ACT, action))
        }
        val said = replies?.texts.orEmpty().take(MOST_REPLIES).mapIndexed { i, reply ->
            Button(reply, record + OTHERS + i, FitbitAnswer(record, FitbitAnswer.Does.ACT, replies!!.action, reply))
        }
        for (button in own + said) sends(button.part, button.answer)
        if (clear != null) sends(record + CLEARED, FitbitAnswer(record, FitbitAnswer.Does.CLEAR))
        message(RECORD_EXPRESSION) {
            fixed32(ID, popup)
            message(EXPRESSION_POPUP) {
                message(POPUP_NOTIFICATION) {
                    number(POPUP_COMMON, common.unsigned())
                    if (said.isNotEmpty()) {
                        message(POPUP_ACTIONS) {
                            message(ACTIONS_SET) {
                                text(ACTION_TEXT, replies!!.label.within(LABEL))
                                for (reply in said) message(ACTION_SET_ACTION) { action(reply.label, SAYS) { event(ACTION_EVENT, SEND, reply.part) } }
                                number(ACTION_TYPE, OFFERED)
                            }
                        }
                    }
                    for (button in own) {
                        message(POPUP_ACTIONS) { message(ACTIONS_ONE) { action(button.label, OFFERED) { event(ACTION_EVENT, SEND, button.part) } } }
                    }
                    if (clear != null) {
                        message(POPUP_ACTIONS) {
                            message(ACTIONS_ONE) {
                                action(clear, NEGATIVE) {
                                    event(ACTION_EVENT, DELETE, record)
                                    event(ACTION_EVENT, SEND, record + CLEARED)
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    internal companion object {
        /** What goes in one message. The tracker takes about twice that in parts, which no text needs. */
        const val MOST_BYTES = Coap.Block.LARGEST

        const val MOST_BUTTONS = 2
        const val MOST_REPLIES = 4

        /** The most of a title, a name or a number, and of a button's label, in bytes; and what a text's own field and the lengths around it may take. */
        private const val LINE = 80
        private const val LABEL = 24
        private const val TEXT_FRAME = 8

        /** How long the tracker keeps it, in seconds, when nothing takes it down before. */
        private const val KEPT = 86_400L
        private const val CALL_KEPT = 120L

        /** The version of the format, as its vendor's app names it. */
        private const val VERSION = "0.4.10"

        // What a record's parts are numbered, from the record's own id on.
        private const val POPUP = 1
        private const val SCHEDULE = 2
        private const val LIFETIME = 3
        private const val COMMON = 4
        private const val LISTED = 5
        private const val CLEARED = 6
        private const val ANSWERED = 7
        private const val DECLINED = 8
        private const val OTHERS = 9

        // What an event does to the part it names.
        private const val SHOW = 48L
        private const val SEND = 49L
        private const val DELETE = 50L

        // What a button is for.
        private const val NEGATIVE = 2L
        private const val OFFERED = 4L
        private const val SAYS = 5L

        // The fields, message by message. A record's, a configuration's and an expression's first is its id.
        private const val ID = 1
        private const val RECORD_VERSION = 2
        private const val RECORD_CONFIGURATION = 3
        private const val RECORD_EXPRESSION = 4
        private const val CONFIGURATION_SCHEDULE = 32
        private const val CONFIGURATION_LIFETIME = 33
        private const val SCHEDULE_TRIGGER = 1
        private const val SCHEDULE_EVENT = 2
        private const val AT_ONCE = 0L
        private const val LIFETIME_POLICY = 1
        private const val LIFETIME_UNTIL = 3
        private const val UNTIL = 2L
        private const val EXPRESSION_POPUP = 34
        private const val EXPRESSION_COMMON = 36
        private const val EXPRESSION_LISTED = 37
        private const val POPUP_NOTIFICATION = 4
        private const val POPUP_CALL = 5
        private const val POPUP_COMMON = 1
        private const val POPUP_ACTIONS = 2
        private const val EXPRESSION_ANSWER = 35
        private const val ANSWER_DATA = 1
        private const val ACTIONS_ONE = 1
        private const val ACTIONS_SET = 2
        private const val ACTION_TEXT = 1
        private const val ACTION_EVENT = 2
        private const val ACTION_TYPE = 3
        private const val ACTION_SET_ACTION = 2
        private const val CALL_NAME = 1
        private const val CALL_NUMBER = 2
        private const val CALL_ACCEPTED = 3
        private const val CALL_REJECTED = 4
        private const val LISTED_COMMON = 1
        private const val LISTED_OPENED = 2
        private const val LISTED_DISMISSED = 3
        private const val COMMON_APP_ID = 1
        private const val COMMON_COLOR = 2
        private const val COMMON_ICON = 3
        private const val COMMON_APP_NAME = 4
        private const val COMMON_TITLE = 5
        private const val COMMON_TEXT = 6
        private const val COMMON_TIME = 7
        private const val COMMON_SUBTITLE = 8
        private const val EVENT_ACTION = 1
        private const val EVENT_PART = 2

        private fun ProtobufWriter.event(field: Int, action: Long, part: Int) = message(field) {
            number(EVENT_ACTION, action)
            fixed32(EVENT_PART, part)
        }

        /** A button's insides: what it says, what [events] it sets off, and what it is for. */
        private fun ProtobufWriter.action(label: String, type: Long, events: ProtobufWriter.() -> Unit) {
            text(ACTION_TEXT, label.within(LABEL))
            events()
            number(ACTION_TYPE, type)
        }

        /** The part [part] of a record: it sends [answer] back when an event says so. */
        private fun ProtobufWriter.sends(part: Int, answer: FitbitAnswer) = message(RECORD_EXPRESSION) {
            fixed32(ID, part)
            message(EXPRESSION_ANSWER) { bytes(ANSWER_DATA, answer.encode()) }
        }

        /** What takes the records with these ids down. */
        fun takeDown(records: List<Int>): ByteArray = protobuf { records.forEach { number(1, it.unsigned()) } }

        private fun Int.unsigned(): Long = toLong() and 0xFFFF_FFFFL
    }
}

/** This text in [bytes] at most, with an ellipsis for an end it loses. No character is cut in two. */
internal fun String.within(bytes: Int): String {
    if (encodeToByteArray().size <= bytes) return this
    val room = bytes - ELLIPSIS.encodeToByteArray().size
    var size = 0
    var end = 0
    while (end < length) {
        val character = Character.charCount(codePointAt(end))
        size += substring(end, end + character).encodeToByteArray().size
        if (size > room) break
        end += character
    }
    return if (room < 0) "" else substring(0, end).trimEnd() + ELLIPSIS
}

private const val ELLIPSIS = "…"

/**
 * The ids of records: the phone's have the top bit, and thirty below it. Each takes [PARTS] in a row,
 * for its parts. They run with the clock, a record a second, so that no id comes back while a tracker
 * may still hold its record, also after the app was closed.
 */
public class FitbitRecordIds(private val epochSeconds: () -> Long) {

    private var last = 0L

    @Synchronized
    public fun next(): Int {
        last = maxOf(last + 1, epochSeconds())
        return Int.MIN_VALUE or ((last * PARTS) and MOST).toInt()
    }

    internal companion object {
        private const val PARTS = 16L
        private const val MOST = 0x3FFF_FFFFL

        /** Whether [id] is of the kind [next] gives. */
        fun isOne(id: Int): Boolean = id ushr 30 == 2 && id % PARTS.toInt() == 0
    }
}
