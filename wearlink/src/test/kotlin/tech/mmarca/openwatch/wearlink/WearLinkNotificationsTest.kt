package tech.mmarca.openwatch.wearlink

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The notification lines, their encoding and their assembly on the watch: pure, no link. */
class WearLinkNotificationsTest {

    private var now = 0L
    private val assembler = WearLinkNotifications.Assembler(clock = { now })

    private fun assemble(notification: RelayedNotification, peer: String = PHONE): RelayedNotification? {
        var done: RelayedNotification? = null
        for (line in WearLinkNotifications.putLines(notification)) {
            val parsed = WearLinkNotifications.parsePut(WearLinkNotifications.format(line))!!
            when (val result = assembler.put(peer, parsed)) {
                is WearLinkNotifications.Assembler.Result.Complete -> done = result.value
                WearLinkNotifications.Assembler.Result.Refused -> return null
                WearLinkNotifications.Assembler.Result.Taken -> Unit
            }
        }
        return done
    }

    @Test
    fun `a short notification is its fields in order, the time last, and comes back whole`() {
        val notification = RelayedNotification(42, "Signal", "Ana", "On my way", 1_764_400_000_000L)
        val lines = WearLinkNotifications.putLines(notification).map(WearLinkNotifications::format)

        assertEquals(
            listOf(
                "NT_PUT 42 0 0 app U2lnbmFs",
                "NT_PUT 42 1 0 title QW5h",
                "NT_PUT 42 2 0 body T24gbXkgd2F5",
                "NT_PUT 42 3 1 when 1764400000000",
            ),
            lines,
        )
        assertEquals(notification, assemble(notification))
        assertEquals(0, assembler.partialCount())
    }

    @Test
    fun `a long non-ASCII body goes over several lines, each within the limit, and is clipped by characters`() {
        // Four-byte characters, past the 1000 a notification keeps: the worst a line can carry.
        val body = "😀".repeat(1200)
        val title = "Ünïcödé ".repeat(20)
        val notification = RelayedNotification(Int.MAX_VALUE, "Ð".repeat(60), title, body, 1L)
        val lines = WearLinkNotifications.putLines(notification)

        assertTrue(lines.size in 3..WearLinkNotifications.MAX_LINES)
        for (line in lines) {
            assertTrue(WearLinkNotifications.format(line).toByteArray(Charsets.UTF_8).size <= WearLinkProtocol.MAX_LINE_LENGTH)
        }
        val back = assemble(notification)!!
        assertEquals("😀".repeat(WearLinkNotifications.MAX_BODY), back.body)
        assertEquals(WearLinkNotifications.clip(title, WearLinkNotifications.MAX_TITLE), back.title)
        assertEquals("Ð".repeat(WearLinkNotifications.MAX_APP_LABEL), back.appLabel)
    }

    @Test
    fun `clipping never cuts a surrogate pair, and a blank or missing field is not sent`() {
        assertEquals("a😀", WearLinkNotifications.clip("a😀b", 2))
        assertEquals("abc", WearLinkNotifications.clip("abc", 5))
        val lines = WearLinkNotifications.putLines(RelayedNotification(7, appLabel = "  ", title = "Hi", body = null, whenEpochMillis = 5))
        assertEquals(listOf("title", "when"), lines.map { it.field })
        assertEquals(RelayedNotification(7, null, "Hi", null, 5), assemble(RelayedNotification(7, "  ", "Hi", null, 5)))
    }

    @Test
    fun `a field the watch does not know is taken and kept out, so a later phone can add one`() {
        val lines = listOf(
            "NT_PUT 9 0 0 title SGk",
            "NT_PUT 9 1 0 picture MDpyZXBseQ",
            "NT_PUT 9 2 1 when 12",
        )
        val results = lines.map { assembler.put(PHONE, WearLinkNotifications.parsePut(it)!!) }

        assertEquals(WearLinkNotifications.Assembler.Result.Taken, results[1])
        assertEquals(WearLinkNotifications.Assembler.Result.Complete(RelayedNotification(9, null, "Hi", null, 12)), results[2])
    }

    @Test
    fun `the actions go as text before the time, and come back with their index, kind and title`() {
        val actions = listOf(
            RelayedAction(0, RelayedAction.Kind.REPLY, "Reply"),
            RelayedAction(1, RelayedAction.Kind.PLAIN, "Mark as read"),
            RelayedAction(3, RelayedAction.Kind.ANSWER),
            RelayedAction(4, RelayedAction.Kind.DECLINE),
        )
        val notification = RelayedNotification(42, "Signal", "Ana", "On my way", 1_764_400_000_000L, actions)
        val lines = WearLinkNotifications.putLines(notification)

        assertEquals(listOf("app", "title", "body", "actions", "when"), lines.map { it.field })
        assertEquals("0 r Reply\n1 p Mark as read\n3 a\n4 d", WearLinkNotifications.formatActions(actions))
        assertEquals(notification, assemble(notification))
        // None is no line at all.
        assertEquals(listOf("title", "when"), WearLinkNotifications.putLines(RelayedNotification(7, title = "Hi")).map { it.field })
    }

