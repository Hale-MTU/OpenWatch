package tech.mmarca.openwatch.devices.fitbit

import java.io.IOException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A session from the first frame to the last, over a simulated tracker: the reset, the proof, the requests, and each way it goes wrong. */
class FitbitSessionTest {

    private val other = FitbitKey("0000BEEF", ByteArray(16) { 7 })

    @Test
    fun `the tracker's key opens a session, and it says what it is and measures`() = runTest {
        val tracker = FakeTracker()
        val steps = mutableListOf<FitbitSessionStep>()

        FitbitSession.open(tracker, listOf(other, FakeTracker.KEY), onStep = steps::add) { session ->
            assertTrue(tracker.trusts)
            assertEquals("1234ABCD", session.keyId)
            assertEquals(FitbitDeviceInfo(batteryPercent = 81, charging = false, firmware = "70.8.1", productId = 74), session.deviceInfo())
            assertEquals(FitbitLiveActivity(stepsToday = 4_210, distanceTodayMillimetres = 3_105_000, heartRateBpm = 64), session.liveActivity())
        }

        assertEquals(listOf(FitbitSessionStep.LINKING, FitbitSessionStep.PROVING), steps)
        assertEquals(listOf("md/606", "liveactivity"), tracker.asked)
    }

    @Test
    fun `a session outlasts the numbers its frames wrap at`() = runTest {
        val tracker = FakeTracker()
        FitbitSession.open(tracker, listOf(tracker.key)) { session ->
            repeat(100) { count ->
                tracker.liveActivity = FakeTracker.live(steps = count)
                assertEquals(count, session.liveActivity().stepsToday)
            }
        }
    }

    @Test
    fun `packets go in frames of the link's size, never more than the tracker has room for`() = runTest {
        val tracker = FakeTracker(maxFrame = 24).apply { window = 3 }
        FitbitSession.open(tracker, listOf(tracker.key)) { assertEquals(81, it.deviceInfo().batteryPercent) }
        assertEquals(3, tracker.mostInFlight)
    }

    @Test
    fun `a tracker that acknowledges nothing is still written to`() = runTest {
        val tracker = FakeTracker(maxFrame = 24).apply { acknowledges = false }
        FitbitSession.open(tracker, listOf(tracker.key)) { assertEquals(81, it.deviceInfo().batteryPercent) }
    }

    /** Its reset is there before anything is asked of it; what it says after takes its time, as on the air. */
    @Test
    fun `a tracker that starts the link itself is not begun with twice`() = runTest(UnconfinedTestDispatcher()) {
        val tracker = FakeTracker().apply { startOver() }
        val onAir = object : FitbitTransport by tracker {
            private var frames = 0

            override suspend fun read(): ByteArray = tracker.read().also { if (frames++ > 0) delay(50) }
        }
        FitbitSession.open(onAir, listOf(tracker.key)) { assertEquals(81, it.deviceInfo().batteryPercent) }
    }

    @Test
    fun `the tracker is told for how long to take a bond, or says it knows none`() = runTest {
        val tracker = FakeTracker()
        FitbitSession.open(tracker, listOf(tracker.key)) { session ->
            for (seconds in listOf(90, 127, 128, 255, 0)) {
                session.allowBond(seconds)
                assertEquals(seconds, tracker.bondWindow)
            }
            tracker.knowsBondWindow = false
            assertTrue(runCatching { session.allowBond(1) }.exceptionOrNull() is FitbitAnswerException)
        }
    }

    @Test
    fun `a long content is read and written in parts, one lost asked for again`() = runTest {
        val content = ByteArray(9_874) { (it * 31).toByte() }
        for ((size, bytes) in listOf(1_024 to content, 256 to content, 1_024 to content.copyOf(2_048), 1_024 to content.copyOf(3))) {
            val tracker = FakeTracker().apply {
                syncRequest = bytes
                blockSize = size
                lostBlocks = 1
            }
            FitbitSession.open(tracker, listOf(tracker.key)) { session ->
                val read = mutableListOf<Int>()
                assertArrayEquals(bytes, session.syncRequest(read::add))
                assertEquals(bytes.size, read.last())
                tracker.lostBlocks = 1
                session.putSyncAnswer(bytes.reversedArray())
            }
            assertArrayEquals(bytes.reversedArray(), tracker.syncAnswer)
        }
    }

