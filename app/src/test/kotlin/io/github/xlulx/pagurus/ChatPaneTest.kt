package io.github.xlulx.pagurus

import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import io.github.xlulx.pagurus.agent.ChatState
import io.github.xlulx.pagurus.ui.ChatActions
import io.github.xlulx.pagurus.ui.ChatPane
import io.github.xlulx.pagurus.ui.permissionPreview
import io.github.xlulx.pagurus.ui.sampleChat
import io.github.xlulx.pagurus.ui.theme.PagurusTheme
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class ChatPaneTest {
    @get:Rule val compose = createComposeRule()

    private fun show(state: ChatState, actions: ChatActions) {
        compose.setContent { PagurusTheme { Surface { ChatPane(state, actions) } } }
    }

    @Test
    fun `a permission request replaces the message box`() {
        val answers = mutableListOf<String>()
        show(
            sampleChat(),
            ChatActions(
                allow = { answers += "allow ${it.requestId}" },
                allowForSession = { answers += "session ${it.requestId}" },
                deny = { request, reason -> answers += "deny ${request.requestId} $reason" },
            ),
        )
        compose.onNodeWithText("The agent asks for permission").assertIsDisplayed()
        compose.onAllNodesWithText("Message the agent").assertCountEquals(0)
        compose.onNodeWithText("Allow").performClick()
        compose.onNodeWithText("Always in this session").performClick()
        compose.onNodeWithText("Deny…").performClick()
        compose.onNodeWithText("Why not, or what to do instead (optional)").performTextInput("run only one test")
        compose.onNodeWithText("Deny").performClick()
        assertEquals(listOf("allow r1", "session r1", "deny r1 run only one test"), answers)
    }

    @Test
    fun `the message box sends, and stops a running turn`() {
        val sent = mutableListOf<String>()
        var state by mutableStateOf(ChatState())
        compose.setContent {
            PagurusTheme { Surface { ChatPane(state, ChatActions(send = { sent += it; state = state.userSent(it) }, stop = { sent += "stop" })) } }
        }
        compose.onNodeWithText("Message the agent").performTextInput("list the files")
        compose.onNodeWithText("Send").performClick()
        compose.onNodeWithText("list the files").assertIsDisplayed()
        compose.onNodeWithText("Stop").performClick()
        assertEquals(listOf("list the files", "stop"), sent)
    }

    @Test
    fun `a tool card opens to show its output`() {
        show(sampleChat(), ChatActions())
        compose.onAllNodesWithText("npm test")[0].performClick()
        compose.onNodeWithText("Tests: 1 failed, 1 total").assertIsDisplayed()
        compose.onNodeWithText("return a - b", substring = true).assertDoesNotExist()
        compose.onNodeWithText("/root/sum/src/sum.js").performClick()
        compose.onNodeWithText("- return a - b").assertIsDisplayed()
        compose.onNodeWithText("+ return a + b").assertIsDisplayed()
    }

    @Test
    fun `what a permission request shows`() {
        assertEquals(listOf("$ npm test"), permissionPreview("Bash", JSONObject().put("command", "npm test")).map { it.text })
        val write = permissionPreview("Write", JSONObject().put("file_path", "/root/a.txt").put("content", "hi"))
        assertEquals(listOf("/root/a.txt", "+ hi"), write.map { it.text })
        assertEquals(listOf("https://example.com"), permissionPreview("WebFetch", JSONObject().put("url", "https://example.com")).map { it.text })
    }

    @Test
    fun `an empty chat explains itself`() {
        show(ChatState(), ChatActions())
        compose.onNodeWithText("Ask the agent", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Send").assertIsDisplayed()
    }

    private fun androidx.compose.ui.test.SemanticsNodeInteractionCollection.assertCountEquals(count: Int) =
        assertEquals(count, fetchSemanticsNodes().size)
}
