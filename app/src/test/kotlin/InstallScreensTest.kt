package io.github.xlulx.pagurus

import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import io.github.xlulx.pagurus.agent.AgentStatus
import io.github.xlulx.pagurus.ui.AgentActions
import io.github.xlulx.pagurus.ui.AgentBusy
import io.github.xlulx.pagurus.ui.AgentPane
import io.github.xlulx.pagurus.ui.AgentUiState
import io.github.xlulx.pagurus.ui.Busy
import io.github.xlulx.pagurus.ui.InstallLinux
import io.github.xlulx.pagurus.ui.LinuxActions
import io.github.xlulx.pagurus.ui.LinuxUiState
import io.github.xlulx.pagurus.ui.theme.PagurusTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class InstallScreensTest {
    @get:Rule val compose = createComposeRule()

    private val calls = mutableListOf<String>()

    private fun linux(state: LinuxUiState) = compose.setContent {
        PagurusTheme {
            Surface {
                InstallLinux("Terminal", state, LinuxActions(install = { calls += "install" }, stopInstall = { calls += "stop" }))
            }
        }
    }

    private var agentState by mutableStateOf(AgentUiState())

    private fun agent(state: AgentUiState) {
        agentState = state
        compose.setContent {
            PagurusTheme {
                Surface { AgentPane(agentState, AgentActions(installAgent = { calls += "install" }, stopInstall = { calls += "stop" })) }
            }
        }
    }

    @Test
    fun `Linux installs from the place's own page`() {
        linux(LinuxUiState())
        compose.onNodeWithText("Terminal").assertExists()
        compose.onNodeWithText("Install Linux").performClick()
        compose.onNodeWithText("From a file…").assertExists()
        assertEquals(listOf("install"), calls)
    }

    @Test
    fun `an install that failed says why on the page, and only once it has ended`() {
        var state by mutableStateOf(LinuxUiState(output = "Failed: no network"))
        compose.setContent { PagurusTheme { Surface { InstallLinux("Terminal", state, LinuxActions()) } } }
        compose.onNodeWithText("Failed: no network").assertExists()
        state = state.copy(busy = Busy.Downloading(50, 100))
        compose.onNodeWithText("Failed: no network").assertDoesNotExist()
    }

    @Test
    fun `while Linux installs it shows one figure and can be stopped once`() {
        linux(LinuxUiState(busy = Busy.Downloading(50, 100)))
        compose.onNodeWithText("Installing… 35%").assertExists()
        compose.onNodeWithText("Install Linux").assertDoesNotExist()
        compose.onNodeWithContentDescription("Stop installing").performClick()
        assertEquals(listOf("stop"), calls)
    }

    @Test
    fun `a stop asked for is not asked again`() {
        linux(LinuxUiState(busy = Busy.Unpacking(1000, 10, 100), stopping = true))
        compose.onNodeWithContentDescription("Stop installing").assertIsNotEnabled()
    }

    @Test
    fun `the agent installs with a figure once the installer's size is known, and can be stopped`() {
        agent(AgentUiState(AgentStatus.NOT_INSTALLED))
        compose.onNodeWithText("Install the agent").performClick()
        agentState = AgentUiState(AgentStatus.NOT_INSTALLED, AgentBusy.INSTALLING)
        compose.onNodeWithText("Installing the agent…").assertExists()
        agentState = AgentUiState(AgentStatus.NOT_INSTALLED, AgentBusy.INSTALLING, downloaded = 25, downloadTotal = 100)
        compose.onNodeWithText("Installing… 25%").assertExists()
        compose.onNodeWithContentDescription("Stop installing").performClick()
        assertEquals(listOf("install", "stop"), calls)
    }
}