    @Test
    fun `a content of more parts than a small number counts is written whole`() = runTest {
        val tracker = FakeTracker()
        val content = ByteArray(88_000) { (it * 7).toByte() }
        FitbitSession.open(tracker, listOf(tracker.key)) { it.putSyncAnswer(content) }
        assertArrayEquals(content, tracker.syncAnswer)
    }

    @Test
    fun `a part that never gets an answer ends the reading`() = runTest {
        val tracker = FakeTracker().apply { lostBlocks = 3 }
        FitbitSession.open(tracker, listOf(tracker.key)) { session ->
            assertTrue(runCatching { session.syncRequest() }.exceptionOrNull() is FitbitTimeoutException)
        }
        assertEquals(3, tracker.asked.size)
    }

    @Test
    fun `a tracker still to be set up says what it is, and why it measures nothing`() = runTest {
        val tracker = FakeTracker().apply { waitsForSetup = true }
        val log = mutableListOf<String>()
        FitbitSession.open(tracker, listOf(tracker.key), log = log::add) { session ->
            assertEquals(81, session.deviceInfo().batteryPercent)
            assertTrue(runCatching { session.liveActivity() }.exceptionOrNull() is FitbitRefusalException)
        }
        assertTrue("liveactivity was refused, 5.00 (org.example -5 not now)" in log)
    }

    @Test
    fun `a reset the tracker dropped is asked for again`() = runTest {
        val tracker = FakeTracker().apply { lostResets = 3 }
        assertEquals(64, FitbitSession.open(tracker, listOf(FakeTracker.KEY)) { it.liveActivity().heartRateBpm })
    }

    @Test
    fun `a tracker that resets the link too, or says its greeting twice, is met`() = runTest {
        for (tracker in listOf(FakeTracker().apply { resetsToo = true }, FakeTracker().apply { lostGreetings = 2 })) {
            FitbitSession.open(tracker, listOf(tracker.key)) { assertEquals(81, it.deviceInfo().batteryPercent) }
        }
    }

    @Test
    fun `an answer that comes after the word that the request arrived is taken, and acknowledged`() = runTest {
        val tracker = FakeTracker().apply { answersSeparately = true }
        FitbitSession.open(tracker, listOf(tracker.key)) {
            assertEquals(64, it.liveActivity().heartRateBpm)
            it.deviceInfo()
        }
        assertEquals(0, tracker.heard.first())
    }

    @Test
    fun `a tracker that asks for another key is told so, and which one is said`() = runTest {
        val tracker = FakeTracker()
        val error = failure<FitbitNoKeyException> { FitbitSession.open(tracker, listOf(other)) { awaitCancellation() } }
        assertEquals("1234ABCD", error.keyId)
        assertEquals(0x73, tracker.alert)
    }

    @Test
    fun `a tracker never set up names no mobile-data key`() = runTest {
        val tracker = FakeTracker().apply { identity = "BOOTSTRAP" }
        assertNull(failure<FitbitNoKeyException> { FitbitSession.open(tracker, listOf(tracker.key)) {} }.keyId)
    }

    @Test
    fun `a key of the right number and the wrong secret is refused`() = runTest {
        val tracker = FakeTracker()
        val wrong = FitbitKey(tracker.key.id, ByteArray(16) { 1 })
        failure<FitbitKeyRefusedException> { FitbitSession.open(tracker, listOf(wrong)) {} }
        assertFalse(tracker.trusts)
    }

    @Test
    fun `silence ends the wait, at the link and at a request`() = runTest {
        val mute = FakeTracker().apply { speaks = false }
        assertEquals("link reset", failure<FitbitTimeoutException> { FitbitSession.open(mute, listOf(mute.key)) {} }.step)

        val tracker = FakeTracker().apply { answers = false }
        assertEquals("md/606", failure<FitbitTimeoutException> { FitbitSession.open(tracker, listOf(tracker.key)) { it.deviceInfo() } }.step)
    }

    @Test
    fun `a refusal and an answer that cannot be read are failures, not readings`() = runTest {
        val tracker = FakeTracker().apply {
            deviceInfo = null
            liveActivity = byteArrayOf(0x10)
        }
        FitbitSession.open(tracker, listOf(tracker.key)) { session ->
            failure<FitbitAnswerException> { session.deviceInfo() }
            failure<FitbitAnswerException> { session.liveActivity() }
        }
    }

