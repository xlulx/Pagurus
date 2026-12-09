package io.github.xlulx.pagurus

import androidx.compose.material3.Surface
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import io.github.xlulx.pagurus.ui.RootfsUpdateRow
import io.github.xlulx.pagurus.ui.theme.PagurusTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class RootfsUpdateRowTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun `an update starts only once the user confirms what stays and what goes`() {
        var updates = 0
        compose.setContent { PagurusTheme { Surface { RootfsUpdateRow("4", "/home/pagurus", enabled = true, onUpdate = { updates++ }) } } }
        compose.onNodeWithText("Debian rootfs 4 is available.").assertExists()

        compose.onNodeWithText("Update").performClick()
        compose.onNodeWithText("Update the Linux environment?").assertExists()
        compose.onNodeWithText("Your home folder (/home/pagurus) stays", substring = true).assertExists()
        compose.onNodeWithText("Packages you installed with apt", substring = true).assertExists()
        compose.onNodeWithText("Cancel").performClick()
        compose.onNodeWithText("Update the Linux environment?").assertDoesNotExist()
        assertEquals(0, updates)

        compose.onNodeWithText("Update").performClick()
        // The dialog's button, not the row's.
        val buttons = compose.onAllNodesWithText("Update").fetchSemanticsNodes()
        assertEquals(2, buttons.size)
        compose.onAllNodesWithText("Update")[1].performClick()
        assertEquals(1, updates)
        compose.onNodeWithText("Update the Linux environment?").assertDoesNotExist()
    }

    @Test
    fun `no update while other work runs`() {
        compose.setContent { PagurusTheme { Surface { RootfsUpdateRow("4", "/home/pagurus", enabled = false, onUpdate = {}) } } }
        compose.onNodeWithText("Update").assertIsNotEnabled()
    }
}
