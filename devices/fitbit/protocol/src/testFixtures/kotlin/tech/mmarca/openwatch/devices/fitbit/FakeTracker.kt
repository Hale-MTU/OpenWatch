package tech.mmarca.openwatch.devices.fitbit

import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableSharedFlow
import tech.mmarca.openwatch.core.crypto.AesCcm

/**
 * A tracker behind the transport: the other end of Gattlink, the DTLS client that names its key
 * and proves it, and the resources a session asks for, with the faults a test wants. It shares no
 * code with the phone's side but AES-CCM, and is written from the same description, so it holds
 * the session to the protocol's layouts, not to a real tracker: that is the hardware check's part.
 */
public class FakeTracker(
    public val key: FitbitKey = KEY,
    override val maxFrame: Int = 182,
) : FitbitTransport {

    /** What it calls itself when it opens a session: its key's number, unless a test says otherwise. */
    public var identity: String = "MD-${key.id}-00000000"

    /** The answers to `md/606` and `liveactivity`, as protobuf fields; null for one it refuses. */
    public var deviceInfo: ByteArray? = fields(3 to 1, 4 to 2, 10 to 0, 13 to 81, 15 to "70.8.1", 17 to 74)
    public var liveActivity: ByteArray? = live(steps = 4_210, distanceMillimetres = 3_105_000, heartRate = 64)

    /** As on its setup screen: it says what it is, and refuses what it measures, with a reason. */
    public var waitsForSetup: Boolean = false

    /** Off, it is reached and never says a word. */
    public var speaks: Boolean = true

    /** How many of the phone's resets it drops unanswered, as it does before the link is encrypted. */
    public var lostResets: Int = 0

    /** Off, it takes requests and answers none. */
    public var answers: Boolean = true

    /** Off, it takes frames and acknowledges none. */
    public var acknowledges: Boolean = true

    /** It asks for a reset of its own as the phone's comes in. */
    public var resetsToo: Boolean = false

    /** How many frames it takes before it wants to have acknowledged one, as its reset says. */
    public var window: Int = 8

    /** How many of the phone's greetings are lost on the way, each asked for again. */
    public var lostGreetings: Int = 0

    /** The answer to a request comes by itself, after the bare word that the request arrived. */
    public var answersSeparately: Boolean = false

    /** For how many seconds it was last told to take a request to bond; null while it takes none. */
    public var bondWindow: Int? = null
        private set

    /** Off, it knows no window for bonds, and says so. */
    public var knowsBondWindow: Boolean = true

    /** What it has for its vendor's servers, and what it was written in answer, once it had all of it. */
    public var syncRequest: ByteArray = ByteArray(0)
    public var syncAnswer: ByteArray? = null
        private set

    /** The most of a long content it takes in one message. */
    public var blockSize: Int = 1_024

    /** How many of the messages with a part of a long content it leaves unanswered. */
    public var lostBlocks: Int = 0

    /** An answer that ends the setup, as its vendor's servers have one; null for one that does not. */
    public var endsSetup: ByteArray? = null

    /** What it was given to show and still has, by the record's id. */
    public val records: MutableMap<Int, FakeRecord> = java.util.Collections.synchronizedMap(linkedMapOf())

    /** Off, it refuses every record. */
    public var takesRecords: Boolean = true

    /** What it was told of about where the phone is, as it came; off, it has no such thing. */
    public val hints: MutableList<ByteArray> = mutableListOf()
    public var takesHints: Boolean = true

    /** The paths asked for, in order. */
    public val asked: MutableList<String> = mutableListOf()

    /** What the phone answered its posts with: the code of each. */
    public val heard: MutableList<Int> = mutableListOf()

    /** The description of the alert the phone ended a handshake with, if it did. */
    public var alert: Int? = null

    /** Whether the phone proved it holds the key. */
    public var trusts: Boolean = false
        private set

    /** The most frames the phone had written before it read that they arrived. */
    public var mostInFlight: Int = 0
        private set

    private val outgoing = Channel<ByteArray>(Channel.UNLIMITED)
    private val random = SecureRandom()

    private var linked = false
    private var asksReset = false
    private var incomingNumber = 0
    private var outgoingNumber = 0
    private var framesTaken = 0
    private var framesKnownTaken = 0
    private val packet = ByteArrayOutputStream()
    private val written = ByteArrayOutputStream()

    private var clientRandom = ByteArray(32).also(random::nextBytes)
    private var transcript = ByteArray(0)
    private var master = ByteArray(0)
    private var keys = ByteArray(0)
    private var plainRecords = 0L
    private var sealedRecords = 0L
    private var messages = 0x4000

    override suspend fun read(): ByteArray {
        val frame = outgoing.receive()
        if (frame[0].toInt() and 0xC0 == 0x40) framesKnownTaken = framesTaken
        return frame
    }

    /** Whether the link was last told it may go slowly. */
    public var resting: Boolean = false
        private set

    override fun rest(resting: Boolean) {
        this.resting = resting
    }

    override val positionAsks: MutableSharedFlow<Boolean> = MutableSharedFlow(replay = 1, extraBufferCapacity = 8)

    /** What it reads as the phone's position, and every one it was sent. */
    public var position: ByteArray? = null
        private set
    public val positions: MutableList<ByteArray> = mutableListOf()

    override fun putPosition(value: ByteArray?, tell: Boolean) {
        position = value
        if (tell && value != null) positions += value
    }

    /** A workout on it that uses the phone's GPS begins, or ends. */
    public fun asksForPosition(asks: Boolean) {
        positionAsks.tryEmit(asks)
    }

    override suspend fun write(frame: ByteArray) {
        check(frame.size <= maxFrame) { "a frame of ${frame.size} bytes on a link of $maxFrame" }
        if (!speaks) return
        when (frame[0].toInt() and 0xFF) {
            0x80 -> if (lostResets > 0) {
                lostResets--
            } else {
                begin()
                if (resetsToo) startOver()
                send(byteArrayOf(0x81.toByte(), 0, 0, window.toByte(), 8))
            }
            0x81 -> if (!linked) {
                // The answer to a reset of its own is answered in turn.
                if (asksReset) send(byteArrayOf(0x81.toByte(), 0, 0, window.toByte(), 8))
                asksReset = false
                linked = true
                greet()
            }
            else -> onData(frame)
        }
    }

    /** Forgets what was said on the link: it greets anew, as another, once the phone's reset is complete. */
    private fun begin() {
        linked = false
        incomingNumber = 0
        outgoingNumber = 0
        packet.reset()
        clientRandom = ByteArray(32).also(random::nextBytes)
        plainRecords = 0
        sealedRecords = 0
    }

    /** Says something happened, as a tracker does unasked. */
    public fun post(path: String, payload: ByteArray = byteArrayOf(1)) {
        message(coap(type = 0, code = 2, id = ++messages, token = byteArrayOf(9), path = path, payload = payload))
    }

    /** Posts what happened, each as the four letters it is known by. */
    public fun says(vararg events: String) {
        post("events", fields(*events.map { 1 to it.fold(0) { code, letter -> (code shl 8) or letter.code } }.toTypedArray()))
    }

    /** The wearer presses [button] of what it shows as [title]. */
    public fun press(title: String, button: String) {
        val record = records.values.single { it.title == title }
        val (answer, clears) = record.press(button)
        if (clears) records -= record.id
        if (answer != null) post("somewhere/unknown", answer)
    }

    /** Starts the link over, as after a fault of its own, or before the phone does. */
    public fun startOver() {
        asksReset = true
        send(byteArrayOf(0x80.toByte()))
    }

    /** Ends the session as DTLS does, with a close. */
    public fun closeSession() {
        packet(sealed(0x15, byteArrayOf(1, 0)))
    }

    /** The link drops. */
    public fun hangUp(cause: Exception) {
        outgoing.close(cause)
    }

    private fun onData(frame: ByteArray) {
        var at = 0
        if (frame[0].toInt() and 0x40 != 0) at = 1
        if (at >= frame.size) return
        check(frame[at].toInt() and 0x1F == incomingNumber) { "frame ${frame[at]} came for $incomingNumber" }
        val number = incomingNumber
        incomingNumber = (incomingNumber + 1) and 0x1F
        framesTaken++
        mostInFlight = maxOf(mostInFlight, framesTaken - framesKnownTaken)
        if (acknowledges) send(byteArrayOf((0x40 or number).toByte()))
        packet.write(frame, at + 1, frame.size - at - 1)
        val bytes = packet.toByteArray()
        if (bytes.size < 20 || bytes.size < int(bytes, 2, 2)) return
        packet.reset()
        check(bytes.copyOfRange(16, 20).contentEquals(TRACKER) && int(bytes, 20, 2) == 5684 && int(bytes, 22, 2) == 49_152) { "a packet for someone else" }
        onDatagram(bytes.copyOfRange(28, bytes.size))
    }

    private fun onDatagram(datagram: ByteArray) {
        var at = 0
        while (at < datagram.size) {
            val end = at + 13 + int(datagram, at + 11, 2)
            onRecord(datagram.copyOfRange(at, at + 13), datagram.copyOfRange(at + 13, end))
            at = end
        }
    }

    private fun onRecord(header: ByteArray, body: ByteArray) {
        val sealed = int(header, 3, 2) == 1
        val content = if (sealed) checkNotNull(open(header, body)) { "a record under another key" } else body
        when (header[0].toInt()) {
            0x15 -> alert = content[1].toInt()
            0x16 -> if (sealed) onServerProof(content) else onGreeting(content)
            0x17 -> onMessage(content)
        }
    }

    private fun greet() {
        val body = bytes(0xFE, 0xFD) + clientRandom + bytes(0, 0, 0, 4, 0xC0, 0xA4, 0x00, 0xFF, 1, 0, 0, 4, 0x00, 0x17, 0, 0)
        val hello = handshake(1, 0, body)
        transcript = hello
        packet(record(0x16, hello))
    }

    private fun onGreeting(message: ByteArray) {
        if (lostGreetings > 0) {
            // Once per flight: its second record goes with the first.
            if (message[0].toInt() == 0x0E) {
                lostGreetings--
                packet(record(0x16, transcript))
            }
            return
        }
        transcript += message
        if (message[0].toInt() == 0x02) {
            keys = message.copyOfRange(14, 46)
            return
        }
        val serverRandom = keys
        val name = identity.encodeToByteArray()
        val exchange = handshake(0x10, 1, number(name.size.toLong(), 2) + name)
        transcript += exchange
        val premaster = bytes(0, 16) + ByteArray(16) + bytes(0, 16) + key.secret
        master = prf(premaster, "extended master secret", sha256(transcript), 48)
        keys = prf(master, "key expansion", serverRandom + clientRandom, 40)
        val proof = handshake(0x14, 2, prf(master, "client finished", sha256(transcript), 12))
        packet(record(0x16, exchange) + record(0x14, bytes(1)) + sealed(0x16, proof))
        transcript += proof
    }

    private fun onServerProof(message: ByteArray) {
        check(message.copyOfRange(12, 24).contentEquals(prf(master, "server finished", sha256(transcript), 12))) { "the phone's proof is wrong" }
        trusts = true
    }

    private fun onMessage(message: ByteArray) {
        val type = (message[0].toInt() shr 4) and 3
        val code = message[1].toInt() and 0xFF
        val id = int(message, 2, 2)
        if (type != 0) {
            heard += code
            return
        }
        val token = message.copyOfRange(4, 4 + (message[0].toInt() and 0x0F))
        val path = pathOf(message, 4 + token.size)
        asked += path
        if (!answers) return
        if (path.startsWith("sync/")) {
            if (lostBlocks > 0) lostBlocks-- else onBlock(message, code, path, id, token)
            return
        }
        if (code == 2) {
            onRecords(path, optionsOf(message, 4 + token.size).second)
            message(coap(type = 2, code = if (takesRecords) 0x44 else 0x80, id = id, token = token))
            return
        }
        if (code == 3 && path == "location/hint") {
            val hint = optionsOf(message, 4 + token.size).second
            // A real one refused a point that had no height; which part it missed is the likeliest reading.
            val isWhole = FakeRecord.Fields(hint).message(1)?.let { point -> (1..5).all { point.has(it) } } == true
            if (takesHints && isWhole) hints += hint
            message(coap(type = 2, code = if (!takesHints) 0x84 else if (isWhole) 0x44 else 0x80, id = id, token = token))
            return
        }
        if (code == 3) {
            check(path == "bond/control") { "$path is not written" }
            val value = message.drop(4 + token.size).dropWhile { it != 0xFF.toByte() }.drop(1)
            check(value[0].toInt() == 0x08) { "the window is the first field" }
            if (knowsBondWindow) bondWindow = value.drop(1).foldIndexed(0) { index, sum, byte -> sum or ((byte.toInt() and 0x7F) shl (7 * index)) }
            message(coap(type = 2, code = if (knowsBondWindow) 0x44 else 0x84, id = id, token = token))
            return
        }
        if (waitsForSetup && path == "liveactivity") {
            message(coap(type = 2, code = 0xA0, id = id, token = token, payload = fields(1 to "org.example", 2 to 9, 3 to "not now")))
            return
        }
        val content = when (path) {
            "md/606" -> deviceInfo
            "liveactivity" -> liveActivity
            else -> null
        }
        val answer = if (content == null) 0x84 else 0x45
        if (answersSeparately) {
            check(type == 0)
            message(coap(type = 2, code = 0, id = id, token = ByteArray(0)))
            message(coap(type = 0, code = answer, id = ++messages, token = token, payload = content ?: ByteArray(0)))
        } else {
            message(coap(type = 2, code = answer, id = id, token = token, payload = content ?: ByteArray(0)))
        }
    }

    private fun onRecords(path: String, content: ByteArray) {
        if (!takesRecords) return
        when (path) {
            "sb/records" -> FakeRecord(content).let { records[it.id] = it }
            "sb/delete-records" -> FakeRecord.idsIn(content).forEach { check(records.remove(it) != null) { "it has no such record" } }
            else -> error("$path is not posted to")
        }
    }

    /** One part of a long content, as RFC 7959 has it: read with option 23, written with option 27. */
    private fun onBlock(message: ByteArray, code: Int, path: String, id: Int, token: ByteArray) {
        val options = optionsOf(message, 4 + token.size)
        if (code == 1) {
            check(path == "sync/dump") { "$path is not read" }
            val block = options.first.getValue(23)
            val asked = 16 shl (block and 7)
            val size = minOf(asked, blockSize)
            val from = (block shr 4) * asked
            val part = syncRequest.copyOfRange(from, minOf(from + size, syncRequest.size))
            val answer = number((((from / size) shl 4) or (if (from + size < syncRequest.size) 8 else 0) or size.countTrailingZeroBits() - 4).toLong(), 3)
            message(bytes(0x60 or token.size, 0x45) + number(id.toLong(), 2) + token + bytes(0xD3, 23 - 13) + answer + bytes(0xFF) + part)
            return
        }
        check(path == "sync/response") { "$path is not written" }
        val block = options.first.getValue(27)
        val from = (block shr 4) * (16 shl (block and 7))
        if (from == 0) written.reset()
        check(from == written.size()) { "a part from $from, after ${written.size()} bytes" }
        written.write(options.second)
        val more = block and 8 != 0
        if (!more) {
            syncAnswer = written.toByteArray()
            if (endsSetup?.contentEquals(syncAnswer) == true) waitsForSetup = false
        }
        val answer = number((((block shr 4) shl 4) or (block and 8) or minOf(block and 7, blockSize.countTrailingZeroBits() - 4)).toLong(), 3)
        message(bytes(0x60 or token.size, if (more) 0x5F else 0x44) + number(id.toLong(), 2) + token + bytes(0xD3, 27 - 13) + answer)
    }

    /** The numbered options of [message] past its path, each as a number, and its content. */
    private fun optionsOf(message: ByteArray, from: Int): Pair<Map<Int, Int>, ByteArray> {
        val options = mutableMapOf<Int, Int>()
        var at = from
        var option = 0
        while (at < message.size && message[at] != 0xFF.toByte()) {
            val step = int(message, at, 1) shr 4
            val short = int(message, at, 1) and 0x0F
            at++
            option += if (step == 13) 13 + int(message, at++, 1) else step
            val size = if (short == 13) 13 + int(message, at++, 1) else short
            if (option > 11) options[option] = int(message, at, size)
            at += size
        }
        return options to message.copyOfRange(minOf(at + 1, message.size), message.size)
    }

    private fun message(coap: ByteArray) = packet(sealed(0x17, coap))

    private fun packet(datagram: ByteArray) {
        val udp = number(49_152, 2) + number(5_684, 2) + number(datagram.size + 8L, 2) + bytes(0, 0) + datagram
        val ip = bytes(0x45, 0) + number(udp.size + 20L, 2) + bytes(0, 1, 0, 0, 64, 17, 0, 0) + TRACKER + PHONE + udp
        for (at in ip.indices step maxFrame - 1) {
            send(byteArrayOf(outgoingNumber.toByte()) + ip.copyOfRange(at, minOf(at + maxFrame - 1, ip.size)))
            outgoingNumber = (outgoingNumber + 1) and 0x1F
        }
    }

    private fun send(frame: ByteArray) {
        outgoing.trySend(frame)
    }

    private fun record(type: Int, body: ByteArray) =
        bytes(type, 0xFE, 0xFD, 0, 0) + number(plainRecords++, 6) + number(body.size.toLong(), 2) + body

    private fun sealed(type: Int, plaintext: ByteArray): ByteArray {
        val nonce = bytes(0, 1) + number(sealedRecords++, 6)
        val associated = nonce + bytes(type, 0xFE, 0xFD) + number(plaintext.size.toLong(), 2)
        val body = nonce + checkNotNull(AesCcm.encrypt(keys.copyOfRange(0, 16), keys.copyOfRange(32, 36) + nonce, associated, plaintext, 16))
        return bytes(type, 0xFE, 0xFD) + nonce + number(body.size.toLong(), 2) + body
    }

    private fun open(header: ByteArray, body: ByteArray): ByteArray? {
        val size = body.size - 24
        val associated = header.copyOfRange(3, 11) + header.copyOfRange(0, 3) + number(size.toLong(), 2)
        val nonce = keys.copyOfRange(36, 40) + body.copyOf(8)
        return AesCcm.decrypt(keys.copyOfRange(16, 32), nonce, associated, body.copyOfRange(8, 8 + size), body.copyOfRange(8 + size, body.size))
    }

    private fun handshake(type: Int, sequence: Int, body: ByteArray): ByteArray {
        val size = number(body.size.toLong(), 3)
        return bytes(type) + size + bytes(0, sequence, 0, 0, 0) + size + body
    }

    private fun coap(type: Int, code: Int, id: Int, token: ByteArray, path: String = "", payload: ByteArray = ByteArray(0)): ByteArray {
        var message = bytes(0x40 or (type shl 4) or token.size, code) + number(id.toLong(), 2) + token
        path.split('/').filter { it.isNotEmpty() }.forEachIndexed { index, segment ->
            message += bytes(((if (index == 0) 11 else 0) shl 4) or segment.length) + segment.encodeToByteArray()
        }
        return if (payload.isEmpty()) message else message + bytes(0xFF) + payload
    }

    private fun pathOf(message: ByteArray, from: Int): String {
        val segments = mutableListOf<String>()
        var at = from
        var option = 0
        while (at < message.size && message[at] != 0xFF.toByte()) {
            option += int(message, at, 1) shr 4
            if (option != 11) break
            val short = int(message, at++, 1) and 0x0F
            val size = if (short == 13) 13 + int(message, at++, 1) else short
            segments += message.copyOfRange(at, at + size).decodeToString()
            at += size
        }
        return segments.joinToString("/")
    }

    private fun prf(secret: ByteArray, label: String, seed: ByteArray, size: Int): ByteArray {
        fun hmac(data: ByteArray) = Mac.getInstance("HmacSHA256").run {
            init(SecretKeySpec(secret, algorithm))
            doFinal(data)
        }
        val start = label.encodeToByteArray() + seed
        val links = generateSequence(hmac(start)) { hmac(it) }
        return links.map { hmac(it + start) }.take(size / 32 + 1).reduce(ByteArray::plus).copyOf(size)
    }

    private fun sha256(data: ByteArray) = MessageDigest.getInstance("SHA-256").digest(data)

    public companion object {
        /** A made-up key, no tracker's. */
        public val KEY: FitbitKey = FitbitKey("1234ABCD", "000102030405060708090a0b0c0d0e0f".hexToByteArray())

        private val TRACKER = bytes(169, 254, 0, 3)
        private val PHONE = bytes(169, 254, 0, 2)

        /** `liveactivity`, with the fields a test names. */
        public fun live(
            steps: Int? = null,
            distanceMillimetres: Int? = null,
            heartRate: Int? = null,
            calories: Int? = null,
            confidence: Int? = null,
        ): ByteArray = fields(
            *listOfNotNull(
                1 to 1_798_300_800,
                steps?.let { 2 to it },
                distanceMillimetres?.let { 3 to it },
                calories?.let { 4 to it },
                heartRate?.let { 7 to it },
                confidence?.let { 8 to it },
            ).toTypedArray(),
        )

        /** A protobuf message of [fields]: a number each, or a text. */
        public fun fields(vararg fields: Pair<Int, Any>): ByteArray {
            val out = ByteArrayOutputStream()
            fun varint(value: Long) {
                var rest = value
                while (rest >= 0x80) {
                    out.write((rest.toInt() and 0x7F) or 0x80)
                    rest = rest ushr 7
                }
                out.write(rest.toInt())
            }
            for ((field, value) in fields) {
                if (value is Int) {
                    varint(field * 8L)
                    varint(value.toLong())
                } else {
                    val text = value.toString().encodeToByteArray()
                    varint(field * 8L + 2)
                    varint(text.size.toLong())
                    out.write(text)
                }
            }
            return out.toByteArray()
        }

        private fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }

        private fun number(value: Long, size: Int) = ByteArray(size) { (value shr (8 * (size - 1 - it))).toByte() }

        private fun int(bytes: ByteArray, at: Int, size: Int): Int = (at until at + size).fold(0) { value, i -> (value shl 8) or (bytes[i].toInt() and 0xFF) }
    }
}
