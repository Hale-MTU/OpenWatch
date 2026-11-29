package tech.mmarca.openwatch.wearlink

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The wrist's request lines, the phone's answers and the reply's assembly: pure, no link. */
class WearLinkWristTest {

    @Test
    fun `a dismissal and an action are one line each and read back`() {
        assertEquals(listOf("NT_DISMISS 42"), WearLinkWrist.lines(WearLinkWrist.Request.Dismiss(42)))
        assertEquals(listOf("NT_ACT 42 3"), WearLinkWrist.lines(WearLinkWrist.Request.Act(42, 3)))
        assertEquals(WearLinkWrist.Line.Dismiss(42), WearLinkWrist.parse("NT_DISMISS 42"))
        assertEquals(WearLinkWrist.Line.Act(2147483647, 99), WearLinkWrist.parse("NT_ACT 2147483647 99"))
    }

    @Test
    fun `a reply goes in chunks within the limit, is clipped to 500 characters, and comes back whole`() {
        val text = "😀".repeat(600)
        val lines = WearLinkWrist.lines(WearLinkWrist.Request.Reply(Int.MAX_VALUE, 1, text))

        assertEquals(7, lines.size)
        assertTrue(lines.all { it.toByteArray(Charsets.UTF_8).size <= WearLinkProtocol.MAX_LINE_LENGTH })
        val assembler = WearLinkWrist.ReplyAssembler()
        val results = lines.map { assembler.take(WearLinkWrist.parse(it) as WearLinkWrist.Line.ReplyPart) }
        assertTrue(results.dropLast(1).all { it == WearLinkWrist.ReplyAssembler.Result.Taken })
        assertEquals(WearLinkWrist.ReplyAssembler.Result.Complete(Int.MAX_VALUE, 1, "😀".repeat(500)), results.last())
    }

    @Test
    fun `a reply's line out of order, of another notification, empty or not UTF-8 is refused`() {
        val assembler = WearLinkWrist.ReplyAssembler()
        fun take(line: String) = assembler.take(WearLinkWrist.parse(line) as WearLinkWrist.Line.ReplyPart)

        assertEquals(WearLinkWrist.ReplyAssembler.Result.Refused, take("NT_REPLY 42 1 1 1 SGk"))
        assertEquals(WearLinkWrist.ReplyAssembler.Result.Taken, take("NT_REPLY 42 1 0 0 SGk"))
        assertEquals(WearLinkWrist.ReplyAssembler.Result.Refused, take("NT_REPLY 43 1 1 1 SGk"))
        assertEquals(WearLinkWrist.ReplyAssembler.Result.Refused, take("NT_REPLY 42 1 1 1 SGk"))
        assertEquals(WearLinkWrist.ReplyAssembler.Result.Refused, take("NT_REPLY 42 1 0 1 _w"))
        assertEquals(WearLinkWrist.ReplyAssembler.Result.Refused, take("NT_REPLY 42 1 0 1 ICA"))
        assertEquals(WearLinkWrist.ReplyAssembler.Result.Complete(42, 1, "Hi"), take("NT_REPLY 42 1 0 1 SGk"))
    }

    @Test
    fun `a reply past what 500 characters encode to is refused before it is decoded`() {
        val assembler = WearLinkWrist.ReplyAssembler()
        val chunk = "A".repeat(400)
        val results = (0 until 7).map { seq -> assembler.take(WearLinkWrist.Line.ReplyPart(1, 0, seq, seq == 6, chunk)) }

        assertEquals(WearLinkWrist.ReplyAssembler.Result.Refused, results.last())
    }

    @Test
    fun `the phone's answers read back, and malformed lines parse to null`() {
        assertEquals(WearLinkWrist.Result.DONE, WearLinkWrist.parseResult(WearLinkWrist.formatResult(WearLinkWrist.Result.DONE)))
        assertEquals("ERROR gone", WearLinkWrist.formatResult(WearLinkWrist.Result.GONE))
        assertEquals(WearLinkWrist.Result.GONE, WearLinkWrist.parseResult("ERROR gone"))
        assertEquals(WearLinkWrist.Result.BAD_REQUEST, WearLinkWrist.parseResult("ERROR bad_request"))
        assertNull(WearLinkWrist.parseResult("ERROR busy"))
        for (reply in listOf(
            WearLinkWrist.HelloReply.Ok(5),
            WearLinkWrist.HelloReply.Unauthorized,
            WearLinkWrist.HelloReply.VersionMismatch(5, 6),
            WearLinkWrist.HelloReply.Error(WearLinkProtocol.ErrorCode.BUSY),
        )) {
            assertEquals(reply, WearLinkWrist.parseHelloReply(WearLinkWrist.formatHelloReply(reply)))
        }
        assertEquals("OK 5", WearLinkWrist.formatHelloReply(WearLinkWrist.HelloReply.Ok(5)))
        assertEquals("UNAUTHORIZED", WearLinkWrist.formatHelloReply(WearLinkWrist.HelloReply.Unauthorized))
        for (line in listOf("OK", "OK 5 hr Watch", "UNAUTHORIZED blocked", "VERSION 6 5", "PONG")) {
            assertNull(line, WearLinkWrist.parseHelloReply(line))
        }
        for (line in listOf(
            "NT_DISMISS",
            "NT_DISMISS -1",
            "NT_DISMISS 2147483648",
            "NT_ACT 1",
            "NT_ACT 1 100",
            "NT_ACT 1 x",
            "NT_REPLY 1 0 0 1",
            "NT_REPLY 1 0 8 1 QQ",
            "NT_REPLY 1 0 0 2 QQ",
            "NT_REPLY 1 0 0 1 Q=",
            "NT_REPLY 1 0 0 1 " + "Q".repeat(461),
            "NT_PUT 1 0 1 title QQ",
        )) {
            assertNull(line, WearLinkWrist.parse(line))
        }
    }
}
