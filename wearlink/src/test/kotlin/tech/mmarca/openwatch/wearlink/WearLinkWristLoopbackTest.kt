package tech.mmarca.openwatch.wearlink

import java.io.ByteArrayInputStream
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.util.Base64
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The wrist's way back over piped streams: the phone's server on its own thread, the watch's
 * client driven by the test, a phone in memory that knows its watches and what it relayed to
 * each. And the whole exchange, line for line: the phone's hello with `nb`, a notification with
 * its actions, and the watch dialling back an action, a reply and a dismissal.
 */
class WearLinkWristLoopbackTest {

    private val token = WearLinkToken.generate()
    private val phone = MemoryPhone().apply {
        watches += MemoryPhone.Watch(WATCH_KEY, WATCH, token).apply { relayed[42] = ACTIONS }
    }

    private fun hello(token: String = this.token, version: Int = WearLinkProtocol.VERSION) =
        WearLinkProtocol.Hello(version, emptySet(), token, "Galaxy Watch8 (89FZ)")

    private fun send(request: WearLinkWrist.Request, link: WristLink = WristLink(phone), hello: WearLinkProtocol.Hello = hello()) =
        WearLinkWristClient.send(link.watch, hello, request)

    @Test
    fun `a switched-on watch with its token says hello, taps an action, and the phone does it`() {
        val link = WristLink(phone)

        assertEquals(WearLinkWristClient.Outcome.DONE, send(WearLinkWrist.Request.Act(42, 1), link))

        assertEquals(listOf("act $WATCH_KEY 42 1"), phone.done)
        assertEquals(WearLinkWristServer.Outcome.SERVED, link.outcome())
    }

    @Test
    fun `a wrong token, an unknown watch and a watch switched off are refused alike, and nothing is done`() {
        val wrong = WristLink(phone)
        assertEquals(WearLinkWristClient.Outcome.UNAUTHORIZED, send(WearLinkWrist.Request.Dismiss(42), wrong, hello(WearLinkToken.generate())))
        assertEquals(WearLinkWristServer.Outcome.UNAUTHORIZED, wrong.outcome())

        val unknown = WristLink(phone, address = "AA:BB:CC:DD:EE:99")
        assertEquals(WearLinkWristClient.Outcome.UNAUTHORIZED, send(WearLinkWrist.Request.Dismiss(42), unknown))
        assertEquals(WearLinkWristServer.Outcome.UNAUTHORIZED, unknown.outcome())

        phone.watches.single().switchedOn = false
        val off = WristLink(phone)
        assertEquals(WearLinkWristClient.Outcome.UNAUTHORIZED, send(WearLinkWrist.Request.Dismiss(42), off))
        assertEquals(WearLinkWristServer.Outcome.UNAUTHORIZED, off.outcome())

        assertEquals(emptyList<String>(), phone.done)
    }

    @Test
    fun `of two watches at one address the one whose token matches is the one acted for`() {
        val other = WearLinkToken.generate()
        phone.watches += MemoryPhone.Watch("other", WATCH, other).apply { relayed[7] = ACTIONS }

        assertEquals(WearLinkWristClient.Outcome.DONE, send(WearLinkWrist.Request.Dismiss(7), hello = hello(other)))
        // The first watch never got 7.
        assertEquals(WearLinkWristClient.Outcome.GONE, send(WearLinkWrist.Request.Dismiss(7)))
        assertEquals(listOf("dismiss other 7"), phone.done)
    }

    @Test
    fun `a notification the phone let go of, or never sent this watch, is gone, and an action it did not offer is a bad request`() {
        assertEquals(WearLinkWristClient.Outcome.GONE, send(WearLinkWrist.Request.Act(9, 1)))
        assertEquals(WearLinkWristClient.Outcome.BAD_REQUEST, send(WearLinkWrist.Request.Act(42, 5)))
        // A reply carries text; tapped as a button it is refused.
        assertEquals(WearLinkWristClient.Outcome.BAD_REQUEST, send(WearLinkWrist.Request.Act(42, 0)))
        assertEquals(WearLinkWristClient.Outcome.BAD_REQUEST, send(WearLinkWrist.Request.Reply(42, 1, "Hi")))
        phone.gone += 42
        assertEquals(WearLinkWristClient.Outcome.GONE, send(WearLinkWrist.Request.Dismiss(42)))

        assertEquals(emptyList<String>(), phone.done)
    }

    @Test
    fun `a reply over two lines is put together on the phone and fired on its last`() {
        val text = "See you at the station at six, by the clock. ".repeat(8)
        assertEquals(2, WearLinkWrist.lines(WearLinkWrist.Request.Reply(42, 0, text)).size)
        val link = WristLink(phone)

        assertEquals(WearLinkWristClient.Outcome.DONE, send(WearLinkWrist.Request.Reply(42, 0, text), link))

        assertEquals(listOf("reply $WATCH_KEY 42 0 $text"), phone.done)
        assertEquals(WearLinkWristServer.Outcome.SERVED, link.outcome())
    }

