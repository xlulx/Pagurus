package io.github.xlulx.pagurus.agent

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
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
    fun `a conversation found through links in Linux is deleted there too`() {
        val rootfs = File(dir, "rootfs")
        val home = "/home/pagurus"
        val id = "22222222-2222-2222-2222-222222222222"
        val claude = File(rootfs, "srv/claude")
        val project = File(claude, "projects/${Transcripts.projectKey(ClaudeCode.conversationFolder(home, id))}").apply { mkdirs() }
        File(project, "$id.jsonl").writeText("""{"type":"user","message":{"role":"user","content":"hi"}}""" + "\n")
        File(project, "$id/subagents").mkdirs()
        val draft = File(rootfs, "srv/agents/$id/draft.txt").apply { parentFile!!.mkdirs(); writeText("working copy") }
        File(rootfs, "home/pagurus").mkdirs()
        Files.createSymbolicLink(File(rootfs, "home/pagurus/.claude").toPath(), java.nio.file.Paths.get("/srv/claude"))
        Files.createSymbolicLink(File(rootfs, "home/pagurus/agents").toPath(), java.nio.file.Paths.get("/srv/agents"))
        assertEquals(listOf(id), ClaudeCode.conversations(rootfs, home).map { it.id })

        ClaudeCode.deleteConversation(rootfs, home, id)

        assertTrue(ClaudeCode.conversations(rootfs, home).isEmpty())
        assertFalse(draft.parentFile!!.exists())
        assertFalse(project.exists())
        assertTrue(Files.isSymbolicLink(File(rootfs, "home/pagurus/.claude").toPath()))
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
    fun `a folder a project link leads to stays, and so does a project with others in it`() = with(Conversation(dir)) {
        val shared = File(rootfs, "srv/shared")
        write(shared)
        link(inFolder, "/srv/shared")
        write(inHome)
        File(inHome, "other").writeText("kept")

        delete()

        assertTrue(listed().isEmpty())
        assertFalse(working.exists())
        assertEquals(0, shared.list()!!.size)
        assertTrue(Files.isSymbolicLink(inFolder.toPath()))
        assertEquals(listOf("other"), inHome.list()!!.toList())
    }

    @Test
    fun `nothing is deleted when a transcript is a link that leads to no file in Linux`() = with(Conversation(dir)) {
        val outside = File(dir, "outside.jsonl").apply { writeText("keep") }
        write(inHome)
        for (target in listOf("missing", outside.path, "/home")) {
            val broken = File(inFolder, "$id.jsonl")
            link(broken, target)
            assertThrows(IOException::class.java) { delete() }
            assertEquals("working copy", draft.readText())
            assertTrue(File(inHome, "$id/subagents").isDirectory)
            assertTrue(Files.isSymbolicLink(broken.toPath()))
            assertEquals(listOf(id), listed())
            broken.delete()
        }
        assertEquals("keep", outside.readText())
        delete()
        assertTrue(listed().isEmpty())
    }

    @Test
    fun `a transcript inside the conversation's own folder goes with it`() = with(Conversation(dir)) {
        write(File(working, "history"))
        link(inFolder, "/home/pagurus/agents/$id/history")
        // The same folder by another way.
        link(inHome, "../../agents/$id/history")
        assertTrue(id in listed())

        delete()

        assertFalse(working.exists())
        assertTrue(listed().isEmpty())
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
    fun `the file a transcript leads to goes too, but not one with other names`() = with(Conversation(dir)) {
        val elsewhere = write(File(rootfs, "srv/history"))
        link(File(inFolder, "$id.jsonl"), "/srv/history/$id.jsonl")
        // The same file by both ways.
        link(File(inHome, "$id.jsonl"), "/srv/history/$id.jsonl")
        delete()
        assertFalse(elsewhere.exists())
        assertTrue(listed().isEmpty())
        assertFalse(inFolder.exists() || inHome.exists())

        val shared = File(rootfs, ".l2s/.l2s.name0001.0002").apply { parentFile!!.mkdirs(); writeText("shared") }
        link(File(rootfs, ".l2s/.l2s.name0001"), ".l2s.name0001.0002")
        link(File(inFolder, "$id.jsonl"), "/.l2s/.l2s.name0001")
        delete()
        assertFalse(inFolder.exists())
        assertEquals("shared", shared.readText())
    }

    @Test
    fun `a project another project's link leads to stays`() = with(Conversation(dir)) {
        write(inHome)
        link(inFolder, inHome.name)
        delete()
        assertTrue(listed().isEmpty())
        assertEquals(0, inHome.list()!!.size)
        assertTrue(inFolder.isDirectory)
    }
}
