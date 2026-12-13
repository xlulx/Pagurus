package io.github.xlulx.pagurus

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import io.github.xlulx.pagurus.ui.AgentController
import io.github.xlulx.pagurus.ui.rememberAgentController
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class AgentControllerTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun `an install or sign-in outlives the screen that started it`() {
        var shown by mutableStateOf(true)
        val seen = mutableListOf<AgentController>()
        compose.setContent { if (shown) seen += rememberAgentController() }
        compose.runOnIdle { shown = false }
        compose.runOnIdle { shown = true }
        compose.waitForIdle()
        assertTrue(seen.size >= 2)
        assertEquals(1, seen.distinct().size)
        assertSame(seen.first(), AgentController.get(RuntimeEnvironment.getApplication()))
    }
}
