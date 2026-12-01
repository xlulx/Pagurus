package io.github.xlulx.pagurus

import android.graphics.Bitmap
import androidx.compose.material3.Surface
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import io.github.xlulx.pagurus.agent.AgentEvent
import io.github.xlulx.pagurus.agent.AgentStatus
import io.github.xlulx.pagurus.agent.Block
import io.github.xlulx.pagurus.agent.ChatState
import io.github.xlulx.pagurus.ui.AgentActions
import io.github.xlulx.pagurus.ui.AgentBusy
import io.github.xlulx.pagurus.ui.AgentPane
import io.github.xlulx.pagurus.ui.AgentUiState
import io.github.xlulx.pagurus.ui.ChatActions
import io.github.xlulx.pagurus.ui.ChatPane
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
        compose.setContent { PagurusTheme { Surface { ChatPane(state, ChatActions(), draft = "And commit the") } } }
        val bitmap = compose.onRoot().captureToImage().asAndroidBitmap()
        File(dir, "agent-6-queued.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun emptyChat() {
        assumeTrue(dir != null)
        compose.setContent { PagurusTheme { Surface { ChatPane(ChatState(), ChatActions()) } } }
        val bitmap = compose.onRoot().captureToImage().asAndroidBitmap()
        File(dir, "agent-7-empty.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
