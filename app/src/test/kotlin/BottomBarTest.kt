package io.github.xlulx.pagurus

import androidx.compose.foundation.layout.width
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import io.github.xlulx.pagurus.ui.BottomBar
import io.github.xlulx.pagurus.ui.Segment
import io.github.xlulx.pagurus.ui.theme.PagurusTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
class BottomBarTest {
    @get:Rule val compose = createComposeRule()

    private fun show(count: Int, selected: () -> Int = { 0 }, width: Int = 300, atTop: Boolean = false, onSelect: (Int) -> Unit = {}) = compose.setContent {
        PagurusTheme {
            Surface(Modifier.width(width.dp)) {
                BottomBar((0 until count).map { Segment("Place $it") }, selected(), onSelect, atTop = atTop)
            }
        }
    }

    private fun widthOf(text: String) = compose.onNodeWithText(text).fetchSemanticsNode().boundsInRoot.width

    @Test
    fun `a tap selects the place`() {
        var selected by mutableIntStateOf(0)
        show(3, { selected }, onSelect = { selected = it })
        compose.onNodeWithText("Place 2").performClick()
        assertEquals(2, selected)
        compose.onNodeWithText("Place 2").assertIsSelected()
        compose.onNodeWithText("Place 0").assertIsNotSelected()
    }

    private fun scrollRange() = compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.HorizontalScrollAxisRange))
        .fetchSemanticsNode().config[SemanticsProperties.HorizontalScrollAxisRange].maxValue()

    // 300 dp less 12 dp margins and 4 dp padding on each side.
    private val strip = 300f - 24f - 8f

    @Test
    fun `up to five places share the width`() {
        show(3)
        assertEquals(0f, scrollRange())
        assertEquals(strip / 3, widthOf("Place 0") / compose.density.density, 1f)
    }

    @Test
    fun `past five places the strip scrolls, five in view`() {
        show(7)
        assertEquals(strip / 5, widthOf("Place 0") / compose.density.density, 1f)
        assertTrue(scrollRange() > 0f)
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp")
    fun `at the top it stays small in the middle`() {
        show(4, width = 1200, atTop = true)
        // 104 dp a place, whatever the width.
        assertEquals(104f, widthOf("Place 0") / compose.density.density, 1f)
        val left = compose.onNodeWithText("Place 0").fetchSemanticsNode().boundsInRoot.left / compose.density.density
        assertEquals((1200f - 4 * 104f) / 2, left, 2f)
    }
}