    @Test
    fun `a line over the limit ends the connection, and a hello that does not read is named`() {
        val long = WristLink(phone)
        val writer = LineWriter(long.watch.output)
        val reader = LineReader(long.watch.input)
        writer.line(WearLinkProtocol.formatHello(hello()))
        writer.flush()
        assertEquals("OK 5", reader.readLine())
        writer.line("NT_REPLY 42 0 0 1 " + "Q".repeat(600))
        writer.flush()
        assertEquals(WearLinkWristServer.Outcome.PROTOCOL_ERROR, long.outcome())
        assertEquals(emptyList<String>(), phone.done)

        val bad = WristLink(phone)
        LineWriter(bad.watch.output).apply { line("NT_DISMISS 42"); flush() }
        assertEquals("ERROR bad_hello", LineReader(bad.watch.input).readLine())
        bad.watch.close()
        assertEquals(WearLinkWristServer.Outcome.BAD_HELLO, bad.outcome())
    }

    @Test
    fun `an older watch is told the versions, a silent one is cut off, and a third at once is told the phone is busy`() {
        val old = WristLink(phone)
        assertEquals(WearLinkWristClient.Outcome.REFUSED, send(WearLinkWrist.Request.Dismiss(42), old, hello(version = 4)))
        assertEquals(WearLinkWristServer.Outcome.VERSION_MISMATCH, old.outcome())

        val quick = WearLinkWristServer(phone, WearLinkWristServer.Options(helloTimeoutMillis = 200))
        val silent = WristLink(phone, server = quick)
        val outcome = silent.outcome(seconds = 3)
        assertTrue("$outcome", outcome == WearLinkWristServer.Outcome.NO_HELLO || outcome == WearLinkWristServer.Outcome.PROTOCOL_ERROR)

        val shared = WearLinkWristServer(phone)
        val one = WristLink(phone, server = shared)
        val two = WristLink(phone, server = shared)
        for (link in listOf(one, two)) {
            LineWriter(link.watch.output).apply { line(WearLinkProtocol.formatHello(hello())); flush() }
            assertEquals("OK 5", LineReader(link.watch.input).readLine())
        }
        assertEquals(WearLinkWristClient.Outcome.REFUSED, send(WearLinkWrist.Request.Dismiss(42), WristLink(phone, server = shared)))
        one.watch.close()
        two.watch.close()
        assertEquals(WearLinkWristServer.Outcome.SERVED, one.outcome())
    }

    @Test
    fun `a watch that hung up before it is told the phone is busy ends its own connection alone`() {
        val server = WearLinkWristServer(phone, WearLinkWristServer.Options(maxClients = 0))
        var closed = false
        val gone = WearLinkConnection(ByteArrayInputStream(ByteArray(0)), HungUpOutput, WATCH) { closed = true }

        assertEquals(WearLinkWristServer.Outcome.PROTOCOL_ERROR, server.serve(gone))
        assertTrue(closed)
        assertEquals(0, server.activeClients)
    }

    @Test
    fun `the phone says it listens, sends the actions, and the watch dials back an action, a reply and a dismissal, line for line`() {
        val loopback = Loopback().also { it.trust.tokens[it.phoneAddress] = token }
        loopback.handler.announced += WearLinkProtocol.CAP_NOTIFICATIONS
        val forward = Transcript()
        val link = loopback.connect(forward)
        val phoneHello = WearLinkProtocol.Hello(
            WearLinkProtocol.VERSION,
            setOf(WearLinkProtocol.CAP_CLOCK, WearLinkProtocol.CAP_BODY_COMPOSITION, WearLinkProtocol.CAP_WRIST_ACTIONS),
            token,
            "Pixel 6 Pro",
        )
        val session = (WearLinkClient.hello(link.clientConnection, phoneHello) as WearLinkOutcome.Ok).value
        val ana = RelayedNotification(42, "Signal", "Ana", "On my way", 1_764_400_000_000L, ACTIONS)
        session.pushNotifications(keep = null, deleted = emptyList(), posted = listOf(ana))
        session.close()
        assertEquals(WearLinkServer.Outcome.SERVED, link.serverOutcome())

        val end = "< END 0 0"
        assertEquals(
            listOf(
                "> HELLO 5 bc,nb,tm $token Pixel 6 Pro",
                "< OK 5 as,hr,hv,nt,sm,st,tm 1763800000000 Galaxy Watch8 (89FZ)",
                "> NT_PUT 42 0 0 app U2lnbmFs", end,
                "> NT_PUT 42 1 0 title QW5h", end,
                "> NT_PUT 42 2 0 body T24gbXkgd2F5", end,
                "> NT_PUT 42 3 0 actions MCByIFJlcGx5CjEgcCBNYXJrIGFzIHJlYWQ", end,
                "> NT_PUT 42 4 1 when 1764400000000", end,
            ),
            forward.lines,
        )
        assertEquals(setOf("bc", "nb", "tm"), loopback.handler.phoneCapabilities[loopback.phoneAddress])
        assertEquals(ACTIONS, loopback.handler.shown.getValue(42).second.actions)

        // The watch's side now: `>` watch to phone, `<` phone to watch, one connection a request.
        val back = Transcript()
        val reply = "See you at the station at six, by the clock. ".repeat(8)
        val encoded = Base64.getUrlEncoder().withoutPadding().encodeToString(reply.toByteArray())
        for (request in listOf(WearLinkWrist.Request.Act(42, 1), WearLinkWrist.Request.Reply(42, 0, reply), WearLinkWrist.Request.Dismiss(42))) {
            assertEquals(WearLinkWristClient.Outcome.DONE, send(request, WristLink(phone, back)))
        }
        val wrong = WearLinkToken.generate()
        assertEquals(WearLinkWristClient.Outcome.UNAUTHORIZED, send(WearLinkWrist.Request.Dismiss(42), WristLink(phone, back), hello(wrong)))

        val hello = "> HELLO 5 - $token Galaxy Watch8 (89FZ)"
        assertEquals(
            listOf(
                hello, "< OK 5", "> NT_ACT 42 1", end,
                hello, "< OK 5", "> NT_REPLY 42 0 0 0 ${encoded.take(400)}", end, "> NT_REPLY 42 0 1 1 ${encoded.drop(400)}", end,
                hello, "< OK 5", "> NT_DISMISS 42", end,
                "> HELLO 5 - $wrong Galaxy Watch8 (89FZ)", "< UNAUTHORIZED",
            ),
            back.lines,
        )
        assertEquals(listOf("act $WATCH_KEY 42 1", "reply $WATCH_KEY 42 0 $reply", "dismiss $WATCH_KEY 42"), phone.done)
    }

