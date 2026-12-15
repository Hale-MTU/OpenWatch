package tech.mmarca.openwatch.wear.ui.components

import androidx.wear.compose.material3.EdgeButtonSize
import org.junit.Assert.assertEquals
import org.junit.Test

class LabelEdgeButtonTest {

    @Test
    fun `a label that wraps at a large font gets the button that holds two lines`() {
        assertEquals(EdgeButtonSize.Medium, edgeButtonSizeFor(fontScale = 1.12f, wrapped = true))
        assertEquals(EdgeButtonSize.Medium, edgeButtonSizeFor(fontScale = 1.24f, wrapped = true))
    }

    @Test
    fun `a label on one line keeps the small button at every font size`() {
        assertEquals(EdgeButtonSize.Small, edgeButtonSizeFor(fontScale = 1f, wrapped = false))
        assertEquals(EdgeButtonSize.Small, edgeButtonSizeFor(fontScale = 1.24f, wrapped = false))
    }

    @Test
    fun `two lines fit the small button up to the usual font sizes`() {
        assertEquals(EdgeButtonSize.Small, edgeButtonSizeFor(fontScale = 0.94f, wrapped = true))
        assertEquals(EdgeButtonSize.Small, edgeButtonSizeFor(fontScale = 1.06f, wrapped = true))
    }
}
