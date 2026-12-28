package tech.mmarca.openwatch.devices.fitbit

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** A notification as the tracker is sent it, read by the simulated one. */
@OptIn(ExperimentalCoroutinesApi::class)
class FitbitNotificationTest {

    private val at = 1_798_300_800L
    private val message = FitbitNotification("org.example.sms", "Messages", "Alex", null, "See you at eight", at, FitbitNotificationKind.MESSAGE)

    @Test
    fun `it pops up at once, is in the list with the same text, and is taken down by its id`() = runTest {
        val tracker = FakeTracker()
        val ids = FitbitRecordIds { at }
        val first = ids.next()
        val second = ids.next()
        FitbitSession.open(tracker, listOf(tracker.key)) { session ->
            session.show(first, message)
            session.show(second, message.copy(appId = "org.example.mail", title = "Bill", subtitle = "June", kind = FitbitNotificationKind.EMAIL))

            val shown = tracker.records.getValue(first)
            assertEquals(listOf("org.example.sms", "Messages", "Alex", null, "See you at eight"), listOf(shown.app, shown.appName, shown.title, shown.subtitle, shown.text))
            assertEquals(131, shown.icon)
            assertEquals(at + 86_400, shown.until)
            assertTrue(shown.isListed)
            assertEquals("June", tracker.records.getValue(second).subtitle)

            session.takeDown(listOf(first))
            session.takeDown(emptyList())
            assertEquals(setOf(second), tracker.records.keys)
        }
        assertEquals(listOf("sb/records", "sb/records", "sb/delete-records"), tracker.asked)
    }

    @Test
    fun `a call has a screen of its own, is in no list and does not stay`() {
        val call = FakeRecord(FitbitNotification("org.example.dialer", "Phone", "Alex", null, "+34 600 000 000", at, FitbitNotificationKind.CALL).encode(FitbitRecordIds { at }.next()))
        assertTrue(call.isCall)
        assertEquals("Alex", call.title)
        assertEquals("+34 600 000 000", call.text)
        assertFalse(call.isListed)
        assertEquals(at + 120, call.until)
    }

    @Test
    fun `a text that is too long loses its end, never half a character`() {
        for (letter in listOf("a", "ñ", "字", "😀")) {
            val shown = FakeRecord(message.copy(title = letter.repeat(500), text = letter.repeat(3_000)).encode(FitbitRecordIds { at }.next()))
            assertTrue("${shown.size} bytes", shown.size in 1_000..FitbitNotification.MOST_BYTES)
            assertTrue(shown.text!!.endsWith("$letter…"))
            assertTrue(shown.title!!.encodeToByteArray().size <= 80)
        }
        val whole = "x".repeat(700)
        assertEquals(whole, FakeRecord(message.copy(text = whole).encode(FitbitRecordIds { at }.next())).text)
    }

    @Test
    fun `what the wearer does with it comes back as it was sent, wherever the tracker posts it`() = runTest(UnconfinedTestDispatcher()) {
        val tracker = FakeTracker()
        val ids = FitbitRecordIds { at }
        val (chat, mail, call) = List(3) { ids.next() }
        FitbitSession.open(tracker, listOf(tracker.key)) { session ->
            val answers = mutableListOf<FitbitAnswer>()
            val listening = launch { session.answers.collect(answers::add) }
            session.show(chat, message.copy(clear = "Clear", buttons = listOf(0 to "Mark as read"), replies = FitbitNotification.Replies(2, "Reply", listOf("OK", "Ya voy, ¿sí?"))))
            session.show(mail, message.copy(title = "Bill", clear = "Clear", buttons = listOf(0 to "Archive", 1 to "Delete", 2 to "Print")))
            session.show(call, message.copy(title = "Mum", kind = FitbitNotificationKind.CALL, canAnswer = true, canDecline = true))
            assertEquals(setOf("Reply > OK", "Reply > Ya voy, ¿sí?", "Clear"), tracker.records.getValue(chat).buttons)
            assertEquals(setOf("Archive", "Delete", "Clear"), tracker.records.getValue(mail).buttons)
            assertEquals(setOf(FakeRecord.ANSWER, FakeRecord.DECLINE), tracker.records.getValue(call).buttons)

            tracker.press("Alex", "Reply > Ya voy, ¿sí?")
            tracker.press("Bill", "Delete")
            tracker.press("Mum", FakeRecord.DECLINE)
            tracker.press("Bill", FakeRecord.CLEAR_IN_LIST)
            tracker.press("Alex", "Clear")
            session.deviceInfo()
            listening.cancel()

            assertEquals(
                listOf(
                    FitbitAnswer(chat, FitbitAnswer.Does.ACT, 2, "Ya voy, ¿sí?"),
                    FitbitAnswer(mail, FitbitAnswer.Does.ACT, 1),
                    FitbitAnswer(call, FitbitAnswer.Does.DECLINE_CALL),
                    FitbitAnswer(mail, FitbitAnswer.Does.CLEAR),
                    FitbitAnswer(chat, FitbitAnswer.Does.CLEAR),
                ),
                answers,
            )
            assertEquals(setOf(call), tracker.records.keys)
        }
        assertEquals(List(5) { 0x44 }, tracker.heard)
    }