    /** One connection from the watch to [server] over pipes; closing either end closes both, its lines kept in [transcript]. */
    private class WristLink(
        phone: MemoryPhone,
        transcript: Transcript? = null,
        address: String = WATCH,
        server: WearLinkWristServer = WearLinkWristServer(phone),
    ) {
        private val toPhone = PipedOutputStream()
        private val toWatch = PipedOutputStream()
        private val phoneInput = PipedInputStream(toPhone, BUFFER)
        private val watchInput = PipedInputStream(toWatch, BUFFER)
        private val outcome = AtomicReference<WearLinkWristServer.Outcome?>()
        private val served = CountDownLatch(1)

        private fun closeAll() {
            runCatching { toPhone.close() }
            runCatching { toWatch.close() }
            runCatching { phoneInput.close() }
            runCatching { watchInput.close() }
        }

        val watch = WearLinkConnection(transcript?.received(watchInput) ?: watchInput, transcript?.sent(toPhone) ?: toPhone, "phone") { closeAll() }
        private val phoneEnd = WearLinkConnection(phoneInput, toWatch, address) { closeAll() }

        init {
            Thread({
                outcome.set(server.serve(phoneEnd))
                served.countDown()
            }, "wrist-phone").apply {
                isDaemon = true
                start()
            }
        }

        fun outcome(seconds: Long = 5): WearLinkWristServer.Outcome? {
            served.await(seconds, TimeUnit.SECONDS)
            return outcome.get()
        }
    }

    /** A phone in memory: its registered watches, what it relayed to each, what it let go of, and what it did. */
    private class MemoryPhone : WearLinkWristHandler {
        class Watch(val key: String, val address: String, val token: String, var switchedOn: Boolean = true) {
            val relayed = HashMap<Int, List<RelayedAction>>()
        }

        val watches: MutableList<Watch> = Collections.synchronizedList(ArrayList())
        val gone: MutableSet<Int> = Collections.synchronizedSet(HashSet())
        val done: MutableList<String> = Collections.synchronizedList(ArrayList())

        override fun peersAt(peerAddress: String): List<WearLinkWristPeer> =
            watches.filter { it.address == peerAddress && it.switchedOn }.map { WearLinkWristPeer(it.key, it.token) }

        override fun dismiss(peer: String, id: Int): WearLinkWrist.Result =
            check(peer, id) { done += "dismiss $peer $id" }

        override fun act(peer: String, id: Int, index: Int): WearLinkWrist.Result =
            check(peer, id, index, reply = false) { done += "act $peer $id $index" }

        override fun reply(peer: String, id: Int, index: Int, text: String): WearLinkWrist.Result =
            check(peer, id, index, reply = true) { done += "reply $peer $id $index $text" }

        private fun check(peer: String, id: Int, index: Int? = null, reply: Boolean = false, act: () -> Unit): WearLinkWrist.Result {
            val offered = watches.first { it.key == peer }.relayed[id] ?: return WearLinkWrist.Result.GONE
            if (index != null && offered.none { it.index == index && (it.kind == RelayedAction.Kind.REPLY) == reply }) return WearLinkWrist.Result.BAD_REQUEST
            if (id in gone) return WearLinkWrist.Result.GONE
            act()
            return WearLinkWrist.Result.DONE
        }
    }

    private companion object {
        const val WATCH = "AA:BB:CC:DD:EE:02"
        const val WATCH_KEY = "watch-1"
        const val BUFFER = 64 * 1024
        val ACTIONS = listOf(RelayedAction(0, RelayedAction.Kind.REPLY, "Reply"), RelayedAction(1, RelayedAction.Kind.PLAIN, "Mark as read"))
    }
}
