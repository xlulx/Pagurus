package io.github.xlulx.pagurus.agent

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.File

/** A past conversation that can be opened again and continued with `--resume`. */
data class SessionSummary(
    val id: String,
    /** Its title, or the start of its first message. */
    val title: String,
    /** When it was last written to, in milliseconds since the epoch. */
    val lastActivity: Long,
)

/**
 * Past conversations, read from the transcripts Claude Code keeps itself in
 * `~/.claude/projects/<working directory>/<session id>.jsonl`. The app keeps
 * no copy of its own.
 *
 * The format was recorded from Claude Code 2.1 (the `*.transcript.jsonl`
 * test fixtures). Its user and assistant lines carry the same messages as
 * the stream-json output, which [AgentEvent] reads. It is not a documented
 * interface either, so reading is lenient: lines that cannot be read are
 * skipped. Lines are read in file order; after a rewind in Claude Code's own
 * interface, the abandoned messages show too.
 */
object Transcripts {
    /** Where the transcripts of conversations started in [cwd] are, under the guest's [rootfs]. */
    fun directory(rootfs: File, cwd: String = GUEST_CWD): File =
        File(rootfs, "root/.claude/projects/${projectKey(cwd)}")

    /** Claude Code's name for a working directory: every character but letters and digits becomes '-'. */
    fun projectKey(cwd: String): String = cwd.replace(NOT_ALPHANUMERIC, "-")

    /** The conversations in [directory], most recent first. Conversations without a message are left out. */
    fun list(directory: File): List<SessionSummary> {
        val files = directory.listFiles { file -> file.isFile && SESSION_FILE.matches(file.name) } ?: return emptyList()
        return files.mapNotNull(::summary).sortedByDescending { it.lastActivity }
    }

    /** The conversation in [file], or null when it has no message from the user. */
    fun summary(file: File): SessionSummary? {
        var customTitle: String? = null
        var aiTitle: String? = null
        var firstMessage: String? = null
        try {
            file.useLines { lines ->
                for (line in lines) {
                    // Checked as text first: transcripts can be large, and most lines are neither.
                    when {
                        line.contains("\"custom-title\"") -> line.json()?.takeIf { it.optString("type") == "custom-title" }
                            ?.optStringOrNull("customTitle")?.let { customTitle = it }
                        line.contains("\"ai-title\"") -> line.json()?.takeIf { it.optString("type") == "ai-title" }
                            ?.optStringOrNull("aiTitle")?.let { aiTitle = it }
                        firstMessage == null && line.contains("\"user\"") -> firstMessage = line.json()?.let(::userPrompt)
                    }
                }
            }
        } catch (e: java.io.IOException) {
            return null
        }
        val message = firstMessage ?: return null
        val title = customTitle ?: aiTitle ?: message.lineSequence().first { it.isNotBlank() }.trim()
        return SessionSummary(file.name.removeSuffix(".jsonl"), title.take(MAX_TITLE), file.lastModified())
    }

    /** Reads the conversation [id] in [directory] back into a chat, or null when there is none. */
    fun load(directory: File, id: String): ChatState? {
        if (!SESSION_FILE.matches("$id.jsonl")) return null
        val file = File(directory, "$id.jsonl")
        if (!file.isFile) return null
        return try {
            file.useLines { read(it, id) }
        } catch (e: java.io.IOException) {
            null
        }
    }

    /**
     * Deletes conversation [id] for good: its transcript, and the folder
     * Claude Code may keep beside it (subagents, large tool results). True
     * when its transcript was there.
     */
    fun delete(directory: File, id: String): Boolean {
        if (!SESSION_FILE.matches("$id.jsonl")) return false
        File(directory, id).takeIf { it.isDirectory }?.deleteRecursively()
        return File(directory, "$id.jsonl").delete()
    }

