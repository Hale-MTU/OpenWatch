package tech.mmarca.openwatch.wear.features.settings

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.DirectionsRun
import androidx.compose.material.icons.automirrored.outlined.DirectionsWalk
import androidx.compose.material.icons.outlined.BatterySaver
import androidx.compose.material.icons.outlined.Bedtime
import androidx.compose.material.icons.outlined.Bloodtype
import androidx.compose.material.icons.outlined.EventSeat
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.Insights
import androidx.compose.material.icons.outlined.MonitorHeart
import androidx.compose.material.icons.outlined.PauseCircle
import androidx.compose.material.icons.outlined.PlayCircle
import androidx.compose.material.icons.outlined.Sensors
import androidx.compose.material.icons.outlined.Thermostat
import androidx.compose.material.icons.outlined.Vibration
import androidx.compose.material.icons.outlined.WaterDrop
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.wear.compose.foundation.lazy.TransformingLazyColumn
import androidx.wear.compose.foundation.lazy.TransformingLazyColumnScope
import androidx.wear.compose.foundation.lazy.rememberTransformingLazyColumnState
import androidx.wear.compose.material3.AlertDialog
import androidx.wear.compose.material3.AlertDialogDefaults
import androidx.wear.compose.material3.AppScaffold
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.ButtonDefaults
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.ListHeader
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.SplitSwitchButton
import androidx.wear.compose.material3.SurfaceTransformation
import androidx.wear.compose.material3.Text
import androidx.wear.compose.material3.lazy.TransformationSpec
import androidx.wear.compose.material3.lazy.rememberTransformationSpec
import androidx.wear.compose.material3.lazy.transformedHeight
import tech.mmarca.openwatch.wear.MeasurementSource
import tech.mmarca.openwatch.wear.R
import tech.mmarca.openwatch.wear.WatchPreferences
import tech.mmarca.openwatch.wear.WearPermissions
import tech.mmarca.openwatch.wear.sources.SourceChoice
import tech.mmarca.openwatch.wear.ui.components.listContentPadding
import tech.mmarca.openwatch.wear.ui.preview.WearPreviews
import tech.mmarca.openwatch.wear.ui.theme.OpenWatchWearTheme
import tech.mmarca.openwatch.wearlink.HeartRateInterval

/** The recording settings' buttons: each switches its setting between two values. */
internal class RecordingSettingsActions(
    val onHeartRatePowerSave: (Boolean) -> Unit,
    val onSyncedSleepHold: (Boolean) -> Unit,
    /** Chooses a source for the heart rate, and for the HRV; one behind a grant of its own asks for it first. */
    val onHeartRateSource: (SourceChoice) -> Unit,
    val onHrvSource: (SourceChoice) -> Unit,
    /** Switches skin temperature on or off; on asks for its grant first. */
    val onSkinTemperature: (Boolean) -> Unit,
    val onSpo2AtNight: (Boolean) -> Unit,
    val onAutoPause: (Boolean) -> Unit = {},
    val onAutoDetect: (Boolean) -> Unit = {},
    val onNightHrv: (Boolean) -> Unit = {},
    val onRecordMotion: (Boolean) -> Unit = {},
    val onRunningDynamics: (Boolean) -> Unit = {},
    val onAutoStartWorkout: (Boolean) -> Unit = {},
    val onSweatLoss: (Boolean) -> Unit = {},
    val onPlatformMotion: (Boolean) -> Unit = {},
    val onMoveReminder: (Boolean) -> Unit = {},
)

/**
 * The recording settings, `recording_settings`, which Settings opens: the
 * screen over its [RecordingSettingsViewModel]. Switching skin temperature or
 * SpO2 on asks for its grant; without it the setting stays off. So does an
 * HRV source behind a grant of its own; refused, the setting steps past it.
 */
