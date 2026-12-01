package io.github.xlulx.pagurus.agent

import java.io.File

/**
 * Sessions recorded from Claude Code 2.1.333 (Haiku) in
 * src/test/resources/stream-json: NAME.in.jsonl is what was written to its
 * stdin, NAME.out.jsonl what it printed, NAME.transcript.jsonl the
 * conversation as Claude Code saved it (only user, assistant and title lines,
 * with the fields the app reads). Paths were rewritten to /root/project and
 * environment-specific lists in the init message trimmed.
 */
object Fixtures {
    fun file(name: String): File {
        val url = javaClass.classLoader!!.getResource("stream-json/$name") ?: error("no fixture $name")
        return File(url.toURI())
    }

    fun output(name: String): List<String> = file("$name.out.jsonl").readLines().filter { it.isNotBlank() }

    fun input(name: String): List<String> = file("$name.in.jsonl").readLines().filter { it.isNotBlank() }

    fun events(name: String): List<AgentEvent> = output(name).map(AgentEvent::parse)

    /** Replays [name]: the user's messages as the app adds them, then Claude Code's events. */
    fun replay(name: String, allow: Boolean = true): ChatState {
        var state = ChatState()
        val messages = input(name).map { org.json.JSONObject(it) }.filter { it.getString("type") == "user" }
        var sent = 0
        fun sendNext() {
            val text = messages[sent++].getJSONObject("message").getJSONArray("content").getJSONObject(0).getString("text")
            state = state.userSent(text)
        }
        sendNext()
        for (event in events(name)) {
            state = state.reduce(event)
            if (event is AgentEvent.PermissionRequest) state = state.permissionAnswered(event.requestId, allow)
            if (event is AgentEvent.TurnEnded && sent < messages.size) sendNext()
        }
        return state
    }
}
