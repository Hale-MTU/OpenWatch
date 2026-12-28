package tech.mmarca.openwatch.devices.fitbit

/**
 * A record as a tracker reads one: what pops up, and what its list has of it. It fails where a part
 * is missing, named twice or never defined. Like [FakeTracker] it shares no code with the phone's
 * side, and holds it to the layouts, not to a real tracker.
 */
public class FakeRecord(content: ByteArray) {

    public val size: Int = content.size
    private val record = Fields(content)
    public val id: Int = record.int(1)

    private val configurations = record.messages(3)
    private val parts = record.messages(4).associateBy { it.int(1) }

    init {
        val ids = listOf(id) + configurations.map { it.int(1) } + record.messages(4).map { it.int(1) }
        check(ids.toSet().size == ids.size) { "an id is there twice" }
        check(ids.all { it < 0 && it and 0x4000_0000 == 0 }) { "an id is not one of a phone's" }
        check(record.text(2) == "0.4.10") { "a format it does not know" }
    }

    private val schedule: Fields? = configurations.mapNotNull { it.message(32) }.singleOrNull()

    /** Whether it pops up as it arrives; else it can only be opened from the list. */
    public val popsUp: Boolean = schedule != null

    /** What its one schedule shows as soon as it arrives, or its place in the list when it is opened. */
    private val popup: Fields = (schedule ?: parts.values.mapNotNull { it.message(37) }.single()).let { from ->
        check(schedule == null || schedule.number(1) == 0L) { "it is not for now" }
        val event = from.messages(2).single()
        check(event.number(1) == 48L) { "it shows nothing" }
        parts.getValue(event.int(2)).message(34)!!
    }

    private val call: Fields? = popup.message(5)
    public val isCall: Boolean = call != null
    private val told: Fields? = popup.message(4)?.let { parts.getValue(it.number(1)!!.toInt()).message(36)!! }

    public val app: String? = told?.text(1)
    public val icon: Int? = told?.number(3)?.toInt()
    public val appName: String? = told?.text(4)
    public val title: String? = if (call != null) call.text(1) else told!!.text(5)
    public val text: String? = if (call != null) call.text(2) else told!!.text(6)
    public val subtitle: String? = told?.text(8)

    /** When the tracker drops it by itself, in seconds since 1970. */
    public val until: Long = configurations.mapNotNull { it.message(33) }.single().let {
        check(it.number(1) == 2L) { "it is kept for ever" }
        it.number(3)!!
    }

    /** Whether the tracker's list has it, reads the same there, and drops it when the wearer does. */
    public val isListed: Boolean = parts.values.mapNotNull { it.message(37) }.any { listed ->
        check(parts.getValue(listed.number(1)!!.toInt()).message(36) != null) { "the list has nothing to say of it" }
        listed.messages(3).any { it.number(1) == 50L && it.int(2) == id }
    }

    /** The buttons under what pops up, and under a set's own label those in it, each with what the tracker does when it is pressed. */
    private val pressed: Map<String, List<Fields>> = buildMap {
        val template = popup.message(4)
        for (offered in template?.messages(2).orEmpty()) {
            offered.message(1)?.let { put(it.text(1)!!, it.messages(2)) }
            offered.message(2)?.let { set -> for (one in set.messages(2)) put("${set.text(1)} > ${one.text(1)}", one.messages(2)) }
        }
        call?.messages(3)?.takeIf { it.isNotEmpty() }?.let { put(ANSWER, it) }
        call?.messages(4)?.takeIf { it.isNotEmpty() }?.let { put(DECLINE, it) }
        parts.values.mapNotNull { it.message(37) }.singleOrNull()?.let { put(CLEAR_IN_LIST, it.messages(3)) }
    }

    public val buttons: Set<String> get() = pressed.keys - CLEAR_IN_LIST

    /** What the tracker sends when [button] is pressed, and whether the record is gone from it then. */
    internal fun press(button: String): Pair<ByteArray?, Boolean> {
        val events = pressed.getValue(button)
        val answer = events.singleOrNull { it.number(1) == 49L }?.let { parts.getValue(it.int(2)).message(35)!!.bytes(1) }
        return answer to events.any { it.number(1) == 50L && it.int(2) == id }
    }

    public companion object {
        /** The buttons that carry no text of the phone's. */
        public const val ANSWER: String = "(answer)"
        public const val DECLINE: String = "(decline)"
        public const val CLEAR_IN_LIST: String = "(clear in the list)"

        /** The ids a request to take records down names. */
        internal fun idsIn(content: ByteArray): List<Int> = Fields(content).numbers(1).map { it.toInt() }
    }

    /** A protobuf message's fields: numbers, four bytes, or what is as long as it says. */
    internal class Fields(message: ByteArray) {
        private val of = mutableMapOf<Int, MutableList<Any>>()

        init {
            var at = 0
            fun number(): Long {
                var value = 0L
                var shift = 0
                while (true) {
                    val next = message[at++].toInt()
                    value = value or ((next and 0x7F).toLong() shl shift)
                    if (next >= 0) return value
                    shift += 7
                }
            }
            while (at < message.size) {
                val key = number().toInt()
                val value: Any = when (key and 7) {
                    0 -> number()
                    2 -> number().toInt().let { size -> message.copyOfRange(at, at + size).also { at += size } }
                    5 -> (0 until 4).fold(0) { sum, i -> sum or ((message[at + i].toInt() and 0xFF) shl (8 * i)) }.also { at += 4 }
                    else -> error("no such kind of field")
                }
                of.getOrPut(key ushr 3) { mutableListOf() } += value
            }
        }

        fun has(field: Int): Boolean = field in of
        fun numbers(field: Int): List<Long> = of[field].orEmpty().map { it as Long }
        fun number(field: Int): Long? = numbers(field).singleOrNull()
        fun int(field: Int): Int = of.getValue(field).single() as Int
        fun text(field: Int): String? = (of[field]?.single() as ByteArray?)?.decodeToString(throwOnInvalidSequence = true)
        fun bytes(field: Int): ByteArray = of.getValue(field).single() as ByteArray
        fun messages(field: Int): List<Fields> = of[field].orEmpty().map { Fields(it as ByteArray) }
        fun message(field: Int): Fields? = messages(field).singleOrNull()
    }
}