    @Test
    fun `an answer is found in a wrapping, and nothing else is taken for one`() {
        val answer = FitbitAnswer(FitbitRecordIds { at }.next(), FitbitAnswer.Does.ACT, 3, "OK")
        assertEquals(answer, FitbitAnswer.parse(byteArrayOf(0x0A, 0x12) + answer.encode()))
        assertNull(FitbitAnswer.parse(answer.copy(record = 7).encode()))
        assertNull(FitbitAnswer.parse(answer.encode().copyOf(12)))
        assertNull(FitbitAnswer.parse(ByteArray(0)))
        assertNull(FitbitAnswer.parse(ByteArray(64)))
    }

    @Test
    fun `with every line and label at its longest there is room for a text, and one without buttons has none`() {
        val long = "字".repeat(100)
        val full = message.copy(appId = "org.example.an.app.with.a.long.name.indeed", appName = long, title = long, subtitle = long, text = long.repeat(9), clear = long)
        for (one in listOf(full.copy(replies = FitbitNotification.Replies(0, long, List(9) { "On my way" })), full.copy(buttons = List(9) { it to long }))) {
            val shown = FakeRecord(one.encode(FitbitRecordIds { at }.next()))
            assertTrue("${shown.size} bytes", shown.size <= FitbitNotification.MOST_BYTES)
            assertTrue("${shown.text?.length}", shown.text!!.length > 40)
        }
        assertTrue(FakeRecord(message.encode(FitbitRecordIds { at }.next())).buttons.isEmpty())
    }

    @Test
    fun `brought up to date quietly it reads anew and does not pop up`() = runTest {
        val tracker = FakeTracker()
        val record = FitbitRecordIds { at }.next()
        FitbitSession.open(tracker, listOf(tracker.key)) { session ->
            session.show(record, message.copy(text = "450 m", keptSeconds = 900))
            assertTrue(tracker.records.getValue(record).popsUp)
            assertEquals(at + 900, tracker.records.getValue(record).until)
            session.show(record, message.copy(text = "300 m"), quietly = true)
        }
        val shown = tracker.records.values.single()
        assertFalse(shown.popsUp)
        assertTrue(shown.isListed)
        assertEquals("300 m", shown.text)
    }

    @Test
    fun `one with neither title nor text is still one`() {
        val shown = FakeRecord(FitbitNotification("org.example", null, null, null, " ", at, FitbitNotificationKind.OTHER).encode(FitbitRecordIds { at }.next()))
        assertEquals(listOf(null, null, null, null), listOf(shown.appName, shown.title, shown.text, shown.icon))
    }

    @Test
    fun `a tracker that will have none says so`() = runTest {
        val tracker = FakeTracker().apply { takesRecords = false }
        FitbitSession.open(tracker, listOf(tracker.key)) { session ->
            try {
                session.show(FitbitRecordIds { at }.next(), message)
                fail("it was shown")
            } catch (expected: FitbitRefusalException) {
                assertTrue(tracker.records.isEmpty())
            }
        }
    }

    @Test
    fun `no two records share an id or a part's, also after the app was closed`() {
        var clock = at
        val before = FitbitRecordIds { clock }
        val ids = List(40) { before.next() }.toMutableList()
        clock += 60
        ids += List(5) { FitbitRecordIds { clock++ }.next() }
        assertEquals(ids.size, ids.toSet().size)
        assertTrue(ids.sorted().zipWithNext().all { (a, b) -> b - a >= 16 })
        assertTrue(ids.all { it < 0 && it and 0x4000_0000 == 0 })
    }
}
