package tech.mmarca.openwatch.features.watches.wearos

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import tech.mmarca.openwatch.ui.components.OpenWatchCard
import tech.mmarca.openwatch.ui.theme.Spacing

/**
 * The watch's hardware report: what the watch says it is built of, asked for only on a tap.
 * The text is shown whole before anything leaves the phone, and it leaves only by the wearer's
 * own Copy or Share; nothing of it is kept once the dialog closes.
 */
@Composable
internal fun WearOsHardwareReportCard(
    report: String?,
    busy: Boolean,
    unavailable: Boolean,
    failed: Boolean,
    onLoad: () -> Unit,
    onDismiss: () -> Unit,
) {
    OpenWatchCard {
        Column(modifier = Modifier.fillMaxWidth().padding(vertical = Spacing.sm)) {
            Text(
                text = stringResource(R.string.watch_hardware_title),
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.padding(horizontal = Spacing.lg),
            )
            Text(
                text = stringResource(
                    when {
                        unavailable -> R.string.watch_hardware_unavailable
                        failed -> R.string.watch_hardware_unreachable
                        else -> R.string.watch_hardware_body
                    },
                ),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = Spacing.lg),
            )
            TextButton(onClick = onLoad, enabled = !busy, modifier = Modifier.padding(horizontal = Spacing.sm)) {
                Text(stringResource(R.string.watch_hardware_read))
            }
        }
    }
    if (report != null) HardwareReportDialog(report, onDismiss)
}

@Composable
private fun HardwareReportDialog(report: String, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val title = stringResource(R.string.watch_hardware_title)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Text(
                text = report,
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
                modifier = Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState()),
            )
        },
        confirmButton = {
            TextButton(onClick = { share(context, title, report) }) { Text(stringResource(R.string.watch_hardware_share)) }
        },
        dismissButton = {
            TextButton(onClick = { copy(context, title, report) }) { Text(stringResource(R.string.watch_hardware_copy)) }
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.watch_hardware_close)) }
        },
    )
}

/** Puts [text] on the clipboard, which the wearer pastes where they report the watch. */
private fun copy(context: Context, label: String, text: String) {
    context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText(label, text))
}

/** Hands [text] to the app the wearer picks. */
private fun share(context: Context, title: String, text: String) {
    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_SUBJECT, title).putExtra(Intent.EXTRA_TEXT, text)
    context.startActivity(Intent.createChooser(send, title))
}
