package io.github.xlulx.pagurus.agent

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.file.Files

class AgentHarnessTest {
    private val dir: File = Files.createTempDirectory("harness").toFile()

    @After
    fun cleanUp() {
        dir.deleteRecursively()
    }

    private class FakeAgent(private val failStart: Boolean = false) : AgentHarness {
        val started = mutableListOf<ChatOptions>()
        val sent = mutableListOf<String>()

        override val name = "Fake Agent"
        override val efforts = emptyList<String>()
        override fun status(shell: GuestShell) = AgentStatus.NOT_INSTALLED
        override fun install(shell: GuestShell, onLine: (String) -> Unit) = 0
        override fun downloadedBytes(rootfs: File, home: String) = 0L
        override fun signIn(shell: GuestShell, onUrl: (String) -> Unit, onLine: (String) -> Unit) = error("unused")
        override fun signOut(shell: GuestShell, onLine: (String) -> Unit) = 0
        override fun isConversationId(id: String) = true
        override fun conversationFolder(home: String, id: String) = "$home/fake/$id"
        override fun conversations(rootfs: File, home: String) = emptyList<SessionSummary>()
        override fun loadConversation(rootfs: File, home: String, id: String): ChatState? = null
        override fun renameConversation(rootfs: File, home: String, id: String, title: String) = false
        override fun deleteConversation(rootfs: File, home: String, id: String) = Unit

        override fun startChat(shell: GuestShell, options: ChatOptions, onEvent: (AgentEvent) -> Unit): AgentConnection {
            if (failStart) throw IOException("no such agent")
            started += options
            return object : AgentConnection {
                override val isRunning = true
                override fun send(text: String) { sent += text }
                override fun allow(request: AgentEvent.PermissionRequest, forSession: Boolean) = Unit
                override fun deny(request: AgentEvent.PermissionRequest, reason: String?) = Unit
                override fun interrupt() = Unit
                override fun setPermissionMode(mode: PermissionMode) = Unit
                override fun setModel(model: String?) = Unit
                override fun close() = Unit
                override fun awaitExit(timeoutMs: Long) = true
            }
        }
    }

    private val noShell = GuestShell { error("the harness starts its own processes") }

    @Test
    fun `conversations run on the agent they are given`() {
        val agent = FakeAgent()
        val conversations = Conversations(noShell, { ChatOptions(home = "/home/pagurus") }, harness = agent)
        // Known before the first message, e.g. to copy attached files there.
        val id = conversations.current.id
        val folder = conversations.current.attachmentFolder()
        conversations.send("hi")
        conversations.current.drain()

        assertEquals(listOf("hi"), agent.sent)
        val options = agent.started.single()
        assertEquals("/home/pagurus/fake/${options.sessionId}", options.cwd)
        assertEquals(folder, options.cwd)
        assertEquals(id, options.sessionId)
    }

    @Test
    fun `an agent that cannot start is named`() {
        val chat = AgentChat(noShell, harness = FakeAgent(failStart = true))
        chat.send("hi")
        chat.drain()
        val notice = chat.state.items.last() as ChatItem.Notice
        assertEquals("Could not start Fake Agent: no such agent", notice.text)
        assertFalse(chat.state.working)
    }

    @Test
    fun `deleting a transcript refuses a project reached through a directory link`() {
        val rootfs = File(dir, "rootfs")
        val home = "/home/pagurus"
        val id = "22222222-2222-2222-2222-222222222222"
        val cwd = ClaudeCode.conversationFolder(home, id)
        val project = File(rootfs, Transcripts.project(home, cwd))
        val draft = File(rootfs, "${cwd.removePrefix("/")}/draft.txt").apply {
            parentFile!!.mkdirs()
            writeText("working copy")
        }
        val other = File(dir, "other").apply { mkdirs() }
        val transcript = File(other, "$id.jsonl").apply { writeText("keep") }
        project.parentFile!!.mkdirs()
        Files.createSymbolicLink(project.toPath(), other.toPath())
        assertThrows(IOException::class.java) { ClaudeCode.deleteConversation(rootfs, home, id) }
        assertEquals("keep", transcript.readText())
        assertEquals("working copy", draft.readText())
    }

