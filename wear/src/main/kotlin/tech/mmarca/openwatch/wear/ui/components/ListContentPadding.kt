package tech.mmarca.openwatch.wear.ui.components

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.max
import androidx.wear.compose.material3.ButtonDefaults
import androidx.wear.compose.material3.ListHeaderDefaults

/**
 * The content padding of a screen's list: the [scaffold]'s, with the room a round screen needs
 * above the first item and below the last one.
 *
 * The scaffold's own vertical padding is a tenth of the screen. A list that rests there leaves
 * its last button where the screen is narrow and the list already squeezes what leaves it, so the
 * button stands cut at rest, and a list shorter than the screen cannot be scrolled out of it. The
 * library's figures for a header at the top and a button at the bottom keep both whole; a bottom
 * the scaffold already raised, for an edge button, stays as it is.
 */
@Composable
fun listContentPadding(scaffold: PaddingValues): PaddingValues {
    val direction = LocalLayoutDirection.current
    return PaddingValues(
        start = scaffold.calculateStartPadding(direction),
        top = max(scaffold.calculateTopPadding(), ListHeaderDefaults.minimumTopListContentPadding),
        end = scaffold.calculateEndPadding(direction),
        bottom = max(scaffold.calculateBottomPadding(), ButtonDefaults.minimumVerticalListContentPadding),
    )
}
