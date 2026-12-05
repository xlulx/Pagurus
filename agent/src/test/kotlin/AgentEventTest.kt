package io.github.xlulx.pagurus.agent

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentEventTest {
    @Test
    fun `every recorded line parses`() {
        for (name in listOf("hello", "read-file", "bash-allowed", "bash-denied", "two-turns", "interrupt")) {
            val events = Fixtures.events(name)
            assertTrue(name, events.none { it is AgentEvent.Output })
            assertTrue(name, events.first() is AgentEvent.SessionStarted)
            assertTrue(name, events.last() is AgentEvent.TurnEnded)
        }
    }

    @Test
    fun `init gives the session, model and mode`() {
        val init = Fixtures.events("hello").first() as AgentEvent.SessionStarted
        assertEquals("claude-haiku-5-5", init.model)
        assertEquals(PermissionMode.MANUAL, init.permissionMode)
        assertEquals("/root/project", init.cwd)
        assertEquals("2.1.333", init.version)
        assertTrue(init.sessionId.isNotEmpty())
    }

    @Test
    fun `text streams as deltas, then comes whole`() {
        val events = Fixtures.events("hello")
        val start = events.filterIsInstance<AgentEvent.BlockStarted>().single()
        assertEquals(Block.Text(""), start.block)
        val delta = events.filterIsInstance<AgentEvent.Delta>().single()
        assertEquals(Block.Kind.TEXT, delta.kind)
        assertEquals("hello", delta.text)
        assertEquals(start.messageId, delta.messageId)
        val message = events.filterIsInstance<AgentEvent.AssistantMessage>().single()
        assertEquals(start.messageId, message.messageId)
        assertEquals(listOf(Block.Text("hello")), message.blocks)
        val end = events.last() as AgentEvent.TurnEnded
        assertEquals("success", end.subtype)
        assertFalse(end.isError)
        assertEquals("hello", end.result)
    }

    @Test
    fun `tool use and its result`() {
        val events = Fixtures.events("read-file")
        val started = events.filterIsInstance<AgentEvent.BlockStarted>().first { it.block is Block.ToolUse }
        val streaming = started.block as Block.ToolUse
        assertEquals("Read", streaming.name)
        assertNull("input is empty while streaming", streaming.input)
        val use = events.filterIsInstance<AgentEvent.AssistantMessage>().flatMap { it.blocks }.filterIsInstance<Block.ToolUse>().single()
        assertEquals(streaming.id, use.id)
        assertEquals("/root/project/notes.txt", use.input!!.getString("file_path"))
        val result = events.filterIsInstance<AgentEvent.ToolResult>().single()
        assertEquals(use.id, result.toolUseId)
        assertTrue(result.output.contains("pagurus is a hermit crab"))
        assertFalse(result.isError)
    }

    @Test
    fun `permission request`() {
        val request = Fixtures.events("bash-denied").filterIsInstance<AgentEvent.PermissionRequest>().single()
        assertEquals("Bash", request.toolName)
        assertEquals("touch made-by-agent.txt", request.input.getString("command"))
        assertEquals("Create empty file made-by-agent.txt", request.description)
        assertTrue(request.toolUseId!!.startsWith("toolu_"))
        assertEquals(3, request.suggestions!!.length())
        val denied = Fixtures.events("bash-denied").filterIsInstance<AgentEvent.ToolResult>().single()
        assertTrue(denied.isError)
        assertEquals(AgentInput.DENIED, denied.output)
    }

    @Test
    fun `interrupt is answered and ends the turn with an error`() {
        val events = Fixtures.events("interrupt")
        assertEquals(AgentEvent.ControlResponse("pagurus-1", null), events.filterIsInstance<AgentEvent.ControlResponse>().single())
        assertEquals("[Request interrupted by user]", events.filterIsInstance<AgentEvent.UserText>().single().text)
        val end = events.last() as AgentEvent.TurnEnded
        assertEquals("error_during_execution", end.subtype)
        assertTrue(end.isError)
    }

    @Test
    fun `other lines`() {
        assertEquals(AgentEvent.Output("Error: not logged in"), AgentEvent.parse("Error: not logged in"))
        assertEquals(AgentEvent.Output("{broken"), AgentEvent.parse("{broken"))
        assertEquals(AgentEvent.Ignored("something_new"), AgentEvent.parse("""{"type":"something_new"}"""))
        // A known type with an unexpected shape is ignored, not fatal.
        assertEquals(AgentEvent.Ignored("assistant"), AgentEvent.parse("""{"type":"assistant","message":42}"""))
        // Recorded from a set_permission_mode request with a bad mode.
        val error = AgentEvent.parse(
            """{"type":"control_response","response":{"subtype":"error","request_id":"r3","error":"Cannot set permission mode","error_code":"invalid_mode"}}""",
        )
        assertEquals(AgentEvent.ControlResponse("r3", "Cannot set permission mode"), error)
        val limited = AgentEvent.parse("""{"type":"rate_limit_event","rate_limit_info":{"status":"rejected","resetsAt":1796112000,"rateLimitType":"five_hour"}}""")
        assertEquals(AgentEvent.RateLimit("rejected", 1796112000, "five_hour"), limited)
        val parts = AgentEvent.parse(
            """{"type":"user","message":{"role":"user","content":[{"type":"tool_result","tool_use_id":"t1","content":[{"type":"text","text":"a"},{"type":"image"},{"type":"text","text":"b"}]}]}}""",
        )
        assertEquals(AgentEvent.ToolResult("t1", "a\nb", false, null), parts)
    }

    @Test
    fun `input lines are what Claude Code took`() {
        val recorded = Fixtures.input("bash-allowed").map(::JSONObject)
        assertEquals(recorded[0].toString(), JSONObject(AgentInput.userMessage(recorded[0].getJSONObject("message").getJSONArray("content").getJSONObject(0).getString("text"))).toString())
        val request = Fixtures.events("bash-allowed").filterIsInstance<AgentEvent.PermissionRequest>().single()
        assertJsonEquals(recorded[1], JSONObject(AgentInput.allow(request.requestId, request.input)))
        val denyRequest = Fixtures.events("bash-denied").filterIsInstance<AgentEvent.PermissionRequest>().single()
        assertJsonEquals(JSONObject(Fixtures.input("bash-denied")[1]), JSONObject(AgentInput.deny(denyRequest.requestId)))
        assertJsonEquals(JSONObject(Fixtures.input("interrupt")[1]), JSONObject(AgentInput.interrupt("pagurus-1")))
        // set_model as Claude Code 2.1.333 took it; "default" goes back to the default model.
        assertEquals("sonnet", JSONObject(AgentInput.setModel("r1", "sonnet")).getJSONObject("request").getString("model"))
        assertEquals("default", JSONObject(AgentInput.setModel("r1", null)).getJSONObject("request").getString("model"))
        val mode = JSONObject(AgentInput.setPermissionMode("r1", PermissionMode.MANUAL))
        assertEquals("default", mode.getJSONObject("request").getString("mode"))
        val always = JSONObject(AgentInput.allow("r", JSONObject(), request.suggestions))
        assertEquals(3, always.getJSONObject("response").getJSONObject("response").getJSONArray("updatedPermissions").length())
    }

    @Test
    fun `usage windows and the context after a turn`() {
        val limit = Fixtures.events("hello").filterIsInstance<AgentEvent.RateLimit>().first()
        assertEquals(listOf("five_hour", "seven_day"), limit.windows.map { it.name })
        assertTrue(limit.windows.all { it.utilization != null && it.resetsAtEpochSeconds != null && it.status == "allowed" })
        val turn = Fixtures.events("hello").filterIsInstance<AgentEvent.TurnEnded>().single()
        assertTrue(turn.contextTokens!! > 1000)
        assertEquals(mapOf("claude-haiku-5-5" to 1_000_000L), turn.contextWindows)
    }

    @Test
    fun `a tool result carries Claude Code's structured result`() {
        val created = Fixtures.events("tasks").filterIsInstance<AgentEvent.ToolResult>().first { it.output.startsWith("Task #1 created") }
        assertEquals("1", created.data!!.getJSONObject("task").getString("id"))
    }

    @Test
    fun `a replayed message is not a notice`() {
        val replays = Fixtures.events("hello").filterIsInstance<AgentEvent.UserReplayed>()
        assertEquals(listOf(AgentEvent.UserReplayed("Reply with exactly the word: hello")), replays)
        assertTrue(Fixtures.events("hello").none { it is AgentEvent.UserText })
    }

    @Test
    fun `permission modes by either name`() {
        assertEquals(PermissionMode.MANUAL, PermissionMode.fromName("default"))
        assertEquals(PermissionMode.MANUAL, PermissionMode.fromName("manual"))
        assertEquals(PermissionMode.BYPASS, PermissionMode.fromName("bypassPermissions"))
        assertNull(PermissionMode.fromName("bogus"))
    }

    @Test
    fun `chat command`() {
        val command = ClaudeCode.chatCommand(ChatOptions(model = "sonnet", permissionMode = PermissionMode.PLAN, resume = "abc"))
        assertEquals(listOf("/usr/bin/env", "CLAUDE_CODE_ENABLE_TODO_TOOLS=1") + ClaudeCode.LAUNCH, command.take(6))
        val args = command.joinToString(" ")
        assertTrue(args.contains("--input-format stream-json --output-format stream-json --verbose --include-partial-messages --replay-user-messages"))
        assertTrue(args.contains("--permission-mode plan --permission-prompt-tool stdio --model sonnet --resume abc"))
        assertFalse(ClaudeCode.chatCommand(ChatOptions()).contains("--model"))
        assertFalse(ClaudeCode.chatCommand(ChatOptions()).contains("--append-system-prompt"))
        assertFalse(ClaudeCode.chatCommand(ChatOptions()).contains("--effort"))
        assertTrue(ClaudeCode.chatCommand(ChatOptions(effort = "xhigh")).joinToString(" ").contains("--effort xhigh"))
        val inFolder = ClaudeCode.chatCommand(ChatOptions(sessionId = "id", cwd = "/home/pagurus/agents/id"))
        assertEquals(ClaudeCode.IN_FOLDER + listOf("/home/pagurus/agents/id", "/usr/bin/env"), inFolder.take(ClaudeCode.IN_FOLDER.size + 2))
        assertTrue(inFolder.joinToString(" ").contains("--session-id id"))
    }

    @Test
    fun `bypass mode only where it is allowed`() {
        val asRoot = ClaudeCode.chatCommand(ChatOptions(permissionMode = PermissionMode.BYPASS)).joinToString(" ")
        assertTrue(asRoot, asRoot.contains("--permission-mode manual"))
        assertFalse(asRoot, asRoot.contains("dangerously"))
        val asUser = ClaudeCode.chatCommand(ChatOptions(permissionMode = PermissionMode.BYPASS, bypassAllowed = true)).joinToString(" ")
        assertTrue(asUser, asUser.contains("--permission-mode bypassPermissions --allow-dangerously-skip-permissions"))
        // Allowed later in the session, whatever it starts with.
        val manual = ClaudeCode.chatCommand(ChatOptions(bypassAllowed = true)).joinToString(" ")
        assertTrue(manual, manual.contains("--permission-mode manual --allow-dangerously-skip-permissions"))
    }

    @Test
    fun `the folder is made and the command runs in it`() {
        val tmp = kotlin.io.path.createTempDirectory("folder").toFile()
        try {
            val folder = java.io.File(tmp, "agents/a b")
            val process = ProcessBuilder(ClaudeCode.IN_FOLDER + listOf(folder.path, "sh", "-c", "pwd; printf '%s|' \"\$@\"", "x", "1", "2 3")).start()
            assertEquals("${folder.canonicalPath}\n1|2 3|", process.inputStream.bufferedReader().readText())
            assertEquals(0, process.waitFor())
        } finally {
            tmp.deleteRecursively()
        }
    }

    @Test
    fun `chat command appends to the system prompt as one argument`() {
        val prompt = "line one\nline \"two\" with spaces"
        val command = ClaudeCode.chatCommand(ChatOptions(appendSystemPrompt = prompt))
        val index = command.indexOf("--append-system-prompt")
        assertEquals(prompt, command[index + 1])
    }

    @Test
    fun `chat asks for thinking summaries through a setting`() {
        val command = ClaudeCode.chatCommand(ChatOptions())
        val settings = JSONObject(command[command.indexOf("--settings") + 1])
        assertEquals(true, settings.getBoolean("showThinkingSummaries"))
        assertFalse(command.contains("--thinking-display"))
    }

    private fun assertJsonEquals(expected: JSONObject, actual: JSONObject) = assertEquals(canonical(expected), canonical(actual))

    /** JSON with sorted keys, to compare objects whatever their key order. */
    private fun canonical(value: Any?): String = when (value) {
        is JSONObject -> value.keys().asSequence().sorted().joinToString(",", "{", "}") { "\"$it\":" + canonical(value.get(it)) }
        is org.json.JSONArray -> (0 until value.length()).joinToString(",", "[", "]") { canonical(value.get(it)) }
        is String -> JSONObject.quote(value)
        else -> value.toString()
    }
}