    @Test
    fun `Claude Code's conversations are listed, opened, renamed and deleted by id`() {
        val rootfs = File(dir, "rootfs")
        val home = "/home/pagurus"
        val id = "22222222-2222-2222-2222-222222222222"
        val project = File(rootfs, Transcripts.project(home, ClaudeCode.conversationFolder(home, id)))
        File(project, "$id.jsonl").apply {
            parentFile!!.mkdirs()
            writeText("""{"type":"user","message":{"role":"user","content":"hi"}}""" + "\n")
        }

        assertEquals(listOf(id), ClaudeCode.conversations(rootfs, home).map { it.id })
        val loaded = ClaudeCode.loadConversation(rootfs, home, id)!!
        assertEquals(id, loaded.sessionId)
        assertEquals("/home/pagurus/agents/$id", loaded.cwd)

        assertTrue(ClaudeCode.renameConversation(rootfs, home, id, "Greeting"))
        assertEquals("Greeting", ClaudeCode.conversations(rootfs, home).single().title)

        assertFalse(ClaudeCode.isConversationId("../$id"))
        val workspace = File(rootfs, "home/pagurus/agents/$id").apply { mkdirs() }
        val sidecar = File(project, "$id/subagents/note").apply { parentFile!!.mkdirs(); writeText("sidecar") }
        ClaudeCode.deleteConversation(rootfs, home, id)
        assertFalse(workspace.exists())
        assertFalse(sidecar.exists())
        assertTrue(ClaudeCode.conversations(rootfs, home).isEmpty())
        assertNull(ClaudeCode.loadConversation(rootfs, home, id))
        assertFalse("an emptied project goes too", project.exists())
    }

    @Test
    fun `nothing of a conversation is deleted when a link on the way leads out of Linux`() {
        val rootfs = File(dir, "rootfs")
        val home = "/home/pagurus"
        val id = "22222222-2222-2222-2222-222222222222"
        val outside = File(dir, "outside")
        val kept = File(outside, "projects/${Transcripts.projectKey(home)}/$id.jsonl").apply { parentFile!!.mkdirs(); writeText("keep") }
        val draft = File(rootfs, "home/pagurus/agents/$id/draft.txt").apply { parentFile!!.mkdirs(); writeText("working copy") }
        Files.createSymbolicLink(File(rootfs, "home/pagurus/.claude").toPath(), outside.toPath())

        assertThrows(IOException::class.java) { ClaudeCode.deleteConversation(rootfs, home, id) }

        assertEquals("keep", kept.readText())
        assertEquals("working copy", draft.readText())
    }

    private class Conversation(dir: File) {
        val rootfs = File(dir, "rootfs")
        val home = "/home/pagurus"
        val id = "22222222-2222-2222-2222-222222222222"
        val inHome = File(rootfs, Transcripts.project(home))
        val inFolder = File(rootfs, Transcripts.project(home, ClaudeCode.conversationFolder(home, id)))
        val working = File(rootfs, "home/pagurus/agents/$id")
        val draft = File(working, "draft.txt").apply { parentFile!!.mkdirs(); writeText("working copy") }

        fun write(project: File) = File(project, "$id.jsonl").apply {
            parentFile!!.mkdirs()
            writeText("""{"type":"user","message":{"role":"user","content":"hi"}}""" + "\n")
            File(project, "$id/subagents").mkdirs()
        }

        fun link(at: File, target: String) {
            at.parentFile!!.mkdirs()
            Files.createSymbolicLink(at.toPath(), java.nio.file.Paths.get(target))
        }

        fun listed() = ClaudeCode.conversations(rootfs, home).map { it.id }
        fun delete() = ClaudeCode.deleteConversation(rootfs, home, id)
    }

    @Test
    fun `a working folder that is a link goes without what it leads to`() = with(Conversation(dir)) {
        write(inFolder)
        val elsewhere = File(rootfs, "srv/work").apply { parentFile!!.mkdirs() }
        assertTrue(working.renameTo(elsewhere))
        link(working, "/srv/work")

        delete()

        assertFalse(Files.isSymbolicLink(working.toPath()))
        assertEquals("working copy", File(elsewhere, "draft.txt").readText())
        assertTrue(listed().isEmpty())
    }

