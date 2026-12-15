package io.github.xlulx.pagurus.agent

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

class AgentChatTest {
    private class FakeClaude(val fixture: String, val linesIn: Int, val received: File) : GuestShell {
        val commands = CopyOnWriteArrayList<List<String>>()
        override fun start(command: List<String>): Process {
            commands += command
            val script = buildString {
                repeat(linesIn) { append("IFS= read -r line; printf '%s\\n' \"\$line\" >> '${received.path}'; ") }
                append("cat '${Fixtures.file("$fixture.out.jsonl").path}'")
            }
            return ProcessBuilder("sh", "-c", script).start()
        }
    }

    private fun awaitState(chat: AgentChat, done: (ChatState) -> Boolean): ChatState {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (!done(chat.state)) {
            check(System.nanoTime() < deadline) { "timed out in ${chat.state}" }
            Thread.sleep(20)
        }
        return chat.state
    }

    @Test
    fun `a message starts Claude Code and the answer comes in`() {
        val received = File.createTempFile("agent-in", ".jsonl")
        try {
            val shell = FakeClaude("hello", 1, received)
            val states = CopyOnWriteArrayList<ChatState>()
            val chat = AgentChat(shell, ChatOptions(model = "haiku")) { states += it }
            chat.send("  Reply with exactly the word: hello ")
            val state = awaitState(chat) { !it.running && it.sessionId != null }

            assertEquals(listOf("Reply with exactly the word: hello", "hello"), state.items.mapNotNull { (it as? ChatItem.UserMessage)?.text ?: (it as? ChatItem.AssistantText)?.text })
            assertTrue(states.first().working)
            assertEquals(ClaudeCode.chatCommand(ChatOptions(model = "haiku")), shell.commands.single())
            assertEquals("Reply with exactly the word: hello", JSONObject(received.readText()).getJSONObject("message").getJSONArray("content").getJSONObject(0).getString("text"))
        } finally {
            received.delete()
        }
    }

    @Test
    fun `after Claude Code exits the next message resumes the session`() {
        val received = File.createTempFile("agent-in", ".jsonl")
        try {
            val shell = FakeClaude("hello", 1, received)
            val chat = AgentChat(shell)
            chat.send("one")
            val sessionId = awaitState(chat) { !it.running && it.sessionId != null }.sessionId!!
            chat.send("two")
            awaitState(chat) { shell.commands.size == 2 && !it.running && !it.working }
            assertTrue(shell.commands[1].containsAll(listOf("--resume", sessionId)))
        } finally {
            received.delete()
        }
    }

    @Test
    fun `answers go to Claude Code and update the chat`() {
        val received = File.createTempFile("agent-in", ".jsonl")
        try {
            val chat = AgentChat(FakeClaude("bash-denied", 2, received))
            chat.send("run it")
            // The fake prints everything only after reading both lines, so answer the recorded request up front.
            val request = Fixtures.events("bash-denied").filterIsInstance<AgentEvent.PermissionRequest>().single()
            chat.deny(request, "use echo instead")
            val state = awaitState(chat) { !it.running && it.sessionId != null }
            val answer = JSONObject(received.readLines()[1]).getJSONObject("response").getJSONObject("response")
            assertEquals("deny", answer.getString("behavior"))
            assertEquals("${AgentInput.DENIED} use echo instead", answer.getString("message"))
            assertTrue(state.permissions.isEmpty())
        } finally {
            received.delete()
        }
    }

    private class StayingClaude(val fixture: String) : GuestShell {
        val commands = CopyOnWriteArrayList<List<String>>()
        val processes = CopyOnWriteArrayList<Process>()

        override fun start(command: List<String>): Process {
            commands += command
            val script = "IFS= read -r line; cat '${Fixtures.file("$fixture.out.jsonl").path}'; cat > /dev/null"
            return ProcessBuilder("sh", "-c", script).start().also { processes += it }
        }
    }

    @Test
    fun `a new effort restarts Claude Code at the next message, resuming the conversation`() {
        val shell = StayingClaude("hello")
        val chat = AgentChat(shell, ChatOptions(effort = "low"))
        chat.send("one")
        val sessionId = awaitState(chat) { it.sessionId != null && !it.working }.sessionId!!
        assertTrue(shell.commands.single().containsAll(listOf("--effort", "low")))

        chat.setOptions(ChatOptions(effort = "high"))
        assertEquals("high", chat.options.effort)
        chat.send("two")
        awaitState(chat) { shell.commands.size == 2 }
        val second = shell.commands[1]
        assertEquals("high", second[second.indexOf("--effort") + 1])
        assertEquals(sessionId, second[second.indexOf("--resume") + 1])
        assertTrue(shell.processes[0].waitFor(10, TimeUnit.SECONDS))
        assertTrue(chat.state.items.none { it is ChatItem.Notice })
        chat.close()
    }

