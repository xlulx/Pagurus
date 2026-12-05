package io.github.xlulx.pagurus.agent

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ToolSummaryTest {
    private fun json(vararg pairs: Pair<String, Any>) = JSONObject().apply { pairs.forEach { (k, v) -> put(k, v) } }

    @Test
    fun targets() {
        assertEquals("npm test", ToolSummary.target("Bash", json("command" to "npm test", "description" to "Run tests")))
        assertEquals("cd app …", ToolSummary.target("Bash", json("command" to "cd app\nnpm test")))
        assertEquals("/root/project/notes.txt", ToolSummary.target("Read", json("file_path" to "/root/project/notes.txt")))
        assertEquals("**/*.kt", ToolSummary.target("Glob", json("pattern" to "**/*.kt")))
        assertEquals("https://example.com", ToolSummary.target("WebFetch", json("url" to "https://example.com", "prompt" to "x")))
        // An unknown tool shows a known kind of target if it has one.
        assertEquals("/x", ToolSummary.target("mcp__fs__read", json("file_path" to "/x")))
        assertNull(ToolSummary.target("mcp__thing", json("a" to 1)))
        assertNull(ToolSummary.target("Bash", null))
    }

    @Test
    fun `the device shell shows its command`() {
        val name = AppTools.qualifiedName("adb_shell")
        assertEquals("Device shell", ToolSummary.title(name))
        assertEquals("Bash", ToolSummary.title("Bash"))
        assertEquals("pm list packages", ToolSummary.target(name, json("command" to "pm list packages")))
        assertEquals(
            listOf(DetailLine("package:android", DetailLine.Kind.PLAIN)),
            ToolSummary.details(name, json("command" to "pm list packages"), "package:android"),
        )
    }

    @Test
    fun `the recorded tools`() {
        val read = Fixtures.events("read-file").filterIsInstance<AgentEvent.AssistantMessage>().flatMap { it.blocks }.filterIsInstance<Block.ToolUse>().single()
        assertEquals("/root/project/notes.txt", ToolSummary.target(read.name, read.input))
        val output = Fixtures.events("read-file").filterIsInstance<AgentEvent.ToolResult>().single().output
        assertEquals("1\tpagurus is a hermit crab", ToolSummary.details(read.name, read.input, output).first().text)
    }

    @Test
    fun `an edit is a diff`() {
        val lines = ToolSummary.details("Edit", json("file_path" to "a.js", "old_string" to "return a - b", "new_string" to "return a + b"), "The file a.js has been updated.")
        assertEquals(listOf(DetailLine("- return a - b", DetailLine.Kind.REMOVED), DetailLine("+ return a + b", DetailLine.Kind.ADDED)), lines)
        val multi = ToolSummary.details(
            "MultiEdit",
            json("edits" to JSONArray().put(json("old_string" to "a", "new_string" to "b")).put(json("old_string" to "c", "new_string" to "d"))),
            null,
        )
        assertEquals(listOf("- a", "+ b", "", "- c", "+ d"), multi.map { it.text })
        // A failed edit has nothing to diff; its error shows instead.
        assertEquals(listOf("String to replace not found"), ToolSummary.details("Edit", null, "String to replace not found").map { it.text })
    }

    @Test
    fun `a command shows its output, and its text when it has several lines`() {
        assertEquals(listOf("ok"), ToolSummary.details("Bash", json("command" to "echo ok"), "ok").map { it.text })
        val lines = ToolSummary.details("Bash", json("command" to "cd a\nls"), "x")
        assertEquals(listOf("$ cd a", "$ ls", "x"), lines.map { it.text })
        assertEquals(DetailLine.Kind.COMMAND, lines[0].kind)
    }

    @Test
    fun `long output is cut`() {
        val output = (1..1000).joinToString("\n")
        val lines = ToolSummary.details("Bash", json("command" to "seq 1000"), output)
        assertEquals(ToolSummary.MAX_LINES + 1, lines.size)
        assertEquals("… 600 more lines", lines.last().text)
    }
}
