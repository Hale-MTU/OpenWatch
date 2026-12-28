package tech.mmarca.openwatch.features.watches.fitbit

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material.icons.outlined.Vibration
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.text.NumberFormat
import tech.mmarca.openwatch.core.presentation.resolve
import tech.mmarca.openwatch.devices.core.sync.DeviceSyncUiState
import tech.mmarca.openwatch.devices.fitbit.R as FitbitR
import tech.mmarca.openwatch.domain.model.BleSensorDevice
import tech.mmarca.openwatch.features.device.R as DeviceR
import tech.mmarca.openwatch.features.watches.PhoneGpsDisclosure
import tech.mmarca.openwatch.features.watches.SyncOutcomeSummary
import tech.mmarca.openwatch.features.watches.WatchDevicePanel
import tech.mmarca.openwatch.features.watches.rememberPhoneGpsAccess
import tech.mmarca.openwatch.features.watches.toScreenError
import tech.mmarca.openwatch.ui.components.OpenWatchCard
import tech.mmarca.openwatch.ui.components.OpenWatchOutlinedButton
import tech.mmarca.openwatch.ui.components.SectionHeader
import tech.mmarca.openwatch.ui.components.SwitchCard
import tech.mmarca.openwatch.ui.components.formatDeviceTime
import tech.mmarca.openwatch.ui.components.rememberRuntimePermissionRequester
import tech.mmarca.openwatch.ui.theme.OpenWatchTheme
import tech.mmarca.openwatch.ui.theme.Spacing

