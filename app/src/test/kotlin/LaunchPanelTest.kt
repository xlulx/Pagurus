package io.github.xlulx.pagurus

import androidx.compose.foundation.layout.width
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import io.github.xlulx.pagurus.ui.LaunchButton
import io.github.xlulx.pagurus.ui.LaunchPanel
import io.github.xlulx.pagurus.ui.LaunchProgress
import io.github.xlulx.pagurus.ui.LaunchStop
import io.github.xlulx.pagurus.ui.LocalTablet
import io.github.xlulx.pagurus.ui.isTablet
import io.github.xlulx.pagurus.ui.theme.PagurusTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w800dp-h1280dp")
class LaunchPanelTest {
    @get:Rule val compose = createComposeRule()

    private val calls = mutableListOf<String>()

    private fun show(tablet: Boolean, progress: LaunchProgress? = null) = compose.setContent {
        CompositionLocalProvider(LocalTablet provides tablet) {
            PagurusTheme {
                Surface(Modifier.width(700.dp)) {
                    LaunchPanel(
                        title = "Place",
                        button = LaunchButton("Go", R.drawable.ic_download, { calls += "go" }),
                        progress = progress,
                        stop = progress?.let { LaunchStop("Stop", { calls += "stop" }) },
                    )
                }
            }
        }
    }

    private fun widthOf(text: String) =
        compose.onNodeWithText(text, useUnmergedTree = false).fetchSemanticsNode().boundsInRoot.width / compose.density.density

    @Test
    fun `on a phone the button takes the width`() {
        show(tablet = false)
        assertEquals(700f, widthOf("Go"), 1f)
        compose.onNodeWithText("Go").performClick()
        assertEquals(listOf("go"), calls)
    }

    @Test
    fun `on a tablet it is a button, not a bar across the screen`() {
        show(tablet = true)
        assertEquals(256f, widthOf("Go"), 1f)
    }

    @Test
    fun `while it installs the button shows how far it has come, beside a stop button`() {
        show(tablet = false, progress = LaunchProgress("Installing… 42%", 42, R.drawable.ic_download))
        compose.onNodeWithText("Installing… 42%").assertExists()
        compose.onNodeWithText("Go").assertDoesNotExist()
        compose.onNodeWithContentDescription("Stop").performClick()
        assertEquals(listOf("stop"), calls)
    }

    @Test
    fun `a tablet is at least 600 dp on its shorter side, whichever way it is held`() {
        assertTrue(isTablet(1280.dp, 800.dp))
        assertTrue(isTablet(600.dp, 960.dp))
        assertFalse(isTablet(891.dp, 411.dp))
        assertFalse(isTablet(599.dp, 2000.dp))
    }
}
