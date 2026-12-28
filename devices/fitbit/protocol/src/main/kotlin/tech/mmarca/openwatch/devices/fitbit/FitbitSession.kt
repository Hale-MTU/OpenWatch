package tech.mmarca.openwatch.devices.fitbit

import java.io.ByteArrayOutputStream
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The link a session talks over, as the protocol needs it: no Bluetooth type in it, so a test
 * stands a tracker up behind it. Whoever opens the link has the tracker's notifications on
 * before the session starts.
 */
public interface FitbitTransport {

    /** The most bytes one write carries. */
    public val maxFrame: Int

    /** Writes one frame, in the order of the calls. */
    public suspend fun write(frame: ByteArray)

    /** The tracker's next frame. Fails once the link is gone. */
    public suspend fun read(): ByteArray

    /** Whether the link may go slowly, to spare both batteries, as nobody waits for an answer. A link that knows one pace ignores it. */
    public fun rest(resting: Boolean) {}

    /**
     * Each time the tracker says whether it asks for the phone's position, the last time included: a
     * workout on it that uses the phone's GPS begins, or ends. It says so beside the session, as a
     * client of the phone's.
     */
    public val positionAsks: Flow<Boolean> get() = emptyFlow()

    /** What the tracker reads as the phone's position from now on, null for nothing at all; it is told of it at once if [tell]. */
    public fun putPosition(value: ByteArray?, tell: Boolean) {}
}

/** Where opening a session stands, for a screen to show. */
public enum class FitbitSessionStep {
    /** The two ends of the link agree to start over. */
    LINKING,

    /** The tracker names its key and proves it holds it. */
    PROVING,
}

/**
 * A session with a tracker, once [open] has it up: requests, each answered with one message.
 * The tracker talks too, to say something happened; it is told it was heard, and nothing else.
 */
