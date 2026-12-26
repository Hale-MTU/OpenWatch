package tech.mmarca.openwatch.features.watches.fitbit

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import tech.mmarca.openwatch.ui.components.OpenWatchCard
import tech.mmarca.openwatch.ui.components.OpenWatchOutlinedButton
import tech.mmarca.openwatch.ui.components.SectionHeader
import tech.mmarca.openwatch.ui.theme.OpenWatchTheme
import tech.mmarca.openwatch.ui.theme.Spacing

/** The setup of a tracker that was reset: its request saved to a file, and the answer to it loaded from one. */
@Composable
internal fun FitbitSetupSection(viewModel: FitbitSetupViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(ANY_BYTES)) { uri -> uri?.let(viewModel::saveRequest) }
    // Any file: one a computer made has no type every file manager knows.
    val load = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let(viewModel::loadAnswer) }
    SectionHeader(stringResource(R.string.fitbit_setup_section))
    FitbitSetupCard(state, onSave = { save.launch(REQUEST_FILE) }, onLoad = { load.launch(arrayOf("*/*")) })
}

@Composable
private fun FitbitSetupCard(state: FitbitSetupUiState, onSave: () -> Unit, onLoad: () -> Unit) {
    OpenWatchCard {
        Column(modifier = Modifier.fillMaxWidth().padding(Spacing.lg), verticalArrangement = Arrangement.spacedBy(Spacing.md)) {
            Text(text = stringResource(R.string.fitbit_setup_body), style = MaterialTheme.typography.bodyMedium)
            if (state.working) {
                Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm), verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                    Text(text = stringResource(R.string.fitbit_setup_working), style = MaterialTheme.typography.bodySmall)
                }
            }
            state.result?.let { result ->
                Text(
                    text = stringResource(result.text),
                    style = MaterialTheme.typography.bodySmall,
                    color = if (result.isFailure) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            OpenWatchOutlinedButton(onClick = onSave, enabled = !state.working, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.fitbit_setup_save))
            }
            OpenWatchOutlinedButton(onClick = onLoad, enabled = !state.working, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.fitbit_setup_load))
            }
        }
    }
}

private val FitbitSetupResult.text: Int get() = when (this) {
    FitbitSetupResult.REQUEST_SAVED -> R.string.fitbit_setup_request_saved
    FitbitSetupResult.REQUEST_FAILED -> R.string.fitbit_setup_request_failed
    FitbitSetupResult.NOT_AN_ANSWER -> R.string.fitbit_setup_not_an_answer
    FitbitSetupResult.ANSWER_FAILED -> R.string.fitbit_setup_answer_failed
    FitbitSetupResult.STILL_WAITING -> R.string.fitbit_setup_still_waiting
    FitbitSetupResult.DONE -> R.string.fitbit_setup_done
}

private val FitbitSetupResult.isFailure: Boolean get() = this != FitbitSetupResult.REQUEST_SAVED && this != FitbitSetupResult.DONE

private const val REQUEST_FILE = "fitbit-setup-request.bin"
private const val ANY_BYTES = "application/octet-stream"

@Preview(showBackground = true)
@Composable
private fun FitbitSetupCardPreview() {
    OpenWatchTheme {
        FitbitSetupCard(FitbitSetupUiState(result = FitbitSetupResult.REQUEST_SAVED), onSave = {}, onLoad = {})
    }
}
