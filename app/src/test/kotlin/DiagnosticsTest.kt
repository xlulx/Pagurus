package io.github.xlulx.pagurus

import io.github.xlulx.pagurus.agent.AgentStatus
import io.github.xlulx.pagurus.runtime.LinuxEnvironment
import io.github.xlulx.pagurus.ui.Diagnostics
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.time.LocalDate

@RunWith(RobolectricTestRunner::class)
class DiagnosticsTest {
    @Test
    fun `without Linux the file still has every section`() {
        val context = RuntimeEnvironment.getApplication()
        val text = Diagnostics.collect(context, LinuxEnvironment(context), AgentStatus(false))

        for (title in listOf("Pagurus", "Device", "Linux", "Self-test", "Agent", "CPU", "App log")) {
            assertTrue(title, text.contains("## $title"))
        }
        assertTrue(text.contains("## Linux\nnot installed\n"))
        assertTrue(text.contains("not run: Linux is not installed"))
    }

    @Test
    fun `sections with a title each, ending in one newline`() {
        val text = Diagnostics.render(
            listOf(Diagnostics.Section("Pagurus", listOf("version: 1.0")), Diagnostics.Section("Agent", listOf("not installed"))),
        )
        assertEquals("## Pagurus\nversion: 1.0\n\n## Agent\nnot installed\n", text)
    }

    @Test
    fun `the agent's lines say whether it is signed in, not how or as whom`() {
        val lines = Diagnostics.agentLines(AgentStatus(true, "2.1.333 (Claude Code)", signedIn = true, authMethod = "claude.ai"))

        assertEquals(listOf("version: 2.1.333 (Claude Code)", "signed in: true"), lines)
        assertFalse(lines.any { "claude.ai" in it })
        assertEquals(listOf("not installed"), Diagnostics.agentLines(AgentStatus(false)))
        assertEquals(listOf("not checked"), Diagnostics.agentLines(null))
    }

    @Test
    fun `tail keeps the last lines`() {
        assertEquals(listOf("3", "4"), Diagnostics.tail("1\n2\n3\n4\n", 2))
        assertEquals(listOf("only"), Diagnostics.tail("only", 5))
    }

    @Test
    fun `files are named by date`() {
        assertEquals("pagurus-diagnostics-2026-12-09.txt", Diagnostics.fileName(LocalDate.of(2026, 12, 9)))
    }
}