    /**
     * Gives conversation [id] the title [title] the way Claude Code keeps one
     * set by the user: a custom-title line at the end of its transcript, which
     * [summary] reads. False when there is no such conversation or no title.
     */
    fun rename(directory: File, id: String, title: String): Boolean {
        if (!SESSION_FILE.matches("$id.jsonl")) return false
        val file = File(directory, "$id.jsonl")
        val clean = title.trim().replace(WHITESPACE, " ").take(MAX_TITLE)
        if (!file.isFile || clean.isEmpty()) return false
        val line = JSONObject().put("type", "custom-title").put("customTitle", clean).put("sessionId", id).toString()
        // The new line must start on a line of its own.
        val endsWithNewline = file.length() == 0L || java.io.RandomAccessFile(file, "r").use { it.seek(it.length() - 1); it.read() == '\n'.code }
        file.appendText((if (endsWithNewline) "" else "\n") + line + "\n")
        return true
    }

    /** Builds the chat of session [id] from the lines of its transcript. */
    fun read(lines: Sequence<String>, id: String): ChatState {
        var state = ChatState()
        var model: String? = null
        var effort: String? = null
        var mode: PermissionMode? = null
        for (line in lines) {
            val json = line.json() ?: continue
            json.optStringOrNull("permissionMode")?.let(PermissionMode::fromName)?.let { mode = it }
            if (json.optBoolean("isSidechain") || json.optBoolean("isMeta") || json.optBoolean("isCompactSummary")) continue
            when (json.optString("type")) {
                "user" -> {
                    val prompt = userPrompt(json)
                    state = when {
                        prompt != null -> state.userSent(prompt)
                        else -> when (val event = AgentEvent.parse(line)) {
                            is AgentEvent.ToolResult ->
                                (if (event.output.startsWith(AgentInput.DENIED)) state.toolDenied(event.toolUseId) else state).reduce(event)
                            is AgentEvent.UserText -> if (event.text.contains(COMMAND_TAG)) state else state.reduce(event)
                            else -> state
                        }
                    }
                }
                "assistant" -> {
                    json.optJSONObject("message")?.optStringOrNull("model")?.let { model = it }
                    json.optStringOrNull("effort")?.let { effort = it }
                    state = state.reduce(AgentEvent.parse(line))
                }
            }
        }
        return state.closed(id, model, effort, mode)
    }

    /**
     * What the user typed, or null when the line is not a prompt: tool
     * results, notices such as "[Request interrupted by user]", and the
     * output of commands such as /model are user lines too.
     */
    private fun userPrompt(json: JSONObject): String? {
        if (json.optString("type") != "user" || json.optBoolean("isMeta") || json.optBoolean("isSidechain")) return null
        val message = json.optJSONObject("message") ?: return null
        val text = when (val content = message.opt("content")) {
            is String -> content
            is JSONArray -> {
                val blocks = (0 until content.length()).mapNotNull { content.optJSONObject(it) }
                if (blocks.any { it.optString("type") == "tool_result" }) return null
                blocks.filter { it.optString("type") == "text" }.joinToString("\n") { it.optString("text") }
            }
            else -> return null
        }.trim()
        if (text.isEmpty() || text.startsWith("[Request interrupted") || text.contains(COMMAND_TAG) || text.contains(LOCAL_COMMAND_TAG)) return null
        return text
    }

    private fun String.json(): JSONObject? = try {
        if (trimStart().startsWith("{")) JSONObject(this) else null
    } catch (e: JSONException) {
        null
    }

    /** Where the chat runs inside the guest. */
    const val GUEST_CWD = "/root"

    private const val MAX_TITLE = 120
    private const val COMMAND_TAG = "<command-"
    private const val LOCAL_COMMAND_TAG = "<local-command-"
    private val NOT_ALPHANUMERIC = Regex("[^A-Za-z0-9]")
    private val WHITESPACE = Regex("\\s+")
    private val SESSION_FILE = Regex("[0-9a-fA-F-]{36}\\.jsonl")
}
