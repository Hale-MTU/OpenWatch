package tech.mmarca.openwatch.features.watches.huawei

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.SatelliteAlt
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import tech.mmarca.openwatch.devices.huawei.HuaweiBridgeAgnss
import tech.mmarca.openwatch.devices.huawei.HuaweiEphemerisImport
import tech.mmarca.openwatch.ui.components.OpenWatchOutlinedButton
import tech.mmarca.openwatch.ui.components.SwitchCard
import tech.mmarca.openwatch.ui.components.formatDeviceTime
import tech.mmarca.openwatch.ui.theme.Spacing

/** The satellite data section's state and what it does. */
class HuaweiEphemerisSection(
    val state: HuaweiEphemerisUiState = HuaweiEphemerisUiState(),
    val onSwitch: (Boolean) -> Unit = {},
    val onImport: () -> Unit = {},
)

/**
 * The watch's satellite data, shown once a watch asked for it: the switch, with what it does and
 * what can go wrong, and while on, the package kept and its import, and what the watch last asked for.
 */
@Composable
internal fun HuaweiEphemerisCard(section: HuaweiEphemerisSection) {
    val state = section.state
    SwitchCard(
        title = stringResource(R.string.huawei_ephemeris_title),
        checked = state.on,
        onCheckedChange = section.onSwitch,
        body = stringResource(R.string.huawei_ephemeris_body),
    )
    if (!state.on) return
    val bridgeAt = state.bridgeAt?.let(::formatDeviceTime)
    Note(
        when {
            !state.bridgeInstalled -> stringResource(R.string.huawei_ephemeris_bridge_missing)
            state.bridge is HuaweiBridgeAgnss.Ready && bridgeAt != null -> stringResource(R.string.huawei_ephemeris_bridge_ready, bridgeAt)
            state.bridge is HuaweiBridgeAgnss.Off -> stringResource(R.string.huawei_ephemeris_bridge_off)
            state.bridge is HuaweiBridgeAgnss.Failed && bridgeAt != null -> stringResource(R.string.huawei_ephemeris_bridge_failed, bridgeAt)
            else -> stringResource(R.string.huawei_ephemeris_bridge_waiting)
        },
        error = state.bridge is HuaweiBridgeAgnss.Off || state.bridge is HuaweiBridgeAgnss.Failed,
    )
    OpenWatchOutlinedButton(onClick = section.onImport, modifier = Modifier.fillMaxWidth()) {
        Icon(imageVector = Icons.Outlined.SatelliteAlt, contentDescription = null, modifier = Modifier.size(IconSize))
        Spacer(modifier = Modifier.width(Spacing.sm))
        Text(stringResource(R.string.huawei_ephemeris_import))
    }
    val held = state.held
    Note(if (held == null) stringResource(R.string.huawei_ephemeris_none) else stringResource(R.string.huawei_ephemeris_held, formatDeviceTime(java.time.Instant.ofEpochMilli(held.madeAtMillis))))
    state.askedAt?.let { at ->
        val time = formatDeviceTime(at)
        Note(state.wanted?.let { stringResource(R.string.huawei_ephemeris_asked, time, it) } ?: stringResource(R.string.huawei_ephemeris_asked_unknown, time))
    }
    when (state.imported) {
        HuaweiEphemerisImport.IMPORTED -> Note(stringResource(R.string.huawei_ephemeris_imported))
        HuaweiEphemerisImport.NOT_A_PACKAGE -> Note(stringResource(R.string.huawei_ephemeris_not_a_package), error = true)
        HuaweiEphemerisImport.UNREADABLE -> Note(stringResource(R.string.huawei_ephemeris_unreadable), error = true)
        null -> Unit
    }
}

@Composable
private fun Note(text: String, error: Boolean = false) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

private val IconSize = 18.dp
