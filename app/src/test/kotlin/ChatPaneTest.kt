package io.github.xlulx.pagurus

import android.content.ClipboardManager
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Surface
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import io.github.xlulx.pagurus.agent.AgentEvent
import io.github.xlulx.pagurus.agent.AppTools
import io.github.xlulx.pagurus.agent.AgentTask
import io.github.xlulx.pagurus.agent.Block
import io.github.xlulx.pagurus.agent.ChatItem
import io.github.xlulx.pagurus.agent.ChatState
import io.github.xlulx.pagurus.agent.ConversationStatus
import io.github.xlulx.pagurus.agent.SessionSummary
import io.github.xlulx.pagurus.agent.TaskStatus
import io.github.xlulx.pagurus.agent.ToolState
import io.github.xlulx.pagurus.ui.ChatActions
import io.github.xlulx.pagurus.ui.ChatPane
import io.github.xlulx.pagurus.ui.ConversationList
import io.github.xlulx.pagurus.ui.DateGroup
import io.github.xlulx.pagurus.ui.ReplyCache
import io.github.xlulx.pagurus.ui.Revealed
import io.github.xlulx.pagurus.ui.conversationGroups
import io.github.xlulx.pagurus.ui.fadeEnd
import io.github.xlulx.pagurus.ui.markdownChat
import io.github.xlulx.pagurus.ui.nextRevealEnd
import io.github.xlulx.pagurus.ui.permissionPreview
import io.github.xlulx.pagurus.ui.rememberRevealedText
import io.github.xlulx.pagurus.ui.sampleChat
import io.github.xlulx.pagurus.ui.sendsOnEnter
import io.github.xlulx.pagurus.ui.theme.PagurusTheme
import io.github.xlulx.pagurus.ui.turnCopies
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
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
    fun `a device command is shown and approved one at a time`() {
        val request = AgentEvent.PermissionRequest(
            "pagurus-tool-1", AppTools.qualifiedName("adb_shell"), "t9", JSONObject().put("command", "pm list packages -3"), null, null,
        )
        show(ChatState().userSent("List my apps").reduce(request), ChatActions())
        compose.onNodeWithText("Device shell").assertIsDisplayed()
        compose.onNodeWithText("$ pm list packages -3").assertIsDisplayed()
        compose.onNodeWithText("Allow").assertIsDisplayed()
        compose.onAllNodesWithText("Always in this session").assertCountEquals(0)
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
    fun `attached files show above the box, can be removed, and send without text`() {
        val calls = mutableListOf<String>()
        var attachments by mutableStateOf(listOf("notes.txt", "photo.png"))
        compose.setContent {
            PagurusTheme {
                Surface {
                    ChatPane(
                        ChatState(),
                        ChatActions(
                            send = { calls += "send '$it'" },
                            attach = { calls += "attach" },
                            removeAttachment = { calls += "remove $it"; attachments = attachments - attachments[it] },
                        ),
                        attachments = attachments,
                    )
                }
            }
        }
        compose.onNodeWithContentDescription("Attach files").performClick()
        compose.onNodeWithText("notes.txt").assertIsDisplayed()
        compose.onNodeWithContentDescription("Remove photo.png").performClick()
        compose.onNodeWithText("photo.png").assertDoesNotExist()
        compose.onNodeWithContentDescription("Send").performClick()
        assertEquals(listOf("attach", "remove 1", "send ''"), calls)
    }

    @Test
    fun `while files are copied nothing more can be sent or attached`() {
        compose.setContent {
            PagurusTheme {
                Surface {
                    ChatPane(ChatState(), ChatActions(), draft = "look", attachments = listOf("notes.txt"), attaching = true)
                }
            }
        }
        compose.onNodeWithContentDescription("Attach files").assertIsNotEnabled()
        compose.onNodeWithText("notes.txt").assertIsNotEnabled()
        compose.onAllNodesWithContentDescription("Send").assertCountEquals(0)
    }

    @Test
    fun `files the agent links show as cards to open, share or save`() {
        val calls = mutableListOf<String>()
        var state = ChatState().userSent("make a report")
        val reply = "Here: [report](/home/pagurus/report.pdf), [gone](/home/pagurus/gone.txt) and `[code](/not/a/file)`."
        state = state.reduce(AgentEvent.AssistantMessage("m1", listOf(Block.Text(reply)), null))
        state = state.reduce(AgentEvent.TurnEnded("success", false, null, null, null))
        compose.setContent {
            PagurusTheme {
                Surface {
                    ChatPane(
                        state,
                        ChatActions(
                            fileSize = { if (it.endsWith("report.pdf")) 2048L else null },
                            openFile = { calls += "open $it" },
                            shareFile = { calls += "share $it" },
                            saveFile = { calls += "save $it" },
                        ),
                    )
                }
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText("report.pdf").assertIsDisplayed()
        compose.onNodeWithText("2.0 kB").assertIsDisplayed()
        compose.onNodeWithText("Not found").assertIsDisplayed()
        compose.onNodeWithText("file").assertDoesNotExist()
        compose.onAllNodesWithContentDescription("Open").onFirst().performClick()
        compose.onAllNodesWithContentDescription("Share").onFirst().performClick()
        compose.onAllNodesWithContentDescription("Save to device").onFirst().performClick()
        compose.onAllNodesWithContentDescription("Open").onLast().assertIsNotEnabled()
        assertEquals(
            listOf("open /home/pagurus/report.pdf", "share /home/pagurus/report.pdf", "save /home/pagurus/report.pdf"),
            calls,
        )
    }

    @Test
    fun `a message's files show as a block, not as text`() {
        val opened = mutableListOf<String>()
        val message = "Fix this\n\nAttached files:\n/home/pagurus/agents/x/attachments/crash.log"
        compose.setContent {
            PagurusTheme { Surface { ChatPane(ChatState().userSent(message), ChatActions(openFile = { opened += it })) } }
        }
        compose.onNodeWithText("Fix this").assertIsDisplayed()
        compose.onNodeWithText("Attached files", substring = true).assertDoesNotExist()
        compose.onNodeWithText("crash.log").performClick()
        assertEquals(listOf("/home/pagurus/agents/x/attachments/crash.log"), opened)
    }

    @Test
    fun `touching the chat leaves the message box`() {
        var draft by mutableStateOf("")
        compose.setContent {
            PagurusTheme {
                Surface { ChatPane(ChatState().userSent("hello"), ChatActions(editDraft = { draft = it }), draft = draft) }
            }
        }
        compose.onNodeWithText("Message the agent").performClick()
        compose.onNode(hasSetTextAction()).assertIsFocused()
        compose.onNodeWithText("hello").performClick()
        compose.onNode(hasSetTextAction()).assertIsNotFocused()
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
    fun `an empty chat greets, says what the mode allows, and offers suggestions`() {
        var draft = ""
        show(ChatState(), ChatActions(editDraft = { draft = it }))
        compose.onNodeWithText("What should we work on?").assertIsDisplayed()
        compose.onNodeWithText("Asks before it changes files or runs commands.").assertIsDisplayed()
        compose.onNodeWithText("What's installed here?").assertIsDisplayed()
        compose.onNodeWithText("Set up a Python project").performClick()
        assertEquals("Set up a Python project", draft)
        compose.onNodeWithContentDescription("Send").assertIsDisplayed()
    }

    @Test
    fun `the task strip shows progress and opens to the list`() {
        val tasks = listOf(
            AgentTask("1", "Read the project", null, TaskStatus.COMPLETED),
            AgentTask("2", "Run tests", "Running tests", TaskStatus.IN_PROGRESS),
            AgentTask("3", "Commit", null, TaskStatus.PENDING),
        )
        show(ChatState(tasks = tasks).userSent("go"), ChatActions())
        compose.onNodeWithText("1/3 · Running tests").assertIsDisplayed()
        compose.onNodeWithContentDescription("Show tasks").performClick()
        compose.onNodeWithText("Tasks  1/3").assertIsDisplayed()
        compose.onNodeWithText("Read the project").assertIsDisplayed()
        compose.onNodeWithText("Commit").assertIsDisplayed()
        compose.onNodeWithContentDescription("In progress").assertIsDisplayed()
    }

    @Test
    fun `the menu lists conversations by date in place of the chat and opens one`() {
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
        compose.onNodeWithContentDescription("More").performClick()
        compose.onNodeWithContentDescription("Conversations").performClick()
        compose.waitForIdle()
        assertEquals(1, refreshed)
        // The list replaces the chat; ✕ stands where ⋮ was.
        compose.onNodeWithText("What should we work on?").assertDoesNotExist()
        compose.onNodeWithContentDescription("More").assertDoesNotExist()
        compose.onNodeWithContentDescription("Close conversations").assertIsDisplayed()
        compose.onNodeWithText("Today").assertIsDisplayed()
        compose.onNodeWithText("Older").assertIsDisplayed()
        compose.onNodeWithContentDescription("Working").assertIsDisplayed()
        compose.onNodeWithText("Set up Python").performClick()
        assertEquals(listOf("b"), opened)
        compose.onNodeWithText("Today").assertDoesNotExist()
        compose.onNodeWithContentDescription("More").assertIsDisplayed()

        compose.onNodeWithContentDescription("More").performClick()
        compose.onNodeWithContentDescription("Conversations").performClick()
        compose.onNodeWithContentDescription("Close conversations").performClick()
        compose.onNodeWithText("Today").assertDoesNotExist()
        compose.onNodeWithText("What should we work on?").assertIsDisplayed()
        assertTrue(newChats == 0)
    }

    @Test
    fun `the menu starts a new chat once there is one to leave`() {
        var newChats = 0
        var state by mutableStateOf(ChatState())
        compose.setContent { PagurusTheme { Surface { ChatPane(state, ChatActions(newChat = { newChats++ })) } } }
        compose.onNodeWithContentDescription("More").performClick()
        compose.onNodeWithContentDescription("New chat").assertIsNotEnabled()
        // ⋮ inside the open menu closes it.
        compose.onAllNodesWithContentDescription("More").onLast().performClick()
        compose.onNodeWithContentDescription("New chat").assertDoesNotExist()

        state = ChatState().userSent("hello")
        compose.onNodeWithContentDescription("More").performClick()
        compose.onNodeWithContentDescription("New chat").performClick()
        assertEquals(1, newChats)
        compose.onNodeWithContentDescription("New chat").assertDoesNotExist()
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

    @Test
    fun `a reply shows as Markdown, and a finished turn copies all its text`() {
        show(markdownChat(), ChatActions())
        compose.onNodeWithText("What I changed").assertIsDisplayed()
        compose.onNodeWithText("js").assertIsDisplayed()
        // Copy buttons: the code block's and the turn's.
        val copies = compose.onAllNodesWithContentDescription("Copy")
        copies.assertCountEquals(2)
        copies[1].performClick()
        val clipboard = ApplicationProvider.getApplicationContext<android.content.Context>().getSystemService(ClipboardManager::class.java)
        val copied = clipboard.primaryClip!!.getItemAt(0).text.toString()
        assertTrue(copied.startsWith("Running the tests.\n\nFound it: `sum`"))
        assertTrue(copied.contains("```js"))
        compose.onNodeWithContentDescription("Copied").assertIsDisplayed()
    }

    @Test
    fun `a turn's text is copied once it ends`() {
        val a = ChatItem.UserMessage("u1", "one")
        val b = ChatItem.AssistantText("t1", "m1", "First.", false, null)
        val c = ChatItem.ToolCall("c1", "x", "Bash", null, ToolState.DONE, parentToolUseId = null)
        val d = ChatItem.AssistantText("t2", "m2", "Second.", false, null)
        val e = ChatItem.UserMessage("u2", "two")
        val f = ChatItem.AssistantText("t3", "m3", "Working on it", true, null)
        assertEquals(mapOf("t2" to "First.\n\nSecond."), turnCopies(listOf(a, b, c, d, e, f), working = true))
        assertEquals(mapOf("t2" to "First.\n\nSecond.", "t3" to "Working on it"), turnCopies(listOf(a, b, c, d, e, f), working = false))
        assertTrue(turnCopies(listOf(a), working = false).isEmpty())
        // A message queued while the agent worked does not end its turn.
        val queued = ChatItem.UserMessage("u3", "also this", sentWhileWorking = true)
        assertTrue(turnCopies(listOf(a, b, queued), working = true).isEmpty())
        assertEquals(mapOf("t3" to "First.\n\nWorking on it"), turnCopies(listOf(a, b, queued, f), working = false))
    }

    @Test
    fun `an opened tool card copies its output`() {
        show(sampleChat(), ChatActions())
        compose.onAllNodesWithText("npm test")[0].performClick()
        compose.onNodeWithContentDescription("Copy").performClick()
        val clipboard = ApplicationProvider.getApplicationContext<android.content.Context>().getSystemService(ClipboardManager::class.java)
        assertTrue(clipboard.primaryClip!!.getItemAt(0).text.toString().contains("Tests: 1 failed, 1 total"))
    }

    @Test
    fun `scrolled up, the chat offers to go back to the end`() {
        var state = ChatState()
        repeat(30) { state = state.userSent("message $it").reduce(AgentEvent.TurnEnded("success", false, null, "s", 1)) }
        show(state, ChatActions())
        compose.onNodeWithText("message 29").assertIsDisplayed()
        compose.onNodeWithContentDescription("Scroll to the end").assertDoesNotExist()
        compose.onNode(hasScrollToIndexAction() and hasAnyDescendant(hasText("message 29"))).performTouchInput { swipeDown(startY = top + 100f, endY = bottom - 100f, durationMillis = 300) }
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Scroll to the end").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("message 29").assertIsDisplayed()
        compose.onNodeWithContentDescription("Scroll to the end").assertDoesNotExist()
    }

    @Test
    fun `a finished reply is parsed once`() {
        val text = "Some **bold** text for the cache test ${System.nanoTime()}"
        assertSame(ReplyCache.parsed(text), ReplyCache.parsed(text))
    }

    @Test
    fun `a streaming reply comes in steadily, not in bursts`() {
        val text = "word ".repeat(100).trim()
        var shown = ""
        compose.mainClock.autoAdvance = false
        compose.setContent { shown = rememberRevealedText(text, streaming = true).text }
        compose.mainClock.advanceTimeBy(100)
        assertTrue("after 100 ms: ${shown.length}", shown.isNotEmpty() && shown.length < text.length)
        // Words come whole.
        assertTrue(shown, shown.endsWith("word"))
        val early = shown.length
        compose.mainClock.advanceTimeBy(100)
        assertTrue(shown.length > early)
        compose.mainClock.advanceTimeBy(2_000)
        assertEquals(text, shown)
        compose.mainClock.autoAdvance = true
    }

    @Test
    fun `the newest characters fade in, then the reveal stops`() {
        val text = "word ".repeat(60).trim()
        var revealed = Revealed("", 0)
        compose.mainClock.autoAdvance = false
        compose.setContent { revealed = rememberRevealedText(text, streaming = true) }
        compose.mainClock.advanceTimeBy(200)
        assertTrue("fading ${revealed.fading} of ${revealed.text.length}", revealed.fading in 1..revealed.text.length)
        compose.mainClock.advanceTimeBy(3_000)
        assertEquals(Revealed(text, 0), revealed)
        compose.mainClock.autoAdvance = true
        // Nothing left to animate: the test clock can go idle.
        compose.waitForIdle()
    }

    @Test
    fun `fading characters get fainter towards the end`() {
        val faded = fadeEnd(AnnotatedString("abcdef"), 3, Color.Black)
        val alphas = faded.spanStyles.sortedBy { it.start }.map { it.item.color.alpha }
        assertEquals(listOf(3, 4, 5), faded.spanStyles.map { it.start }.sorted())
        assertTrue(alphas.toString(), alphas.zipWithNext().all { (a, b) -> a > b })
        assertEquals(AnnotatedString("abc"), fadeEnd(AnnotatedString("abc"), 0, Color.Black))
    }

    @Test
    fun `a reply that is not streaming shows at once`() {
        var shown = ""
        compose.setContent { shown = rememberRevealedText("All of it", streaming = false).text }
        compose.waitForIdle()
        assertEquals("All of it", shown)
    }

    @Test
    fun `the reveal keeps pace with what is behind`() {
        val text = "a".repeat(10_000)
        // Far behind: fast enough to catch up in well under a second.
        assertTrue(nextRevealEnd(text, 0, 0.1) >= 1_500)
        // Little behind: at least the minimum speed, one character at a time at worst.
        assertEquals(1, nextRevealEnd("ab", 0, 0.0001))
        assertEquals(2, nextRevealEnd("ab", 1, 10.0))
        // Stops at the end of a word that is near.
        assertEquals(5, nextRevealEnd("hello world", 0, 0.03))
    }

    /** The top of [text]'s node, in the root. */
    private fun top(text: String) = compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().first().boundsInRoot.top

    @Test
    fun `a message just sent slides to the top, and its reply is written downwards without moving it`() {
        var state by mutableStateOf(ChatState())
        repeat(20) { state = state.userSent("message $it").reduce(AgentEvent.TurnEnded("success", false, null, "s", 1)) }
        compose.setContent { PagurusTheme { Surface { ChatPane(state, ChatActions()) } } }
        state = state.userSent("the new question")
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(1_000)
        val list = compose.onNode(hasScrollToIndexAction() and hasAnyDescendant(hasText("the new question"))).fetchSemanticsNode().boundsInRoot
        val pinnedTop = top("the new question")
        assertTrue("$pinnedTop vs list ${list.top}", pinnedTop - list.top < 100f)

        state = state.reduce(AgentEvent.BlockStarted("m", 0, Block.Text(""), null))
        compose.mainClock.autoAdvance = false
        var lastReplyTop = Float.NaN
        for (n in 1..8) {
            state = state.reduce(AgentEvent.Delta("m", 0, Block.Kind.TEXT, "line $n of the answer\n\n", null))
            repeat(6) {
                compose.mainClock.advanceTimeByFrame()
                // The question does not move, and never overlaps the reply.
                assertEquals(pinnedTop, top("the new question"), 0.5f)
                val question = compose.onAllNodesWithText("the new question").fetchSemanticsNodes().first().boundsInRoot
                compose.onAllNodesWithText("line 1 of", substring = true).fetchSemanticsNodes().firstOrNull()?.let {
                    assertTrue("overlap: $question / ${it.boundsInRoot}", question.bottom <= it.boundsInRoot.top + 0.5f)
                    if (!lastReplyTop.isNaN()) assertEquals(lastReplyTop, it.boundsInRoot.top, 0.5f)
                    lastReplyTop = it.boundsInRoot.top
                }
            }
        }
        compose.mainClock.autoAdvance = true

        // Past the bottom of the screen the chat still does not move; ↓ offers the end.
        for (n in 9..80) state = state.reduce(AgentEvent.Delta("m", 0, Block.Kind.TEXT, "line $n of the answer\n\n", null))
        compose.mainClock.advanceTimeBy(5_000)
        compose.waitForIdle()
        assertEquals(pinnedTop, top("the new question"), 0.5f)
        compose.onNodeWithContentDescription("Scroll to the end").assertIsDisplayed()
    }

    @Test
    fun `the end stays in view when the chat gets shorter, as when the keyboard opens`() {
        var state = ChatState()
        repeat(30) { state = state.userSent("message $it").reduce(AgentEvent.TurnEnded("success", false, null, "s", 1)) }
        var height by mutableStateOf(800.dp)
        compose.setContent { PagurusTheme { Surface { ChatPane(state, ChatActions(), Modifier.height(height)) } } }
        fun lastInView(): Boolean {
            val list = compose.onNode(hasScrollToIndexAction() and hasAnyDescendant(hasText("message 29"))).fetchSemanticsNode().boundsInRoot
            val last = compose.onAllNodesWithText("message 29").fetchSemanticsNodes().single().boundsInRoot
            return last.top >= list.top && last.bottom <= list.bottom
        }
        assertTrue(lastInView())
        for (h in listOf(700, 600, 500, 400)) {
            height = h.dp
            compose.waitForIdle()
            assertTrue("at $h dp", lastInView())
        }
        compose.onNodeWithContentDescription("Scroll to the end").assertDoesNotExist()
    }

    @Test
    fun `a short chat does not move while the keyboard opens`() = shortChatKeepsStill(justSent = false)

    @Test
    fun `a message just sent stays at the top while the keyboard opens`() = shortChatKeepsStill(justSent = true)

    private fun shortChatKeepsStill(justSent: Boolean) {
        var state by mutableStateOf(ChatState().userSent("first").reduce(AgentEvent.TurnEnded("success", false, null, "s", 1)))
        var height by mutableStateOf(800.dp)
        compose.setContent { PagurusTheme { Surface { ChatPane(state, ChatActions(), Modifier.height(height)) } } }
        if (justSent) state = state.userSent("second")
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(1_000)
        val probe = if (justSent) "second" else "first"
        val before = top(probe)
        compose.mainClock.autoAdvance = false
        for (h in 800 downTo 500 step 10) {
            height = h.dp
            compose.mainClock.advanceTimeByFrame()
            assertEquals("at $h dp", before, top(probe), 0.5f)
        }
        compose.mainClock.autoAdvance = true
    }

    private fun androidx.compose.ui.test.SemanticsNodeInteractionCollection.assertCountEquals(count: Int) =
        assertEquals(count, fetchSemanticsNodes().size)
}
