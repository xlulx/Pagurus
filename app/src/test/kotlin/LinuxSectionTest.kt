package io.github.xlulx.pagurus

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Surface
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import io.github.xlulx.pagurus.runtime.DiskUsage
import io.github.xlulx.pagurus.ui.BackupSection
import io.github.xlulx.pagurus.ui.LinuxActions
import io.github.xlulx.pagurus.ui.LinuxSection
import io.github.xlulx.pagurus.ui.LinuxUiState
import io.github.xlulx.pagurus.ui.theme.PagurusTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class LinuxSectionTest {
    @get:Rule val compose = createComposeRule()

    private var resets = 0
    private var removes = 0
    private var cleanUps = 0
    private var backUps = 0
    private var restores = 0

    private fun show(state: LinuxUiState) {
        compose.setContent {
            PagurusTheme {
                Surface {
                    LinuxSection(
                        state,
                        LinuxActions(reset = { resets++ }, remove = { removes++ }, cleanUp = { cleanUps++ }),
                    )
                }
            }
        }
    }

    private val installed = LinuxUiState(installedVersion = "4", home = "/home/pagurus")

    @Test
    fun `remove asks first and says the home folder goes too`() {
        show(installed)

        compose.onNodeWithText("Remove").performClick()
        compose.onNodeWithText("Remove the Linux environment?").assertExists()
        compose.onNodeWithText("your home folder (/home/pagurus) too", substring = true).assertExists()
        compose.onNodeWithText("Cancel").performClick()
        assertEquals(0, removes)

        compose.onNodeWithText("Remove").performClick()
        compose.onAllNodesWithText("Remove")[1].performClick()
        assertEquals(1, removes)
        compose.onNodeWithText("Remove the Linux environment?").assertDoesNotExist()
    }

    @Test
    fun `reset asks first and says the home folder stays`() {
        show(installed)

        compose.onNodeWithText("Reset").performClick()
        compose.onNodeWithText("Your home folder (/home/pagurus) stays", substring = true).assertExists()
        compose.onAllNodesWithText("Reset")[1].performClick()
        assertEquals(1, resets)
        assertEquals(0, removes)
    }

    @Test
    fun `disk usage, without clean up when nothing is left over`() {
        show(installed.copy(diskUsage = DiskUsage(system = 3, home = 2, leftovers = 0, free = 40, total = 128)))
        compose.onNodeWithText("Linux system", substring = true).assertExists()
        compose.onNodeWithText("Home folder", substring = true).assertExists()
        compose.onNodeWithText("Android, other apps and their files", substring = true).assertExists()
        compose.onNodeWithText("Free on this device", substring = true).assertExists()
        compose.onNodeWithText("Unfinished downloads", substring = true).assertDoesNotExist()
        compose.onNodeWithText("Clean up").assertDoesNotExist()
    }

    @Test
    fun `clean up when downloads or installs were left unfinished`() {
        show(installed.copy(diskUsage = DiskUsage(system = 0, home = 0, leftovers = 5_000_000, free = 0)))
        compose.onNodeWithText("Unfinished downloads and installs", substring = true).assertExists()
        compose.onNodeWithText("Clean up").performClick()
        assertEquals(1, cleanUps)
    }

    @Test
    fun `storage shows as measuring until known`() {
        show(installed)
        compose.onNodeWithText("Measuring storage…").assertExists()
    }

    @Test
    fun `back up goes straight to saving, restore asks first and says what stays`() {
        compose.setContent {
            PagurusTheme {
                Surface {
                    Column {
                        BackupSection(installed, LinuxActions(backUp = { backUps++ }, restore = { restores++ }))
                    }
                }
            }
        }

        compose.onNodeWithText("Back up").performClick()
        assertEquals(1, backUps)

        compose.onNodeWithText("Restore…").performClick()
        compose.onNodeWithText("Restore a backup?").assertExists()
        compose.onNodeWithText("your home folder (/home/pagurus); other files stay", substring = true).assertExists()
        compose.onNodeWithText("Cancel").performClick()
        assertEquals(0, restores)

        compose.onNodeWithText("Restore…").performClick()
        compose.onNodeWithText("Choose backup").performClick()
        assertEquals(1, restores)
    }

    @Test
    fun `the Linux card has no backup buttons`() {
        show(installed)
        compose.onNodeWithText("Back up").assertDoesNotExist()
    }
}
