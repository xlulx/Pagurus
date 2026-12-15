package io.github.xlulx.pagurus.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatStateTest {
    @Test
    fun `hello streams into one finished message`() {
        var state = ChatState().userSent("Reply with exactly the word: hello")
        assertTrue(state.working)
        val events = Fixtures.events("hello")
        for (event in events) {
            state = state.reduce(event)
            if (event is AgentEvent.Delta) {
                val text = state.items.last() as ChatItem.AssistantText
                assertTrue("streaming after a delta", text.streaming)
            }
        }
        assertFalse(state.working)
        assertEquals("claude-haiku-5-5", state.model)
        assertEquals(PermissionMode.MANUAL, state.permissionMode)
        assertEquals((events.first() as AgentEvent.SessionStarted).sessionId, state.sessionId)
        assertEquals((events.first() as AgentEvent.SessionStarted).cwd, state.cwd)
        assertEquals(2, state.items.size)
        assertEquals("Reply with exactly the word: hello", (state.items[0] as ChatItem.UserMessage).text)
        val reply = state.items[1] as ChatItem.AssistantText
        assertEquals("hello", reply.text)
        assertFalse(reply.streaming)
        assertEquals(state.items.map { it.key }.distinct(), state.items.map { it.key })
    }

    @Test
    fun `a message withdrawn during a turn leaves the turn and the next message's replay alone`() {
        var state = ChatState().userSent("A").reduce(AgentEvent.UserReplayed("A"))
        state = state.userSent("B")
        val b = state.items.last().key
        state = state.withdrawn(b)
        assertTrue(state.working)
        assertEquals(listOf("A"), state.items.map { (it as ChatItem.UserMessage).text })

        state = state.userSent("C").reduce(AgentEvent.UserReplayed("C"))
        assertFalse((state.items.last() as ChatItem.UserMessage).queued)
    }

    @Test
    fun `a message withdrawn while a later one is on its way leaves that one working`() {
        var state = ChatState().userSent("A")
        val a = state.items.last().key
        state = state.userSent("C").withdrawn(a)
        assertTrue(state.working)
        assertEquals(listOf("C"), state.items.map { (it as ChatItem.UserMessage).text })
    }

    @Test
    fun `a message withdrawn with no turn running leaves nothing working`() {
        val state = ChatState().userSent("A")
        val withdrawn = state.withdrawn(state.items.last().key)
        assertFalse(withdrawn.working)
        assertTrue(withdrawn.items.isEmpty())
    }

    @Test
    fun `two messages withdrawn one after the other with no turn running leave nothing working`() {
        var state = ChatState().userSent("A")
        val a = state.items.last().key
        state = state.userSent("B")
        val b = state.items.last().key
        state = state.withdrawn(a)
        assertTrue(state.working)
        state = state.withdrawn(b)
        assertFalse(state.working)
        assertTrue(state.items.isEmpty())
    }

    @Test
    fun `a failed start leaves a message sent since working, until it fails too`() {
        var state = ChatState().userSent("A")
        val a = state.items.last().key
        state = state.userSent("B")
        val b = state.items.last().key
        state = state.withdrawn(a).failed("Could not start")
        assertTrue(state.working)
        state = state.withdrawn(b).failed("Could not start")
        assertFalse(state.working)
    }

    @Test
    fun `a tool call gets its input and output`() {
        val state = Fixtures.replay("read-file")
        val kinds = state.items.map { it::class.simpleName }
        assertEquals(listOf("UserMessage", "ToolCall", "AssistantText"), kinds)
        val tool = state.items[1] as ChatItem.ToolCall
        assertEquals("Read", tool.name)
        assertEquals("/root/project/notes.txt", tool.input!!.getString("file_path"))
        assertEquals(ToolState.DONE, tool.state)
        assertTrue(tool.output!!.contains("pagurus is a hermit crab"))
        assertEquals("pagurus", (state.items[2] as ChatItem.AssistantText).text)
    }

    @Test
    fun `a permission request waits for the user`() {
        var state = ChatState().userSent("run it")
        val events = Fixtures.events("bash-allowed")
        val request = events.filterIsInstance<AgentEvent.PermissionRequest>().single()
        for (event in events.takeWhile { it !== request }) state = state.reduce(event)
        state = state.reduce(request)
        assertEquals(listOf(request), state.permissions)
        assertEquals(ToolState.RUNNING, (state.items.last() as ChatItem.ToolCall).state)
        state = state.permissionAnswered(request.requestId, allowed = true)
        assertTrue(state.permissions.isEmpty())
        for (event in events.dropWhile { it !== request }.drop(1)) state = state.reduce(event)
        val tool = state.items.filterIsInstance<ChatItem.ToolCall>().single()
        assertEquals(ToolState.DONE, tool.state)
        assertEquals("done", (state.items.last() as ChatItem.AssistantText).text)
    }

    @Test
    fun `a denied tool stays denied`() {
        val state = Fixtures.replay("bash-denied", allow = false)
        val tool = state.items.filterIsInstance<ChatItem.ToolCall>().single()
        assertEquals(ToolState.DENIED, tool.state)
        assertEquals(AgentInput.DENIED, tool.output)
        assertEquals("denied", (state.items.last() as ChatItem.AssistantText).text.trimEnd('.'))
    }

    @Test
    fun `two turns in one session`() {
        val state = Fixtures.replay("two-turns")
        val texts = state.items.map {
            when (it) {
                is ChatItem.UserMessage -> "user: ${it.text}"
                is ChatItem.AssistantText -> "agent: ${it.text}"
                else -> it.toString()
            }
        }
        assertEquals(
            listOf(
                "user: Remember the number 7. Reply with: ok",
                "agent: ok",
                "user: What number did I ask you to remember? Reply with the digit only.",
                "agent: 7",
            ),
            texts,
        )
        assertFalse(state.working)
    }

    @Test
    fun `an interrupted turn ends with one notice`() {
        val state = Fixtures.replay("interrupt")
        assertFalse(state.working)
        val notices = state.items.filterIsInstance<ChatItem.Notice>()
        assertEquals(listOf("[Request interrupted by user]"), notices.map { it.text })
        assertTrue(state.items.none { it is ChatItem.AssistantText && it.streaming })
        assertTrue(state.items.none { it is ChatItem.Thinking && it.streaming })
    }

    @Test
    fun `a failed turn and an exit show why`() {
        var state = ChatState().userSent("hi")
        state = state.reduce(AgentEvent.TurnEnded("error_max_turns", true, null, "s1", null))
        assertEquals("error_max_turns", (state.items.last() as ChatItem.Notice).text)
        state = state.reduce(AgentEvent.Exited(1, listOf("Invalid API key")))
        assertFalse(state.running)
        val notice = state.items.last() as ChatItem.Notice
        assertTrue(notice.isError)
        assertTrue(notice.text.contains("Invalid API key"))
        assertEquals(state, state.reduce(AgentEvent.Status("requesting")))
    }

    @Test
    fun `rate limits show until the next message`() {
        var state = ChatState().reduce(AgentEvent.RateLimit("rejected", 1L, "five_hour"))
        assertEquals("rejected", state.rateLimited!!.status)
        state = state.userSent("again")
        assertNull(state.rateLimited)
        assertNull(state.reduce(AgentEvent.RateLimit("allowed", 1L, "five_hour")).rateLimited)
    }

    @Test
    fun `subagent work is kept out of the main list`() {
        var state = ChatState().userSent("hi")
        state = state.reduce(AgentEvent.AssistantMessage("m1", listOf(Block.ToolUse("t1", "Task", null)), null))
        state = state.reduce(AgentEvent.AssistantMessage("m2", listOf(Block.Text("inside")), "t1"))
        state = state.reduce(AgentEvent.UserText("sub prompt", "t1"))
        assertEquals(3, state.items.size)
        assertEquals(2, state.topLevel.size)
        state = state.reduce(AgentEvent.AssistantMessage("m3", listOf(Block.Thinking("")), null))
        state = state.reduce(AgentEvent.Delta("m4", 0, Block.Kind.THINKING, "", null))
        assertEquals(3, state.topLevel.size)
        state = state.reduce(AgentEvent.AssistantMessage("m4", listOf(Block.Thinking("")), null))
        assertEquals(2, state.topLevel.size)
    }

    @Test
    fun `deltas without a block start still stream`() {
        var state = ChatState()
        state = state.reduce(AgentEvent.Delta("m1", 0, Block.Kind.THINKING, "hmm", null))
        state = state.reduce(AgentEvent.Delta("m1", 1, Block.Kind.TEXT, "he", null))
        state = state.reduce(AgentEvent.Delta("m1", 1, Block.Kind.TEXT, "llo", null))
        assertEquals("hmm", (state.items[0] as ChatItem.Thinking).text)
        assertEquals("hello", (state.items[1] as ChatItem.AssistantText).text)
        state = ChatState().reduce(AgentEvent.AssistantMessage("m1", listOf(Block.Text("whole")), null))
        assertEquals("whole", (state.items.single() as ChatItem.AssistantText).text)
    }

    @Test
    fun `a refused control request shows why`() {
        var state = ChatState().reduce(AgentEvent.ControlResponse("pagurus-1", null))
        assertTrue(state.items.isEmpty())
        state = state.reduce(AgentEvent.ControlResponse("pagurus-2", "Model 'bogus-model' not found"))
        val notice = state.items.single() as ChatItem.Notice
        assertTrue(notice.isError)
        assertEquals("Model 'bogus-model' not found", notice.text)
        assertEquals(PermissionMode.PLAN, state.permissionModeChanged(PermissionMode.PLAN).permissionMode)
    }

    @Test
    fun `local command output shows without its tags`() {
        var state = ChatState()
        // Recorded after a set_model request (Claude Code 2.1.333).
        state = state.reduce(AgentEvent.UserText("<local-command-stdout>Set model to `sonnet (claude-sonnet-5-5)`</local-command-stdout>", null))
        state = state.reduce(AgentEvent.UserText("<local-command-caveat>Caveat: for the model</local-command-caveat>", null))
        state = state.reduce(AgentEvent.UserText("<local-command-stdout></local-command-stdout>", null))
        assertEquals(listOf("Set model to `sonnet (claude-sonnet-5-5)`"), state.items.map { (it as ChatItem.Notice).text })
    }

    /** The recorder sent the second message after the first tool result. */
    private fun replayQueued(name: String, check: (ChatState) -> Unit = {}): ChatState {
        val texts = Fixtures.input(name).map { org.json.JSONObject(it) }.filter { it.getString("type") == "user" }
            .map { it.getJSONObject("message").getJSONArray("content").getJSONObject(0).getString("text") }
        var state = ChatState().userSent(texts[0])
        var sent = false
        for (event in Fixtures.events(name)) {
            state = state.reduce(event)
            if (event is AgentEvent.ToolResult && !sent) {
                sent = true
                state = state.userSent(texts[1])
                check(state)
            }
        }
        return state
    }

    @Test
    fun `a message sent while the agent works is queued until Claude Code hands it over`() {
        val state = replayQueued("queued") {
            val queued = it.queued.single()
            assertEquals("Also: end your final reply with the word BANANA.", queued.text)
            assertTrue(queued.queued)
        }
        assertTrue(state.queued.isEmpty())
        assertFalse(state.working)
        val messages = state.items.filterIsInstance<ChatItem.UserMessage>()
        assertEquals(listOf(false, true), messages.map { it.sentWhileWorking })
        assertTrue(messages.all { it.delivered })
        // Handed over at the next tool step of the same turn: tool calls come after it.
        val delivered = state.items.indexOf(messages[1])
        assertTrue(state.items.drop(delivered + 1).any { it is ChatItem.ToolCall })
    }

    @Test
    fun `send now interrupts the turn and the queued message starts the next`() {
        val state = replayQueued("send-now")
        assertTrue(state.queued.isEmpty())
        assertFalse(state.working)
        assertTrue(state.items.any { it is ChatItem.Notice && it.text == "[Request interrupted by user]" })
        assertTrue((state.items.last() as ChatItem.AssistantText).text.contains("BANANA"))
    }

    @Test
    fun `a new process acknowledges only messages still being prepared when the old one ended`() {
        val accepted = ChatState().userSent("first").userSent("next")
        val next = accepted.items.last().key
        val settled = accepted.copy(preparing = setOf(next)).reduce(AgentEvent.Exited(0, emptyList()))
        assertEquals(listOf("next"), settled.queued.map { it.text })
        assertTrue(settled.working)
        val replayed = settled.copy(preparing = emptySet()).reduce(AgentEvent.UserReplayed("next"))
        assertTrue(replayed.queued.isEmpty())
    }

    @Test
    fun `a message is not left queued once Claude Code has exited`() {
        val state = ChatState().userSent("one").userSent("two").reduce(AgentEvent.Exited(1, emptyList()))
        assertTrue(state.queued.isEmpty())
    }

    @Test
    fun `a turn leaves the context usage against the model's window`() {
        val context = Fixtures.replay("hello").context!!
        assertEquals(1_000_000L, context.window)
        assertTrue(context.tokens > 1000)
    }

    @Test
    fun `task tools build the task list and their cards are not shown`() {
        val states = mutableListOf<ChatState>()
        var state = ChatState().userSent("make tasks")
        for (event in Fixtures.events("tasks")) {
            state = state.reduce(event)
            states += state
        }
        assertEquals(listOf("Read", "Fix", "Test"), state.tasks.map { it.subject })
        assertTrue(state.tasks.all { it.status == TaskStatus.COMPLETED })
        assertTrue(
            states.any { s ->
                s.tasks.map { it.status } == listOf(TaskStatus.COMPLETED, TaskStatus.IN_PROGRESS, TaskStatus.PENDING)
            },
        )
        val shownTools = state.topLevel.filterIsInstance<ChatItem.ToolCall>().map { it.name }.toSet()
        assertTrue(shownTools.none { it in ChatState.TASK_TOOLS })
        assertTrue(state.items.filterIsInstance<ChatItem.ToolCall>().any { it.name == "ToolSearch" })
        assertTrue("ToolSearch" !in shownTools)
        assertTrue(state.items.filterIsInstance<ChatItem.ToolCall>().any { it.name == "TaskCreate" })

        assertTrue(state.userSent("next").tasks.isEmpty())
    }

    @Test
    fun `an unfinished task list stays, and deleted tasks go away`() {
        fun call(id: String, name: String, input: org.json.JSONObject) =
            AgentEvent.AssistantMessage("m-$id", listOf(Block.ToolUse(id, name, input)), null)
        var state = ChatState().userSent("go")
        for (event in listOf(
            call("a", "TaskCreate", org.json.JSONObject().put("subject", "One").put("activeForm", "Doing one")),
            AgentEvent.ToolResult("a", "Task #1 created successfully: One", false, null),
            call("b", "TaskCreate", org.json.JSONObject().put("subject", "Two")),
            AgentEvent.ToolResult("b", "Task #2 created successfully: Two", false, null),
            call("c", "TaskUpdate", org.json.JSONObject().put("taskId", "1").put("status", "in_progress")),
            AgentEvent.ToolResult("c", "Updated task #1 status", false, null),
            call("d", "TaskUpdate", org.json.JSONObject().put("taskId", "2").put("status", "deleted")),
            AgentEvent.ToolResult("d", "Updated task #2 status", false, null),
            call("e", "TaskUpdate", org.json.JSONObject().put("taskId", "9").put("status", "completed")),
            AgentEvent.ToolResult("e", "Task not found", true, null),
        )) {
            state = state.reduce(event)
        }
        assertEquals(listOf(AgentTask("1", "One", "Doing one", TaskStatus.IN_PROGRESS)), state.tasks)
        assertEquals(state.tasks, state.userSent("more").tasks)
    }

    @Test
    fun `the older TodoWrite replaces the whole list`() {
        val todos = org.json.JSONArray()
            .put(org.json.JSONObject().put("content", "Read").put("status", "completed").put("activeForm", "Reading"))
            .put(org.json.JSONObject().put("content", "Fix").put("status", "in_progress").put("activeForm", "Fixing"))
        val state = ChatState().userSent("go")
            .reduce(AgentEvent.AssistantMessage("m", listOf(Block.ToolUse("t", "TodoWrite", org.json.JSONObject().put("todos", todos))), null))
            .reduce(AgentEvent.ToolResult("t", "Todos have been modified successfully", false, null))
        assertEquals(
            listOf(AgentTask("1", "Read", "Reading", TaskStatus.COMPLETED), AgentTask("2", "Fix", "Fixing", TaskStatus.IN_PROGRESS)),
            state.tasks,
        )
        assertTrue(state.topLevel.isNotEmpty() && state.topLevel.none { it is ChatItem.ToolCall })
    }
}
