package tech.mmarca.openwatch.wear.features.settings

import android.content.Context
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.wear.compose.foundation.lazy.TransformingLazyColumn
import androidx.wear.compose.foundation.lazy.rememberTransformingLazyColumnState
import androidx.wear.compose.material3.AppScaffold
import androidx.wear.compose.material3.ListHeader
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.SurfaceTransformation
import androidx.wear.compose.material3.Text
import androidx.wear.compose.material3.lazy.rememberTransformationSpec
import androidx.wear.compose.material3.lazy.transformedHeight
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import tech.mmarca.openwatch.wear.R
import tech.mmarca.openwatch.wear.ui.components.listContentPadding
import tech.mmarca.openwatch.wear.ui.preview.WearPreviews
import tech.mmarca.openwatch.wear.ui.theme.OpenWatchWearTheme
import tech.mmarca.openwatch.wear.wearGraph
import tech.mmarca.openwatch.wearlink.WearLinkHardware

/**
 * What the watch is built of, read once off the main thread when the screen
 * opens: the lines the phone sends with a report of a watch the app does not
 * know ([WearLinkHardware.describe]). Null until read.
 */
internal class HardwareViewModel(
    read: () -> List<String>,
    io: CoroutineDispatcher,
    scope: CoroutineScope,
) : ViewModel(scope) {

    val lines: StateFlow<List<String>?> = flow<List<String>?> { emit(read()) }
        .flowOn(io)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS), null)

    companion object {
        private const val STOP_TIMEOUT_MILLIS = 5_000L

        /** The screen's ViewModel over the process's graph. */
        fun create(context: Context): HardwareViewModel {
            val graph = context.applicationContext.wearGraph
            return HardwareViewModel(
                read = { WearLinkHardware.describe(graph.hardwareReport()) },
                io = Dispatchers.IO,
                scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
            )
        }
    }
}

/** The watch's hardware, `hardware`, which Settings opens: the screen over its [HardwareViewModel]. */
@Composable
internal fun HardwareRoute() {
    val context = LocalContext.current
    val viewModel = viewModel { HardwareViewModel.create(context) }
    val lines by viewModel.lines.collectAsStateWithLifecycle()
    HardwareScreen(lines)
}

/**
 * What this watch is built of and how the app listens to it, a line each: the
 * watch and the app, every sensor with its buffer and whether it wakes the
 * watch, what is registered now, and what of its vendor's the watch has. It
 * holds no reading. The phone copies the same lines for a report.
 */
@Composable
internal fun HardwareScreen(lines: List<String>?) {
    val listState = rememberTransformingLazyColumnState()
    val spec = rememberTransformationSpec()
    ScreenScaffold(scrollState = listState) { contentPadding ->
        TransformingLazyColumn(state = listState, contentPadding = listContentPadding(contentPadding)) {
            item {
                ListHeader(
                    modifier = Modifier.fillMaxWidth().transformedHeight(this, spec),
                    transformation = SurfaceTransformation(spec),
                ) { Text(stringResource(R.string.settings_hardware)) }
            }
            item { Line(stringResource(R.string.hardware_note)) }
            lines?.forEach { line -> item { Line(line) } }
        }
    }
}

@Composable
private fun Line(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 2.dp),
    )
}

@WearPreviews
@Composable
private fun HardwareScreenPreview() {
    OpenWatchWearTheme {
        AppScaffold {
            HardwareScreen(
                listOf(
                    "A maker A watch (codename), Android API 35",
                    "OpenWatch 0.5.1 (2000000019), batching hub-40s",
                    "Sensors: 2",
                    "android.sensor.accelerometer: buffer 0/300, 10000-200000 us, mode 0, Accelerometer, A vendor, v1",
                    "android.sensor.heart_rate (wake-up): buffer 600/600, 1000000-1000000 us, mode 0, Heart rate, A vendor, v1",
                ),
            )
        }
    }
}
