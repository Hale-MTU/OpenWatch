package tech.mmarca.openwatch.wear.ui.components

import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import androidx.wear.compose.material3.FilledTonalIconButton
import androidx.wear.compose.material3.Icon
import kotlinx.coroutines.delay

/** One step per tap; held, it keeps stepping, as the watch's own stepper does. The release of a hold steps no further. */
@Composable
internal fun StepButton(icon: ImageVector, description: String, enabled: Boolean, onStep: () -> Unit) {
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
        } else {
            // A hold that ends at the last value, or by scrolling, brings no click: the next tap counts.
            held = false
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
