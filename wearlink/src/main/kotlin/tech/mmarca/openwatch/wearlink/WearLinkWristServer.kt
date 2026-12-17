package tech.mmarca.openwatch.wearlink

import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

/** A watch the phone would take a wrist request from: the phone's own key for it, and the token the phone presents to it. */
data class WearLinkWristPeer(val key: String, val token: String)

/** What the phone does with the wrist's requests ([WearLinkWrist]). Called on the connection's thread. */
interface WearLinkWristHandler {
    /**
     * The watches a connection from [peerAddress] may come from: a bonded device that is a Wear OS
     * watch the phone has registered, enabled and switched on for notifications, each with the token
     * the phone presents to it. Empty refuses the hello. The server compares the hello's token with
     * each in constant time, and names the one that matches to the requests that follow.
     */
    fun peersAt(peerAddress: String): List<WearLinkWristPeer>

    /** The watch [peer] cleared notification [id]: the phone clears it too. */
    fun dismiss(peer: String, id: Int): WearLinkWrist.Result

    /** The watch [peer] tapped action [index] of notification [id]. */
    fun act(peer: String, id: Int, index: Int): WearLinkWrist.Result

    /** The watch [peer] answered the reply action [index] of notification [id] with [text]. */
    fun reply(peer: String, id: Int, index: Int, text: String): WearLinkWrist.Result
}

/**
 * The phone's end of the wrist's way back, from the watch's hello to its close, on the caller's
 * thread (the phone keeps one thread per accepted watch). The hello decides: only an `OK` opens
 * the request loop, which ends when the watch closes. Watchdogs close the socket when the watch
 * never says hello, goes quiet, or stays too long; beyond [Options.maxClients] at once the next
 * gets `ERROR busy`.
 */
class WearLinkWristServer(
    private val handler: WearLinkWristHandler,
    private val options: Options = Options(),
) {

    data class Options(
        /** The watch must say hello within this. */
        val helloTimeoutMillis: Long = 5_000L,
        /** Between requests on an open connection. */
        val idleTimeoutMillis: Long = 15_000L,
        /** One connection may not live longer than this: a watch sends one request and goes. */
        val maxLifetimeMillis: Long = 120_000L,
        /** Beyond this many connections at once, the next gets `ERROR busy`. */
        val maxClients: Int = 2,
        /** After a refusal, how long to wait for the watch to close before closing. */
        val refusalCloseWaitMillis: Long = 2_000L,
        /** The versions the phone speaks; a test gives another range. */
        val versions: IntRange = WearLinkProtocol.MIN_VERSION..WearLinkProtocol.VERSION,
    )

    /** How a connection ended; [IDLE] is a served watch that went quiet past the idle timeout. */
    enum class Outcome { SERVED, IDLE, UNAUTHORIZED, VERSION_MISMATCH, BAD_HELLO, BUSY, NO_HELLO, PROTOCOL_ERROR, INTERNAL_ERROR }

    private val active = AtomicInteger(0)

    /** Connections being served right now. */
    val activeClients: Int
        get() = active.get()

    fun serve(connection: WearLinkConnection): Outcome {
        val busy = active.incrementAndGet() > options.maxClients
        val lifetime = WearLinkWatchdog(options.maxLifetimeMillis) { connection.close() }
        // The refusal too: a watch that gave up waiting has hung up by now, and an exception left to the
        // caller's thread ends the process, with everything else it runs.
        try {
            if (busy) {
                refuse(connection, WearLinkWrist.formatHelloReply(WearLinkWrist.HelloReply.Error(WearLinkProtocol.ErrorCode.BUSY)))
                return Outcome.BUSY
            }
            return serveInner(connection)
        } catch (_: LineTooLongException) {
            return Outcome.PROTOCOL_ERROR
        } catch (_: IOException) {
            return Outcome.PROTOCOL_ERROR
        } catch (_: RuntimeException) {
            runCatching { LineWriter(connection.output).apply { line(WearLinkProtocol.formatError(WearLinkProtocol.ErrorCode.INTERNAL)); flush() } }
            return Outcome.INTERNAL_ERROR
        } finally {
            lifetime.cancel()
            connection.close()
            active.decrementAndGet()
        }
    }

    private fun serveInner(connection: WearLinkConnection): Outcome {
        val reader = LineReader(connection.input)
        val writer = LineWriter(connection.output)
        val watchdog = WearLinkWatchdog(options.helloTimeoutMillis) { connection.close() }
        try {
            val line = reader.readLine() ?: return Outcome.NO_HELLO
            val hello = WearLinkProtocol.parseHello(line)
            // Below the phone's oldest version is VERSION; a token no watch the phone takes at
            // that address holds, or an address it does not take at all, is one UNAUTHORIZED.
            val refusal = when {
                hello == null -> WearLinkWrist.HelloReply.Error(WearLinkProtocol.ErrorCode.BAD_HELLO) to Outcome.BAD_HELLO
                hello.version < options.versions.first ->
                    WearLinkWrist.HelloReply.VersionMismatch(options.versions.first, options.versions.last) to Outcome.VERSION_MISMATCH
                else -> null
            }
            val peer = if (refusal == null && hello != null) matching(connection.peerAddress, hello.token) else null
            if (hello == null || peer == null) {
                val (reply, outcome) = refusal ?: (WearLinkWrist.HelloReply.Unauthorized to Outcome.UNAUTHORIZED)
                watchdog.cancel()
                refuse(connection, WearLinkWrist.formatHelloReply(reply))
                return outcome
            }
            // The highest version both speak: the watch's own when the phone speaks it, and the watch checks it.
            writer.line(WearLinkWrist.formatHelloReply(WearLinkWrist.HelloReply.Ok(minOf(hello.version, options.versions.last))))
            writer.flush()
            watchdog.reset(options.idleTimeoutMillis)
            val replies = WearLinkWrist.ReplyAssembler()
            while (true) {
                val request = readRequest(reader) ?: return if (watchdog.hasFired) Outcome.IDLE else Outcome.SERVED
                watchdog.reset(options.idleTimeoutMillis)
                writer.line(WearLinkWrist.formatResult(answer(peer, request, replies)))
                writer.flush()
            }
        } finally {
            watchdog.cancel()
        }
    }

    /** The peer at [peerAddress] whose token is [token]; every candidate is compared, in constant time each. */
    private fun matching(peerAddress: String, token: String): String? {
        var match: String? = null
        for (peer in handler.peersAt(peerAddress)) {
            if (WearLinkToken.matches(peer.token, token) && match == null) match = peer.key
        }
        return match
    }

    private fun answer(peer: String, line: String, replies: WearLinkWrist.ReplyAssembler): WearLinkWrist.Result =
        when (val request = WearLinkWrist.parse(line)) {
            null -> WearLinkWrist.Result.BAD_REQUEST
            is WearLinkWrist.Line.Dismiss -> handler.dismiss(peer, request.id)
            is WearLinkWrist.Line.Act -> handler.act(peer, request.id, request.index)
            is WearLinkWrist.Line.ReplyPart -> when (val result = replies.take(request)) {
                WearLinkWrist.ReplyAssembler.Result.Taken -> WearLinkWrist.Result.DONE
                WearLinkWrist.ReplyAssembler.Result.Refused -> WearLinkWrist.Result.BAD_REQUEST
                is WearLinkWrist.ReplyAssembler.Result.Complete -> handler.reply(peer, result.id, result.index, result.text)
            }
        }

    /** The next request, or null once the watch closed: a Bluetooth socket reports a close as an exception. */
    private fun readRequest(reader: LineReader): String? =
        try {
            reader.readLine()
        } catch (e: LineTooLongException) {
            throw e
        } catch (_: IOException) {
            null
        }

    /** Sends one refusal line, then waits briefly for the watch to close so the line is not dropped with the socket. */
    private fun refuse(connection: WearLinkConnection, line: String) {
        val writer = LineWriter(connection.output)
        writer.line(line)
        writer.flush()
        val watchdog = WearLinkWatchdog(options.refusalCloseWaitMillis) { connection.close() }
        try {
            while (connection.input.read() >= 0) Unit
        } catch (_: IOException) {
            // The watchdog or the watch closed it.
        } finally {
            watchdog.cancel()
        }
    }
}

