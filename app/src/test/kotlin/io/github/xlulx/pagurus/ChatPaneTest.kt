package io.github.xlulx.pagurus

import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import io.github.xlulx.pagurus.agent.ChatState
import io.github.xlulx.pagurus.agent.ConversationStatus
import io.github.xlulx.pagurus.agent.SessionSummary
import io.github.xlulx.pagurus.ui.ChatActions
import io.github.xlulx.pagurus.ui.ChatPane
import io.github.xlulx.pagurus.ui.ConversationList
import io.github.xlulx.pagurus.ui.DateGroup
import io.github.xlulx.pagurus.ui.conversationGroups
import io.github.xlulx.pagurus.ui.permissionPreview
import io.github.xlulx.pagurus.ui.sampleChat
import io.github.xlulx.pagurus.ui.sendsOnEnter
import io.github.xlulx.pagurus.ui.theme.PagurusTheme
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDateTime
import java.time.ZoneId

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class ChatPaneTest {
    @get:Rule val compose = createComposeRule()

    private fun show(state: ChatState, actions: ChatActions, conversations: ConversationList = ConversationList()) {
        compose.setContent { PagurusTheme { Surface { ChatPane(state, actions, conversations = conversations) } } }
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
    fun `the message box sends, stops a running turn, and queues while the agent works`() {
        val sent = mutableListOf<String>()
        var state by mutableStateOf(ChatState())
        var draft by mutableStateOf("")
        compose.setContent {
            PagurusTheme {
                Surface {
                    ChatPane(
                        state,
                        ChatActions(send = { sent += it; state = state.userSent(it) }, stop = { sent += "stop" }, editDraft = { draft = it }),
                        draft = draft,
                    )
                }
            }
        }
        compose.onNodeWithContentDescription("Send").assertIsNotEnabled()
        compose.onNodeWithText("Message the agent").performTextInput("list the files")
        compose.onNodeWithContentDescription("Send").performClick()
        compose.onNodeWithText("list the files").assertIsDisplayed()
        assertEquals("", draft)
        // Working with an empty box: the button stops the turn.
        compose.onNodeWithContentDescription("Stop").performClick()
        // Typing while it works brings back Send; the message is queued.
        compose.onNodeWithText("Message the agent").performTextInput("and count them")
        compose.onNodeWithContentDescription("Send").performClick()
        compose.onNodeWithText("Queued").assertIsDisplayed()
        assertEquals(listOf("list the files", "stop", "and count them"), sent)
    }

    @Test
    fun `only the last queued message offers send now`() {
        var sendNow = 0
        show(ChatState().userSent("one").userSent("two").userSent("three"), ChatActions(sendNow = { sendNow++ }))
        compose.onAllNodesWithText("Queued").assertCountEquals(2)
        compose.onAllNodesWithText("Send now").assertCountEquals(1)
        compose.onNodeWithText("Send now").performClick()
        assertEquals(1, sendNow)
    }

    @Test
    fun `enter sends only from a physical keyboard without shift`() {
        assertTrue(sendsOnEnter(shift = false, physicalKeyboard = true))
        assertFalse(sendsOnEnter(shift = true, physicalKeyboard = true))
        assertFalse(sendsOnEnter(shift = false, physicalKeyboard = false))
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
        compose.onNodeWithContentDescription("Send").assertIsDisplayed()
    }

    @Test
    fun `the side menu lists conversations by date and opens one`() {
        val now = System.currentTimeMillis()
        val day = 24 * 60 * 60 * 1000L
        val list = ConversationList(
            listOf(
                SessionSummary("a", "Fix the build", now),
                SessionSummary("b", "Set up Python", now - 40 * day),
            ),
            mapOf("a" to ConversationStatus.WORKING),
        )
        val opened = mutableListOf<String>()
        var refreshed = 0
        var newChats = 0
        show(
            ChatState(),
            ChatActions(openConversation = { opened += it }, refreshConversations = { refreshed++ }, newChat = { newChats++ }),
            list,
        )
        compose.onNodeWithContentDescription("Conversations").performClick()
        compose.waitForIdle()
        assertEquals(1, refreshed)
        compose.onNodeWithText("Today").assertIsDisplayed()
        compose.onNodeWithText("Older").assertIsDisplayed()
        compose.onNodeWithContentDescription("Working").assertIsDisplayed()
        compose.onNodeWithText("Set up Python").performClick()
        assertEquals(listOf("b"), opened)

        compose.onNodeWithContentDescription("Conversations").performClick()
        compose.onAllNodesWithText("New chat")[0].performClick()
        assertEquals(1, newChats)
    }

    @Test
    fun `at the limit no new turn starts`() {
        compose.setContent { PagurusTheme { Surface { ChatPane(ChatState(), ChatActions(), draft = "hello", atLimit = true) } } }
        compose.onNodeWithText("3 conversations are working. Wait for one to finish.").assertIsDisplayed()
        compose.onNodeWithContentDescription("Send").assertIsNotEnabled()
    }

    @Test
    fun `conversations are grouped by the day of their last activity`() {
        val zone = ZoneId.of("UTC")
        val now = LocalDateTime.of(2026, 12, 10, 9, 0).atZone(zone).toInstant().toEpochMilli()
        fun at(day: Int, hour: Int = 12) = LocalDateTime.of(2026, 12, day, hour, 0).atZone(zone).toInstant().toEpochMilli()
        val items = listOf(
            SessionSummary("today", "t", at(10, 1)),
            SessionSummary("yesterday", "y", at(9, 23)),
            SessionSummary("week", "w", at(3)),
            SessionSummary("older", "o", at(2)),
        )
        assertEquals(
            listOf(
                DateGroup.TODAY to listOf("today"),
                DateGroup.YESTERDAY to listOf("yesterday"),
                DateGroup.PREVIOUS_7_DAYS to listOf("week"),
                DateGroup.OLDER to listOf("older"),
            ),
            conversationGroups(items, now, zone).map { (group, list) -> group to list.map { it.id } },
        )
        assertTrue(conversationGroups(emptyList(), now, zone).isEmpty())
    }

    private fun androidx.compose.ui.test.SemanticsNodeInteractionCollection.assertCountEquals(count: Int) =
        assertEquals(count, fetchSemanticsNodes().size)
}
