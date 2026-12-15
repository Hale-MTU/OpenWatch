package tech.mmarca.openwatch.wear.ui.components

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.max
import androidx.wear.compose.foundation.requestFocusOnHierarchyActive
import androidx.wear.compose.foundation.rotary.RotaryScrollableDefaults
import androidx.wear.compose.foundation.rotary.rotaryScrollable

/**
 * The rows of a screen that is not a list, centred between the time and the foot of the screen
 * while they fit there. Rows that a large font or a longer language makes taller than that room
 * scroll, by touch and with the crown, instead of running under the time and off the screen's edge.
 *
 * The room is the scaffold's [contentPadding], and above it at least the time's own height
 * ([clockClearance]). A [modifier] that pads the sides goes around the scroll.
 */
@Composable
fun CentredRows(
    contentPadding: PaddingValues,
    modifier: Modifier = Modifier,
    scrollState: ScrollState = rememberScrollState(),
    spacing: Dp = 0.dp,
    content: @Composable ColumnScope.() -> Unit,
) {
    val focusRequester = remember { FocusRequester() }
    Column(
        modifier = modifier
            .fillMaxSize()
            .requestFocusOnHierarchyActive()
            .rotaryScrollable(
                // Rows that fit have nothing to scroll: the crown then stays silent.
                behavior = RotaryScrollableDefaults.behavior(scrollState, hapticFeedbackEnabled = scrollState.maxValue > 0),
                focusRequester = focusRequester,
            )
            .verticalScroll(scrollState)
            // Inside the scroll: the rows are centred in what the padding leaves, and scroll once they pass it.
            .padding(top = max(contentPadding.calculateTopPadding(), clockClearance()), bottom = contentPadding.calculateBottomPadding()),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(spacing, Alignment.CenterVertically),
        content = content,
    )
}
