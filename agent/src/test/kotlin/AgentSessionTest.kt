package io.github.xlulx.pagurus.agent

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Runs AgentSession against a script that prints a recorded session. */
class AgentSessionTest {
    /** Prints [fixture] after reading [linesIn] lines of stdin into [received]. */
    private fun shell(fixture: String, linesIn: Int, received: File, exit: Int = 0) = GuestShell { command ->
        assertEquals(ClaudeCode.chatCommand(ChatOptions()), command)
        val script = buildString {
            repeat(linesIn) { append("IFS= read -r line; printf '%s\\n' \"\$line\" >> '${received.path}'; ") }
            append("cat '${Fixtures.file("$fixture.out.jsonl").path}'; exit $exit")
        }
        ProcessBuilder("sh", "-c", script).redirectErrorStream(true).start()
    }

    @Test
    fun `a session reads events and writes answers`() {
        val received = File.createTempFile("agent-in", ".jsonl")
        try {
            val events = CopyOnWriteArrayList<AgentEvent>()
            val exited = CountDownLatch(1)
            val session = AgentSession.start(shell("bash-allowed", 2, received), ChatOptions()) {
                events += it
                if (it is AgentEvent.Exited) exited.countDown()
            }
            session.send("hi")
            val request = Fixtures.events("bash-allowed").filterIsInstance<AgentEvent.PermissionRequest>().single()
            session.allow(request)
            assertTrue(exited.await(10, TimeUnit.SECONDS))

            assertEquals(Fixtures.events("bash-allowed").map { it.toString() }, events.dropLast(1).map { it.toString() })
            assertEquals(AgentEvent.Exited(0, emptyList()), events.last())
            val written = received.readLines().map(::JSONObject)
            assertEquals("hi", written[0].getJSONObject("message").getJSONArray("content").getJSONObject(0).getString("text"))
            assertEquals("allow", written[1].getJSONObject("response").getJSONObject("response").getString("behavior"))
        } finally {
            received.delete()
        }
    }

    @Test
    fun `an exit keeps what Claude Code printed`() {
        val events = CopyOnWriteArrayList<AgentEvent>()
        val shell = GuestShell { ProcessBuilder("sh", "-c", "echo 'Error: something broke'; exit 3").start() }
        val session = AgentSession.start(shell, ChatOptions()) { events += it }
        session.awaitExit(10_000)
        assertEquals(AgentEvent.Exited(3, listOf("Error: something broke")), events.last())
    }

    @Test
    fun `close ends a session that waits for input`() {
        val events = CopyOnWriteArrayList<AgentEvent>()
        val shell = GuestShell { ProcessBuilder("sh", "-c", "cat > /dev/null").start() }
        val session = AgentSession.start(shell, ChatOptions()) { events += it }
        session.close()
        session.awaitExit(10_000)
        assertEquals(AgentEvent.Exited(0, emptyList()), events.single())
    }
}