    @Test
    fun `nothing is deleted through a link in the home, and the link is named`() = with(Conversation(dir)) {
        val homeFolder = File(rootfs, home)
        for (way in listOf("agents", ".claude", ".claude/projects", ".claude/projects/${inFolder.name}")) {
            val transcripts = listOf(write(inFolder), write(inHome))
            val at = File(homeFolder, way)
            val elsewhere = File(rootfs, "srv/elsewhere").apply { parentFile!!.mkdirs() }
            assertTrue(at.renameTo(elsewhere))
            link(at, "/srv/elsewhere")
            assertEquals(setOf(id), listed().toSet())

            val error = assertThrows(IOException::class.java) { delete() }

            assertTrue(error.message!!, error.message!!.startsWith("~/$way is a link"))
            assertTrue(at.delete())
            assertTrue(elsewhere.renameTo(at))
            assertTrue(transcripts.all { it.isFile && File(it.parentFile, "$id/subagents").isDirectory })
            assertEquals("working copy", draft.readText())
        }
        delete()
        assertFalse(working.exists() || inFolder.exists())
    }

    @Test
    fun `another conversation with the same id stays, and can be deleted next`() = with(Conversation(dir)) {
        write(inFolder)
        val other = write(inHome).apply { appendText("other\n") }
        delete()
        assertFalse(working.exists() || inFolder.exists())
        assertTrue(other.readText().endsWith("other\n") && File(inHome, "$id/subagents").isDirectory)
        assertEquals(listOf(id), listed())
        delete()
        assertFalse(inHome.exists())
    }

    @Test
    fun `a link in the home's project does not matter to a conversation in its own`() = with(Conversation(dir)) {
        write(inFolder)
        link(inHome, "/srv/elsewhere")
        delete()
        assertFalse(working.exists() || inFolder.exists())
        assertTrue(Files.isSymbolicLink(inHome.toPath()))

        draft.parentFile!!.mkdirs()
        draft.writeText("working copy")
        assertThrows(IOException::class.java) { delete() }
        assertEquals("working copy", draft.readText())
    }

    @Test
    fun `conversations are listed when the home's project cannot be opened`() = with(Conversation(dir)) {
        write(inFolder)
        val locked = File(rootfs, "srv/locked").apply { assertTrue(File(this, "project").mkdirs()) }
        link(inHome, "/srv/locked/project")
        assertTrue(locked.setExecutable(false, false))
        try {
            // Root may open it anyway.
            assumeFalse(File(locked, "project").exists())
            assertEquals(listOf(id), listed())
        } finally {
            locked.setExecutable(true)
        }
    }

    @Test
    fun `a transcript that is a link stops the deletion, wherever it leads`() = with(Conversation(dir)) {
        val outside = File(dir, "outside.jsonl").apply { writeText("keep") }
        val other = File(inHome, "33333333-3333-3333-3333-333333333333.jsonl")
        write(inHome)
        other.writeText("another conversation")
        for (target in listOf("missing", outside.path, "/home", "../${inHome.name}/${other.name}")) {
            val transcript = File(inFolder, "$id.jsonl")
            link(transcript, target)
            assertThrows(IOException::class.java) { delete() }
            assertEquals("working copy", draft.readText())
            assertTrue(File(inHome, "$id/subagents").isDirectory)
            assertTrue(transcript.delete())
        }
        delete()
        assertFalse(working.exists())
        assertEquals(listOf(other.name), inHome.list()!!.toList())
        assertEquals("keep", outside.readText())
    }

    @Test
    fun `a transcript with other hard links goes without them`() = with(Conversation(dir)) {
        val file = File(rootfs, ".l2s/.l2s.name0001.0002").apply { parentFile!!.mkdirs(); writeText("shared") }
        link(File(rootfs, ".l2s/.l2s.name0001"), ".l2s.name0001.0002")
        link(File(inFolder, "$id.jsonl"), File(rootfs, ".l2s/.l2s.name0001").path)
        delete()
        assertFalse(working.exists() || inFolder.exists())
        assertEquals("shared", file.readText())
    }

    @Test
    fun `a home that is a link itself is no reason to refuse`() = with(Conversation(dir)) {
        write(inFolder)
        assertTrue(File(rootfs, home).renameTo(File(rootfs, "srv")))
        link(File(rootfs, home), "/srv")
        delete()
        assertFalse(File(rootfs, "srv/agents/$id").exists())
        assertTrue(listed().isEmpty())
    }
}
