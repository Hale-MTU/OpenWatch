package tech.mmarca.openwatch.wear.features.quicklog

import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Remove
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.rotary.onRotaryScrollEvent
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.max
import androidx.wear.compose.material3.AppScaffold
import androidx.wear.compose.material3.EdgeButton
import androidx.wear.compose.material3.FilledTonalIconButton
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.Text
import kotlin.math.roundToInt
import kotlin.math.sign
import kotlinx.coroutines.delay
import tech.mmarca.openwatch.wear.R
import tech.mmarca.openwatch.wear.UnitSystem
import tech.mmarca.openwatch.wear.ui.components.MetricValueRow
import tech.mmarca.openwatch.wear.ui.components.PoundsPerKilogram
import tech.mmarca.openwatch.wear.ui.components.clockClearance
import tech.mmarca.openwatch.wear.ui.components.formatCount
import tech.mmarca.openwatch.wear.ui.components.formatOneDecimal
import tech.mmarca.openwatch.wear.ui.preview.WearPreviews
import tech.mmarca.openwatch.wear.ui.theme.OpenWatchWearTheme

/** The weights the stepper offers, kilograms. */
private val WeightRangeKg = 20..300

/**
 * The pressures the steppers offer, mmHg: what a cuff reads, within what
 * Health Connect stores (a systolic of 20 to 200, a diastolic of 10 to 180),
 * so an entry the phone cannot write is never made.
 */
private val SystolicRange = 70..200
private val DiastolicRange = 40..150

/**
 * One number picked with the buttons either side of it or with the crown, and saved with the edge
 * button. [range] is in whole steps, so a weight in tenths of a kilogram counts 0.1 kg per step.
 *
 * The number stands between its two buttons, the title above and the unit below. The watch's own
 * stepper leaves its content a third of the screen, which holds the number and nothing to save it
 * with: there the save button was a line under the number, and at a large font it was gone. Rows
 * that a large font makes taller than the room above the edge button scroll, clear of the time.
 */
@Composable
fun ValueStepper(
    title: String,
    unit: String,
    value: Int,
    onValueChange: (Int) -> Unit,
    range: IntRange,
    format: (Int) -> String,
    onConfirm: () -> Unit,
) {
    val focusRequester = remember { FocusRequester() }
    val scrollState = rememberScrollState()
    val currentValue by rememberUpdatedState(value)
    val step = { by: Int -> onValueChange((currentValue + by).coerceIn(range)) }
    LaunchedEffect(Unit) { focusRequester.requestFocus() }

    // The scaffold gives an edge button over a plain scrolling column no height, so it is placed here,
    // as on a spot measurement: the rows keep clear of the height it turns out to have.
    var edgeButtonHeight by remember { mutableStateOf(0.dp) }
    val density = LocalDensity.current
    ScreenScaffold(scrollState = scrollState) { contentPadding ->
        Box(modifier = Modifier.fillMaxSize()) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .onRotaryScrollEvent { event ->
                        val turn = event.verticalScrollPixels.sign.toInt()
                        if (turn != 0) step(turn)
                        true
                    }
                    .focusRequester(focusRequester)
                    .focusable()
                    .verticalScroll(scrollState)
                    // Inside the scroll: the rows are centred in what the time and the edge button leave.
                    .padding(top = max(contentPadding.calculateTopPadding(), clockClearance()), bottom = edgeButtonHeight + 4.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Text(text = title, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    StepButton(Icons.Outlined.Remove, stringResource(R.string.action_decrease), enabled = value > range.first) { step(-1) }
                    MetricValueRow(value = format(value), valueStyle = MaterialTheme.typography.displaySmall)
                    StepButton(Icons.Outlined.Add, stringResource(R.string.action_increase), enabled = value < range.last) { step(1) }
                }
                Text(text = unit, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .onSizeChanged { edgeButtonHeight = with(density) { it.height.toDp() } },
            ) {
                EdgeButton(onClick = onConfirm) { Icon(Icons.Outlined.Check, contentDescription = stringResource(R.string.action_save)) }
            }
        }
    }
}

