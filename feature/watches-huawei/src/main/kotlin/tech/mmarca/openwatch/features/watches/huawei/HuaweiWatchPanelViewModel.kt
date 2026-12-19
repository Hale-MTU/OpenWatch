package tech.mmarca.openwatch.features.watches.huawei

import android.os.Build
import androidx.compose.runtime.Immutable
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.navigation.toRoute
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import tech.mmarca.openwatch.core.performance.DispatcherProvider
import tech.mmarca.openwatch.core.presentation.AppVersionName
import tech.mmarca.openwatch.devices.huawei.HuaweiAlarms
import tech.mmarca.openwatch.devices.huawei.HuaweiBandFinder
import tech.mmarca.openwatch.devices.huawei.HuaweiCalendarRelay
import tech.mmarca.openwatch.devices.huawei.HuaweiCameraRemote
import tech.mmarca.openwatch.devices.huawei.HuaweiGps
import tech.mmarca.openwatch.devices.huawei.HuaweiCalendarSync
import tech.mmarca.openwatch.devices.huawei.HuaweiFindBand
import tech.mmarca.openwatch.devices.huawei.HuaweiLog
import tech.mmarca.openwatch.devices.huawei.HuaweiStore
import tech.mmarca.openwatch.devices.huawei.HuaweiWatchFaces
import tech.mmarca.openwatch.domain.model.BleSensorDevice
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
    /** Whether the band said it can be found from the phone. */
    val canFind: Boolean = false,
    /** Whether the band said it takes alarms. */
    val hasAlarms: Boolean = false,
    /** Whether the band said it has watch faces to manage. */
    val hasFaces: Boolean = false,
    /** Whether the band has a calendar app the phone fills. */
    val hasCalendar: Boolean = false,
    /** Whether the phone's calendar goes to the band. */
    val calendar: Boolean = false,
    /** Whether the band's camera app works the phone's camera. */
    val hasCamera: Boolean = false,
    /** Whether the band's workouts can take the phone's GPS. */
    val hasGps: Boolean = false,
    /** Whether they do. */
    val phoneGps: Boolean = false,
)

/** Finding the band: whether it is alerting, and whether the last try could not reach it. */
@Immutable
data class HuaweiFindState(val alerting: Boolean = false, val failed: Boolean = false)

/** The Huawei panel's state, read from what the family keeps for the band. */
@HiltViewModel
class HuaweiWatchPanelViewModel internal constructor(
    savedStateHandle: SavedStateHandle,
    private val store: HuaweiStore,
    private val dispatchers: DispatcherProvider,
    private val findBand: suspend (BleSensorDevice, Deferred<Unit>) -> Boolean,
    private val calendarSwitchedOn: () -> Unit = {},
    /** The app's version, which the sync details' first line names. */
    val appVersion: String = "",
    private val logLines: () -> List<String> = { HuaweiLog.lines() },
) : ViewModel() {

    @Inject
    constructor(
        savedStateHandle: SavedStateHandle,
        store: HuaweiStore,
        dispatchers: DispatcherProvider,
        finder: HuaweiBandFinder,
        calendar: HuaweiCalendarRelay,
        @AppVersionName versionName: String,
    ) : this(savedStateHandle, store, dispatchers, finder::find, calendar::syncNow, versionName)

    private val deviceId: String = savedStateHandle.toRoute<DeviceDetail>().deviceId

    private val _band = MutableStateFlow(read())
    val band: StateFlow<HuaweiBandRow> = _band.asStateFlow()

    private val _find = MutableStateFlow(HuaweiFindState())
    val find: StateFlow<HuaweiFindState> = _find.asStateFlow()

    private var stopFind: CompletableDeferred<Unit>? = null

    private val _syncDetails = MutableStateFlow<List<String>?>(null)

    /** The family's log as it stood when the wearer asked for it; null while it is not shown. */
    val syncDetails: StateFlow<List<String>?> = _syncDetails.asStateFlow()

    /** Shows what the bands' links and syncs did, as [HuaweiLog] holds it now. */
    fun showSyncDetails() {
        _syncDetails.value = logLines()
    }

    fun dismissSyncDetails() {
        _syncDetails.value = null
    }

    /** The band's calendar switch; on, the calendar goes at once over the held link. The screen asks for the permission first. */
    fun setCalendar(on: Boolean) {
        _band.value = _band.value.copy(calendar = on)
        viewModelScope.launch(dispatchers.io) {
            store.putCalendar(deviceId, on)
            if (on) calendarSwitchedOn()
        }
    }

    /** The phone's GPS for the band's workouts. The screen asks for the location permission first. */
    fun setPhoneGps(on: Boolean) {
        _band.value = _band.value.copy(phoneGps = on)
        viewModelScope.launch(dispatchers.io) { store.putPhoneGps(deviceId, on) }
    }

    /** Has the band alert, or stops it: one control for both, as the band alerts for a minute unless stopped. */
    fun toggleFind(device: BleSensorDevice) {
        if (_find.value.alerting) {
            stopFind?.complete(Unit)
            return
        }
        val stop = CompletableDeferred<Unit>()
        stopFind = stop
        _find.value = HuaweiFindState(alerting = true)
        viewModelScope.launch(dispatchers.io) {
            val reached = findBand(device, stop)
            _find.value = HuaweiFindState(alerting = false, failed = !reached)
        }
    }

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
            canFind = HuaweiFindBand.available(store.capabilities(deviceId)),
            hasAlarms = store.capabilities(deviceId).supports(HuaweiAlarms.SERVICE, HuaweiAlarms.EVENT_ALARMS),
            hasFaces = store.capabilities(deviceId).supports(HuaweiWatchFaces.SERVICE, HuaweiWatchFaces.PARAMS),
            hasCalendar = HuaweiCalendarSync.availableOn(store.capabilities(deviceId)),
            calendar = store.calendar(deviceId),
            hasCamera = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && HuaweiCameraRemote.available(store.capabilities(deviceId)),
            hasGps = HuaweiGps.available(store.capabilities(deviceId)),
            phoneGps = store.phoneGps(deviceId),
        )
    }
}
