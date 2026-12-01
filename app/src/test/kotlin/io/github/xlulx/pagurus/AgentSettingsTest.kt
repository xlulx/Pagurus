package io.github.xlulx.pagurus

import androidx.compose.material3.Surface
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import io.github.xlulx.pagurus.agent.ChatOptions
import io.github.xlulx.pagurus.agent.PermissionMode
import io.github.xlulx.pagurus.ui.AgentChoices
import io.github.xlulx.pagurus.ui.AppSettings
import io.github.xlulx.pagurus.ui.theme.PagurusTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class AgentSettingsTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun `model and permissions are picked from menus`() {
        val picked = mutableListOf<ChatOptions>()
        compose.setContent { PagurusTheme { Surface { androidx.compose.foundation.layout.Column { AgentChoices(ChatOptions()) { picked += it } } } } }
        compose.onNodeWithText("Asks before it changes files or runs commands.").assertIsDisplayed()
        compose.onNodeWithText("Default").performClick()
        compose.onNodeWithText("Sonnet").performClick()
        compose.onNodeWithText("Ask first").performClick()
        compose.onNodeWithText("Plan only").performClick()
        assertEquals(listOf(ChatOptions(model = "sonnet"), ChatOptions(permissionMode = PermissionMode.PLAN)), picked)
    }

    @Test
    fun `the choice is saved`() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        assertEquals(ChatOptions(), AppSettings.chatOptions(context))
        AppSettings(context).updateChatOptions(ChatOptions(model = "opus", permissionMode = PermissionMode.ACCEPT_EDITS, resume = "x"))
        assertEquals(ChatOptions(model = "opus", permissionMode = PermissionMode.ACCEPT_EDITS), AppSettings.chatOptions(context))
        assertEquals(ChatOptions(model = "opus", permissionMode = PermissionMode.ACCEPT_EDITS), AppSettings(context).chatOptions)
        AppSettings(context).updateChatOptions(ChatOptions())
        assertEquals(ChatOptions(), AppSettings.chatOptions(context))
    }
}
