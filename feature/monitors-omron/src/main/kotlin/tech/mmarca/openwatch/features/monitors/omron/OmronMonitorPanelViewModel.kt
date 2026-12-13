package tech.mmarca.openwatch.features.monitors.omron

import androidx.compose.runtime.Immutable
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.navigation.toRoute
import dagger.hilt.android.lifecycle.HiltViewModel
import java.time.Instant
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import tech.mmarca.openwatch.devices.omron.OmronReading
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
 * first, each with what the monitor flagged on it and what became of it. Health Connect has
 * the pressures and the pulse; the flags are only here.
 */
@HiltViewModel
class OmronMonitorPanelViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    private val store: OmronStore,
) : ViewModel() {

    private val deviceId: String = savedStateHandle.toRoute<DeviceDetail>().deviceId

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