    @Test
    fun `Claude Code starts under the use of Linux the message was sent with, which ends after`() {
        val startedUnder = mutableListOf<AutoCloseable>()
        var closed = false
        val use = AutoCloseable { closed = true }
        val inner = StayingClaude("hello")
        val shell = object : GuestShell {
            override fun start(command: List<String>): Process = error("started without the use")

            override fun start(command: List<String>, held: AutoCloseable): Process {
                startedUnder += held
                return inner.start(command)
            }
        }
        val chat = AgentChat(shell)
        chat.send("one", use)
        chat.drain()
        assertEquals(listOf(use), startedUnder)
        assertTrue(closed)
        chat.close()
    }

    @Test
    fun `buffered replies are delivered before the chat starts its next process`() {
        var starts = 0
        val harness = object : AgentHarness by ClaudeCode {
            override fun startChat(shell: GuestShell, options: ChatOptions, onEvent: (AgentEvent) -> Unit): AgentConnection {
                val first = ++starts == 1
                if (!first) assertEquals("previous", options.resume)
                return object : AgentConnection {
                    override var isRunning = true
                    override fun send(text: String) {
                        onEvent(AgentEvent.UserReplayed(text))
                        isRunning = false
                    }
                    override fun awaitExit(timeoutMs: Long): Boolean {
                        onEvent(AgentEvent.SessionStarted("previous", null, null, null, null))
                        onEvent(AgentEvent.AssistantMessage("reply", listOf(Block.Text("last reply")), null))
                        onEvent(AgentEvent.Exited(0, emptyList()))
                        return true
                    }
                    override fun allow(request: AgentEvent.PermissionRequest, forSession: Boolean) = Unit
                    override fun deny(request: AgentEvent.PermissionRequest, reason: String?) = Unit
                    override fun interrupt() = Unit
                    override fun setPermissionMode(mode: PermissionMode) = Unit
                    override fun setModel(model: String?) = Unit
                    override fun close() = Unit
                }
            }
        }
        val chat = AgentChat({ error("unused") }, harness = harness)
        chat.send("first")
        chat.drain()
        chat.send("second")
        chat.drain()
        assertEquals(2, starts)
        assertEquals(listOf("last reply"), chat.state.items.filterIsInstance<ChatItem.AssistantText>().map { it.text })
        assertTrue(chat.state.queued.isEmpty())
    }

    @Test
    fun `idle cleanup queued while a replacement starts closes only the old session`() {
        val starting = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        val replacement = StayingClaude("hello")
        val first = ProcessBuilder("sh", "-c", "read line").start()
        var starts = 0
        val chat = AgentChat({ command ->
            if (++starts == 1) first else {
                starting.countDown()
                check(release.await(10, TimeUnit.SECONDS))
                replacement.start(command)
            }
        })
        try {
            chat.send("one")
            awaitState(chat) { !it.working && !first.isAlive }
            chat.send("two")
            assertTrue(starting.await(10, TimeUnit.SECONDS))
            chat.closeIdleSession()
            release.countDown()
            chat.drain()
            assertFalse(replacement.processes.single().waitFor(200, TimeUnit.MILLISECONDS))
        } finally {
            release.countDown()
            chat.close()
        }
    }

    @Test
    fun `closing while Claude Code starts for a sent message closes the session it starts`() {
        val starting = java.util.concurrent.CountDownLatch(1)
        val go = java.util.concurrent.CountDownLatch(1)
        val inner = StayingClaude("hello")
        val chat = AgentChat({ command ->
            starting.countDown()
            go.await(5, TimeUnit.SECONDS)
            inner.start(command)
        })
        chat.send("one")
        assertTrue(starting.await(5, TimeUnit.SECONDS))
        chat.close()
        go.countDown()
        chat.drain()
        assertTrue(inner.processes.single().waitFor(10, TimeUnit.SECONDS))
    }

    @Test
    fun `the account's usage windows are reported`() {
        val received = File.createTempFile("agent-in", ".jsonl")
        try {
            val usage = CopyOnWriteArrayList<List<UsageWindow>>()
            val chat = AgentChat(FakeClaude("hello", 1, received), onUsage = { usage += it })
            chat.send("hi")
            awaitState(chat) { !it.running && it.sessionId != null }
            assertEquals(listOf("five_hour", "seven_day"), usage.first().map { it.name })
        } finally {
            received.delete()
        }
    }

