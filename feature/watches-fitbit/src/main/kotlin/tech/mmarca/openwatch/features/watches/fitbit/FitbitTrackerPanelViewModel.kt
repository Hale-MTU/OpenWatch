package tech.mmarca.openwatch.features.watches.fitbit

import androidx.compose.runtime.Immutable
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.navigation.toRoute
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlin.math.roundToInt
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.runningFold
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import tech.mmarca.openwatch.data.repository.contract.DeviceRegistry
import tech.mmarca.openwatch.devices.core.LiveReading
import tech.mmarca.openwatch.devices.core.LiveReadingKind
import tech.mmarca.openwatch.devices.fitbit.FitbitDeviceFamily
import tech.mmarca.openwatch.devices.fitbit.FitbitDirectionsRelay
import tech.mmarca.openwatch.devices.fitbit.FitbitFinder
import tech.mmarca.openwatch.devices.fitbit.FitbitGpsRelay
import tech.mmarca.openwatch.devices.fitbit.FitbitNotificationRelay
import tech.mmarca.openwatch.devices.fitbit.FitbitRecorder
import tech.mmarca.openwatch.devices.fitbit.FitbitStore
import tech.mmarca.openwatch.domain.model.BleSensorDevice
import tech.mmarca.openwatch.navigation.DeviceDetail

/** What the tracker says as it goes: null while it has said nothing of it. */
@Immutable
data class FitbitLiveState(
    val heartRateBpm: Int? = null,
    val stepsToday: Int? = null,
) {
    internal fun with(reading: LiveReading): FitbitLiveState = when (reading.kind) {
        LiveReadingKind.HEART_RATE -> copy(heartRateBpm = reading.value.roundToInt())
        LiveReadingKind.STEPS -> copy(stepsToday = reading.value.roundToInt())
        else -> this
    }
}

/** What is kept of the tracker that the panel shows. */
@Immutable
data class FitbitKeptState(val keyRefused: Boolean, val unmeasured: Boolean, val clockWrong: Boolean, val firmware: String?)

/** CoMaps' directions on the tracker: whether they are switched on, and whether CoMaps lets them be read. */
@Immutable
data class FitbitDirectionsState(val shown: Boolean, val allowed: Boolean)

/** Finding the tracker: whether it is buzzing, and whether the last try could not reach it. */
@Immutable
data class FitbitFindState(val buzzing: Boolean = false, val failed: Boolean = false)

/**
 * The Fitbit panel's state: the tracker's heart rate and steps while the screen is open, which
 * holds its link, the switches that have it recorded all day, show the phone's notifications and
 * CoMaps' directions and use the phone's GPS, and what the last session left: whether it refused its key, or to say
 * what it measures, whether its clock is wrong, and its firmware.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class FitbitTrackerPanelViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    registry: DeviceRegistry,
    family: FitbitDeviceFamily,
    private val store: FitbitStore,
    private val recorder: FitbitRecorder,
    private val notifications: FitbitNotificationRelay,
    private val gps: FitbitGpsRelay,
    private val directions: FitbitDirectionsRelay,
    private val finder: FitbitFinder,
) : ViewModel() {

    private val deviceId: String = savedStateHandle.toRoute<DeviceDetail>().deviceId

    /** The live readings of a tracker switched on; a stream starts over when it is switched off and on, or its row goes. */
    val live: StateFlow<FitbitLiveState> = registry.devicesFlow
        .map { devices -> devices.firstOrNull { it.id == deviceId && it.enabled } }
        .distinctUntilChanged { before, after -> before?.id == after?.id }
        .flatMapLatest { device -> device?.let(family::liveReadings) ?: emptyFlow() }
        .runningFold(FitbitLiveState()) { state, reading -> state.with(reading) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(LIVE_STOP_TIMEOUT_MS), FitbitLiveState())

    /** What is kept, read again each time the tracker's session comes up or ends. */
    val kept: StateFlow<FitbitKeptState> = family.connections
        .map { it[deviceId] }
        .distinctUntilChanged()
        .map { read() }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(LIVE_STOP_TIMEOUT_MS), read())

    private val _recorded = MutableStateFlow(store.isRecorded(deviceId))

    /** Whether the tracker is recorded all day. */
    val recorded: StateFlow<Boolean> = _recorded.asStateFlow()

    fun setRecorded(recorded: Boolean) {
        recorder.setRecorded(deviceId, recorded)
        _recorded.value = recorded
    }

    private val _showsNotifications = MutableStateFlow(store.showsNotifications(deviceId))

    /** Whether the phone's notifications show on the tracker. */
    val showsNotifications: StateFlow<Boolean> = _showsNotifications.asStateFlow()

    fun setShowsNotifications(shown: Boolean) {
        notifications.setShown(deviceId, shown)
        _showsNotifications.value = shown
    }

    private val _phoneSends = MutableStateFlow(notifications.phoneSends)

    /** Whether the phone's notifications go to watches at all: with that switch off this tracker's does nothing. */
    val phoneSends: StateFlow<Boolean> = _phoneSends.asStateFlow()

    /** Reads again what another screen may have changed. */
    fun refresh() {
        _phoneSends.value = notifications.phoneSends
        _directions.value = readDirections()
    }

    private val _lendsGps = MutableStateFlow(store.lendsGps(deviceId))

    /** Whether the tracker's workouts use the phone's GPS. */
    val lendsGps: StateFlow<Boolean> = _lendsGps.asStateFlow()

    fun setLendsGps(lent: Boolean) {
        gps.setLent(deviceId, lent)
        _lendsGps.value = lent
    }

    private val _directions = MutableStateFlow(readDirections())

    /** Whether CoMaps' directions show on the tracker, and whether CoMaps lets this app read them. */
    val directionsShown: StateFlow<FitbitDirectionsState> = _directions.asStateFlow()

    fun setShowsDirections(shown: Boolean) {
        directions.setShown(deviceId, shown)
        _directions.value = readDirections()
    }

    /** What to ask Android for before directions can be read: CoMaps' own permission, or null where it is not installed or has allowed it. */
    fun directionsPermission(): String? = directions.permissionName()?.takeUnless { directions.hasPermission() }

    fun onDirectionsPermissionAnswered() {
        directions.onPermissionAnswered()
        _directions.value = readDirections()
    }

    private fun readDirections() = FitbitDirectionsState(store.showsDirections(deviceId), directions.hasPermission())

    private val _find = MutableStateFlow(FitbitFindState())
    val find: StateFlow<FitbitFindState> = _find.asStateFlow()

    private var stopFind: CompletableDeferred<Unit>? = null

    /** Has the tracker buzz, or stops it: one control for both, as it goes on for a minute unless stopped. */
    fun toggleFind(device: BleSensorDevice) {
        if (_find.value.buzzing) {
            stopFind?.complete(Unit)
            return
        }
        val stop = CompletableDeferred<Unit>()
        stopFind = stop
        _find.value = FitbitFindState(buzzing = true)
        viewModelScope.launch {
            val reached = finder.find(device, stop)
            _find.value = FitbitFindState(failed = !reached)
        }
    }

    private fun read() = FitbitKeptState(
        keyRefused = store.isRefused(deviceId),
        unmeasured = store.isUnmeasured(deviceId),
        clockWrong = store.isClockWrong(deviceId),
        firmware = store.firmware(deviceId),
    )

    private companion object {
        /** Keeps the stream through a rotation; longer, and the tracker's link stays up for nothing. */
        const val LIVE_STOP_TIMEOUT_MS = 5_000L
    }
}
