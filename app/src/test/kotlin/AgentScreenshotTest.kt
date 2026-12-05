package io.github.xlulx.pagurus

import android.graphics.Bitmap
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import io.github.xlulx.pagurus.agent.AgentEvent
import io.github.xlulx.pagurus.agent.AgentStatus
import io.github.xlulx.pagurus.agent.AgentTask
import io.github.xlulx.pagurus.agent.Block
import io.github.xlulx.pagurus.agent.ChatOptions
import io.github.xlulx.pagurus.agent.ChatState
import io.github.xlulx.pagurus.agent.ConversationStatus
import io.github.xlulx.pagurus.agent.SessionSummary
import io.github.xlulx.pagurus.agent.TaskStatus
import io.github.xlulx.pagurus.agent.UsageWindow
import io.github.xlulx.pagurus.ui.AccountUsage
import io.github.xlulx.pagurus.ui.AgentActions
import io.github.xlulx.pagurus.ui.AgentBusy
import io.github.xlulx.pagurus.ui.AgentPane
import io.github.xlulx.pagurus.ui.AgentUiState
import io.github.xlulx.pagurus.ui.ChatActions
import io.github.xlulx.pagurus.ui.ChatPane
import io.github.xlulx.pagurus.ui.ConversationList
import io.github.xlulx.pagurus.ui.markdownChat
import io.github.xlulx.pagurus.ui.sampleChat
import io.github.xlulx.pagurus.ui.theme.PagurusTheme
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Saves the agent pane's setup steps to $PAGURUS_SCREENSHOTS; skipped when it is not set. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AgentScreenshotTest {
    @get:Rule val compose = createComposeRule()

    private val dir = System.getenv("PAGURUS_SCREENSHOTS")?.takeIf { it.isNotEmpty() }?.let(::File)

    private fun shoot(name: String, agent: AgentUiState) {
        assumeTrue(dir != null)
        compose.setContent {
            PagurusTheme { AgentPane(linuxInstalled = true, linuxBusy = false, agent = agent, actions = AgentActions()) }
        }
        val bitmap = compose.onRoot().captureToImage().asAndroidBitmap()
        File(dir, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private val installed = AgentStatus(true, "2.1.333 (Claude Code)")

    @Test fun install() = shoot("agent-1-install", AgentUiState(AgentStatus.NOT_INSTALLED))

    @Test fun installing() = shoot(
        "agent-2-installing",
        AgentUiState(AgentStatus.NOT_INSTALLED, AgentBusy.INSTALLING, lastLine = "Installing Claude Code native build latest..."),
    )

    @Test fun signIn() = shoot("agent-3-sign-in", AgentUiState(installed))

    @Test fun signingIn() = shoot(
        "agent-4-signing-in",
        AgentUiState(installed, AgentBusy.SIGNING_IN, signInUrl = "https://claude.ai/oauth/authorize"),
    )

    @Test fun chat() {
        assumeTrue(dir != null)
        compose.setContent { PagurusTheme { Surface { ChatPane(sampleChat(), ChatActions()) } } }
        val bitmap = compose.onRoot().captureToImage().asAndroidBitmap()
        File(dir, "agent-5-chat.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    /** A turn in progress with a queued message, and text being typed. */
    @Test fun queued() {
        assumeTrue(dir != null)
        var state = ChatState().userSent("The tests fail, can you fix them?")
        state = state.reduce(AgentEvent.UserReplayed("The tests fail, can you fix them?"))
        state = state.reduce(AgentEvent.AssistantMessage("m1", listOf(Block.Text("Running the tests.")), null))
        state = state.reduce(AgentEvent.AssistantMessage("m1", listOf(Block.ToolUse("t1", "Bash", JSONObject().put("command", "npm test"))), null))
        state = state.userSent("Also update the README when you are done.")
        compose.setContent {
            PagurusTheme { Surface { ChatPane(state, ChatActions(), draft = "And commit the", attachments = listOf("screenshot.png", "build-log.txt")) } }
        }
        val bitmap = compose.onRoot().captureToImage().asAndroidBitmap()
        File(dir, "agent-6-queued.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun fileFromAgent() {
        val sent = "Make a PDF of the test results.\n\nAttached files:\n/home/pagurus/agents/x/attachments/results.xml"
        var state = ChatState().userSent(sent)
        val reply = "Done. The report is ready: [test-report.pdf](/home/pagurus/agents/x/test-report.pdf)"
        state = state.reduce(AgentEvent.AssistantMessage("m1", listOf(Block.Text(reply)), null))
        val actions = ChatActions(fileSize = { 48_213L })
        compose.setContent { PagurusTheme { Surface { ChatPane(state, actions, options = ChatOptions(model = "sonnet")) } } }
        val bitmap = compose.onRoot().captureToImage().asAndroidBitmap()
        File(dir, "agent-14-file.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun emptyChat() {
        assumeTrue(dir != null)
        compose.setContent { PagurusTheme { Surface { ChatPane(ChatState(), ChatActions()) } } }
        val bitmap = compose.onRoot().captureToImage().asAndroidBitmap()
        File(dir, "agent-7-empty.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    /** The ⋮ menu, then the conversation list in place of the chat, with a working and an unseen conversation. */
    @Test fun conversations() {
        assumeTrue(dir != null)
        val now = System.currentTimeMillis()
        val day = 24 * 60 * 60 * 1000L
        val list = ConversationList(
            listOf(
                SessionSummary("s1", "The tests fail, can you fix them?", now),
                SessionSummary("s2", "Set up a Python project with a virtual environment", now - 60 * 60 * 1000L),
                SessionSummary("s3", "Clone pagurus and explain its modules", now - day),
                SessionSummary("s4", "What is installed here?", now - 3 * day),
                SessionSummary("s5", "Create a small web server", now - 20 * day),
            ),
            mapOf("s2" to ConversationStatus.WORKING, "s3" to ConversationStatus.UNSEEN),
        )
        compose.setContent { PagurusTheme { Surface { ChatPane(sampleChat(), ChatActions(), conversations = list) } } }
        compose.onNodeWithContentDescription("More").performClick()
        compose.waitForIdle()
        save("agent-8-menu")
        compose.onNodeWithContentDescription("Conversations").performClick()
        compose.waitForIdle()
        save("agent-8-conversations")
    }

    private fun save(name: String) {
        val bitmap = compose.onRoot().captureToImage().asAndroidBitmap()
        File(dir, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private val usage get() = System.currentTimeMillis().let { now ->
        AccountUsage(
            listOf(UsageWindow("five_hour", 0.68, now / 1000 + 2 * 3600, "allowed"), UsageWindow("seven_day", 0.21, now / 1000 + 4 * 86400, "allowed")),
            now - 120_000,
        )
    }

    /** The model, effort and permissions sheet. */
    @Test fun optionsSheet() {
        assumeTrue(dir != null)
        compose.setContent {
            PagurusTheme { Surface { ChatPane(sampleChat(), ChatActions(), options = ChatOptions(model = "sonnet", effort = "high"), usage = usage) } }
        }
        save("agent-9-header")
        compose.onNodeWithText("High · Ask first").performClick()
        compose.waitForIdle()
        save("agent-10-options")
    }

    /** The usage panel. */
    @Test fun usagePanel() {
        assumeTrue(dir != null)
        val state = sampleChat().reduce(AgentEvent.TurnEnded("success", false, null, "s1", 1, 310_000, mapOf("claude-sonnet-5-5" to 1_000_000L)))
        compose.setContent { PagurusTheme { Surface { ChatPane(state, ChatActions(), options = ChatOptions(model = "sonnet", effort = "high"), usage = usage) } } }
        compose.onNodeWithContentDescription("Usage").performClick()
        compose.waitForIdle()
        save("agent-11-usage")
    }

    /** A reply in Markdown: headings, lists, inline code, a code block and a table. */
    @Test fun markdown() {
        assumeTrue(dir != null)
        compose.setContent { PagurusTheme { Surface { ChatPane(markdownChat(), ChatActions(), options = ChatOptions(model = "sonnet")) } } }
        compose.waitForIdle()
        save("agent-12-markdown")
    }

    /** The empty chat on a tablet: suggestions in two columns. */
    @Test
    @Config(qualifiers = "w960dp-h600dp-xhdpi")
    fun emptyChatTablet() {
        assumeTrue(dir != null)
        compose.setContent { PagurusTheme { Surface { ChatPane(ChatState(), ChatActions()) } } }
        save("agent-13-empty-tablet")
    }

    /** A turn in progress with its task list, closed and open. */
    @Test fun tasks() {
        assumeTrue(dir != null)
        val tasks = listOf(
            AgentTask("1", "Read the project", null, TaskStatus.COMPLETED),
            AgentTask("2", "Fix sum()", null, TaskStatus.COMPLETED),
            AgentTask("3", "Run the tests", "Running the tests", TaskStatus.IN_PROGRESS),
            AgentTask("4", "Update the README", null, TaskStatus.PENDING),
            AgentTask("5", "Commit", null, TaskStatus.PENDING),
        )
        val state = markdownChat().userSent("Also update the README and commit.").copy(tasks = tasks)
        compose.setContent { PagurusTheme { Surface { ChatPane(state, ChatActions(), options = ChatOptions(model = "sonnet")) } } }
        save("agent-14-tasks")
        compose.onNodeWithContentDescription("Show tasks").performClick()
        compose.waitForIdle()
        save("agent-15-tasks-open")
    }

    /** A long press on a conversation in the list, then deleting it. */
    @Test fun conversationMenu() {
        assumeTrue(dir != null)
        val now = System.currentTimeMillis()
        val list = ConversationList(
            listOf(
                SessionSummary("s1", "The tests fail, can you fix them?", now),
                SessionSummary("s2", "Set up a Python project with a virtual environment", now - 3_600_000L),
                SessionSummary("s3", "Write a web server in Go", now - 3 * 86_400_000L),
            ),
            mapOf("s2" to ConversationStatus.WORKING),
        )
        compose.setContent { PagurusTheme { Surface { ChatPane(ChatState(), ChatActions(), conversations = list) } } }
        compose.onNodeWithContentDescription("More").performClick()
        compose.onNodeWithContentDescription("Conversations").performClick()
        compose.onNodeWithText("Write a web server in Go").performTouchInput { longClick() }
        compose.waitForIdle()
        save("agent-16-conversation-menu")
        compose.onNodeWithText("Delete").performClick()
        compose.waitForIdle()
        save("agent-17-delete")
    }

    /** A question just sent: at the top, its reply being written below it. */
    @Test fun pinnedTurn() {
        assumeTrue(dir != null)
        var state by mutableStateOf(markdownChat())
        compose.setContent { PagurusTheme { Surface { ChatPane(state, ChatActions(), options = ChatOptions(model = "sonnet")) } } }
        state = state.userSent("Now add a test for negative numbers.")
        compose.waitForIdle()
        state = state.reduce(AgentEvent.BlockStarted("m9", 0, Block.Text(""), null))
            .reduce(AgentEvent.Delta("m9", 0, Block.Kind.TEXT, "Sure. I will add a test that sums **-2 and 5**, then run the whole suite again so", null))
        compose.mainClock.advanceTimeBy(500)
        compose.waitForIdle()
        save("agent-18-pinned-turn")
    }
}
