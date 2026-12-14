package tech.mmarca.openwatch.wear.ui.components

import androidx.compose.runtime.Composable
import androidx.wear.compose.material3.Text

/**
 * A button's second line of text, whole. A button gives its secondary label two lines and ends a
 * longer one in an ellipsis, which a sentence at a large font or in a longer language reaches: the
 * button grows with its text instead.
 */
@Composable
fun SecondaryLabel(text: String) {
    Text(text, maxLines = Int.MAX_VALUE)
}