/** One step per tap; held, it keeps stepping, as the watch's own stepper does. The release of a hold steps no further. */
@Composable
private fun StepButton(icon: ImageVector, description: String, enabled: Boolean, onStep: () -> Unit) {
    val currentOnStep by rememberUpdatedState(onStep)
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    var held by remember { mutableStateOf(false) }
    LaunchedEffect(pressed, enabled) {
        if (pressed && enabled) {
            delay(HOLD_DELAY_MILLIS)
            held = true
            while (true) {
                currentOnStep()
                delay(HOLD_REPEAT_MILLIS)
            }
        }
    }
    FilledTonalIconButton(
        onClick = {
            if (!held) onStep()
            held = false
        },
        enabled = enabled,
        interactionSource = interactionSource,
        modifier = Modifier.size(StepButtonSize),
    ) {
        Icon(icon, contentDescription = description)
    }
}

/** Two of them and a five-digit weight between them fit the narrowest round screen. */
private val StepButtonSize = 44.dp
private const val HOLD_DELAY_MILLIS = 500L
private const val HOLD_REPEAT_MILLIS = 60L

/** Weight in the unit system's unit, 0.1 per step, saved in kilograms. */
@Composable
fun WeightEntryScreen(
    initialKg: Double,
    unitSystem: UnitSystem,
    onSave: (kilograms: Double) -> Unit,
) {
    val perKg = if (unitSystem == UnitSystem.IMPERIAL) PoundsPerKilogram else 1.0
    val range = (WeightRangeKg.first * perKg * 10).roundToInt()..(WeightRangeKg.last * perKg * 10).roundToInt()
    var tenths by rememberSaveable { mutableIntStateOf((initialKg * perKg * 10).roundToInt().coerceIn(range)) }
    ValueStepper(
        title = stringResource(R.string.metric_weight),
        unit = stringResource(if (unitSystem == UnitSystem.IMPERIAL) R.string.unit_lb else R.string.unit_kg),
        value = tenths,
        onValueChange = { tenths = it },
        range = range,
        format = { formatOneDecimal(it / 10.0) },
        onConfirm = { onSave(tenths / 10.0 / perKg) },
    )
}

/** Systolic first, then diastolic, as a cuff shows them. */
@Composable
fun BloodPressureEntryScreen(
    initialSystolic: Int,
    initialDiastolic: Int,
    onSave: (systolic: Int, diastolic: Int) -> Unit,
) {
    var systolic by rememberSaveable { mutableIntStateOf(initialSystolic.coerceIn(SystolicRange)) }
    var diastolic by rememberSaveable { mutableIntStateOf(initialDiastolic.coerceIn(DiastolicRange)) }
    var editingDiastolic by rememberSaveable { mutableStateOf(false) }
    val unit = stringResource(R.string.unit_mmhg)
    if (!editingDiastolic) {
        ValueStepper(
            title = stringResource(R.string.quicklog_systolic),
            unit = unit,
            value = systolic,
            onValueChange = { systolic = it },
            range = SystolicRange,
            format = ::formatCount,
            onConfirm = { editingDiastolic = true },
        )
    } else {
        ValueStepper(
            title = stringResource(R.string.quicklog_diastolic),
            unit = unit,
            value = diastolic,
            onValueChange = { diastolic = it },
            range = DiastolicRange,
            format = ::formatCount,
            onConfirm = { onSave(systolic, diastolic) },
        )
    }
}

@WearPreviews
@Composable
private fun WeightEntryScreenPreview() {
    OpenWatchWearTheme {
        AppScaffold {
            WeightEntryScreen(initialKg = 72.4, unitSystem = UnitSystem.METRIC, onSave = {})
        }
    }
}

@WearPreviews
@Composable
private fun BloodPressureEntryScreenPreview() {
    OpenWatchWearTheme {
        AppScaffold {
            BloodPressureEntryScreen(initialSystolic = 120, initialDiastolic = 80, onSave = { _, _ -> })
        }
    }
}
