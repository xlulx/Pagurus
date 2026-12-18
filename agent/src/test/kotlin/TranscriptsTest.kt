package io.github.xlulx.pagurus.agent

import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class TranscriptsTest {
    private val dir: File = Files.createTempDirectory("transcripts").toFile()

    @After
    fun cleanUp() {
        dir.deleteRecursively()
    }

    private fun install(name: String, extraLines: List<String> = emptyList()): String {
        val lines = Fixtures.file("$name.transcript.jsonl").readLines().filter { it.isNotBlank() }
        val id = JSONObject(lines.first()).getString("sessionId")
        File(dir, "$id.jsonl").writeText((lines + extraLines).joinToString("\n", postfix = "\n"))
        return id
    }

    /** Keys differ between the two ways of building it. */
    private fun shown(state: ChatState): List<String> = state.topLevel.map {
        when (it) {
            is ChatItem.UserMessage -> "user: ${it.text}"
            is ChatItem.AssistantText -> "assistant: ${it.text}"
            is ChatItem.Thinking -> "thinking: ${it.text}"
            is ChatItem.ToolCall -> "tool: ${it.name} ${it.input} ${it.state} ${it.output}"
            is ChatItem.Notice -> "notice: ${it.text} ${it.isError}"
        }
    }

    @Test
    fun `a transcript reads back as the chat that was shown live`() {
        for (name in listOf("hello", "read-file", "bash-allowed", "bash-denied", "two-turns", "interrupt", "tasks")) {
            val id = install(name)
            val live = Fixtures.replay(name, allow = name != "bash-denied")
            val loaded = Transcripts.load(dir, id)!!
            assertEquals(name, shown(live), shown(loaded))
            assertEquals(id, loaded.sessionId)
            assertFalse(loaded.running)
            assertFalse(loaded.working)
            assertEquals("claude-haiku-5-5", loaded.model)
            assertEquals("medium", loaded.effort)
            assertEquals(PermissionMode.MANUAL, loaded.permissionMode)
        }
    }

    @Test
    fun `the task list reads back from the transcript`() {
        val loaded = Transcripts.load(dir, install("tasks"))!!
        assertEquals(listOf("Read", "Fix", "Test"), loaded.tasks.map { it.subject })
        assertTrue(loaded.tasks.all { it.status == TaskStatus.COMPLETED })
    }

    @Test
    fun `a denied tool reads back as denied`() {
        val loaded = Transcripts.load(dir, install("bash-denied"))!!
        assertEquals(ToolState.DENIED, loaded.items.filterIsInstance<ChatItem.ToolCall>().single().state)
    }

    @Test
    fun `the list holds each conversation, most recent first, titled by its first message`() {
        val older = install("two-turns")
        val newer = install("hello")
        File(dir, "$older.jsonl").setLastModified(1_000_000)
        File(dir, "$newer.jsonl").setLastModified(2_000_000)
        File(dir, "notes.txt").writeText("not a transcript")
        File(dir, "00000000-0000-0000-0000-000000000000.jsonl").writeText("{\"type\":\"queue-operation\"}\n")

        assertEquals(
            listOf(
                SessionSummary(newer, "Reply with exactly the word: hello", 2_000_000),
                SessionSummary(older, "Remember the number 7. Reply with: ok", 1_000_000),
            ),
            Transcripts.list(dir),
        )
    }

    @Test
    fun `a first message of nameless attachments is titled by its text, and spoils no other conversation`() {
        val message = "Attached files:\n/"
        val line = JSONObject().put("type", "user").put("uuid", "1")
            .put("message", JSONObject().put("role", "user").put("content", message)).toString()
        File(dir, "11111111-1111-1111-1111-111111111111.jsonl").writeText(line + "\n")
        install("hello")
        assertEquals(
            listOf("Attached files:", "Reply with exactly the word: hello"),
            Transcripts.list(dir).map { it.title }.sorted(),
        )
    }

    @Test(timeout = 20_000)
    fun `a long conversation shows its last lines, with the mode set before them`() {
        val total = 100_000
        fun user(i: Int) = JSONObject().put("type", "user").put("uuid", "$i")
            .put("message", JSONObject().put("role", "user").put("content", "message $i")).toString()
        val lines = sequence {
            yield(JSONObject(user(-1)).put("permissionMode", "plan").toString())
            for (i in 0 until total) yield(user(i))
        }
        val shown = shown(Transcripts.read(lines, "long"))
        assertEquals("notice: ${Transcripts.EARLIER_NOT_SHOWN} false", shown.first())
        assertEquals(Transcripts.MAX_LINES + 1, shown.size)
        assertEquals("user: message ${total - Transcripts.MAX_LINES}", shown[1])
        assertEquals("user: message ${total - 1}", shown.last())
        assertEquals(PermissionMode.PLAN, Transcripts.read(lines, "long").permissionMode)
    }

    @Test
    fun `tasks made before the lines shown are kept, and updated after them`() {
        val lines = Fixtures.file("tasks.transcript.jsonl").readLines().filter { it.isNotBlank() }
        val whole = Transcripts.read(lines.asSequence(), "tasks")
        assertTrue(whole.tasks.isNotEmpty())
        val created = lines.indexOfLast { it.contains("created") } + 1
        val filler = List(Transcripts.MAX_LINES) {
            JSONObject().put("type", "system").put("uuid", "f$it").toString()
        }
        val cut = Transcripts.read((lines.take(created) + filler + lines.drop(created)).asSequence(), "tasks")
        assertEquals("notice: ${Transcripts.EARLIER_NOT_SHOWN} false", shown(cut).first())
        assertEquals(whole.tasks, cut.tasks)
    }

    @Test
    fun `a title set by the user wins over one Claude Code made`() {
        val id = install("hello", listOf("""{"type":"ai-title","aiTitle":"Saying hello","sessionId":"x"}"""))
        assertEquals("Saying hello", Transcripts.list(dir).single().title)
        File(dir, "$id.jsonl").appendText("""{"type":"custom-title","customTitle":"My title","sessionId":"x"}""" + "\n")
        assertEquals("My title", Transcripts.list(dir).single().title)
    }

    @Test
    fun `commands, their output and meta lines are not shown as the user's messages`() {
        val lines = listOf(
            """{"type":"user","message":{"role":"user","content":"Fix the build\nthen run tests"},"uuid":"1"}""",
            """{"type":"user","isMeta":true,"message":{"role":"user","content":"<local-command-caveat>Caveat</local-command-caveat>"},"uuid":"2"}""",
            """{"type":"user","message":{"role":"user","content":"<command-name>/model</command-name>\n<command-args>haiku</command-args>"},"uuid":"3"}""",
            """{"type":"user","message":{"role":"user","content":"<local-command-stdout>Set model to haiku</local-command-stdout>"},"uuid":"4"}""",
            """{"type":"user","isSidechain":true,"message":{"role":"user","content":"a subagent's task"},"uuid":"5"}""",
            "not json",
        )
        val state = Transcripts.read(lines.asSequence(), "abc")
        assertEquals(listOf("user: Fix the build\nthen run tests", "notice: Set model to haiku false"), shown(state))
        File(dir, "11111111-1111-1111-1111-111111111111.jsonl").writeText(lines.joinToString("\n"))
        assertEquals("Fix the build", Transcripts.list(dir).single().title)
    }

    @Test
    fun `a rename is a custom title at the end of the transcript`() {
        val id = install("hello")
        File(dir, "$id.jsonl").writeText(File(dir, "$id.jsonl").readText().trimEnd())
        assertTrue(Transcripts.rename(dir, id, "  Saying\n hello  "))
        assertEquals("Saying hello", Transcripts.list(dir).single().title)
        val last = org.json.JSONObject(File(dir, "$id.jsonl").readLines().last())
        assertEquals("custom-title", last.getString("type"))
        assertEquals(id, last.getString("sessionId"))
        assertEquals("hello", (Transcripts.load(dir, id)!!.items.last() as ChatItem.AssistantText).text)
        assertTrue(Transcripts.rename(dir, id, "Again"))
        assertEquals("Again", Transcripts.list(dir).single().title)
        assertFalse(Transcripts.rename(dir, id, "   "))
        assertFalse(Transcripts.rename(dir, "33333333-3333-3333-3333-333333333333", "x"))
    }

    @Test
    fun `only session files in the directory can be loaded`() {
        install("hello")
        assertNull(Transcripts.load(dir, "../hello"))
        assertNull(Transcripts.load(dir, "22222222-2222-2222-2222-222222222222"))
        assertTrue(Transcripts.list(File(dir, "missing")).isEmpty())
    }

    @Test
    fun `directory of the chat's working directory`() {
        assertEquals("-root", Transcripts.projectKey("/root"))
        assertEquals("-root-my-app", Transcripts.projectKey("/root/my_app"))
        assertEquals(File("/data/rootfs/root/.claude/projects/-root"), Transcripts.directory(File("/data/rootfs"), "/root"))
        assertEquals(
            File("/data/rootfs/home/pagurus/.claude/projects/-home-pagurus"),
            Transcripts.directory(File("/data/rootfs"), "/home/pagurus"),
        )
    }

    @Test
    fun `conversations in their own folders are found, listed and run there again`() {
        val rootfs = File(dir, "rootfs")
        val home = "/home/pagurus"
        val inHome = "11111111-1111-1111-1111-111111111111"
        val inFolder = "22222222-2222-2222-2222-222222222222"
        val other = "33333333-3333-3333-3333-333333333333"
        val user = """{"type":"user","message":{"role":"user","content":"hi"}}"""
        val homeProject = Transcripts.directory(rootfs, home)
        val folderProject = Transcripts.directory(rootfs, home, Transcripts.folder(home, inFolder))
        File(homeProject, "$inHome.jsonl").apply { parentFile!!.mkdirs(); writeText(user + "\n"); setLastModified(1_000_000) }
        File(folderProject, "$inFolder.jsonl").apply { parentFile!!.mkdirs(); writeText(user + "\n"); setLastModified(2_000_000) }
        // Claude Code run by hand in a conversation's folder: not one of the app's conversations.
        File(folderProject, "$other.jsonl").writeText(user + "\n")

        assertEquals(File(rootfs, "home/pagurus/.claude/projects/-home-pagurus-agents-$inFolder"), folderProject)
        assertEquals(listOf(inFolder, inHome), Transcripts.listAll(rootfs, home).map { it.id })
        assertEquals(folderProject, Transcripts.directoryOf(rootfs, home, inFolder))
        assertEquals(homeProject, Transcripts.directoryOf(rootfs, home, inHome))
        assertNull(Transcripts.directoryOf(rootfs, home, other))
        assertEquals("/home/pagurus/agents/$inFolder", Transcripts.cwdOf(rootfs, home, inFolder))
        assertEquals(home, Transcripts.cwdOf(rootfs, home, inHome))
        assertTrue(Transcripts.isSessionId(inHome))
        assertFalse(Transcripts.isSessionId("../../../../etc/passwd-is-36-chars-x"))
        assertTrue(Transcripts.listAll(File(dir, "none"), home).isEmpty())
    }

    @Test
    fun `a conversation that began with only files is named after them`() {
        val id = "44444444-4444-4444-4444-444444444444"
        val text = Attachments.message("", listOf("/home/pagurus/agents/$id/attachments/a.png", "/home/pagurus/agents/$id/attachments/b.txt"))
        val line = JSONObject().put("type", "user").put("message", JSONObject().put("role", "user").put("content", text))
        File(dir, "$id.jsonl").writeText("$line\n")
        assertEquals("a.png, b.txt", Transcripts.list(dir).single().title)
    }
}
