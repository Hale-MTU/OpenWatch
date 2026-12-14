package tech.mmarca.openwatch.wear.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.wear.compose.material3.EdgeButton
import androidx.wear.compose.material3.EdgeButtonSize
import androidx.wear.compose.material3.Text

/**
 * A screen's edge button with [label] on it.
 *
 * In a scaffold an edge button is as tall as its size says, whatever stands on it, and its foot is
 * the screen's edge. A small one holds two lines of a label at the usual font sizes; at a large
 * font the second line of a label that wraps ("Start activity" on a narrow watch, more labels in a
 * longer language) was cut off by the edge. A label that wraps at such a font gets a medium button,
 * which holds both lines, and keeps it: on the wider button it may fit one line again, and a size
 * taken back then would wrap it again.
 */
@Composable
fun LabelEdgeButton(label: String, onClick: () -> Unit) {
    val fontScale = LocalDensity.current.fontScale
    var wrapped by remember(label, fontScale) { mutableStateOf(false) }
    EdgeButton(onClick = onClick, buttonSize = edgeButtonSizeFor(fontScale, wrapped)) {
        Text(label, onTextLayout = { if (it.lineCount > 1) wrapped = true })
    }
}

/**
 * The size of an edge button whose label [wrapped] onto a second line at [fontScale]. Two lines of the
 * label's 18 sp and the button's 14 dp of padding pass a small button's 56 dp a little above 1.1.
 */
internal fun edgeButtonSizeFor(fontScale: Float, wrapped: Boolean): EdgeButtonSize =
    if (wrapped && fontScale > SMALL_EDGE_BUTTON_FONT_SCALE) EdgeButtonSize.Medium else EdgeButtonSize.Small

private const val SMALL_EDGE_BUTTON_FONT_SCALE = 1.1f