    @Test
    fun `at most eight actions go, an index at most twice, titles clipped to forty characters on one line, every line within the limit`() {
        val title = "😀\n" + "Ü".repeat(60)
        val actions = (0 until 12).map { RelayedAction(it, RelayedAction.Kind.PLAIN, title) } + RelayedAction(100, RelayedAction.Kind.PLAIN, "Far")
        val notification = RelayedNotification(1, "Ð".repeat(48), "😀".repeat(100), "😀".repeat(1000), 1L, actions)
        val lines = WearLinkNotifications.putLines(notification)

        assertTrue(lines.size <= 23)
        for (line in lines) {
            assertTrue(WearLinkNotifications.format(line).toByteArray(Charsets.UTF_8).size <= WearLinkProtocol.MAX_LINE_LENGTH)
        }
        val back = assemble(notification)!!.actions
        assertEquals((0 until WearLinkNotifications.MAX_ACTIONS).toList(), back.map { it.index })
        assertEquals("😀 " + "Ü".repeat(38), back.first().title)
        assertEquals(WearLinkNotifications.MAX_ACTION_TITLE, back.first().title!!.codePointCount(0, back.first().title!!.length))
    }

    @Test
    fun `an action line the watch cannot read is skipped and the rest kept, a later kind too`() {
        val text = "0 r Reply\n1 x Later\nx p Bad\n123 p Long\n0 p Again\n2 p\n\n5 d Ignored? no: kept"

        assertEquals(
            listOf(
                RelayedAction(0, RelayedAction.Kind.REPLY, "Reply"),
                RelayedAction(2, RelayedAction.Kind.PLAIN),
                RelayedAction(5, RelayedAction.Kind.DECLINE, "Ignored? no: kept"),
            ),
            WearLinkNotifications.parseActions(text),
        )
        // Not base64url of UTF-8: the notification is refused, as for its text.
        assertEquals(WearLinkNotifications.Assembler.Result.Taken, assembler.put(PHONE, put(3, 0, false, "actions", "_w")))
        assertEquals(WearLinkNotifications.Assembler.Result.Refused, assembler.put(PHONE, put(3, 1, true, "when", "1")))
    }

    @Test
    fun `a line out of order is refused and drops what came before, and line 0 starts over`() {
        assertEquals(WearLinkNotifications.Assembler.Result.Taken, assembler.put(PHONE, put(5, 0, false, "title", "SGk")))
        assertEquals(WearLinkNotifications.Assembler.Result.Refused, assembler.put(PHONE, put(5, 2, true, "when", "1")))
        assertEquals(0, assembler.partialCount())
        assertEquals(WearLinkNotifications.Assembler.Result.Refused, assembler.put(PHONE, put(5, 1, true, "when", "1")))

        // A resend after a link that failed half-way starts at 0 and wins over the half it replaces.
        assembler.put(PHONE, put(6, 0, false, "title", "T2xk"))
        assembler.put(PHONE, put(6, 0, false, "title", "TmV3"))
        assertEquals(
            WearLinkNotifications.Assembler.Result.Complete(RelayedNotification(6, null, "New", null, 3)),
            assembler.put(PHONE, put(6, 1, true, "when", "3")),
        )
    }

    @Test
    fun `a notification whose next line does not come within 30 seconds is dropped`() {
        assembler.put(PHONE, put(5, 0, false, "title", "SGk"))
        now += WearLinkNotifications.PARTIAL_TIMEOUT_MILLIS
        assertEquals(WearLinkNotifications.Assembler.Result.Taken, assembler.put(PHONE, put(5, 1, false, "body", "SGk")))
        now += WearLinkNotifications.PARTIAL_TIMEOUT_MILLIS + 1
        assertEquals(0, assembler.partialCount())
        assertEquals(WearLinkNotifications.Assembler.Result.Refused, assembler.put(PHONE, put(5, 2, true, "when", "1")))
    }

    @Test
    fun `text that is not base64url of UTF-8, a time that is no number, or a field past its cap is refused`() {
        // "/w" is not in the alphabet; the parser refuses it before the assembler sees it.
        assertNull(WearLinkNotifications.parsePut("NT_PUT 1 0 1 title a/b"))
        // Valid characters, a length no encoding has.
        assembler.put(PHONE, put(1, 0, false, "title", "Q"))
        assertEquals(WearLinkNotifications.Assembler.Result.Refused, assembler.put(PHONE, put(1, 1, true, "when", "1")))
        // Bytes that are no UTF-8: 0xFF.
        assembler.put(PHONE, put(2, 0, false, "body", "_w"))
        assertEquals(WearLinkNotifications.Assembler.Result.Refused, assembler.put(PHONE, put(2, 1, true, "when", "1")))
        assertEquals(WearLinkNotifications.Assembler.Result.Refused, assembler.put(PHONE, put(3, 0, true, "when", "abc")))
        val tooLong = "QUFB".repeat(40)
        assembler.put(PHONE, put(4, 0, false, "app", tooLong))
        assertEquals(WearLinkNotifications.Assembler.Result.Refused, assembler.put(PHONE, put(4, 1, false, "app", tooLong)))
    }

