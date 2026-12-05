package io.github.xlulx.pagurus

import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import io.github.xlulx.pagurus.agent.AgentEvent
import io.github.xlulx.pagurus.agent.ChatOptions
import io.github.xlulx.pagurus.agent.ChatState
import io.github.xlulx.pagurus.agent.ContextUsage
import io.github.xlulx.pagurus.agent.PermissionMode
import io.github.xlulx.pagurus.agent.UsageWindow
import io.github.xlulx.pagurus.ui.AccountUsage
import io.github.xlulx.pagurus.ui.AppSettings
import io.github.xlulx.pagurus.ui.ChatActions
import io.github.xlulx.pagurus.ui.ChatPane
import io.github.xlulx.pagurus.ui.modelChoice
import io.github.xlulx.pagurus.ui.modelLabel
import io.github.xlulx.pagurus.ui.resetTime
import io.github.xlulx.pagurus.ui.theme.PagurusTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Locale
import java.util.TimeZone

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class ChatOptionsTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun `the header shows the conversation's options and opens the sheet to change them`() {
        var options by mutableStateOf(ChatOptions(model = "sonnet", effort = "high"))
        compose.setContent {
            PagurusTheme { Surface { ChatPane(ChatState(), ChatActions(setOptions = { options = it }), options = options) } }
        }
        compose.onNodeWithText("Sonnet").assertIsDisplayed()
        compose.onNodeWithText("High · Ask first").performClick()
        compose.onNodeWithText("Applies from the next message.").assertIsDisplayed()
        compose.onNodeWithText("Opus").performClick()
        compose.onNodeWithText("Extra high").performClick()
        compose.onNodeWithText("Plan only").performClick()
        assertEquals(ChatOptions(model = "opus", effort = "xhigh", permissionMode = PermissionMode.PLAN), options)
    }

    @Test
    fun `accept everything shows only where it is allowed, and asks first the first time`() {
        var options by mutableStateOf(ChatOptions(effort = "high"))
        compose.setContent {
            PagurusTheme {
                Surface { ChatPane(ChatState(), ChatActions(setOptions = { options = it }), options = options, warnBeforeBypass = true) }
            }
        }
        compose.onNodeWithText("High · Ask first").performClick()
        compose.onAllNodesWithText("Accept everything").assertCountEquals(0)

        options = options.copy(bypassAllowed = true)
        compose.onNodeWithText("Accept everything").performScrollTo().performClick()
        compose.onNodeWithText("Accept everything?").assertExists()
        assertEquals(PermissionMode.MANUAL, options.permissionMode)
        compose.onNode(hasText("Accept everything") and hasAnyAncestor(isDialog())).performClick()
        assertEquals(PermissionMode.BYPASS, options.permissionMode)
    }

    @Test
    fun `accept everything is chosen at once once the user was warned`() {
        var options by mutableStateOf(ChatOptions(effort = "high", bypassAllowed = true))
        compose.setContent {
            PagurusTheme { Surface { ChatPane(ChatState(), ChatActions(setOptions = { options = it }), options = options) } }
        }
        compose.onNodeWithText("High · Ask first").performClick()
        compose.onNodeWithText("Accept everything").performScrollTo().performClick()
        compose.onAllNodesWithText("Accept everything?").assertCountEquals(0)
        assertEquals(PermissionMode.BYPASS, options.permissionMode)
    }

    @Test
    fun `the usage ring opens the account's windows and the conversation's context`() {
        val now = System.currentTimeMillis()
        val usage = AccountUsage(
            listOf(UsageWindow("five_hour", 0.68, now / 1000 + 3600, "allowed"), UsageWindow("seven_day", 0.21, now / 1000 + 5 * 86400, "allowed")),
            now - 120_000,
        )
        val state = ChatState().reduce(AgentEvent.TurnEnded("success", false, null, "s1", 1, 310_000, mapOf("m" to 1_000_000L)))
        compose.setContent { PagurusTheme { Surface { ChatPane(state, ChatActions(), usage = usage) } } }
        compose.onNodeWithContentDescription("Usage").performClick()
        compose.onNodeWithText("5-hour limit").assertIsDisplayed()
        compose.onNodeWithText("68%").assertIsDisplayed()
        compose.onNodeWithText("Weekly limit").assertIsDisplayed()
        compose.onNodeWithText("This conversation").assertIsDisplayed()
        compose.onNodeWithText("31%").assertIsDisplayed()
        compose.onNodeWithText("Updated", substring = true).assertDoesNotExist()
    }

    @Test
    fun `a window whose reset time passed is empty until the next report`() {
        val now = 1_800_000_000_000L
        val usage = AccountUsage(
            listOf(
                UsageWindow("five_hour", 1.0, now / 1000 - 60, "rejected"),
                UsageWindow("seven_day", 0.4, now / 1000 + 86400, "allowed"),
            ),
            now - 6 * 3_600_000L,
        )
        assertTrue(usage.limited)
        val current = usage.at(now)
        assertEquals(UsageWindow("five_hour", 0.0, null, null), current.windows[0])
        assertEquals(usage.windows[1], current.windows[1])
        assertFalse(current.limited)
        assertEquals(0.4, current.fullest, 0.0)
    }

    @Test
    fun `before any report the usage panel says when it shows`() {
        compose.setContent { PagurusTheme { Surface { ChatPane(ChatState(), ChatActions()) } } }
        compose.onNodeWithContentDescription("Usage").performClick()
        compose.onNodeWithText("Shown after the first message.").assertIsDisplayed()
    }

    @Test
    fun `only what changed is saved as the last choices`() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        assertEquals(ChatOptions(), AppSettings.chatOptions(context))
        AppSettings.saveChatChoices(context, ChatOptions(), ChatOptions(model = "opus", effort = "max", permissionMode = PermissionMode.ACCEPT_EDITS))
        assertEquals(ChatOptions(model = "opus", effort = "max", permissionMode = PermissionMode.ACCEPT_EDITS), AppSettings.chatOptions(context))
        // A conversation from a transcript runs with a full model name; changing its effort keeps the saved model.
        val opened = ChatOptions(model = "claude-haiku-5-5", effort = "medium")
        AppSettings.saveChatChoices(context, opened, opened.copy(effort = "low"))
        assertEquals(ChatOptions(model = "opus", effort = "low", permissionMode = PermissionMode.ACCEPT_EDITS), AppSettings.chatOptions(context))
        AppSettings.saveChatChoices(context, AppSettings.chatOptions(context), ChatOptions())
        assertEquals(ChatOptions(), AppSettings.chatOptions(context))
    }

    @Test
    fun `model names`() {
        assertEquals("Sonnet", modelLabel("sonnet", "claude-opus-5-5"))
        assertEquals("Haiku 5.5", modelLabel(null, "claude-haiku-5-5"))
        assertEquals("Opus 5.5", modelLabel("claude-opus-5-5", null))
        assertEquals("Opus 5.5", modelLabel("claude-opus-5-5[1m]", null))
        assertEquals("some-model", modelLabel(null, "some-model"))
        assertNull(modelLabel(null, null))
        assertEquals("haiku", modelChoice("claude-haiku-5-5"))
        assertEquals("sonnet", modelChoice("sonnet"))
        assertNull(modelChoice(null))
    }

    @Test
    fun `usage survives as JSON and tells when a limit is reached`() {
        val usage = AccountUsage(listOf(UsageWindow("five_hour", 0.85, 100, "allowed"), UsageWindow("seven_day", null, null, null)), 42)
        assertEquals(usage, AccountUsage.fromJson(usage.toJson()))
        assertEquals(0.85, usage.fullest, 0.0)
        assertFalse(usage.limited)
        assertTrue(AccountUsage(listOf(UsageWindow("five_hour", 0.2, null, "rejected")), 0).limited)
        assertNull(AccountUsage.fromJson("not json"))
        assertNull(AccountUsage.fromJson(null))
    }

    @Test
    fun `reset times name the day when it is not within a day`() {
        val zone = TimeZone.getDefault()
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
        try {
            val now = 1_796_000_000_000L
            assertFalse(resetTime(now + 3_600_000, now, Locale.US).contains(" "))
            assertTrue(resetTime(now + 3 * 86_400_000L, now, Locale.US).matches(Regex("[A-Z][a-z]{2} .+")))
        } finally {
            TimeZone.setDefault(zone)
        }
    }
}
