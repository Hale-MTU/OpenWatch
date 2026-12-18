package tech.mmarca.openwatch.features.watches.huawei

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
import kotlinx.coroutines.launch
import tech.mmarca.openwatch.core.performance.DispatcherProvider
import tech.mmarca.openwatch.devices.huawei.HuaweiStore
import tech.mmarca.openwatch.navigation.DeviceDetail

/** What the panel says of the band: what it is, as it said at its last session. */
@Immutable
data class HuaweiBandRow(
    val model: String?,
    val software: String?,
    val charging: Boolean?,
    /** The band refused the kept key at its last session: it must be added again. */
    val refused: Boolean,
    /** Whether the phone's notifications go to the band. */
    val notifications: Boolean = true,
)

/** The Huawei panel's state, read from what the family keeps for the band. */
@HiltViewModel
class HuaweiWatchPanelViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    private val store: HuaweiStore,
    private val dispatchers: DispatcherProvider,
) : ViewModel() {

    private val deviceId: String = savedStateHandle.toRoute<DeviceDetail>().deviceId

    private val _band = MutableStateFlow(read())
    val band: StateFlow<HuaweiBandRow> = _band.asStateFlow()

    /** Reads what is kept again: a sync started or ended. */
    fun refresh() {
        _band.value = read()
    }

    /** The band's switch for the phone's notifications. Kept with the band; off the main thread. */
    fun setNotifications(on: Boolean) {
        _band.value = _band.value.copy(notifications = on)
        viewModelScope.launch(dispatchers.io) { store.putShowsNotifications(deviceId, on) }
    }

    private fun read(): HuaweiBandRow {
        val info = store.bandInfo(deviceId)
        return HuaweiBandRow(
            model = info?.name ?: info?.model,
            software = info?.softwareVersion,
            charging = store.charging(deviceId),
            refused = store.isRefused(deviceId),
            notifications = store.showsNotifications(deviceId),
        )
    }
}
