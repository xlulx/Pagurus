package io.github.xlulx.pagurus.agent

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

class AppToolTest {
    private class Shell : AppTool {
        val calls = CopyOnWriteArrayList<JSONObject>()
        override val name = "adb_shell"
        override val description = "Runs a shell command on this Android device as the shell user."
        override val inputSchema = JSONObject("""{"type":"object","properties":{"command":{"type":"string"}},"required":["command"]}""")

        override fun call(arguments: JSONObject): AppToolResult {
            calls += arguments
            return AppToolResult("package:com.example.one\npackage:com.example.two\n")
        }
    }

    @Test
    fun `the server answers Claude Code as the recording did`() {
        val server = AppToolServer(listOf(Shell()))
        val requests = Fixtures.events("app-tool").filterIsInstance<AgentEvent.McpMessage>()
        assertEquals(
            listOf("initialize", "notifications/initialized", "tools/list", "tools/call"),
            requests.map { it.message.optString("method") },
        )
        assertTrue(requests.all { it.server == AppTools.SERVER })
        val recorded = Fixtures.input("app-tool").map(::JSONObject)
            .filter { it.optString("type") == "control_response" }
            .associate { it.getJSONObject("response").getString("request_id") to it.getJSONObject("response").getJSONObject("response") }

        for (request in requests) {
            val call = server.toolCall(request.message)
            val reply = if (call != null) {
                assertEquals("pm list packages -3", call.second.getString("command"))
                server.result(request.message, call.first!!.call(call.second))
            } else {
                server.answer(request.message)
            }
            val expected = recorded.getValue(request.requestId).getJSONObject("mcp_response")
            assertEquals(expected.toString(), JSONObject(AgentInput.mcpResponse(request.requestId, reply))
                .getJSONObject("response").getJSONObject("response").getJSONObject("mcp_response").toString())
        }
        assertEquals("toolu_01", AppToolServer.toolUseId(requests.last().message)!!.take(8))
    }

    @Test
    fun `unknown methods and tools are refused`() {
        val server = AppToolServer(listOf(Shell()))
        val unknown = server.answer(JSONObject("""{"jsonrpc":"2.0","id":7,"method":"resources/list"}"""))
        assertEquals(-32601, unknown.getJSONObject("error").getInt("code"))
        val call = server.toolCall(JSONObject("""{"jsonrpc":"2.0","id":8,"method":"tools/call","params":{"name":"rm","arguments":{}}}"""))!!
        assertEquals(null, call.first)
    }

    @Test
    fun `the command allows the tools and starts with initialize`() {
        val options = ChatOptions(appTools = listOf(Shell()))
        val command = ClaudeCode.chatCommand(options)
        val settings = JSONObject(command[command.indexOf("--settings") + 1])
        assertEquals("mcp__pagurus__adb_shell", settings.getJSONObject("permissions").getJSONArray("allow").getString(0))
        assertTrue(settings.getBoolean("showThinkingSummaries"))
        assertFalse(ClaudeCode.chatCommand(ChatOptions()).any { it.contains("permissions") })
    }

    /** Reads initialize, prints one tools/call request, reads the answer, exits. */
    private fun shell(received: File) = GuestShell {
        val call = Fixtures.output("app-tool").first { it.contains("\"tools/call\"") }.replace("'", "'\\''")
        ProcessBuilder(
            "sh", "-c",
            "IFS= read -r line; printf '%s\\n' \"\$line\" >> '${received.path}'; printf '%s\\n' '$call'; " +
                "IFS= read -r line; printf '%s\\n' \"\$line\" >> '${received.path}'",
        ).start()
    }

    private fun run(options: ChatOptions, answer: (AgentConnection, AgentEvent.PermissionRequest) -> Unit): Pair<List<AgentEvent>, List<JSONObject>> {
        val received = File.createTempFile("agent-in", ".jsonl")
        try {
            val events = CopyOnWriteArrayList<AgentEvent>()
            lateinit var session: AgentConnection
            val started = java.util.concurrent.CountDownLatch(1)
            session = AgentSession.start(shell(received), options) { event ->
                events += event
                if (event is AgentEvent.PermissionRequest) {
                    started.await(5, TimeUnit.SECONDS)
                    answer(session, event)
                }
            }
            started.countDown()
            session.awaitExit(10_000)
            return events to received.readLines().map(::JSONObject)
        } finally {
            received.delete()
        }
    }

    private fun toolResult(written: List<JSONObject>): JSONObject =
        written[1].getJSONObject("response").getJSONObject("response").getJSONObject("mcp_response").getJSONObject("result")

    @Test
    fun `each call waits for the user`() {
        val tool = Shell()
        val (events, written) = run(ChatOptions(appTools = listOf(tool))) { session, request -> session.allow(request) }
        val request = events.filterIsInstance<AgentEvent.PermissionRequest>().single()
        assertEquals("mcp__pagurus__adb_shell", request.toolName)
        assertEquals("pm list packages -3", request.input.getString("command"))
        assertEquals("initialize", written[0].getJSONObject("request").getString("subtype"))
        assertEquals(listOf("pagurus"), written[0].getJSONObject("request").getJSONArray("sdkMcpServers").getString(0).let(::listOf))
        assertEquals(1, tool.calls.size)
        assertFalse(toolResult(written).getBoolean("isError"))
    }

    @Test
    fun `a denied call does not run`() {
        val tool = Shell()
        val (_, written) = run(ChatOptions(appTools = listOf(tool))) { session, request -> session.deny(request, "not now") }
        assertEquals(0, tool.calls.size)
        val result = toolResult(written)
        assertTrue(result.getBoolean("isError"))
        assertEquals("${AgentInput.DENIED} not now", result.getJSONArray("content").getJSONObject(0).getString("text"))
    }

    @Test
    fun `accept everything runs without asking`() {
        val tool = Shell()
        val options = ChatOptions(appTools = listOf(tool), permissionMode = PermissionMode.BYPASS, bypassAllowed = true)
        val (events, written) = run(options) { _, _ -> error("asked") }
        assertTrue(events.none { it is AgentEvent.PermissionRequest })
        assertEquals(1, tool.calls.size)
        assertFalse(toolResult(written).getBoolean("isError"))
    }
}