@Composable
internal fun RecordingSettingsRoute() {
    val context = LocalContext.current
    val viewModel = viewModel { RecordingSettingsViewModel.create(context) }
    val state by viewModel.state.collectAsStateWithLifecycle()
    val askSkin = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) viewModel.setSkinTemperature(true)
    }
    val askSpo2 = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) viewModel.setSpo2AtNight(true)
    }
    // The source whose grant is being asked for, and the choices it is one of.
    var asked by remember { mutableStateOf<SourceChoice?>(null) }
    val hrvChoices by rememberUpdatedState(state.hrvChoices)
    // Refused, the source is passed over and the setting goes on to the one after it.
    val askSource = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val choice = asked
        asked = null
        val next = if (granted) choice else choice?.let { nextChoice(hrvChoices, it.id) }
        if (next != null) viewModel.setHrvSource(next.id)
    }
    val actions = remember(viewModel, askSkin, askSpo2, askSource) {
        RecordingSettingsActions(
            onHeartRatePowerSave = viewModel::setHeartRatePowerSave,
            onSyncedSleepHold = viewModel::setSyncedSleepHold,
            onHeartRateSource = { viewModel.setHeartRateSource(it.id) },
            onHrvSource = { choice ->
                val permission = choice.permission
                if (permission != null && !WearPermissions.isGranted(context, permission)) {
                    asked = choice
                    askSource.launch(permission)
                } else {
                    viewModel.setHrvSource(choice.id)
                }
            },
            onSkinTemperature = { on ->
                if (on && !WearPermissions.hasSkinTemperature(context)) askSkin.launch(WearPermissions.skinTemperature) else viewModel.setSkinTemperature(on)
            },
            onSpo2AtNight = { on ->
                if (on && !WearPermissions.hasOxygenSaturation(context)) askSpo2.launch(WearPermissions.oxygenSaturation) else viewModel.setSpo2AtNight(on)
            },
            onAutoPause = viewModel::setAutoPause,
            onAutoDetect = viewModel::setAutoDetect,
            onNightHrv = viewModel::setNightHrv,
            onRecordMotion = viewModel::setRecordMotion,
            onRunningDynamics = viewModel::setRunningDynamics,
            onAutoStartWorkout = viewModel::setAutoStartWorkout,
            onMoveReminder = viewModel::setMoveReminder,
            onSweatLoss = viewModel::setSweatLoss,
            onPlatformMotion = viewModel::setPlatformMotion,
        )
    }
    RecordingSettingsScreen(state, actions)
}

/**
 * The watch's own recording settings ([WearSettings]), grouped under a
 * heading each (all day, sleep, workouts, Samsung sources), in the phone's
 * shape: one compact row each, a switch with its icon whose text opens
 * what it does (a source: a button that steps to the next, its long press opens it), what it costs in battery and what it loses — the heart rate
 * outside bedtime mode and how a sleep hold works, a workout's pause by
 * itself and the offer of a walk or a run the watch sees, and, where the
 * watch's vendor offers more than the sensor, where the heart rate and the
 * HRV windows come from; skin temperature and SpO2 wherever the watch has a
 * source of each. The running service follows a change at once, and a change
 * the phone makes shows at once too.
 */
@Composable
internal fun RecordingSettingsScreen(state: RecordingSettingsUiState, actions: RecordingSettingsActions) {
    val listState = rememberTransformingLazyColumnState()
    val spec = rememberTransformationSpec()
    // The setting whose explanation the long press opened: label and explained.
    var info by remember { mutableStateOf<Info?>(null) }
    ScreenScaffold(scrollState = listState) { contentPadding ->
        TransformingLazyColumn(state = listState, contentPadding = listContentPadding(contentPadding)) {
            item {
                ListHeader(
                    modifier = Modifier.fillMaxWidth().transformedHeight(this, spec),
                    transformation = SurfaceTransformation(spec),
                ) { Text(stringResource(R.string.settings_recording)) }
            }
            state.settings?.let { settings ->
                recordingSettingsItems(settings, state, spec, actions) { label, explained -> info = Info(label, explained) }
            }
        }
    }
    info?.let { opened ->
        AlertDialog(
            visible = true,
            onDismissRequest = { info = null },
            confirmButton = { AlertDialogDefaults.ConfirmButton(onClick = { info = null }) },
            title = { Text(stringResource(opened.label)) },
            text = { Text(stringResource(opened.explained)) },
        )
    }
}

/** One setting's explanation, opened from its row's long press. */
private data class Info(@StringRes val label: Int, @StringRes val explained: Int)

