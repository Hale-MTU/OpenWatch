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
import tech.mmarca.openwatch.devices.huawei.HuaweiWatches
import tech.mmarca.openwatch.navigation.HuaweiSettings

/** Where the last change went: to the band at once, or kept for its next link. */
enum class HuaweiSettingsSaved { SENT, KEPT }

@Immutable
data class HuaweiSettingsUiState(
    val choices: HuaweiChoices = HuaweiChoices(),
    /** The commands of the settings the band takes; one it does not take is not shown. */
    val takes: Set<Int> = emptySet(),
    val saved: HuaweiSettingsSaved? = null,
    /** The Huawei ID kept for the band; empty for none. */
    val account: String = "",
    /** The Huawei ID as it stands in its field. */
    val accountInput: String = "",
    /** Where the last change of the Huawei ID went. */
    val accountSaved: HuaweiSettingsSaved? = null,
) {
    val accountChanged: Boolean get() = accountInput != account
}

/** A band's own settings: each change kept at once and sent over the held link, or at the band's next link. Its Huawei ID is kept when saved. */
@HiltViewModel
class HuaweiSettingsViewModel internal constructor(
    savedStateHandle: SavedStateHandle,
    private val dispatchers: DispatcherProvider,
    read: (String) -> HuaweiChoices,
    takes: (String) -> Set<Int>,
    private val save: suspend (String, HuaweiChoices) -> Boolean,
    readAccount: (String) -> String? = { null },
    private val saveAccount: suspend (String, String?) -> Boolean = { _, _ -> false },
) : ViewModel() {

    @Inject
    constructor(savedStateHandle: SavedStateHandle, dispatchers: DispatcherProvider, store: HuaweiStore, service: HuaweiSettingsService) :
        this(savedStateHandle, dispatchers, store::choices, service::takes, service::save, service::account, service::saveAccount)

    private val deviceId: String = savedStateHandle.toRoute<HuaweiSettings>().deviceId

    private val _state = MutableStateFlow(
        readAccount(deviceId).orEmpty().let { account -> HuaweiSettingsUiState(read(deviceId), takes(deviceId), account = account, accountInput = account) },
    )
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

    /** The Huawei ID as typed: its digits, as many as an ID has at most. */
    fun updateAccountInput(value: String) {
        _state.update { it.copy(accountInput = value.filter(Char::isDigit).take(HuaweiWatches.ACCOUNT_MAX_LENGTH), accountSaved = null) }
    }

    /** Keeps the Huawei ID in the field, or none for an empty one, and has the band told. */
    fun saveAccount() {
        val account = _state.value.accountInput
        if (account == _state.value.account) return
        _state.update { it.copy(account = account, accountSaved = null) }
        viewModelScope.launch(dispatchers.io) {
            val told = runSuspendCatching { saveAccount(deviceId, account.ifEmpty { null }) }.getOrDefault(false)
            _state.update { it.copy(accountSaved = if (told) HuaweiSettingsSaved.SENT else HuaweiSettingsSaved.KEPT) }
        }
    }
}
