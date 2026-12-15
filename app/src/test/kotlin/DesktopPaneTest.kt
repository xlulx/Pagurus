package io.github.xlulx.pagurus

import androidx.compose.material3.Surface
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import io.github.xlulx.pagurus.ui.DesktopActions
import io.github.xlulx.pagurus.ui.DesktopPane
import io.github.xlulx.pagurus.ui.DesktopStatus
import io.github.xlulx.pagurus.ui.DesktopUiState
import io.github.xlulx.pagurus.ui.theme.PagurusTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class DesktopPaneTest {
    @get:Rule val compose = createComposeRule()

    private val calls = mutableListOf<String>()
    private val actions = DesktopActions(
        install = { calls += "install" },
        open = { calls += "open" },
        openCompositor = { calls += "screen" },
        stop = { calls += "stop" },
        scale = { calls += "scale $it" },
        reset = { calls += "reset" },
    )

    private fun show(state: DesktopUiState) = compose.setContent {
        PagurusTheme { Surface { DesktopPane(state, actions) } }
    }

    @Test
    fun `waits for the status`() {
        show(DesktopUiState(busy = true))
        compose.onNodeWithText("Checking…").assertExists()
        compose.onNodeWithText("Open desktop").assertIsNotEnabled()
    }

    @Test
    fun `without desktop packages the compositor can open on its own`() {
        show(DesktopUiState(DesktopStatus.NOT_INSTALLED))
        compose.onNodeWithText("Desktop settings").assertDoesNotExist()
        compose.onNodeWithText("Install desktop").performClick()
        compose.onNodeWithText("Open Wayland screen for terminal apps").performScrollTo().performClick()
        assertEquals(listOf("install", "screen"), calls)
    }

    @Test
    fun `while it installs the button shows how far it has come`() {
        show(DesktopUiState(DesktopStatus.NOT_INSTALLED, busy = true, installProgress = 42))
        compose.onNodeWithText("Installing… 42%").assertExists()
        compose.onNodeWithText("Install desktop").assertDoesNotExist()
        compose.onNodeWithText("Open Wayland screen for terminal apps").assertIsNotEnabled()
        compose.onNodeWithContentDescription("Stop installing").assertIsEnabled().performClick()
        assertEquals(listOf("stop"), calls)
    }

    @Test
    fun `installed opens and has settings`() {
        show(DesktopUiState(DesktopStatus.INSTALLED, scale = 2f))
        compose.onNodeWithContentDescription("Stop").assertDoesNotExist()
        compose.onNodeWithText("Open desktop").assertIsEnabled().performScrollTo().performClick()
        compose.onNodeWithText("1.5×").performClick()
        compose.onNodeWithText("Auto").performClick()
        compose.onNodeWithText("Reset desktop settings").performClick()
        assertEquals(listOf("open", "scale 1.5", "scale null", "reset"), calls)
    }

    @Test
    fun `running can be stopped and says what went wrong`() {
        show(DesktopUiState(DesktopStatus.RUNNING, message = "no output"))
        compose.onNodeWithText("Running.").assertExists()
        compose.onNodeWithText("no output").assertExists()
        compose.onNodeWithContentDescription("Stop").performScrollTo().performClick()
        assertEquals(listOf("stop"), calls)
    }
}