private fun TransformingLazyColumnScope.recordingSettingsItems(
    settings: WatchPreferences,
    state: RecordingSettingsUiState,
    spec: TransformationSpec,
    actions: RecordingSettingsActions,
    showInfo: (Int, Int) -> Unit,
) {
    section(spec, R.string.settings_section_day)
    val powerSave = settings.heartRateDay == HeartRateInterval.POWER_SAVE
    toggle(
        spec,
        R.string.settings_toggle_power_save,
        if (powerSave) R.string.settings_heart_rate_power_save_note else R.string.settings_heart_rate_every_10_seconds_explained,
        powerSave,
        Icons.Outlined.BatterySaver,
        showInfo,
        actions.onHeartRatePowerSave,
    )
    toggle(spec, R.string.settings_toggle_move_reminder, R.string.settings_move_reminder_explained, settings.moveReminder, Icons.Outlined.EventSeat, showInfo, actions.onMoveReminder)
    section(spec, R.string.settings_section_sleep)
    item { Line(stringResource(R.string.settings_sleep_note)) }
    toggle(spec, R.string.settings_toggle_synced_wake, R.string.settings_sleep_hold_explained, settings.syncedSleepHold, Icons.Outlined.Bedtime, showInfo, actions.onSyncedSleepHold)
    toggle(spec, R.string.settings_toggle_night_hrv, R.string.settings_night_hrv_explained, settings.nightHrv, Icons.Outlined.MonitorHeart, showInfo, actions.onNightHrv)
    section(spec, R.string.settings_section_workouts)
    toggle(spec, R.string.settings_toggle_auto_pause, R.string.settings_auto_pause_explained, settings.autoPause, Icons.Outlined.PauseCircle, showInfo, actions.onAutoPause)
    toggle(spec, R.string.settings_toggle_auto_detect, R.string.settings_auto_detect_explained, settings.autoDetect, Icons.AutoMirrored.Outlined.DirectionsWalk, showInfo, actions.onAutoDetect)
    if (settings.autoDetect) {
        toggle(spec, R.string.settings_toggle_auto_start, R.string.settings_auto_start_explained, settings.autoStartWorkout, Icons.Outlined.PlayCircle, showInfo, actions.onAutoStartWorkout)
    }
    toggle(spec, R.string.settings_toggle_running_dynamics, R.string.settings_running_dynamics_explained, settings.runningDynamics, Icons.AutoMirrored.Outlined.DirectionsRun, showInfo, actions.onRunningDynamics)
    // A debuggable build only: the files are read with adb's run-as, which a release build refuses.
    if (state.rawMotion) {
        toggle(spec, R.string.settings_toggle_record_motion, R.string.settings_record_motion_explained, settings.recordMotion, Icons.Outlined.Sensors, showInfo, actions.onRecordMotion)
    }
    val choices = state.heartRateChoices.isNotEmpty() || state.hrvChoices.isNotEmpty()
    // Skin temperature and SpO2 stand under it too, also on a watch with no choice of source (a Pixel Watch's skin sensor).
    if (choices || state.skin || state.spo2) section(spec, R.string.settings_section_sources)
    if (choices) {
        state.sourcesNote?.let { note -> item { Line(stringResource(note)) } }
        sourceSetting(spec, state.heartRateChoices, settings.heartRateSource, R.string.settings_heart_rate_source_explained, Icons.Outlined.FavoriteBorder, showInfo, actions.onHeartRateSource)
        sourceSetting(spec, state.hrvChoices, settings.hrvSource, R.string.settings_hrv_source_explained, Icons.Outlined.Insights, showInfo, actions.onHrvSource)
    }
    if (state.motion) {
        toggle(spec, R.string.settings_toggle_platform_motion, R.string.settings_platform_motion_explained, settings.platformMotion, Icons.Outlined.Vibration, showInfo, actions.onPlatformMotion)
    }
    // Above the two the refusal stops: what happened, and the way out on this watch.
    state.refusedNote?.let { note -> item { Line(stringResource(note), MaterialTheme.colorScheme.error) } }
    if (state.skin) {
        toggle(spec, R.string.settings_toggle_skin, R.string.settings_skin_explained, settings.skinTemperature, Icons.Outlined.Thermostat, showInfo, actions.onSkinTemperature)
    }
    if (state.spo2) {
        toggle(spec, R.string.settings_toggle_spo2, R.string.settings_spo2_explained, settings.spo2AtNight, Icons.Outlined.Bloodtype, showInfo, actions.onSpo2AtNight)
    }
    if (state.sweatLoss) {
        toggle(spec, R.string.settings_toggle_sweat, R.string.settings_sweat_loss_explained, settings.sweatLoss, Icons.Outlined.WaterDrop, showInfo, actions.onSweatLoss)
    }
}