    @Test
    fun `two phones' notifications of one id are assembled apart`() {
        assembler.put(PHONE, put(1, 0, false, "title", "QQ"))
        assembler.put(OTHER, put(1, 0, false, "title", "Qg"))
        assertEquals(
            WearLinkNotifications.Assembler.Result.Complete(RelayedNotification(1, null, "A", null, 1)),
            assembler.put(PHONE, put(1, 1, true, "when", "1")),
        )
        assertEquals(
            WearLinkNotifications.Assembler.Result.Complete(RelayedNotification(1, null, "B", null, 2)),
            assembler.put(OTHER, put(1, 1, true, "when", "2")),
        )
    }

    @Test
    fun `a phone that starts more notifications than it finishes loses its oldest, never the one in hand`() {
        repeat(WearLinkNotifications.MAX_PARTIALS + 3) { id -> assembler.put(PHONE, put(id, 0, false, "title", "QQ")) }
        assertEquals(WearLinkNotifications.MAX_PARTIALS, assembler.partialCount())
        assertEquals(
            WearLinkNotifications.Assembler.Result.Complete(RelayedNotification(WearLinkNotifications.MAX_PARTIALS + 2, null, "A", null, 1)),
            assembler.put(PHONE, put(WearLinkNotifications.MAX_PARTIALS + 2, 1, true, "when", "1")),
        )
    }

    @Test
    fun `the reconcile's list goes over as many lines as it takes and comes back whole`() {
        val ids = (1..95).map { 2_000_000_000 + it }
        val lines = WearLinkNotifications.keepLines(ids)

        assertEquals(3, lines.size)
        assertEquals(listOf(false, false, true), lines.map { it.last })
        for (line in lines) assertTrue(WearLinkNotifications.format(line).toByteArray().size <= WearLinkProtocol.MAX_LINE_LENGTH)
        val results = lines.map { assembler.keep(PHONE, WearLinkNotifications.parseKeep(WearLinkNotifications.format(it))!!) }
        assertEquals(WearLinkNotifications.Assembler.Result.Complete(ids.toSet()), results.last())

        assertEquals(listOf("NT_KEEP 0 1 -"), WearLinkNotifications.keepLines(emptyList()).map(WearLinkNotifications::format))
        assertEquals(WearLinkNotifications.Assembler.Result.Complete(emptySet<Int>()), assembler.keep(PHONE, WearLinkNotifications.KeepLine(0, true, emptyList())))
        // A part out of order is refused.
        assembler.keep(PHONE, WearLinkNotifications.KeepLine(0, false, listOf(1)))
        assertEquals(WearLinkNotifications.Assembler.Result.Refused, assembler.keep(PHONE, WearLinkNotifications.KeepLine(2, true, listOf(2))))
    }

    @Test
    fun `malformed lines parse to null`() {
        for (line in listOf(
            "NT_PUT -1 0 1 title QQ",
            "NT_PUT 2147483648 0 1 title QQ",
            "NT_PUT 1 48 1 title QQ",
            "NT_PUT 1 0 2 title QQ",
            "NT_PUT 1 0 1 Title QQ",
            "NT_PUT 1 0 1 title",
            "NT_PUT 1 0 1 title " + "Q".repeat(461),
        )) {
            assertNull(line, WearLinkNotifications.parsePut(line))
        }
        assertNull(WearLinkNotifications.parseDelete("NT_DEL x"))
        assertNull(WearLinkNotifications.parseDelete("NT_DEL"))
        assertNull(WearLinkNotifications.parseKeep("NT_KEEP 0 1 1,,2"))
        assertNull(WearLinkNotifications.parseKeep("NT_KEEP 0 1 " + (1..41).joinToString(",")))
        assertNull(WearLinkNotifications.parseKeep("NT_KEEP 0 1"))
        assertEquals(17, WearLinkNotifications.parseDelete("NT_DEL 17"))
    }

    private fun put(id: Int, seq: Int, last: Boolean, field: String, chunk: String) = WearLinkNotifications.PutLine(id, seq, last, field, chunk)

    private companion object {
        const val PHONE = "AA:BB:CC:DD:EE:01"
        const val OTHER = "AA:BB:CC:DD:EE:02"
    }
}