public class FitbitSession private constructor(
    private val transport: FitbitTransport,
    keys: List<FitbitKey>,
    private val random: SecureRandom,
    private val epochSeconds: () -> Long,
    private val log: (String) -> Unit,
) {
    private val link = Gattlink()
    private val dtls = DtlsServer({ id -> keys.firstOrNull { it.id == id } }, random, epochSeconds)
    private val linked = CompletableDeferred<Unit>()
    private val proven = CompletableDeferred<Unit>()

    /** What waits to be written, packet by packet: the frames of two never mix. */
    private val outbox = Channel<Outgoing>(Channel.UNLIMITED)
    private val acknowledged = Channel<Unit>(Channel.CONFLATED)

    /** The requests under way, by their token. */
    private val awaited = ConcurrentHashMap<String, CompletableDeferred<Coap>>()

    /** The two ends as the tracker's last datagram had them. */
    @Volatile
    private var ends: Pair<UdpEnd, UdpEnd>? = null

    @Volatile
    private var closed = false
    private val over = Job()

    /** Which of the keys the tracker took, by its number. */
    @Volatile
    public var keyId: String = ""
        private set

    private val _events = MutableSharedFlow<FitbitEvent>(replay = 16, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /** What the tracker says happened, the last few times included: it speaks as soon as the session is up, before anyone listens. */
    public val events: SharedFlow<FitbitEvent> = _events.asSharedFlow()

    private val _answers = MutableSharedFlow<FitbitAnswer>(extraBufferCapacity = 16)

    /** What the wearer does on the tracker with what it was sent to [show], from when it is listened to on. */
    public val answers: SharedFlow<FitbitAnswer> = _answers.asSharedFlow()

    /** Whether the tracker said last that it was taken off. One that said nothing yet is on, as far as anyone knows. */
    @Volatile
    private var isOffWrist = false

    private var packets = 0
    private var requests = random.nextInt()

    /** What to write: a datagram as it is, or a message to seal as one; and what the session ends with once it is written. */
    private class Outgoing(val bytes: ByteArray, val isMessage: Boolean = false, val then: FitbitException? = null)

    /** What the tracker says of itself. */
    public suspend fun deviceInfo(): FitbitDeviceInfo =
        get("md/606", FitbitDeviceInfo::parse).also { log("its clock is ${it.clockAgainst(epochSeconds())}") }

    /** What the tracker measures now, and has counted today. Off the wrist it may still see a pulse where there is none: that is no heart rate. */
    public suspend fun liveActivity(): FitbitLiveActivity =
        get("liveactivity", FitbitLiveActivity::parse).let { if (isOffWrist) it.copy(heartRateBpm = null) else it }

    /**
     * Has the tracker show [notification], as the record [record] ([FitbitRecordIds]); [quietly], in
     * place of what it has as that record, without popping up. Fails with a [FitbitRefusalException] when it will not.
     */
    public suspend fun show(record: Int, notification: FitbitNotification, quietly: Boolean = false) {
        request(Coap.POST, "sb/records", notification.encode(record, quietly))
    }

    /** Has the tracker take down what it was sent as [records]. */
    public suspend fun takeDown(records: List<Int>) {
        if (records.isNotEmpty()) request(Coap.POST, "sb/delete-records", FitbitNotification.takeDown(records))
    }

    /** Each time the tracker says whether a workout on it asks for the phone's position, the last time included. */
    public val positionAsks: Flow<Boolean> get() = transport.positionAsks

    /** Has the tracker know where the phone is: it is sent a [position] that was found, and can read any other. Null gives it nothing to read. */
    public fun tell(position: FitbitPosition?) {
        transport.putPosition(position?.encode(), tell = position is FitbitPosition.At)
    }

    /** Tells the tracker about where the phone is, for its own GPS to find itself sooner. Fails with a [FitbitRefusalException] when it will not have it. */
    public suspend fun hint(position: FitbitPosition.At) {
        request(Coap.PUT, "location/hint", position.encodeHint())
    }

    /** Returns once the session is over, whatever ended it: for whoever waits for something else than an answer. */
    public suspend fun awaitEnd() {
        over.join()
    }

    /**
     * What the tracker answers a read of [path] with, as it is, for a build that looks into a
     * tracker. Fails with a [FitbitRefusalException] that names the refusal.
     */
    public suspend fun read(path: String): ByteArray {
        val content = ByteArrayOutputStream()
        var answer = exchange(Coap.GET, path)
        while (true) {
            content.write(answer.payload)
            val got = answer.asked ?: break
            if (!got.more) break
            if (answer.payload.size != got.size || content.size() > LARGEST_CONTENT) throw FitbitAnswerException("$path cannot be read")
            answer = exchange(Coap.GET, path, asked = Coap.Block(content.size(), got.size, more = false))
            if (answer.asked?.offset != content.size()) throw FitbitAnswerException("$path came out of turn")
        }
        log("$path -> ${content.size()} bytes")
        return content.toByteArray()
    }

    /**
     * Has the tracker take a request to bond for the next [seconds], 255 at most. Outside of that
     * it leaves one from a phone unanswered.
     */
    public suspend fun allowBond(seconds: Int) {
        require(seconds in 0..255) { "$seconds seconds" }
        request(Coap.PUT, "bond/control", if (seconds < 0x80) byteArrayOf(BOND_SECONDS, seconds.toByte()) else byteArrayOf(BOND_SECONDS, seconds.toByte(), 1))
    }

    /**
     * What the tracker has for its vendor's servers, as it is: they alone read it, and answer with
     * what [putSyncAnswer] writes. [onProgress] is told the bytes read so far.
     */
    public suspend fun syncRequest(onProgress: (Int) -> Unit = {}): ByteArray {
        val content = ByteArrayOutputStream()
        var block = Coap.Block(0, Coap.Block.LARGEST, more = false)
        while (true) {
            val answer = exchange(Coap.GET, SYNC_REQUEST, asked = block, tries = BLOCK_TRIES)
            val got = answer.asked
            if (got != null && got.offset != content.size()) throw FitbitAnswerException("$SYNC_REQUEST came out of turn")
            content.write(answer.payload)
            onProgress(content.size())
            if (got == null || !got.more) break
            if (answer.payload.size != got.size || content.size() > LARGEST_CONTENT) throw FitbitAnswerException("$SYNC_REQUEST cannot be read")
            block = Coap.Block(content.size(), got.size, more = false)
        }
        log("$SYNC_REQUEST -> ${content.size()} bytes in all")
        return content.toByteArray()
    }

    /** Writes the servers' [answer] to what [syncRequest] read. Returns once the tracker has taken all of it. */
    public suspend fun putSyncAnswer(answer: ByteArray, onProgress: (Int) -> Unit = {}) {
        require(answer.size in 1..LARGEST_CONTENT) { "${answer.size} bytes" }
        var size = Coap.Block.LARGEST
        var at = 0
        while (at < answer.size) {
            val end = minOf(at + size, answer.size)
            val taken = exchange(Coap.PUT, SYNC_ANSWER, answer.copyOfRange(at, end), sent = Coap.Block(at, size, more = end < answer.size), tries = BLOCK_TRIES)
            if (end < answer.size && taken.code != Coap.CONTINUE) throw FitbitAnswerException("$SYNC_ANSWER was taken before its end, ${taken.codeName}")
            at = end
            onProgress(at)
            // The tracker may ask for smaller parts than it was sent.
            size = minOf(size, taken.sent?.size ?: size)
        }
        log("$SYNC_ANSWER <- ${answer.size} bytes in all")
    }

    private suspend fun <T : Any> get(path: String, parse: (ByteArray) -> T?): T =
        parse(request(Coap.GET, path)) ?: throw FitbitAnswerException("$path cannot be read")

    /** What the tracker answers [path] with. */
    private suspend fun request(method: Int, path: String, payload: ByteArray = ByteArray(0)): ByteArray {
        val message = exchange(method, path, payload)
        log("$path -> ${message.codeName}, ${message.payload.size} bytes")
        return message.payload
    }

    /** The tracker's answer to one message, said again up to [tries] times in all while there is none. */
    private suspend fun exchange(
        method: Int,
        path: String,
        payload: ByteArray = ByteArray(0),
        sent: Coap.Block? = null,
        asked: Coap.Block? = null,
        tries: Int = 1,
    ): Coap {
        val number = synchronized(this) { ++requests }
        val token = bigEndian(number.toLong(), 4)
        val answer = CompletableDeferred<Coap>()
        awaited[token.toHexString()] = answer
        try {
            if (closed) throw FitbitSessionLostException("the session is over")
            // Said again under the same number, so a tracker that had it takes it for the same one.
            val request = Coap(Coap.CONFIRMABLE, method, number and 0xFFFF, token, path, payload, sent, asked)
            var message: Coap? = null
            for (attempt in 1..tries) {
                if (attempt > 1) log("$path is asked again")
                send(request)
                message = withTimeoutOrNull(ANSWER) { answer.await() }
                if (message != null) break
            }
            if (message == null) throw FitbitTimeoutException(path)
            if (!message.isSuccess) {
                val refusal = "$path was refused, ${message.codeName}${message.reason?.let { " ($it)" }.orEmpty()}"
                log(refusal)
                throw FitbitRefusalException(refusal)
            }
            return message
        } finally {
            awaited.remove(token.toHexString())
        }
    }

    private suspend fun start(onStep: (FitbitSessionStep) -> Unit) {
        withTimeoutOrNull(LINK) {
            // A write the tracker does not take is not said to be lost: one that comes before the
            // link is encrypted, as it is a moment after a bonded tracker connects, is just dropped.
            while (withTimeoutOrNull(RESET_AGAIN) { linked.await() } == null) {
                link.openAgain()?.let { transport.write(it) }
            }
        } ?: throw FitbitTimeoutException("link reset")
        onStep(FitbitSessionStep.PROVING)
        withTimeoutOrNull(PROOF) { proven.await() } ?: throw FitbitTimeoutException("handshake")
        // The tracker is asked nothing in the moment after it proved itself, as its vendor's app does.
        delay(SETTLE)
    }

    /** Reads the tracker's frames until the link is gone or the session fails. */
    private suspend fun readFrames() {
        while (true) {
            for (event in link.receive(transport.read())) {
                when (event) {
                    is Gattlink.Event.Reply -> transport.write(event.frame)
                    is Gattlink.Event.Packet -> onPacket(event.bytes)
                    Gattlink.Event.Acknowledged -> acknowledged.trySend(Unit)
                    Gattlink.Event.Ready -> {
                        log("link reset")
                        linked.complete(Unit)
                    }
                    Gattlink.Event.Reset -> {
                        log("the tracker started the link over")
                        dtls.reset()
                        // A handshake can begin again on it; a session in use is over.
                        if (proven.isCompleted) throw FitbitSessionLostException("the tracker started over")
                    }
                }
            }
        }
    }

    private suspend fun onPacket(packet: ByteArray) {
        val datagram = IpUdp.parse(packet) ?: return
        ends = datagram.to to datagram.from
        for (event in dtls.receive(datagram.payload)) {
            when (event) {
                is DtlsServer.Event.Send -> outbox.send(Outgoing(event.datagram))
                is DtlsServer.Event.Message -> onMessage(event.bytes)
                is DtlsServer.Event.Established -> {
                    log("session up")
                    keyId = event.keyId
                    proven.complete(Unit)
                }
                is DtlsServer.Event.Ended -> {
                    log("session ended: ${event.error::class.simpleName}")
                    val farewell = event.farewell ?: throw event.error
                    outbox.send(Outgoing(farewell, then = event.error))
                }
            }
        }
    }

    private suspend fun onMessage(bytes: ByteArray) {
        val message = Coap.parse(bytes) ?: return
        when {
            message.isResponse -> {
                awaited[message.token.toHexString()]?.complete(message)
                // An answer that came on its own, not on the word that the request arrived, wants that word too.
                if (message.type == Coap.CONFIRMABLE) send(Coap(Coap.ACKNOWLEDGEMENT, Coap.EMPTY, message.id, ByteArray(0), ""))
            }
            message.type == Coap.CONFIRMABLE && message.code == Coap.POST -> {
                log("the tracker posts ${message.path}, ${message.payload.size} bytes")
                // Which path a tracker answers a notification on is not known: what it says tells it for one.
                val answer = if (message.path in HEARD) null else FitbitAnswer.parse(message.payload)
                if (answer != null) _answers.tryEmit(answer)
                if (message.path in HEARD || answer != null) send(Coap(Coap.ACKNOWLEDGEMENT, Coap.CHANGED, message.id, message.token, message.path))
                if (message.path == EVENTS) FitbitEvent.parse(message.payload).forEach(::happened)
            }
            // Its vendor's app is asked for nothing this way that is known: one that is asked shows here first.
            message.code != Coap.EMPTY -> log("the tracker asks for ${message.path} (${message.code}), and gets no answer")
        }
    }

    private fun happened(event: FitbitEvent) {
        log("the tracker says ${event.name}")
        when (event) {
            FitbitEvent.ON_WRIST -> isOffWrist = false
            FitbitEvent.OFF_WRIST -> isOffWrist = true
            else -> Unit
        }
        _events.tryEmit(event)
    }

    private suspend fun send(message: Coap) = outbox.send(Outgoing(message.encode(), isMessage = true))

    /** Writes what waits, in frames the tracker has room for. */
    private suspend fun writePackets() {
        for (outgoing in outbox) {
            val (from, to) = ends ?: continue
            // Sealed here, by the one that writes, so records go out in the order of their numbers.
            val datagram = (if (outgoing.isMessage) dtls.seal(outgoing.bytes) else outgoing.bytes) ?: continue
            val packet = IpUdp.build(UdpDatagram(from, to, datagram), ++packets and 0xFFFF)
            for (at in packet.indices step transport.maxFrame - 1) {
                transport.write(numbered(packet.copyOfRange(at, minOf(at + transport.maxFrame - 1, packet.size))))
            }
            outgoing.then?.let { throw it }
        }
    }

    /** [payload] as a frame, once the tracker has acknowledged enough of those before; or without its word, when that is overdue. */
    private suspend fun numbered(payload: ByteArray): ByteArray {
        while (true) {
            link.frame(payload)?.let { return it }
            if (withTimeoutOrNull(ROOM) { acknowledged.receive() } == null) {
                log("frames unacknowledged")
                link.assumeArrived()
            }
        }
    }

    /** Whoever still waits for an answer is told there will be none. */
    private fun close() {
        closed = true
        val lost = FitbitSessionLostException("the session is over")
        awaited.values.forEach { it.completeExceptionally(lost) }
        over.complete()
    }

    public companion object {
        /** How long the tracker has to answer the reset, to begin and finish its handshake, and to answer a request. */
        private val LINK = 15.seconds
        private val RESET_AGAIN = 2.seconds
        private val PROOF = 30.seconds
        private val ANSWER = 10.seconds
        private val SETTLE = 1.seconds

        /** How long a frame waits for the tracker's window before it goes out regardless. */
        private val ROOM: Duration = 2.seconds

        /** What the tracker has for its vendor's servers, and where their answer is written. */
        private const val SYNC_REQUEST = "sync/dump"
        private const val SYNC_ANSWER = "sync/response"
        private const val BLOCK_TRIES = 3

        /** Far more than either is: a content that never ends is not read for ever. */
        private const val LARGEST_CONTENT = 8 shl 20

        /** The one field of a bond's window: a number, the first. */
        private const val BOND_SECONDS: Byte = 0x08

        private const val EVENTS = "/events"

        /** What the tracker posts that is answered. The rest its vendor's app answers with content this app has none of. */
        private val HEARD = setOf(EVENTS, "/sync/request", "/md/3d02")

        /**
         * Opens a session over [transport] with whichever of [keys] the tracker names, runs [body]
         * with it, and ends it with [body]. Fails with a [FitbitException] that says why there is
         * no session ([FitbitNoKeyException], [FitbitKeyRefusedException], [FitbitTimeoutException]),
         * or with what [transport] fails with. [log] is told the steps, never a value.
         */
        public suspend fun <T> open(
            transport: FitbitTransport,
            keys: List<FitbitKey>,
            onStep: (FitbitSessionStep) -> Unit = {},
            log: (String) -> Unit = {},
            random: SecureRandom = SecureRandom(),
            epochSeconds: () -> Long = { System.currentTimeMillis() / 1_000 },
            body: suspend (FitbitSession) -> T,
        ): T = coroutineScope {
            val session = FitbitSession(transport, keys, random, epochSeconds, log)
            onStep(FitbitSessionStep.LINKING)
            // Before the tracker is read. It may have asked for a reset itself: answered before it
            // is asked for one, it greets on the answer and again after its own, and a handshake
            // begun on the first greeting fails as if the key were wrong.
            transport.write(session.link.open())
            // Either one failing ends the whole: the scope throws what it failed with.
            val workers = listOf(launch { session.readFrames() }, launch { session.writePackets() })
            try {
                session.start(onStep)
                body(session)
            } finally {
                session.close()
                workers.forEach { it.cancel() }
            }
        }
    }
}