    @Test
    fun `changed options go to the running session`() {
        val received = File.createTempFile("agent-in", ".jsonl")
        try {
            // Reads three lines: the message, then the model and the mode.
            val chat = AgentChat(FakeClaude("hello", 3, received))
            chat.send("hi")
            chat.drain()
            chat.setOptions(ChatOptions(model = "opus", permissionMode = PermissionMode.ACCEPT_EDITS))
            assertEquals(PermissionMode.ACCEPT_EDITS, chat.state.permissionMode)
            awaitState(chat) { !it.running && it.sessionId != null }
            val requests = received.readLines().drop(1).map { JSONObject(it).getJSONObject("request") }
            assertEquals(listOf("set_model", "set_permission_mode"), requests.map { it.getString("subtype") })
            assertEquals("opus", requests[0].getString("model"))
            assertEquals("acceptEdits", requests[1].getString("mode"))
        } finally {
            received.delete()
        }
    }

    @Test
    fun `a new chat drops the old session's events`() {
        val chat = AgentChat({ ProcessBuilder("sh", "-c", "sleep 1; echo '{\"type\":\"system\",\"subtype\":\"init\",\"session_id\":\"old\"}'").start() })
        chat.send("hi")
        chat.drain()
        chat.newChat()
        Thread.sleep(1500)
        assertTrue(chat.state.items.isEmpty())
        assertNull(chat.state.sessionId)
        assertFalse(chat.state.working)
    }

    private class Recorded(private val run: () -> Unit = {}) : Preparation {
        var ran = 0
        var closed = 0
        var notSent: String? = null

        override fun notSent(reason: String) {
            notSent = reason
        }

        override fun run() {
            ran++
            run.invoke()
        }

        override fun close() {
            closed++
        }
    }

    @Test
    fun `a message's preparation runs once Claude Code runs, before the message is written`() {
        val received = File.createTempFile("agent-in", ".jsonl")
        try {
            val shell = FakeClaude("hello", 1, received)
            var seen: Pair<Int, String>? = null
            val preparation = Recorded { seen = shell.commands.size to received.readText() }
            val chat = AgentChat(shell)
            chat.send("hello", preparation = preparation)
            awaitState(chat) { !it.running && it.sessionId != null }
            assertEquals(1 to "", seen)
            assertEquals(listOf(1, 1), listOf(preparation.ran, preparation.closed))
            assertTrue(received.readText().contains("hello"))
        } finally {
            received.delete()
        }
    }

    @Test
    fun `a message whose preparation fails is not written, and goes back with the reason`() {
        val shell = StayingClaude("hello")
        val preparation = Recorded { throw java.io.IOException("Could not attach notes.txt") }
        val chat = AgentChat(shell)
        chat.send("hello", preparation = preparation)
        chat.drain()
        assertEquals("Could not attach notes.txt", preparation.notSent)
        assertTrue(chat.state.items.none { it is ChatItem.UserMessage })
        assertFalse(chat.state.working)
        assertEquals(1, preparation.closed)
        // Nothing was written: Claude Code still waits for its first line.
        assertFalse(shell.processes.single().waitFor(200, TimeUnit.MILLISECONDS))
        chat.close()
    }

    @Test
    fun `a message whose Claude Code ends while it is prepared goes back`() {
        lateinit var process: Process
        val chat = AgentChat({ ProcessBuilder("sh", "-c", "exit 0").start().also { process = it } })
        val preparation = Recorded { process.waitFor(10, TimeUnit.SECONDS) }
        chat.send("hello", preparation = preparation)
        chat.drain()
        assertEquals("Claude Code ended before the message was sent", preparation.notSent)
        assertTrue(chat.state.items.none { it is ChatItem.UserMessage })
        assertEquals(1, preparation.closed)
    }

    @Test
    fun `a message whose Claude Code cannot start is not prepared, and goes back with the reason`() {
        val preparation = Recorded()
        val chat = AgentChat({ throw java.io.IOException("Linux is busy") })
        chat.send("hello", preparation = preparation)
        chat.drain()
        assertEquals(listOf(0, 1), listOf(preparation.ran, preparation.closed))
        assertEquals("Could not start Claude Code: Linux is busy", preparation.notSent)
        assertTrue(chat.state.items.none { it is ChatItem.UserMessage })
        assertFalse(chat.state.working)
    }

