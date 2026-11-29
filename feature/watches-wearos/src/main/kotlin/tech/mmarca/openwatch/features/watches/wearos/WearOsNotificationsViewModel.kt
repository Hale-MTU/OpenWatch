package tech.mmarca.openwatch.features.watches.wearos

import androidx.compose.runtime.Immutable
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.navigation.toRoute
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import tech.mmarca.openwatch.core.performance.DispatcherProvider
import tech.mmarca.openwatch.data.repository.WatchNotificationPrefsStore
import tech.mmarca.openwatch.devices.wearos.WearOsNotificationSwitch
import tech.mmarca.openwatch.devices.wearos.WearOsVendorCompanions
import tech.mmarca.openwatch.features.watches.WatchNotificationsGateway
import tech.mmarca.openwatch.navigation.DeviceDetail

/** The Wear OS panel's notifications section: this watch's switch, and what stands in its way. */
@Immutable
data class WearOsNotificationsUiState(
    /** This watch's own switch, "Show phone notifications". */
    val on: Boolean = false,
    /** The global switch is on and Android granted notification access: the phone sends notifications at all. */
    val forwarding: Boolean = false,
    /** Galaxy Wearable or the Pixel Watch app is on the phone: the watch may show each notification twice. */
    val vendorCompanion: Boolean = false,
    /** The shared notifications screen is to open, once; cleared by [WearOsNotificationsViewModel.onOpenNotificationsHandled]. */
    val openNotifications: Boolean = false,
) {
    /** Switched on, and nothing comes: the phone sends no notifications to any watch. */
    val heldBack: Boolean get() = on && !forwarding
}

/**
 * One Wear OS watch's switch for the phone's notifications. Off by default. Turning it on where
 * the phone sends notifications at all switches it on at once. Where it does not (the global
 * switch is off, or Android has not granted notification access), it opens the shared
 * notifications screen, which runs the disclosure, the grant and the global switch, and turns this
 * watch's switch on when the panel is back with the global one on. Coming back without it leaves
 * this one off.
 */
@HiltViewModel
class WearOsNotificationsViewModel @Inject constructor(
    private val savedStateHandle: SavedStateHandle,
    private val switch: WearOsNotificationSwitch,
    private val prefs: WatchNotificationPrefsStore,
    private val gateway: WatchNotificationsGateway,
    private val vendorCompanions: WearOsVendorCompanions,
    private val dispatchers: DispatcherProvider,
) : ViewModel() {

    private val deviceId: String = savedStateHandle.toRoute<DeviceDetail>().deviceId

    private val state = MutableStateFlow(WearOsNotificationsUiState())
    val uiState: StateFlow<WearOsNotificationsUiState> = state.asStateFlow()

    /**
     * Reads the switches and the grant again: the screen calls it each time it resumes, since
     * Android grants notification access in its own settings. Back from the shared screen with
     * notifications on, a switch the user turned on there is turned on here.
     */
    fun refresh() {
        viewModelScope.launch {
            var read = withContext(dispatchers.io) { read() }
            if (savedStateHandle.remove<Boolean>(PENDING_SWITCH_KEY) == true && read.forwarding && !read.on) {
                withContext(dispatchers.io) { switch.setOn(deviceId, true) }
                read = read.copy(on = true)
            }
            state.update { read.copy(openNotifications = it.openNotifications) }
        }
    }

    /** The switch: off at once; on at once where notifications flow, through the shared screen where they do not. */
    fun setOn(on: Boolean) {
        viewModelScope.launch {
            if (!on) {
                savedStateHandle.remove<Boolean>(PENDING_SWITCH_KEY)
                withContext(dispatchers.io) { switch.setOn(deviceId, false) }
                state.update { it.copy(on = false) }
                return@launch
            }
            val read = withContext(dispatchers.io) { read() }
            if (read.forwarding) {
                withContext(dispatchers.io) { switch.setOn(deviceId, true) }
                state.update { read.copy(on = true) }
                return@launch
            }
            // Kept through a process death, so the way back still finds it.
            savedStateHandle[PENDING_SWITCH_KEY] = true
            state.update { read.copy(openNotifications = true) }
        }
    }

    /** The screen opened the shared notifications screen. */
    fun onOpenNotificationsHandled() {
        state.update { it.copy(openNotifications = false) }
    }

    /** Off the main thread: the switch's first read loads the stored ones, and the vendor check asks the package manager. */
    private fun read() = WearOsNotificationsUiState(
        on = switch.isOn(deviceId),
        forwarding = prefs.enabled && gateway.isNotificationAccessGranted(),
        vendorCompanion = vendorCompanions.anyInstalled(),
    )

    private companion object {
        /** The user turned this watch's switch on and was sent to the shared screen for the rest. */
        const val PENDING_SWITCH_KEY = "pendingNotificationsSwitch"
    }
}