    @Test
    fun `a field left out is no reading, and a heart rate of zero is none`() = runTest {
        val tracker = FakeTracker().apply {
            deviceInfo = FakeTracker.fields(3 to 1, 4 to 188, 5 to 58, 10 to 1)
            liveActivity = FakeTracker.live(heartRate = 0)
        }
        FitbitSession.open(tracker, listOf(tracker.key)) { session ->
            assertEquals(FitbitDeviceInfo(batteryPercent = null, charging = true, firmware = "1.188.58", productId = null), session.deviceInfo())
            assertEquals(FitbitLiveActivity(stepsToday = null, distanceTodayMillimetres = null, heartRateBpm = null), session.liveActivity())
        }
    }

    @Test
    fun `what the tracker posts is heard, and only what is known is answered`() = runTest {
        val tracker = FakeTracker()
        FitbitSession.open(tracker, listOf(tracker.key)) { session ->
            tracker.post("events")
            tracker.post("sync/request")
            tracker.post("app/started")
            session.deviceInfo()
        }
        assertEquals(listOf(0x44, 0x44), tracker.heard)
    }

    @Test
    fun `off the wrist it has no heart rate, whatever it measures, until it is put on again`() = runTest {
        val tracker = FakeTracker()
        FitbitSession.open(tracker, listOf(tracker.key)) { session ->
            assertEquals(64, session.liveActivity().heartRateBpm)
            tracker.says("wrs-")
            assertEquals(FitbitLiveActivity(stepsToday = 4_210, distanceTodayMillimetres = 3_105_000, heartRateBpm = null), session.liveActivity())
            tracker.says("wrs+")
            assertEquals(64, session.liveActivity().heartRateBpm)
        }
        assertEquals(listOf(0x44, 0x44), tracker.heard)
    }

    @Test
    fun `what happened reaches whoever listens, in order, and what is not known is passed over`() = runTest(UnconfinedTestDispatcher()) {
        val tracker = FakeTracker()
        FitbitSession.open(tracker, listOf(tracker.key)) { session ->
            val heard = mutableListOf<FitbitEvent>()
            val listening = launch { session.events.collect(heard::add) }
            tracker.says("bsnc", "nope", "cgps", "aofl")
            tracker.post("events", byteArrayOf(0x7F))
            session.deviceInfo()
            assertEquals(listOf(FitbitEvent.SYNC_WANTED, FitbitEvent.POSITION_WANTED, FitbitEvent.FILE_WAITING), heard)
            listening.cancel()
        }
    }

    @Test
    fun `a session the tracker ends, starts over or drops fails whoever uses it`() = runTest {
        val ends = listOf<Pair<Class<out Exception>, FakeTracker.() -> Unit>>(
            FitbitSessionLostException::class.java to { closeSession() },
            FitbitSessionLostException::class.java to { startOver() },
            IOException::class.java to { hangUp(IOException("gone")) },
        )
        for ((expected, end) in ends) {
            val tracker = FakeTracker()
            val error = failure<Exception> {
                FitbitSession.open(tracker, listOf(tracker.key)) {
                    tracker.end()
                    awaitCancellation()
                }
            }
            assertEquals(expected, error::class.java)
        }
    }

    @Test
    fun `a request made of a session that is over fails at once`() = runTest {
        val tracker = FakeTracker().apply { answers = false }
        lateinit var kept: FitbitSession
        FitbitSession.open(tracker, listOf(tracker.key)) { session ->
            kept = session
        }
        failure<FitbitSessionLostException> { kept.deviceInfo() }

        val another = FakeTracker().apply { answers = false }
        val waiting = FitbitSession.open(another, listOf(another.key)) { session ->
            backgroundScope.async { runCatching { session.deviceInfo() } }.also { while (another.asked.isEmpty()) yield() }
        }
        assertTrue(waiting.await().exceptionOrNull() is FitbitSessionLostException)
    }

    /** What [block] fails with, which has to be an [E]. */
    private inline fun <reified E : Exception> failure(block: () -> Unit): E {
        try {
            block()
        } catch (error: Exception) {
            if (error is E) return error
            throw error
        }
        throw AssertionError("no ${E::class.simpleName}")
    }
}