    @Test
    fun `a Claude Code that cannot start says so`() {
        val chat = AgentChat({ throw java.io.IOException("the Linux environment is not installed") })
        chat.send("hi")
        chat.drain()
        val notice = chat.state.items.single() as ChatItem.Notice
        assertTrue(notice.isError)
        assertTrue(notice.text.contains("not installed"))
        assertFalse(chat.state.working)
    }

    @Test
    fun `session rules keep only allow rules, for this session`() {
        val request = Fixtures.events("bash-allowed").filterIsInstance<AgentEvent.PermissionRequest>().single()
        val rules = AgentInput.sessionRules(request.suggestions)
        assertEquals(1, rules.length())
        val rule = rules.getJSONObject(0)
        assertEquals("addRules", rule.getString("type"))
        assertEquals("session", rule.getString("destination"))
        assertEquals("touch made-by-agent.txt", rule.getJSONArray("rules").getJSONObject(0).getString("ruleContent"))
        assertEquals("localSettings", request.suggestions!!.getJSONObject(0).getString("destination"))
        assertEquals(0, AgentInput.sessionRules(null).length())
        assertEquals(0, AgentInput.sessionRules(JSONArray().put(JSONObject().put("type", "setMode"))).length())
    }

    @Test
    fun `an opened conversation is shown and the next message resumes it`() {
        val received = File.createTempFile("agent-in", ".jsonl")
        try {
            val shell = FakeClaude("hello", 1, received)
            val chat = AgentChat(shell)
            val history = Transcripts.read(sequenceOf("""{"type":"user","message":{"role":"user","content":"earlier"}}"""), "earlier-session")
            chat.open(history)
            assertEquals(listOf("earlier"), chat.state.items.map { (it as ChatItem.UserMessage).text })
            assertFalse(chat.state.working)
            chat.send("again")
            awaitState(chat) { shell.commands.size == 1 && !it.running && !it.working }
            assertTrue(shell.commands.single().containsAll(listOf("--resume", "earlier-session")))
        } finally {
            received.delete()
        }
    }

    private class NoClaude : GuestShell {
        val commands = CopyOnWriteArrayList<List<String>>()
        override fun start(command: List<String>): Process {
            commands += command
            throw java.io.IOException("no")
        }
    }

    @Test
    fun `with a home, a new conversation starts in its own folder with its id, kept until Claude Code starts`() {
        val shell = NoClaude()
        val chat = AgentChat(shell, ChatOptions(home = "/home/pagurus"))
        chat.send("one")
        chat.send("two")
        chat.drain()

        val (first, second) = shell.commands
        val id = first[first.indexOf("--session-id") + 1]
        assertEquals(id, java.util.UUID.fromString(id).toString())
        assertEquals(ClaudeCode.IN_FOLDER + "/home/pagurus/agents/$id", first.take(ClaudeCode.IN_FOLDER.size + 1))
        assertFalse(first.contains("--resume"))
        assertEquals(first, second)

        chat.newChat()
        chat.send("three")
        chat.drain()
        assertFalse(shell.commands[2].contains(id))
    }

    @Test
    fun `with a home, a conversation resumes where it ran, or in the home`() {
        val shell = NoClaude()
        val chat = AgentChat(shell, ChatOptions(home = "/home/pagurus"))
        val history = Transcripts.read(sequenceOf("""{"type":"user","message":{"role":"user","content":"earlier"}}"""), "earlier-session")
        chat.open(history.copy(cwd = "/home/pagurus/agents/earlier-session"))
        chat.send("again")
        chat.drain()
        chat.open(history)
        chat.send("again")
        chat.drain()

        val (inFolder, inHome) = shell.commands
        assertEquals(ClaudeCode.IN_FOLDER + "/home/pagurus/agents/earlier-session", inFolder.take(ClaudeCode.IN_FOLDER.size + 1))
        assertTrue(inFolder.containsAll(listOf("--resume", "earlier-session")))
        assertFalse(inFolder.contains("--session-id"))
        assertEquals(ClaudeCode.IN_FOLDER + "/home/pagurus", inHome.take(ClaudeCode.IN_FOLDER.size + 1))
    }

    @Test
    fun `without a home, Claude Code runs where the guest starts it`() {
        val shell = NoClaude()
        AgentChat(shell).apply { send("hi"); drain() }
        assertEquals("/usr/bin/env", shell.commands.single().first())
        assertFalse(shell.commands.single().contains("--session-id"))
    }
}
