package tech.mmarca.openwatch.devices.fitbit

import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import tech.mmarca.openwatch.core.performance.DispatcherProvider
import tech.mmarca.openwatch.core.security.testSeal
import tech.mmarca.openwatch.data.repository.contract.FakeDeviceRegistry
import tech.mmarca.openwatch.data.repository.contract.FakeDeviceStateRepository
import tech.mmarca.openwatch.domain.model.BleDeviceKind
import tech.mmarca.openwatch.domain.model.BleSensorDevice

/** A setup a computer starts, fetches the request of and brings the answer to, over the simulated tracker. */
@OptIn(ExperimentalCoroutinesApi::class)
class FitbitSetupByComputerTest {

    @get:Rule
    val temporary = TemporaryFolder()

    private val registry = FakeDeviceRegistry()
    private val store = FitbitStore(FakeDeviceStateRepository(), testSeal())
    private val tracker = FakeTracker().apply {
        waitsForSetup = true
        syncRequest = ByteArray(2_500) { it.toByte() }
        endsSetup = ANSWER
    }
    private val radio = FakeFitbitRadio { tracker }
    private val folder: File get() = File(temporary.root, "setup")

    private fun added(name: String, address: String): BleSensorDevice =
        registry.addDevice(name, address, "Charge 6", emptySet(), null, BleDeviceKind.WATCH, FitbitTrackers.INTEGRATION).also { store.putKey(it.id, FakeTracker.KEY) }

    private fun TestScope.byComputer(): FitbitSetupByComputer {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val dispatchers = object : DispatcherProvider {
            override val main = dispatcher
            override val mainImmediate = dispatcher
            override val io = dispatcher
            override val default = dispatcher
        }
        return FitbitSetupByComputer(FitbitSetup(FitbitSessions(radio, store, registry, backgroundScope)), registry, store, dispatchers, backgroundScope, folder)
    }

    private fun sha256(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).toHexString()

    @Test
    fun `the computer takes the request and brings the answer, and no file is left`() = runTest {
        store.putUnmeasured(added("One", "D3:C7:69:F4:1B:21").id, true)
        val setup = byComputer()
        assertNull(setup.request())
        assertEquals(FitbitSetupStart.STARTED, setup.start(again = false))
        assertEquals(FitbitSetupStart.BUSY, setup.start(again = false))
        assertNull(setup.answer())
        advanceTimeBy(10_000)

        assertEquals(FitbitSetupStep.WAITING, setup.step.value)
        assertArrayEquals(tracker.syncRequest, checkNotNull(setup.request()).readBytes())
        // Cut short on its way, then whole.
        checkNotNull(setup.answer()).writeBytes(ANSWER.copyOf(1))
        assertFalse(setup.take(sha256(ANSWER)))
        checkNotNull(setup.answer()).writeBytes(ANSWER)
        assertTrue(setup.take(sha256(ANSWER)))
        advanceTimeBy(30_000)

        assertEquals(FitbitSetupStep.DONE, setup.step.value)
        assertArrayEquals(ANSWER, tracker.syncAnswer)
        assertFalse(folder.exists())
        assertFalse(setup.take(sha256(ANSWER)))
    }

    @Test
    fun `it starts with the one tracker still to be set up, or with the only one when asked to`() = runTest {
        val setup = byComputer()
        assertEquals(FitbitSetupStart.NO_TRACKER, setup.start(again = true))
        val one = added("One", "D3:C7:69:F4:1B:21")
        assertEquals(FitbitSetupStart.NO_TRACKER, setup.start(again = false))
        val other = added("Other", "D3:C7:69:F4:1B:22")
        assertEquals(FitbitSetupStart.SEVERAL, setup.start(again = true))
        store.putUnmeasured(one.id, true)
        store.putUnmeasured(other.id, true)
        assertEquals(FitbitSetupStart.SEVERAL, setup.start(again = false))
        store.putUnmeasured(one.id, false)
        assertEquals(FitbitSetupStart.STARTED, setup.start(again = false))
        advanceTimeBy(10_000)
        assertEquals(other.address, radio.links.single().first)
    }

    @Test
    fun `a tracker out of reach, or a computer that never answers, ends it, and it can be started again`() = runTest {
        store.putUnmeasured(added("One", "D3:C7:69:F4:1B:21").id, true)
        val setup = byComputer()
        tracker.speaks = false
        setup.start(again = false)
        advanceTimeBy(60_000)
        assertEquals(FitbitSetupStep.FAILED, setup.step.value)

        tracker.speaks = true
        assertEquals(FitbitSetupStart.STARTED, setup.start(again = false))
        advanceTimeBy(6 * 60_000)
        assertEquals(FitbitSetupStep.FAILED, setup.step.value)
        assertFalse(folder.exists())
        assertNull(tracker.syncAnswer)
    }

    private companion object {
        val ANSWER = byteArrayOf(4, 2)
    }
}
