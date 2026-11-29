package tech.mmarca.openwatch.features.watches.wearos

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import tech.mmarca.openwatch.features.device.R as DeviceR
import tech.mmarca.openwatch.features.watches.NavigationRow
import tech.mmarca.openwatch.ui.components.OpenWatchCard
import tech.mmarca.openwatch.ui.components.SectionHeader
import tech.mmarca.openwatch.ui.components.SwitchRow
import tech.mmarca.openwatch.ui.theme.Spacing

/**
 * The phone's notifications on this Wear OS watch: its own switch, a line when the phone sends
 * none to any watch, the note about a vendor app that relays them too, and the way to the shared
 * screen of the apps that send.
 */
@Composable
internal fun WearOsNotificationsSection(
    state: WearOsNotificationsUiState,
    onSwitch: (Boolean) -> Unit,
    onOpenApps: () -> Unit,
) {
    SectionHeader(stringResource(DeviceR.string.settings_watch_notifications_section))
    OpenWatchCard {
        Column(modifier = Modifier.fillMaxWidth().padding(vertical = Spacing.sm)) {
            SwitchRow(
                title = stringResource(R.string.settings_watch_wearos_notifications_switch),
                body = stringResource(
                    if (state.heldBack) R.string.settings_watch_wearos_notifications_held_back else R.string.settings_watch_wearos_notifications_switch_body,
                ),
                checked = state.on,
                onCheckedChange = onSwitch,
            )
            if (state.on && state.vendorCompanion) {
                Text(
                    text = stringResource(R.string.settings_watch_wearos_notifications_twice),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = Spacing.lg, vertical = Spacing.sm),
                )
            }
        }
    }
    NavigationRow(
        Icons.Outlined.NotificationsActive,
        DeviceR.string.settings_watch_notifications_title,
        DeviceR.string.settings_watch_notifications_body,
        onOpenApps,
    )
}