/** The Fitbit half of the device destination: the only place that knows the panel's ViewModel. */
@Composable
fun FitbitTrackerPanelRoute(
    device: BleSensorDevice,
    sync: DeviceSyncUiState,
    onSync: () -> Unit,
    onAllowSyncGrants: (Set<String>) -> Unit,
    onOpenNotifications: () -> Unit,
    viewModel: FitbitTrackerPanelViewModel = hiltViewModel(),
    content: @Composable (WatchDevicePanel) -> Unit,
) {
    val kept by viewModel.kept.collectAsStateWithLifecycle()
    content(
        WatchDevicePanel(
            afterHeader = {
                FitbitSyncCard(device, sync, kept, onSync, onAllowSyncGrants)
                if (device.enabled && !kept.keyRefused) {
                    val find by viewModel.find.collectAsStateWithLifecycle()
                    FitbitFindButton(find, onToggle = { viewModel.toggleFind(device) })
                }
                if (device.enabled) {
                    // What another screen or Android's settings may have changed meanwhile.
                    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { viewModel.refresh() }
                    val recorded by viewModel.recorded.collectAsStateWithLifecycle()
                    SwitchCard(
                        title = stringResource(R.string.fitbit_record_title),
                        checked = recorded,
                        onCheckedChange = viewModel::setRecorded,
                        info = stringResource(R.string.fitbit_record_info),
                    )
                    val showsNotifications by viewModel.showsNotifications.collectAsStateWithLifecycle()
                    SwitchCard(
                        title = stringResource(R.string.fitbit_notifications_title),
                        checked = showsNotifications,
                        onCheckedChange = viewModel::setShowsNotifications,
                        info = stringResource(R.string.fitbit_notifications_info),
                    )
                    if (showsNotifications) {
                        val phoneSends by viewModel.phoneSends.collectAsStateWithLifecycle()
                        if (!phoneSends) {
                            Text(
                                text = stringResource(R.string.fitbit_notifications_none_sent, stringResource(DeviceR.string.settings_watch_notifications_title)),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                        OpenWatchOutlinedButton(onClick = onOpenNotifications, modifier = Modifier.fillMaxWidth()) {
                            Icon(imageVector = Icons.Outlined.Notifications, contentDescription = null, modifier = Modifier.size(ButtonIconSize))
                            Spacer(modifier = Modifier.width(Spacing.sm))
                            Text(stringResource(R.string.fitbit_notifications_apps))
                        }
                    }
                    FitbitGpsSwitch(viewModel)
                    FitbitDirectionsSwitch(viewModel)
                }
                // A tracker that refuses its key, or is still to be set up, says nothing: the card
                // would wait for ever, and its link be held for it. A sync that works brings it back.
                if (device.enabled && !kept.keyRefused && !kept.unmeasured) {
                    val live by viewModel.live.collectAsStateWithLifecycle()
                    SectionHeader(stringResource(R.string.fitbit_live_section))
                    FitbitLiveCard(live)
                }
                if (device.enabled && kept.unmeasured && !kept.keyRefused) FitbitSetupSection()
            },
        ),
    )
}

/** Has the tracker buzz until it is found, or stops it. */
@Composable
private fun FitbitFindButton(find: FitbitFindState, onToggle: () -> Unit) {
    OpenWatchOutlinedButton(onClick = onToggle, modifier = Modifier.fillMaxWidth()) {
        Icon(
            imageVector = if (find.buzzing) Icons.Outlined.Stop else Icons.Outlined.Vibration,
            contentDescription = null,
            modifier = Modifier.size(ButtonIconSize),
        )
        Spacer(modifier = Modifier.width(Spacing.sm))
        Text(stringResource(if (find.buzzing) R.string.fitbit_find_stop else R.string.fitbit_find))
    }
    if (find.buzzing || find.failed) {
        Text(
            text = stringResource(if (find.buzzing) R.string.fitbit_find_buzzing else R.string.fitbit_find_failed),
            style = MaterialTheme.typography.bodySmall,
            color = if (find.failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** The phone's GPS for the tracker's workouts, with the location it needs. */
@Composable
private fun FitbitGpsSwitch(viewModel: FitbitTrackerPanelViewModel) {
    val lent by viewModel.lendsGps.collectAsStateWithLifecycle()
    val gps = rememberPhoneGpsAccess(
        PhoneGpsDisclosure(
            title = stringResource(R.string.fitbit_gps_disclosure_title),
            body = stringResource(R.string.fitbit_gps_disclosure_body),
            proceed = stringResource(R.string.fitbit_gps_disclosure_continue),
        ),
        viewModel::setLendsGps,
    )
    SwitchCard(
        title = stringResource(R.string.fitbit_gps_title),
        checked = lent,
        onCheckedChange = gps.onChange,
        info = stringResource(R.string.fitbit_gps_info),
    )
    if (lent && !gps.allTime) {
        Text(
            text = stringResource(R.string.fitbit_gps_all_time),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        OpenWatchOutlinedButton(onClick = gps.onAllowAllTime, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.fitbit_gps_allow_all_time))
        }
    }
}

/** CoMaps' directions on the tracker, with CoMaps' own permission, asked for as it is switched on. */
@Composable
private fun FitbitDirectionsSwitch(viewModel: FitbitTrackerPanelViewModel) {
    val directions by viewModel.directionsShown.collectAsStateWithLifecycle()
    val permission = rememberRuntimePermissionRequester { viewModel.onDirectionsPermissionAnswered() }
    SwitchCard(
        title = stringResource(R.string.fitbit_directions_title),
        checked = directions.shown,
        onCheckedChange = { shown ->
            viewModel.setShowsDirections(shown)
            if (shown) viewModel.directionsPermission()?.let { permission.request(listOf(it)) }
        },
        info = stringResource(R.string.fitbit_directions_info),
    )
    if (directions.shown && !directions.allowed) {
        Text(
            text = stringResource(R.string.fitbit_directions_not_allowed),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
        )
    }
}

/** What a sync does, when the last one was, what it wrote and what it waits for, and the button. */
@Composable
private fun FitbitSyncCard(
    device: BleSensorDevice,
    sync: DeviceSyncUiState,
    kept: FitbitKeptState,
    onSync: () -> Unit,
    onAllowGrants: (Set<String>) -> Unit,
) {
    val syncingThis = sync.isSyncingDevice(device.id)
    val failure = sync.failureFor(device.id)?.toScreenError().resolve()
    OpenWatchCard {
        Column(
            modifier = Modifier.fillMaxWidth().padding(Spacing.lg),
            verticalArrangement = Arrangement.spacedBy(Spacing.md),
        ) {
            Text(text = stringResource(R.string.fitbit_sync_body), style = MaterialTheme.typography.bodyMedium)
            val syncedAt = device.lastSyncedAt
            Text(
                text = listOfNotNull(
                    if (syncedAt == null) {
                        stringResource(DeviceR.string.settings_watch_never_synced)
                    } else {
                        stringResource(DeviceR.string.settings_watch_last_synced, formatDeviceTime(syncedAt))
                    },
                    kept.firmware?.let { stringResource(R.string.fitbit_firmware, it) },
                ).joinToString("\n"),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            sync.lastFor(device.id)?.let { SyncOutcomeSummary(it, onAllowGrants) }
            val standing = when {
                kept.keyRefused -> stringResource(FitbitR.string.fitbit_sync_key_refused)
                kept.unmeasured -> stringResource(FitbitR.string.fitbit_sync_unmeasured)
                kept.clockWrong -> stringResource(R.string.fitbit_clock_wrong)
                else -> null
            }
            (failure ?: standing)?.let { message ->
                Text(text = message, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
            OpenWatchOutlinedButton(
                onClick = onSync,
                // One sync at a time for this tracker; another device may sync beside it.
                enabled = !syncingThis,
                modifier = Modifier.fillMaxWidth(),
            ) {
                if (syncingThis) {
                    CircularProgressIndicator(modifier = Modifier.size(ButtonIconSize), strokeWidth = ProgressStroke)
                } else {
                    Icon(imageVector = Icons.Outlined.Sync, contentDescription = null, modifier = Modifier.size(ButtonIconSize))
                }
                Spacer(modifier = Modifier.width(Spacing.sm))
                Text(stringResource(if (syncingThis) R.string.fitbit_syncing else R.string.fitbit_sync_now))
            }
        }
    }
}

/** The tracker's heart rate and the day's steps, as it says them. */
@Composable
private fun FitbitLiveCard(live: FitbitLiveState) {
    OpenWatchCard {
        Column(modifier = Modifier.fillMaxWidth().padding(Spacing.lg), verticalArrangement = Arrangement.spacedBy(Spacing.md)) {
            LiveLine(
                label = stringResource(R.string.fitbit_live_heart_rate),
                value = live.heartRateBpm?.let { stringResource(R.string.fitbit_live_heart_rate_value, it) },
            )
            LiveLine(
                label = stringResource(R.string.fitbit_live_steps),
                value = live.stepsToday?.let { NumberFormat.getIntegerInstance().format(it) },
            )
            Text(
                text = stringResource(R.string.fitbit_live_body),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun LiveLine(label: String, value: String?) {
    Column {
        Text(text = label, style = MaterialTheme.typography.bodyLarge)
        Text(
            text = value ?: stringResource(DeviceR.string.device_live_waiting),
            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
        )
    }
}

@Preview(showBackground = true)
@Composable
private fun FitbitLiveCardPreview() {
    OpenWatchTheme {
        Column {
            FitbitLiveCard(FitbitLiveState(heartRateBpm = 64, stepsToday = 4_210))
            FitbitLiveCard(FitbitLiveState())
        }
    }
}

private val ButtonIconSize = 18.dp
private val ProgressStroke = 2.dp