/**
 * The watch's end of the wrist's way back: says hello on a fresh connection to the phone, sends
 * one request line by line, reads each answer, and closes. Blocking; the caller owns the time it
 * may take (closing the connection unblocks every read here).
 */
object WearLinkWristClient {

    /** What one request came to. */
    enum class Outcome {
        /** The phone did it. */
        DONE,

        /** The phone no longer has the notification. */
        GONE,

        /** The phone refused the request as malformed, or one it did not offer. */
        BAD_REQUEST,

        /** The phone does not take requests from this watch with this token. */
        UNAUTHORIZED,

        /** The phone was busy, speaks no version in common, or could not serve. */
        REFUSED,

        /** The connection ended before the answer. */
        CLOSED,

        /** The phone answered something the protocol does not allow. */
        PROTOCOL_ERROR,
    }

    /** The versions this build speaks. */
    val VERSIONS: IntRange = WearLinkProtocol.MIN_VERSION..WearLinkProtocol.VERSION

    /** Says [hello] on [connection], sends [request], and closes [connection] whatever came of it. */
    fun send(connection: WearLinkConnection, hello: WearLinkProtocol.Hello, request: WearLinkWrist.Request): Outcome {
        val reader = LineReader(connection.input)
        val writer = LineWriter(connection.output)
        return try {
            writer.line(WearLinkProtocol.formatHello(hello))
            writer.flush()
            val reply = reader.readLine() ?: return Outcome.CLOSED
            when (val parsed = WearLinkWrist.parseHelloReply(reply)) {
                null -> return Outcome.PROTOCOL_ERROR
                is WearLinkWrist.HelloReply.Ok -> if (parsed.version !in VERSIONS) return Outcome.REFUSED
                WearLinkWrist.HelloReply.Unauthorized -> return Outcome.UNAUTHORIZED
                is WearLinkWrist.HelloReply.VersionMismatch, is WearLinkWrist.HelloReply.Error -> return Outcome.REFUSED
            }
            for (line in WearLinkWrist.lines(request)) {
                writer.line(line)
                writer.flush()
                val answer = reader.readLine() ?: return Outcome.CLOSED
                when (WearLinkWrist.parseResult(answer)) {
                    null -> return Outcome.PROTOCOL_ERROR
                    WearLinkWrist.Result.DONE -> Unit
                    WearLinkWrist.Result.GONE -> return Outcome.GONE
                    WearLinkWrist.Result.BAD_REQUEST -> return Outcome.BAD_REQUEST
                }
            }
            Outcome.DONE
        } catch (_: LineTooLongException) {
            Outcome.PROTOCOL_ERROR
        } catch (_: IOException) {
            Outcome.CLOSED
        } finally {
            connection.close()
        }
    }
}
