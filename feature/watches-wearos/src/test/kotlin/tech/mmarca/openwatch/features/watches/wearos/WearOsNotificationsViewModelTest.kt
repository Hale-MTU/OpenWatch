package tech.mmarca.openwatch.features.watches.wearos

import android.app.Application
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tech.mmarca.openwatch.data.repository.WatchNotificationPrefsStore
import tech.mmarca.openwatch.devices.FakeSharedPreferences
import tech.mmarca.openwatch.devices.wearos.WearOsNotificationSwitch
import tech.mmarca.openwatch.devices.wearos.WearOsVendorCompanions
import tech.mmarca.openwatch.features.watches.InstalledApp
import tech.mmarca.openwatch.features.watches.WatchNotificationsGateway
import tech.mmarca.openwatch.navigation.DeviceDetail
import tech.mmarca.openwatch.navigation.routeHandle
import tech.mmarca.openwatch.util.MainDispatcherRule

/** The Wear OS panel's notifications switch: at once where notifications flow, through the shared screen where they do not. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class WearOsNotificationsViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val switch = FakeSwitch()
    private val prefs = WatchNotificationPrefsStore(FakeSharedPreferences())
    private val gateway = FakeGateway()

    private fun viewModel(installed: Set<String> = emptySet()) = WearOsNotificationsViewModel(
        savedStateHandle = routeHandle(DeviceDetail(WATCH)),
        switch = switch,
        prefs = prefs,
        gateway = gateway,
        vendorCompanions = WearOsVendorCompanions { it in installed },
        dispatchers = mainDispatcherRule.dispatcherProvider,
    )

    @Test
    fun `where notifications flow, the switch turns on and off at once`() {
        prefs.enabled = true
        gateway.access = true
        val vm = viewModel()

        vm.setOn(true)
        assertTrue(switch.on.getValue(WATCH))
        assertTrue(vm.uiState.value.on)
        assertFalse(vm.uiState.value.openNotifications)

        vm.setOn(false)
        assertFalse(switch.on.getValue(WATCH))
        assertFalse(vm.uiState.value.on)
    }

    @Test
    fun `without the global switch it opens the shared screen, and back with it on the watch's switch is on`() {
        gateway.access = true
        val vm = viewModel()

        vm.setOn(true)
        assertTrue(vm.uiState.value.openNotifications)
        assertEquals(emptyMap<String, Boolean>(), switch.on)
        vm.onOpenNotificationsHandled()
        assertFalse(vm.uiState.value.openNotifications)

        // The shared screen ran the disclosure and switched notifications on.
        prefs.enabled = true
        vm.refresh()

        assertTrue(switch.on.getValue(WATCH))
        assertTrue(vm.uiState.value.on)
        assertTrue(vm.uiState.value.forwarding)
    }

    @Test
    fun `back from the shared screen without notifications on, the switch stays off, and later resumes leave it alone`() {
        prefs.enabled = true
        val vm = viewModel()

        // On, but Android has not granted notification access.
        vm.setOn(true)
        assertTrue(vm.uiState.value.openNotifications)
        vm.onOpenNotificationsHandled()
        vm.refresh()
        assertFalse(vm.uiState.value.on)

        gateway.access = true
        vm.refresh()
        assertFalse(vm.uiState.value.on)
        assertEquals(emptyMap<String, Boolean>(), switch.on)
    }

    @Test
    fun `a switch left on while the phone sends none says so, and a vendor app's doubles are noted`() {
        switch.on[WATCH] = true
        val vm = viewModel(installed = setOf("com.google.android.apps.wear.companion"))

        vm.refresh()

        assertTrue(vm.uiState.value.heldBack)
        assertTrue(vm.uiState.value.vendorCompanion)
        prefs.enabled = true
        gateway.access = true
        vm.refresh()
        assertFalse(vm.uiState.value.heldBack)
        assertFalse(viewModel().also { it.refresh() }.uiState.value.vendorCompanion)
    }

    private class FakeSwitch : WearOsNotificationSwitch {
        val on = linkedMapOf<String, Boolean>()
        private val ids = MutableStateFlow<Set<String>>(emptySet())
        override fun isOn(deviceId: String): Boolean = on[deviceId] ?: false
        override fun setOn(deviceId: String, on: Boolean) {
            this.on[deviceId] = on
            ids.value = this.on.filterValues { it }.keys
        }
        override fun switchedOn(): StateFlow<Set<String>> = ids
    }

    private class FakeGateway : WatchNotificationsGateway {
        var access = false
        override fun isNotificationAccessGranted(): Boolean = access
        override fun openNotificationAccessSettings() = Unit
        override fun listLaunchableApps(): List<InstalledApp> = emptyList()
        override fun pushConfiguration() = Unit
    }

    private companion object {
        const val WATCH = "wearos-1"
    }
}
