package tech.mmarca.openwatch.features.watches.fitbit

import android.app.Application
import android.net.Uri
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tech.mmarca.openwatch.core.security.testSeal
import tech.mmarca.openwatch.data.repository.contract.FakeDeviceRegistry
import tech.mmarca.openwatch.data.repository.contract.FakeDeviceStateRepository
import tech.mmarca.openwatch.devices.fitbit.FakeTracker
import tech.mmarca.openwatch.devices.fitbit.FitbitRadio
import tech.mmarca.openwatch.devices.fitbit.FitbitSessions
import tech.mmarca.openwatch.devices.fitbit.FitbitSetup
import tech.mmarca.openwatch.devices.fitbit.FitbitSetupStep
import tech.mmarca.openwatch.devices.fitbit.FitbitStore
import tech.mmarca.openwatch.devices.fitbit.FitbitTrackers
import tech.mmarca.openwatch.devices.fitbit.FitbitTransport
import tech.mmarca.openwatch.domain.model.BleDeviceKind
import tech.mmarca.openwatch.navigation.DeviceDetail
import tech.mmarca.openwatch.navigation.routeHandle
import tech.mmarca.openwatch.util.MainDispatcherRule

/** The setup of a reset tracker through two files, over the simulated tracker. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class FitbitSetupViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val tracker = FakeTracker().apply {
        waitsForSetup = true
        syncRequest = byteArrayOf(1, 2, 3)
        endsSetup = byteArrayOf(9)
    }
    private val radio = object : FitbitRadio {
        override suspend fun <T> withTransport(address: String, owner: String, body: suspend (FitbitTransport) -> T): T = body(tracker)
    }
    private val registry = FakeDeviceRegistry()
    private val store = FitbitStore(FakeDeviceStateRepository(), testSeal())
    private val device = registry.addDevice("My tracker", "D3:C7:69:F4:1B:21", "Charge 6", emptySet(), null, BleDeviceKind.WATCH, FitbitTrackers.INTEGRATION)
        .also { store.putKey(it.id, FakeTracker.KEY) }

    private val file = Uri.parse("content://files/setup")
    private var held: ByteArray? = byteArrayOf()
    private var writable = true
    private val files = object : FitbitSetupViewModel.Files {
        override fun read(uri: Uri) = held
        override fun write(uri: Uri, bytes: ByteArray) = writable.also { if (it) held = bytes }
        override fun delete(uri: Uri) {
            held = null
        }
    }

    private fun TestScope.model() = FitbitSetupViewModel(
        routeHandle(DeviceDetail(device.id)),
        mainDispatcherRule.dispatcherProvider,
        registry,
        FitbitSetup(FitbitSessions(radio, store, registry, backgroundScope)),
        MutableStateFlow(FitbitSetupStep.IDLE),
        files,
    )

    @Test
    fun `the request goes to the file, and the answer in one ends the setup`() = runTest(UnconfinedTestDispatcher()) {
        val model = model()
        model.saveRequest(file)
        assertTrue(model.state.value.working)
        settle()
        assertEquals(FitbitSetupUiState(result = FitbitSetupResult.REQUEST_SAVED), model.state.value)
        assertArrayEquals(byteArrayOf(1, 2, 3), held)

        held = byteArrayOf(8)
        model.loadAnswer(file)
        settle()
        assertEquals(FitbitSetupResult.STILL_WAITING, model.state.value.result)

        held = byteArrayOf(9)
        model.loadAnswer(file)
        settle()
        assertEquals(FitbitSetupResult.DONE, model.state.value.result)
    }

    @Test
    fun `a file that cannot be written or read is said, and none is left empty`() = runTest(UnconfinedTestDispatcher()) {
        val model = model()
        writable = false
        model.saveRequest(file)
        settle()
        assertEquals(FitbitSetupResult.REQUEST_FAILED, model.state.value.result)
        assertNull(held)

        model.loadAnswer(file)
        settle()
        assertEquals(FitbitSetupResult.NOT_AN_ANSWER, model.state.value.result)
        assertNull(tracker.syncAnswer)
    }

    @Test
    fun `a tracker that stays silent leaves no file`() = runTest(UnconfinedTestDispatcher()) {
        tracker.speaks = false
        val model = model()
        model.saveRequest(file)
        settle()
        assertEquals(FitbitSetupResult.REQUEST_FAILED, model.state.value.result)
        assertNull(held)
    }

    private fun TestScope.settle() = repeat(2) {
        advanceTimeBy(60_000)
        mainDispatcherRule.testDispatcher.scheduler.advanceTimeBy(60_000)
    }
}
