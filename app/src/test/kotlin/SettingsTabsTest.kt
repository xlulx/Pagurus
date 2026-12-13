package io.github.xlulx.pagurus

import androidx.compose.material3.Surface
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import io.github.xlulx.pagurus.adb.PhantomProcesses
import io.github.xlulx.pagurus.agent.AgentStatus
import io.github.xlulx.pagurus.ui.AgentUiState
import io.github.xlulx.pagurus.ui.DiagnosticsUiState
import io.github.xlulx.pagurus.ui.LinuxActions
import io.github.xlulx.pagurus.ui.LinuxUiState
import io.github.xlulx.pagurus.ui.SettingsScreen
import io.github.xlulx.pagurus.ui.theme.PagurusTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SettingsTabsTest {
    @get:Rule val compose = createComposeRule()

    private var diagnosticsSaves = 0
    private var cpuShows = 0

    private var batteryOpens = 0
    private var notificationAsks = 0
    private var notificationOffs = 0

    private fun show(
        linux: LinuxUiState,
        diagnostics: DiagnosticsUiState = DiagnosticsUiState(),
        batteryUnrestricted: Boolean = true,
        notifications: Boolean = true,
        onOpenDesktop: (() -> Unit)? = null,
    ) = compose.setContent {
        PagurusTheme {
            Surface {
                SettingsScreen(
                    linux = linux,
                    agent = AgentUiState(AgentStatus(true, "2.1.333", true, "claude.ai")),
                    onSignOut = {}, onCheckAgent = {},
                    materialYou = false,
                    phantom = PhantomProcesses.Status.NOT_APPLICABLE,
                    version = "1.0.0",
                    nativeInfo = "native: ok",
                    linuxActions = LinuxActions(),
                    onMaterialYou = {},
                    sharedStorage = false, sharedStorageGranted = false, onSharedStorage = {}, onAllowSharedStorage = {},
                    fastPath = true, onFastPath = {},
                    onOpenDeveloperOptions = {},
                    diagnostics = diagnostics,
                    onSaveDiagnostics = { diagnosticsSaves++ },
                    onShowCpu = { cpuShows++ },
                    batteryUnrestricted = batteryUnrestricted,
                    onBatterySettings = { batteryOpens++ },
                    backgroundNotifications = notifications,
                    onNotifications = { on -> if (on) notificationAsks++ else notificationOffs++ },
                    onOpenDesktop = onOpenDesktop,
                )
            }
        }
    }

    private fun notificationsSwitch() = compose.onAllNodes(isToggleable())[1]

    private fun tab(text: String) =
        compose.onNode(hasText(text) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab))

    @Test
    fun `each tab shows its own settings`() {
        show(LinuxUiState(installedVersion = "4"))
        tab("General").assertIsSelected()
        compose.onNodeWithText("Material You").assertExists()
        compose.onNodeWithText("Fast path").assertDoesNotExist()

        tab("Linux environment").performClick()
        tab("Linux environment").assertIsSelected()
        compose.onNodeWithText("Fast path").assertExists()
        compose.onNodeWithText("Options").assertExists()
        compose.onNodeWithText("Backup").assertExists()
        compose.onNodeWithText("Back up").assertExists()
        compose.onNodeWithText("Material You").assertDoesNotExist()

        tab("Agent").performClick()
        compose.onNodeWithText("Sign out").assertExists()
    }

    @Test
    fun `the desktop is offered only where the build has it`() {
        var opens = 0
        show(LinuxUiState(installedVersion = "4"), onOpenDesktop = { opens++ })
        compose.onNodeWithText("Open desktop").performScrollTo().performClick()
        assertEquals(1, opens)
    }

    @Test
    fun `no desktop without one in the build`() {
        show(LinuxUiState(installedVersion = "4"))
        compose.onNodeWithText("Desktop (experimental)").assertDoesNotExist()
    }

    @Test
    fun `the agent tab asks for Linux first`() {
        show(LinuxUiState())
        tab("Agent").performClick()
        compose.onNodeWithText("Install the Linux environment first.").assertExists()
        compose.onNodeWithText("Sign out").assertDoesNotExist()
    }

    @Test
    fun `no options or backup cards without Linux`() {
        show(LinuxUiState())
        tab("Linux environment").performClick()
        compose.onNodeWithText("Back up").assertDoesNotExist()
        compose.onNodeWithText("Options").assertDoesNotExist()
    }

    @Test
    fun `diagnostics are saved from General`() {
        show(LinuxUiState())
        compose.onNodeWithText("Save diagnostics…").performScrollTo().performClick()
        assertEquals(1, diagnosticsSaves)
    }

    @Test
    fun `diagnostics show progress while collecting`() {
        show(LinuxUiState(), DiagnosticsUiState(busy = true))
        compose.onNodeWithText("Save diagnostics…").assertIsNotEnabled()
        compose.onNodeWithText("Collecting", substring = true).assertExists()
    }

    @Test
    fun `CPU use is measured from General and shown there`() {
        show(LinuxUiState())
        compose.onNodeWithText("CPU use").performScrollTo().performClick()
        assertEquals(1, cpuShows)
    }

    @Test
    fun `CPU use shows its measurement`() {
        show(LinuxUiState(), DiagnosticsUiState(cpuBusy = true))
        compose.onNodeWithText("CPU use").assertIsNotEnabled()
        compose.onNodeWithText("Measuring", substring = true).assertExists()
    }

    @Test
    fun `CPU use shows its result`() {
        show(LinuxUiState(), DiagnosticsUiState(cpu = "app: 1m 02s"))
        compose.onNodeWithText("app: 1m 02s").performScrollTo().assertExists()
    }

    @Test
    fun `the background card always has the notifications switch`() {
        show(LinuxUiState(installedVersion = "4"))
        compose.onNodeWithText("Background").assertExists()
        notificationsSwitch().performScrollTo().performClick()
        assertEquals(1, notificationOffs)
        compose.onNodeWithText("Open app settings").assertDoesNotExist()
    }

    @Test
    fun `the background card asks for notifications and unrestricted battery use`() {
        show(LinuxUiState(installedVersion = "4"), batteryUnrestricted = false, notifications = false)
        compose.onNodeWithText("running with the screen off", substring = true).assertExists()
        notificationsSwitch().performScrollTo().performClick()
        assertEquals(1, notificationAsks)
        compose.onNodeWithText("Unrestricted", substring = true).assertExists()
        compose.onNodeWithText("Open app settings").performScrollTo().performClick()
        assertEquals(1, batteryOpens)

        tab("Linux environment").performClick()
        compose.onNodeWithText("Open app settings").assertDoesNotExist()
    }
}
