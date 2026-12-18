package tech.mmarca.openwatch.features.watches.huawei

import androidx.compose.runtime.Immutable
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.navigation.toRoute
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import tech.mmarca.openwatch.core.performance.DispatcherProvider
import tech.mmarca.openwatch.core.performance.runSuspendCatching
import tech.mmarca.openwatch.devices.huawei.HuaweiChoices
import tech.mmarca.openwatch.devices.huawei.HuaweiSettingsService
import tech.mmarca.openwatch.devices.huawei.HuaweiStore
import tech.mmarca.openwatch.navigation.HuaweiSettings

/** Where the last change went: to the band at once, or kept for its next link. */
enum class HuaweiSettingsSaved { SENT, KEPT }

@Immutable
data class HuaweiSettingsUiState(
    val choices: HuaweiChoices = HuaweiChoices(),
    /** The commands of the settings the band takes; one it does not take is not shown. */
    val takes: Set<Int> = emptySet(),
    val saved: HuaweiSettingsSaved? = null,
)

/** A band's own settings: each change kept at once and sent over the held link, or at the band's next link. */
@HiltViewModel
class HuaweiSettingsViewModel internal constructor(
    savedStateHandle: SavedStateHandle,
    private val dispatchers: DispatcherProvider,
    read: (String) -> HuaweiChoices,
    takes: (String) -> Set<Int>,
    private val save: suspend (String, HuaweiChoices) -> Boolean,
) : ViewModel() {

    @Inject
    constructor(savedStateHandle: SavedStateHandle, dispatchers: DispatcherProvider, store: HuaweiStore, service: HuaweiSettingsService) :
        this(savedStateHandle, dispatchers, store::choices, service::takes, service::save)

    private val deviceId: String = savedStateHandle.toRoute<HuaweiSettings>().deviceId

    private val _state = MutableStateFlow(HuaweiSettingsUiState(read(deviceId), takes(deviceId)))
    val state: StateFlow<HuaweiSettingsUiState> = _state.asStateFlow()

    private var saving: Job? = null

    /** Applies [change] and saves the result; a change made while one is sent replaces it, as it carries every choice. */
    fun update(change: (HuaweiChoices) -> HuaweiChoices) {
        val choices = change(_state.value.choices)
        _state.update { it.copy(choices = choices, saved = null) }
        saving?.cancel()
        saving = viewModelScope.launch(dispatchers.io) {
            val sent = runSuspendCatching { save(deviceId, choices) }.getOrDefault(false)
            _state.update { it.copy(saved = if (sent) HuaweiSettingsSaved.SENT else HuaweiSettingsSaved.KEPT) }
        }
    }
}
