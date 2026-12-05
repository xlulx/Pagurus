package io.github.xlulx.pagurus

import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import io.github.xlulx.pagurus.ui.SharedStorageRow
import io.github.xlulx.pagurus.ui.theme.PagurusTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SharedStorageRowTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun `the switch turns shared storage on, and asks for access until it is allowed`() {
        var enabled by mutableStateOf(false)
        var granted by mutableStateOf(false)
        var asked = 0
        compose.setContent {
            PagurusTheme { Surface { SharedStorageRow(enabled, granted, onEnabled = { enabled = it }, onAllow = { asked++ }) } }
        }
        compose.onNode(isToggleable()).assertIsOff()
        compose.onNodeWithText("Allow access").assertDoesNotExist()

        compose.onNode(isToggleable()).performClick()
        compose.onNode(isToggleable()).assertIsOn()
        compose.onNodeWithText("Pagurus needs access to all files for this.").assertExists()
        compose.onNodeWithText("Allow access").performClick()
        assertEquals(1, asked)

        granted = true
        compose.waitForIdle()
        compose.onNodeWithText("Allow access").assertDoesNotExist()

        compose.onNode(isToggleable()).performClick()
        assertEquals(false, enabled)
    }
}
