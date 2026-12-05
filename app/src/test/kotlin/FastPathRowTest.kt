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
import io.github.xlulx.pagurus.runtime.FastPathStatus
import io.github.xlulx.pagurus.ui.FastPathRow
import io.github.xlulx.pagurus.ui.theme.PagurusTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class FastPathRowTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun `the row shows the check's result while the fast path is on`() {
        var enabled by mutableStateOf(true)
        var status by mutableStateOf<FastPathStatus?>(FastPathStatus.Checking)
        compose.setContent {
            PagurusTheme { Surface { FastPathRow(enabled, status, onEnabled = { enabled = it }) } }
        }
        compose.onNode(isToggleable()).assertIsOn()
        compose.onNodeWithText("Checking…").assertExists()

        status = FastPathStatus.Failed("exit 127: no such file")
        compose.waitForIdle()
        compose.onNodeWithText("Run pagurus-selftest fastpath", substring = true).assertExists()
        compose.onNodeWithText("exit 127", substring = true).assertDoesNotExist()

        status = FastPathStatus.On
        compose.waitForIdle()
        compose.onNodeWithText("In use.").assertExists()

        compose.onNode(isToggleable()).performClick()
        assertEquals(false, enabled)
        compose.onNode(isToggleable()).assertIsOff()
        compose.onNodeWithText("In use.").assertDoesNotExist()
    }
}
