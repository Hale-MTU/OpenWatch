package tech.mmarca.openwatch.devices.fitbit

import java.io.ByteArrayOutputStream

/**
 * Gattlink, the link layer between a tracker's two characteristics and the IP packets it speaks:
 * a reset both sides agree on, then numbered frames, each acknowledged, that a packet is cut into.
 *
 * One instance follows one link, both ways, and does no I/O: [receive] says what each frame from
 * the tracker asks for, [frame] numbers one to send. Called from the coroutine that reads and the
 * one that writes, so each call holds the lock.
 */
internal class Gattlink {

    sealed interface Event {
        /** [frame] is to be written to the tracker, now. */
        class Reply(val frame: ByteArray) : Event

        /** Both sides are reset: packets may follow. */
        data object Ready : Event

        /** The tracker started over: what was under way on the link is gone. */
        data object Reset : Event

        /** A whole IP packet arrived. */
        class Packet(val bytes: ByteArray) : Event

        /** The tracker acknowledged frames: there may be room for more. */
        data object Acknowledged : Event
    }

    private enum class State { INITIAL, AWAITING_COMPLETE_OF_OURS, AWAITING_COMPLETE_OF_THEIRS, READY }

    private var state = State.INITIAL
    private var nextOutgoing = 0
    private var firstUnacknowledged = 0
    private var nextIncoming = 0
    private var lastIncoming = 0
    private var sendWindow = WINDOW
    private var receiveWindow = WINDOW

    private val packet = ByteArrayOutputStream()
    private var packetLength = 0

    /** The frame that opens the link: the reset request. */
    @Synchronized
    fun open(): ByteArray {
        state = State.AWAITING_COMPLETE_OF_OURS
        return byteArrayOf(RESET_REQUEST.toByte())
    }

    /** The reset request once more, or null when the tracker has answered in some way since. */
    @Synchronized
    fun openAgain(): ByteArray? = if (state == State.AWAITING_COMPLETE_OF_OURS) open() else null

    @Synchronized
    fun receive(frame: ByteArray): List<Event> = when {
        frame.isEmpty() -> emptyList()
        frame.u8(0) == RESET_REQUEST -> {
            val wasReady = state == State.READY
            state = State.AWAITING_COMPLETE_OF_THEIRS
            resetNumbers()
            listOfNotNull(Event.Reset.takeIf { wasReady }, Event.Reply(resetComplete()))
        }
        frame.u8(0) == RESET_COMPLETE -> onResetComplete(frame)
        frame.u8(0) and CONTROL != 0 -> emptyList()
        else -> onData(frame)
    }

    /** [payload] behind the next number, or null while the tracker's window is full. */
    @Synchronized
    fun frame(payload: ByteArray): ByteArray? {
        if (distance(firstUnacknowledged, nextOutgoing) >= sendWindow) return null
        val number = nextOutgoing
        nextOutgoing = next(nextOutgoing)
        return byteArrayOf(number.toByte()) + payload
    }

    /** Takes every frame sent as arrived: for a tracker whose word of it is overdue. */
    @Synchronized
    fun assumeArrived() {
        firstUnacknowledged = nextOutgoing
    }

    private fun onResetComplete(frame: ByteArray): List<Event> {
        val ours = state == State.AWAITING_COMPLETE_OF_OURS
        if (frame.size < RESET_COMPLETE_SIZE || (!ours && state != State.AWAITING_COMPLETE_OF_THEIRS)) return emptyList()
        // What the tracker takes at once, then what it sends at once.
        sendWindow = frame.u8(3).coerceIn(1, WINDOW)
        receiveWindow = frame.u8(4).coerceIn(1, WINDOW)
        resetNumbers()
        state = State.READY
        return listOfNotNull(Event.Reply(resetComplete()).takeIf { ours }, Event.Ready)
    }

    private fun onData(frame: ByteArray): List<Event> {
        val events = mutableListOf<Event>()
        var at = 0
        if (frame.u8(0) and ACKNOWLEDGEMENT != 0) {
            if (acknowledge(frame.u8(0) and NUMBER)) events += Event.Acknowledged
            at = 1
        }
        if (at >= frame.size || state != State.READY) return events
        val number = frame.u8(at) and NUMBER
        if (number != nextIncoming) {
            // One already had, sent again because our word of it was lost: said again. Any other
            // is out of turn, and the tracker sends from the one missing.
            if (distance(number, nextIncoming) < receiveWindow) events += Event.Reply(acknowledgement(lastIncoming))
            return events
        }
        lastIncoming = number
        nextIncoming = next(number)
        events += Event.Reply(acknowledgement(number))
        assemble(frame, at + 1)?.let { events += Event.Packet(it) }
        return events
    }

    /** Takes [number] and every frame before it as arrived; false when it is none of those under way. */
    private fun acknowledge(number: Int): Boolean {
        val through = distance(firstUnacknowledged, number) + 1
        if (through > distance(firstUnacknowledged, nextOutgoing)) return false
        firstUnacknowledged = next(number)
        return true
    }

    /** Adds the bytes of [frame] from [from] to the packet under way; the packet, once its IP header's length is there. */
    private fun assemble(frame: ByteArray, from: Int): ByteArray? {
        if (from >= frame.size) return null
        if (packetLength == 0) {
            packetLength = IpUdp.lengthOf(frame, from) ?: return null
            packet.reset()
        }
        packet.write(frame, from, frame.size - from)
        if (packet.size() < packetLength) return null
        val whole = packet.toByteArray().copyOf(packetLength)
        packetLength = 0
        return whole
    }

    private fun resetNumbers() {
        nextOutgoing = 0
        firstUnacknowledged = 0
        nextIncoming = 0
        lastIncoming = 0
        packetLength = 0
    }

    private fun resetComplete() = byteArrayOf(RESET_COMPLETE.toByte(), VERSION, VERSION, WINDOW.toByte(), WINDOW.toByte())

    private fun acknowledgement(number: Int) = byteArrayOf((ACKNOWLEDGEMENT or number).toByte())

    private fun next(number: Int) = (number + 1) and NUMBER

    /** How many steps [to] is after [from], the numbers wrapping. */
    private fun distance(from: Int, to: Int) = (to - from) and NUMBER

    private companion object {
        const val CONTROL = 0x80
        const val RESET_REQUEST = 0x80
        const val RESET_COMPLETE = 0x81
        const val RESET_COMPLETE_SIZE = 5
        const val VERSION: Byte = 0
        const val ACKNOWLEDGEMENT = 0x40

        /** Numbers are five bits, and wrap. */
        const val NUMBER = 0x1F
        const val WINDOW = 8
    }
}
