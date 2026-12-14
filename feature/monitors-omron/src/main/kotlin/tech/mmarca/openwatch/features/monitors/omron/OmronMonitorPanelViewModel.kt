package tech.mmarca.openwatch.features.monitors.omron

import androidx.compose.runtime.Immutable
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.navigation.toRoute
import dagger.hilt.android.lifecycle.HiltViewModel
import java.time.Instant
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import tech.mmarca.openwatch.core.performance.DispatcherProvider
import tech.mmarca.openwatch.devices.omron.OmronReading
import tech.mmarca.openwatch.devices.omron.OmronReadingWatch
import tech.mmarca.openwatch.devices.omron.OmronStore
import tech.mmarca.openwatch.navigation.DeviceDetail

/** One reading of the monitor's memory, as the panel lists it. */
@Immutable
data class OmronReadingRow(
    val systolicMmHg: Int,
    val diastolicMmHg: Int,
    val pulseBpm: Int,
    /** When it was taken; null where the monitor's clock could not say. */
    val at: Instant?,
    val state: OmronReading.State,
    val irregularPulse: Boolean,
    val bodyMovement: Boolean,
    val cuffLoose: Boolean,
)

/**
 * The Omron panel's state: the monitor's memory as the last sync read it, the newest reading
 * first, each with what the monitor flagged on it and what became of it, and whether a reading
 * the monitor takes starts its sync. Health Connect has the pressures and the pulse; the flags
 * are only here.
 */
@HiltViewModel
class OmronMonitorPanelViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    private val store: OmronStore,
    private val watch: OmronReadingWatch,
    private val dispatchers: DispatcherProvider,
) : ViewModel() {

    private val deviceId: String = savedStateHandle.toRoute<DeviceDetail>().deviceId

    private val _automatic = MutableStateFlow(watch.isAutomatic(deviceId))
    val automatic: StateFlow<Boolean> = _automatic.asStateFlow()

    /** The monitor's switch. The scan it starts or stops is the system's, so off the main thread. */
    fun setAutomatic(automatic: Boolean) {
        _automatic.value = automatic
        viewModelScope.launch(dispatchers.io) { watch.setAutomatic(deviceId, automatic) }
    }

    private val _readings = MutableStateFlow(read())
    val readings: StateFlow<List<OmronReadingRow>> = _readings.asStateFlow()

    /** Reads what is kept again: a sync started or ended, here or while the screen was away. */
    fun refresh() {
        _readings.value = read()
    }

    private fun read(): List<OmronReadingRow> = store.readings(deviceId).mapNotNull { reading ->
        val record = reading.record ?: return@mapNotNull null
        OmronReadingRow(
            systolicMmHg = record.systolicMmHg,
            diastolicMmHg = record.diastolicMmHg,
            pulseBpm = record.pulseBpm,
            at = reading.atMillis?.let(Instant::ofEpochMilli),
            state = reading.state,
            irregularPulse = record.irregularPulse,
            bodyMovement = record.bodyMovement,
            cuffLoose = record.cuffLoose,
        )
    }
}
