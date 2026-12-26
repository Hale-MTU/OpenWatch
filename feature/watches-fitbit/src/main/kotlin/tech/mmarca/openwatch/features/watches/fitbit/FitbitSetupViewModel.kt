package tech.mmarca.openwatch.features.watches.fitbit

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import androidx.compose.runtime.Immutable
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.navigation.toRoute
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.ByteArrayOutputStream
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import tech.mmarca.openwatch.core.performance.DispatcherProvider
import tech.mmarca.openwatch.core.performance.runSuspendCatching
import tech.mmarca.openwatch.data.repository.contract.DeviceRegistry
import tech.mmarca.openwatch.devices.fitbit.FitbitSetup
import tech.mmarca.openwatch.devices.fitbit.FitbitSetupByComputer
import tech.mmarca.openwatch.devices.fitbit.FitbitSetupStep
import tech.mmarca.openwatch.domain.model.BleSensorDevice
import tech.mmarca.openwatch.navigation.DeviceDetail

/** How the last step of a tracker's setup went. */
enum class FitbitSetupResult {
    /** What the tracker has for its vendor's servers is in the file picked. */
    REQUEST_SAVED,

    /** The tracker did not hand it over, or the file could not be written. */
    REQUEST_FAILED,

    /** The file picked cannot be read, or holds nothing an answer could be. */
    NOT_AN_ANSWER,

    /** The tracker did not take the answer. */
    ANSWER_FAILED,

    /** The tracker took the answer, and is still in its setup. */
    STILL_WAITING,

    /** The tracker is set up. */
    DONE,
}

@Immutable
data class FitbitSetupUiState(val working: Boolean = false, val result: FitbitSetupResult? = null)

/**
 * The setup of a tracker that was reset: a computer does it all ([byComputer]), or the wearer carries
 * two files, what the tracker has for its vendor's servers and what they answered.
 */
@HiltViewModel
class FitbitSetupViewModel internal constructor(
    savedStateHandle: SavedStateHandle,
    private val dispatchers: DispatcherProvider,
    private val registry: DeviceRegistry,
    private val setup: FitbitSetup,
    byComputer: StateFlow<FitbitSetupStep>,
    private val files: Files,
) : ViewModel() {

    @Inject
    constructor(
        savedStateHandle: SavedStateHandle,
        dispatchers: DispatcherProvider,
        registry: DeviceRegistry,
        setup: FitbitSetup,
        byComputer: FitbitSetupByComputer,
        @ApplicationContext context: Context,
    ) : this(savedStateHandle, dispatchers, registry, setup, byComputer.step, DocumentFiles(context))

    /** The documents the wearer picks. */
    internal interface Files {
        /** What the document holds, or null when it cannot be read or is too large. */
        fun read(uri: Uri): ByteArray?

        fun write(uri: Uri, bytes: ByteArray): Boolean

        fun delete(uri: Uri)
    }

    private val deviceId: String = savedStateHandle.toRoute<DeviceDetail>().deviceId

    private val _state = MutableStateFlow(FitbitSetupUiState())
    val state: StateFlow<FitbitSetupUiState> = _state.asStateFlow()

    /** Where a setup that a computer started stands: it needs nothing from the wearer. */
    val byComputer: StateFlow<FitbitSetupStep> = byComputer

    /** Reads what the tracker has for the servers into the new document at [uri], which goes again when that fails. */
    fun saveRequest(uri: Uri) = work(FitbitSetupResult.REQUEST_FAILED) { device ->
        val saved = runSuspendCatching { setup.request(device) }.getOrNull()?.let { it.isNotEmpty() && files.write(uri, it) } ?: false
        if (!saved) files.delete(uri)
        if (saved) FitbitSetupResult.REQUEST_SAVED else FitbitSetupResult.REQUEST_FAILED
    }

    /** Writes the servers' answer in the document at [uri] to the tracker. */
    fun loadAnswer(uri: Uri) = work(FitbitSetupResult.ANSWER_FAILED) { device ->
        val answer = files.read(uri)
        when {
            answer == null || answer.isEmpty() -> FitbitSetupResult.NOT_AN_ANSWER
            setup.finish(device, answer) -> FitbitSetupResult.DONE
            else -> FitbitSetupResult.STILL_WAITING
        }
    }

    private fun work(failed: FitbitSetupResult, step: suspend (BleSensorDevice) -> FitbitSetupResult) {
        val device = registry.devices.firstOrNull { it.id == deviceId } ?: return
        if (_state.value.working) return
        _state.value = FitbitSetupUiState(working = true)
        viewModelScope.launch(dispatchers.io) {
            _state.value = FitbitSetupUiState(result = runSuspendCatching { step(device) }.getOrDefault(failed))
        }
    }

    private class DocumentFiles(private val context: Context) : Files {
        override fun read(uri: Uri): ByteArray? = runCatching {
            context.contentResolver.openInputStream(uri)?.use { input ->
                val out = ByteArrayOutputStream()
                val buffer = ByteArray(BUFFER)
                while (out.size() <= MAX_BYTES) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    out.write(buffer, 0, read)
                }
                out.takeIf { it.size() <= MAX_BYTES }?.toByteArray()
            }
        }.getOrNull()

        override fun write(uri: Uri, bytes: ByteArray): Boolean = runCatching {
            context.contentResolver.openOutputStream(uri)?.use { it.write(bytes) } != null
        }.getOrDefault(false)

        override fun delete(uri: Uri) {
            runCatching { DocumentsContract.deleteDocument(context.contentResolver, uri) }
        }
    }

    private companion object {
        /** Far more than an answer is. */
        const val MAX_BYTES = 8 * 1024 * 1024
        const val BUFFER = 64 * 1024
    }
}
