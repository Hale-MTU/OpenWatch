package tech.mmarca.openwatch.features.watches.wearos

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.KeyboardType
import tech.mmarca.openwatch.core.ui.R as UiR
import tech.mmarca.openwatch.ui.components.InfoButton
import tech.mmarca.openwatch.ui.components.SwitchRow
import tech.mmarca.openwatch.ui.theme.Spacing
import tech.mmarca.openwatch.wearlink.WearLinkSettings
import tech.mmarca.openwatch.wearlink.WearLinkSettings.Control

/**
 * The settings the watch has the phone show, drawn as the watch describes them: grouped under its
 * areas in its order, each area a row that opens and closes its settings (all closed at first, so a
 * long list stays short), each setting with its words, its control and, behind an info button, what
 * it does. Nothing here names a setting, so a setting a newer watch app adds shows without a phone update.
 */
@Composable
internal fun WatchDescribedSettings(settings: List<WearLinkSettings.Setting>, busy: Boolean, onSet: (key: String, value: String) -> Unit) {
    val byArea = remember(settings) { settings.groupBy { it.area } }
    var open by rememberSaveable { mutableStateOf(emptyList<String>()) }
    byArea.forEach { (area, inArea) ->
        val expanded = area in open
        AreaRow(area, inArea, expanded) { open = if (expanded) open - area else open + area }
        AnimatedVisibility(visible = expanded) {
            Column { inArea.forEach { setting -> DescribedSetting(setting, enabled = !busy, onSet = onSet) } }
        }
    }
}

/** An area's row: its name, how many of its switches are on, and whether it is open. */
@Composable
private fun AreaRow(area: String, inArea: List<WearLinkSettings.Setting>, expanded: Boolean, onClick: () -> Unit) {
    val switches = inArea.mapNotNull { setting -> (setting.control as? Control.Switch)?.let { setting.value == it.on } }
    // A screen reader says what a tap does and whether the area is open; the row's text names it.
    val action = stringResource(if (expanded) R.string.watch_settings_area_collapse else R.string.watch_settings_area_expand)
    val state = stringResource(if (expanded) R.string.watch_settings_area_expanded else R.string.watch_settings_area_collapsed)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClickLabel = action, onClick = onClick)
            .semantics { stateDescription = state }
            .padding(horizontal = Spacing.lg, vertical = Spacing.sm),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = area, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
            Text(
                text = if (switches.isEmpty()) {
                    pluralStringResource(R.plurals.watch_settings_area_count, inArea.size, inArea.size)
                } else {
                    stringResource(R.string.watch_settings_area_on, switches.count { it }, switches.size)
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Icon(
            imageVector = if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun DescribedSetting(setting: WearLinkSettings.Setting, enabled: Boolean, onSet: (String, String) -> Unit) {
    val info = setting.info.ifEmpty { null }
    val note = setting.note.ifEmpty { null }
    when (val control = setting.control) {
        is Control.Switch -> SwitchRow(
            title = setting.title,
            body = note,
            info = info,
            checked = setting.value == control.on,
            enabled = enabled,
            contentPadding = DescribedSettingPadding,
            onCheckedChange = { onSet(setting.key, if (it) control.on else control.off) },
        )
        is Control.Choice -> Column(modifier = Modifier.fillMaxWidth().padding(DescribedSettingPadding)) {
            SettingTitle(setting.title, info)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                control.options.forEach { option ->
                    FilterChip(
                        selected = setting.value == option.value,
                        onClick = { if (setting.value != option.value) onSet(setting.key, option.value) },
                        label = { Text(option.label) },
                        enabled = enabled,
                    )
                }
            }
            note?.let { NoteText(it) }
        }
        is Control.Number -> NumberSetting(setting, control, info, note, enabled, onSet)
    }
}

/**
 * A number the watch takes within [Control.Number.min]..[Control.Number.max]: a field and a button
 * to send it. Where the watch allows none, an empty field sends its value for none.
 */
@Composable
private fun NumberSetting(
    setting: WearLinkSettings.Setting,
    control: Control.Number,
    info: String?,
    note: String?,
    enabled: Boolean,
    onSet: (String, String) -> Unit,
) {
    val shown = setting.value.takeIf { it != control.none?.value }.orEmpty()
    var text by remember(setting.value) { mutableStateOf(shown) }
    val value = if (text.isEmpty()) control.none?.value else text.toIntOrNull()?.takeIf { it in control.min..control.max }?.toString()
    Column(modifier = Modifier.fillMaxWidth().padding(DescribedSettingPadding)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = text,
                onValueChange = { typed -> text = typed.filter(Char::isDigit).take(control.max.toString().length) },
                label = { Text(setting.title) },
                placeholder = control.none?.let { none -> { Text(none.label) } },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                singleLine = true,
                enabled = enabled,
                modifier = Modifier.weight(1f),
            )
            info?.let { InfoButton(title = setting.title, info = it) }
            TextButton(onClick = { value?.let { onSet(setting.key, it) } }, enabled = enabled && value != null && text != shown) {
                Text(stringResource(UiR.string.action_save))
            }
        }
        note?.let { NoteText(it) }
    }
}

@Composable
private fun SettingTitle(title: String, info: String?) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(text = title, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        info?.let { InfoButton(title = title, info = it) }
    }
}

@Composable
private fun NoteText(text: String) {
    Text(text = text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

private val DescribedSettingPadding = PaddingValues(horizontal = Spacing.lg, vertical = Spacing.xs)
