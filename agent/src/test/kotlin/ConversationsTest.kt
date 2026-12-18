package io.github.xlulx.pagurus.agent

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class ConversationsTest {
    private val dir: File = Files.createTempDirectory("conversations").toFile()

    @After
    fun cleanUp() {
        dir.deleteRecursively()
    }

    private inner class PausingClaude(vararg runs: Pair<String, (String) -> Boolean>) : GuestShell {
        private val runs = ArrayDeque(runs.toList())
        val flags = CopyOnWriteArrayList<File>()
        val processes = CopyOnWriteArrayList<Process>()

        override fun start(command: List<String>): Process {
            val (fixture, pause) = synchronized(runs) { runs.removeFirst() }
            val lines = Fixtures.output(fixture)
            val cut = lines.indexOfFirst(pause).let { if (it < 0) lines.size else it + 1 }
            val head = File(dir, "${flags.size}.head").apply { writeText(lines.take(cut).joinToString("\n", postfix = "\n")) }
            val tail = File(dir, "${flags.size}.tail").apply { writeText(lines.drop(cut).joinToString("\n", postfix = "\n")) }
            val flag = File(dir, "${flags.size}.go").also { flags += it }
            val script = "IFS= read -r line; cat '${head.path}'; while [ ! -e '${flag.path}' ]; do sleep 0.05; done; cat '${tail.path}'"
            return ProcessBuilder("sh", "-c", script).start().also { processes += it }
        }

        fun finish(run: Int) = flags[run].createNewFile()
    }

    private fun await(what: String, done: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (!done()) {
            check(System.nanoTime() < deadline) { "timed out waiting until $what" }
            Thread.sleep(20)
        }
    }

    private fun untilResult(): (String) -> Boolean = { it.contains("\"type\":\"result\"") }
    private val untilPermission: (String) -> Boolean = { it.contains("\"can_use_tool\"") }

    private fun pausedBeforeResult(fixture: String): Pair<String, (String) -> Boolean> {
        val lines = Fixtures.output(fixture)
        val beforeLast = lines[lines.indexOfLast { it.contains("\"type\":\"result\"") } - 1]
        return fixture to { line: String -> line == beforeLast }
    }

    @Test
    fun `a working conversation keeps working in the background and is unseen when it ends`() {
        val shell = PausingClaude(pausedBeforeResult("hello"))
        val conversations = Conversations(shell)
        conversations.send("Reply with exactly the word: hello")
        await("the session starts") { conversations.state.sessionId != null && conversations.state.working }
        val first = conversations.current
        val id = conversations.state.sessionId!!

        conversations.newChat()
        assertTrue(conversations.state.items.isEmpty())
        assertEquals(mapOf(id to ConversationStatus.WORKING), conversations.statuses())
        assertTrue(conversations.anyWorking)

        shell.finish(0)
        await("the background turn ends") { conversations.statuses()[id] == ConversationStatus.UNSEEN }
        await("its process is closed") { !shell.processes[0].isAlive }
        assertFalse(conversations.anyWorking)

        assertTrue(conversations.switchTo(id))
        assertSame(first, conversations.current)
        assertEquals("hello", (conversations.state.items.last() as ChatItem.AssistantText).text)
        assertTrue(conversations.statuses().isEmpty())
    }

    @Test
    fun `a conversation waiting for permission shows as waiting`() {
        val shell = PausingClaude("bash-allowed" to untilPermission)
        val conversations = Conversations(shell)
        conversations.send("run it")
        await("the permission request") { conversations.state.permissions.isNotEmpty() }
        val id = conversations.state.sessionId!!
        conversations.newChat()
        assertEquals(mapOf(id to ConversationStatus.WAITING), conversations.statuses())
        assertTrue(conversations.anyWaiting)
        shell.finish(0)
    }

    @Test
    fun `an idle conversation that is left is closed and dropped`() {
        val shell = PausingClaude("hello" to untilResult())
        val conversations = Conversations(shell)
        conversations.send("Reply with exactly the word: hello")
        await("the turn ends") { conversations.state.sessionId != null && !conversations.state.working }
        val id = conversations.state.sessionId!!
        conversations.newChat()
        await("its process is closed") { !shell.processes[0].isAlive }
        assertTrue(conversations.statuses().isEmpty())
        assertFalse(conversations.switchTo(id))
        shell.finish(0)
    }

    @Test
    fun `a new chat left before its first message is the next new chat`() {
        val conversations = Conversations(PausingClaude())
        val unstarted = conversations.current
        val id = unstarted.id
        conversations.newChat()
        assertSame(unstarted, conversations.current)

        conversations.open(ChatState(sessionId = "b"))
        assertEquals("b", conversations.current.id)
        conversations.newChat()
        assertSame(unstarted, conversations.current)
        assertEquals(id, conversations.current.id)
    }

    @Test
    fun `deleting the conversation on screen shows the new chat that was left`() {
        val conversations = Conversations(PausingClaude())
        val unstarted = conversations.current
        conversations.open(ChatState(sessionId = "b"))
        assertTrue(conversations.forget("b"))
        assertSame(unstarted, conversations.current)
    }

    @Test
    fun `a message for a conversation that was left is not sent`() {
        val shell = PausingClaude()
        val conversations = Conversations(shell)
        val left = conversations.current
        conversations.open(ChatState(sessionId = "b"))
        assertFalse(conversations.send("hello", to = left))
        assertTrue(conversations.state.items.isEmpty())
        assertTrue(shell.processes.isEmpty())
    }

    @Test
    fun `no new turn starts past the limit, but a queued message can be sent`() {
        val shell = PausingClaude(pausedBeforeResult("hello"), pausedBeforeResult("two-turns"))
        val conversations = Conversations(shell, maxWorking = 1)
        assertTrue(conversations.send("Reply with exactly the word: hello"))
        await("the first turn runs") { conversations.state.sessionId != null }
        assertFalse(conversations.atLimit)
        conversations.newChat()
        assertTrue(conversations.atLimit)
        assertFalse(conversations.send("a second turn"))
        assertTrue(conversations.state.items.isEmpty())

        shell.finish(0)
        await("the first turn ends") { !conversations.atLimit }
        assertTrue(conversations.send("Remember the number 7. Reply with: ok"))
        await("the second Claude Code starts") { shell.processes.size == 2 }
        shell.finish(1)
    }

    @Test
    fun `opening a conversation shows it, and the next message resumes it`() {
        val shell = PausingClaude("hello" to untilResult())
        val conversations = Conversations(shell)
        val history = Transcripts.read(sequenceOf("""{"type":"user","message":{"role":"user","content":"earlier"}}"""), "earlier-session")
        conversations.open(history)
        assertEquals("earlier-session", conversations.state.sessionId)
        assertFalse(conversations.state.running)
        conversations.send("again")
        await("Claude Code starts") { shell.processes.isNotEmpty() }
        shell.finish(0)
        await("the turn ends") { !conversations.anyWorking }
        assertTrue(conversations.statuses().isEmpty())
        conversations.closeAll()
        await("Claude Code exits") { !shell.processes[0].isAlive }
    }

    @Test
    fun `an opened conversation continues with its own model, effort and mode`() {
        val shell = PausingClaude("hello" to untilResult())
        val conversations = Conversations(shell, { ChatOptions(model = "opus", effort = "max") })
        assertEquals(ChatOptions(model = "opus", effort = "max"), conversations.currentOptions)
        val lines = Fixtures.file("hello.transcript.jsonl").readLines().filter { it.isNotBlank() }
        conversations.open(Transcripts.read(lines.asSequence(), "from-transcript"))
        assertEquals("claude-haiku-5-5", conversations.currentOptions.model)
        assertEquals("medium", conversations.currentOptions.effort)
        assertEquals(PermissionMode.MANUAL, conversations.currentOptions.permissionMode)

        conversations.setOptions(conversations.currentOptions.copy(effort = "low"))
        assertEquals("low", conversations.currentOptions.effort)
        conversations.newChat()
        assertEquals(ChatOptions(model = "opus", effort = "max"), conversations.currentOptions)
        shell.flags.forEach { it.createNewFile() }
    }

    @Test
    fun `an opened conversation does not take bypass mode from its transcript`() {
        val shell = PausingClaude("hello" to untilResult())
        val conversations = Conversations(shell, { ChatOptions(permissionMode = PermissionMode.PLAN, bypassAllowed = true) })
        val lines = Fixtures.file("hello.transcript.jsonl").readLines().filter { it.isNotBlank() }
            .map { it.replace("\"permissionMode\":\"default\"", "\"permissionMode\":\"bypassPermissions\"") }
        val history = Transcripts.read(lines.asSequence(), "from-transcript")
        assertEquals(PermissionMode.BYPASS, history.permissionMode)
        conversations.open(history)
        assertEquals(PermissionMode.PLAN, conversations.currentOptions.permissionMode)
        shell.flags.forEach { it.createNewFile() }
    }

    @Test
    fun `an earlier process exit does not allow deletion during attachment preparation`() {
        val shell = PausingClaude(pausedBeforeResult("hello"))
        val conversations = Conversations(shell)
        conversations.send("hello")
        val chat = conversations.current
        await("the session starts") { chat.state.sessionId != null }
        val id = chat.state.sessionId!!
        val copying = CountDownLatch(1)
        val release = CountDownLatch(1)
        val preparation = object : Preparation {
            override fun run() {
                copying.countDown()
                check(release.await(10, TimeUnit.SECONDS))
            }

            override fun notSent(reason: String) = Unit
            override fun close() = Unit
        }
        conversations.send("next", preparation = preparation)
        try {
            assertTrue(copying.await(10, TimeUnit.SECONDS))
            conversations.newChat()
            shell.finish(0)
            await("the process exits") { !chat.state.running }
            assertTrue(conversations.isWorking(id))
            assertFalse(conversations.forget(id))
        } finally {
            release.countDown()
        }
        chat.drain()
        assertTrue(conversations.forget(id))
    }

    @Test
    fun `a conversation is let go before it is deleted, but not while it works`() {
        val shell = PausingClaude(pausedBeforeResult("hello"), "two-turns" to untilResult())
        val conversations = Conversations(shell)
        conversations.send("Reply with exactly the word: hello")
        await("the turn runs") { conversations.state.sessionId != null }
        val working = conversations.state.sessionId!!
        assertTrue(conversations.isWorking(working))
        assertFalse(conversations.forget(working))

        shell.finish(0)
        await("the turn ends") { !conversations.anyWorking }
        assertTrue(conversations.forget(working))
        assertTrue(conversations.state.items.isEmpty())
        await("its process is closed") { !shell.processes[0].isAlive }
        assertFalse(conversations.switchTo(working))
        assertTrue(conversations.forget("not-open"))
    }

    @Test
    fun `a new chat left before its first message is the next new chat, with the same id`() {
        val conversations = Conversations(GuestShell { error("nothing is sent") })
        val first = conversations.current
        conversations.newChat()
        assertSame(first, conversations.current)
        conversations.open(ChatState(sessionId = "b"))
        conversations.newChat()
        assertSame(first, conversations.current)
    }

    @Test
    fun `a new chat whose Claude Code could not start is the next new chat, saying why`() {
        val conversations = Conversations(GuestShell { throw java.io.IOException("Linux is busy") })
        val failed = conversations.current
        conversations.send("hi")
        failed.drain()
        assertTrue((failed.state.items.last() as ChatItem.Notice).isError)
        conversations.open(ChatState(sessionId = "b"))
        conversations.newChat()
        assertSame(failed, conversations.current)
        assertTrue((failed.state.items.single() as ChatItem.Notice).isError)
    }

    @Test
    fun `new chats left before they started are all kept, and come back oldest first`() {
        val conversations = Conversations(GuestShell { throw java.io.IOException("Linux is busy") })
        val failed = conversations.current
        conversations.send("hi")
        failed.drain()
        conversations.newChat()
        val empty = conversations.current
        conversations.open(ChatState(sessionId = "h"))
        conversations.newChat()
        assertSame(failed, conversations.current)
        conversations.newChat()
        assertSame(empty, conversations.current)
    }

    @Test
    fun `a new chat left while it starts, which then cannot, is the next new chat`() {
        val go = java.util.concurrent.CountDownLatch(1)
        val conversations = Conversations(GuestShell {
            go.await(5, TimeUnit.SECONDS)
            throw java.io.IOException("Linux is busy")
        })
        val failed = conversations.current
        conversations.send("hi")
        conversations.open(ChatState(sessionId = "h"))
        go.countDown()
        failed.drain()
        await("it has failed") { !failed.state.working }
        conversations.newChat()
        assertSame(failed, conversations.current)
        assertTrue((failed.state.items.single() as ChatItem.Notice).isError)
    }

    @Test
    fun `a new chat from an empty one shows a chat that could not start`() {
        val go = java.util.concurrent.CountDownLatch(1)
        val conversations = Conversations(GuestShell {
            go.await(5, TimeUnit.SECONDS)
            throw java.io.IOException("Linux is busy")
        })
        val failed = conversations.current
        conversations.send("hi")
        conversations.newChat()
        val empty = conversations.current
        assertFalse(conversations.hasSpare)
        go.countDown()
        failed.drain()
        await("it has failed") { conversations.hasSpare }
        conversations.newChat()
        assertSame(failed, conversations.current)
        conversations.newChat()
        assertSame(empty, conversations.current)
        // Still unsent, so it waits again.
        assertTrue(conversations.hasSpare)
    }
}