/** A source's setting: a button that names the source in use and steps to the next of [choices], its long press opens what it does; nothing without any. */
private fun TransformingLazyColumnScope.sourceSetting(
    spec: TransformationSpec,
    choices: List<SourceChoice>,
    chosen: MeasurementSource,
    @StringRes explained: Int,
    icon: ImageVector,
    showInfo: (Int, Int) -> Unit,
    onChoose: (SourceChoice) -> Unit,
) {
    val current = choices.firstOrNull { it.id == chosen } ?: choices.firstOrNull() ?: return
    item {
        Button(
            onClick = { nextChoice(choices, current.id)?.let(onChoose) },
            onLongClick = { showInfo(current.label, explained) },
            onLongClickLabel = stringResource(R.string.settings_setting_info),
            label = { Text(stringResource(current.label)) },
            icon = { Icon(icon, contentDescription = null) },
            colors = ButtonDefaults.filledTonalButtonColors(),
            modifier = Modifier.fillMaxWidth().transformedHeight(this, spec),
            transformation = SurfaceTransformation(spec),
        )
    }
}

/**
 * One setting that is on or off: the switch switches it, a tap on its text opens what it does,
 * as the phone's info button does.
 */
private fun TransformingLazyColumnScope.toggle(
    spec: TransformationSpec,
    @StringRes label: Int,
    @StringRes explained: Int,
    checked: Boolean,
    icon: ImageVector,
    showInfo: (Int, Int) -> Unit,
    onChange: (Boolean) -> Unit,
) {
    item {
        SplitSwitchButton(
            checked = checked,
            onCheckedChange = onChange,
            toggleContentDescription = stringResource(label),
            onContainerClick = { showInfo(label, explained) },
            containerClickLabel = stringResource(R.string.settings_setting_info),
            label = { Row(verticalAlignment = Alignment.CenterVertically) { Icon(icon, contentDescription = null, modifier = Modifier.padding(end = 6.dp).size(20.dp)); Text(stringResource(label)) } },
            modifier = Modifier.fillMaxWidth().transformedHeight(this, spec),
            transformation = SurfaceTransformation(spec),
        )
    }
}

/** A group of settings under its heading. */
private fun TransformingLazyColumnScope.section(spec: TransformationSpec, @StringRes title: Int) {
    item {
        ListHeader(
            modifier = Modifier.fillMaxWidth().transformedHeight(this, spec),
            transformation = SurfaceTransformation(spec),
        ) { Text(stringResource(title), style = MaterialTheme.typography.titleSmall) }
    }
}

@Composable
private fun Line(text: String, color: Color = MaterialTheme.colorScheme.onSurfaceVariant) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = color,
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 2.dp),
    )
}

/** The choice after [current] in [choices], round again from the last to the first; null without a choice. */
internal fun nextChoice(choices: List<SourceChoice>, current: MeasurementSource): SourceChoice? {
    if (choices.isEmpty()) return null
    return choices[(choices.indexOfFirst { it.id == current } + 1) % choices.size]
}

@WearPreviews
@Composable
private fun RecordingSettingsScreenPreview() {
    val settings = WatchPreferences(
        heartRateDay = HeartRateInterval.EVERY_10_SECONDS,
        heartRateSource = MeasurementSource.RAW_SENSOR,
        hrvSource = MeasurementSource.RAW_SENSOR,
        syncedSleepHold = true,
        skinTemperature = true,
        spo2AtNight = false,
    )
    OpenWatchWearTheme {
        AppScaffold {
            RecordingSettingsScreen(
                RecordingSettingsUiState(
                    settings,
                    heartRateChoices = listOf(SourceChoice(MeasurementSource.RAW_SENSOR, R.string.settings_heart_rate_source_sensor)),
                    hrvChoices = listOf(SourceChoice(MeasurementSource.RAW_SENSOR, R.string.status_hrv_source_ppg)),
                    skin = true,
                    spo2 = true,
                ),
                RecordingSettingsActions({}, {}, {}, {}, {}, {}),
            )
        }
    }
}
