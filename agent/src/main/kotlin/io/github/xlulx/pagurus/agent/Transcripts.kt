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
 * Conversations from Claude Code's transcripts (`~/.claude/projects/<cwd>/<id>.jsonl`); the app keeps no copy.
 * Undocumented format, read leniently, in file order (rewound branches show too).
 */
object Transcripts {
    /** Where the transcripts of conversations started in [cwd] are, in [home] in the guest's [rootfs]. */
    fun directory(rootfs: File, home: String, cwd: String = home): File =
        File(rootfs, "${home.removePrefix("/")}/.claude/projects/${projectKey(cwd)}")

    /** Each conversation's own folder, where it runs: `~/agents/<id>`. Deleted with the conversation. */
    fun folder(home: String, id: String): String = "$home/$FOLDERS/$id"

    /** Whether [id] looks like a session id: no path in it. */
    fun isSessionId(id: String): Boolean = SESSION_FILE.matches("$id.jsonl")

    /** Where [id]'s transcript is: its folder's project, or the home's (conversations from before folders). */
    fun directoryOf(rootfs: File, home: String, id: String): File? =
        listOf(directory(rootfs, home, folder(home, id)), directory(rootfs, home)).firstOrNull { File(it, "$id.jsonl").isFile }

    /** Where conversation [id] runs again: its folder if it started there, otherwise the home. */
    fun cwdOf(rootfs: File, home: String, id: String): String =
        if (File(directory(rootfs, home, folder(home, id)), "$id.jsonl").isFile) folder(home, id) else home

    /** Every conversation, most recent first: those in the home's project and each in its folder's. */
    fun listAll(rootfs: File, home: String): List<SessionSummary> {
        val projects = directory(rootfs, home).parentFile!!
        val prefix = projectKey(folder(home, ""))
        val inFolders = projects.listFiles { file -> file.isDirectory && file.name.startsWith(prefix) }.orEmpty()
            .mapNotNull { dir ->
                // Only the conversation the folder is for; others Claude Code may keep there are not the app's.
                File(dir, dir.name.removePrefix(prefix) + ".jsonl").takeIf { SESSION_FILE.matches(it.name) && it.isFile }
            }
            .mapNotNull(::summary)
        return (list(directory(rootfs, home)) + inFolders).sortedByDescending { it.lastActivity }
    }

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

    /** Deletes [id]'s transcript and the folder beside it; true if the transcript existed. */
    fun delete(directory: File, id: String): Boolean {
        if (!SESSION_FILE.matches("$id.jsonl")) return false
        File(directory, id).takeIf { it.isDirectory }?.deleteRecursively()
        return File(directory, "$id.jsonl").delete()
    }

    /** Sets [id]'s title as Claude Code does: a `custom-title` line appended to the transcript. */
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

    /** What the user typed, or null for tool results, notices and command output (also user lines). */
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

    private const val FOLDERS = "agents"
    private const val MAX_TITLE = 120
    private const val COMMAND_TAG = "<command-"
    private const val LOCAL_COMMAND_TAG = "<local-command-"
    private val NOT_ALPHANUMERIC = Regex("[^A-Za-z0-9]")
    private val WHITESPACE = Regex("\\s+")
    private val SESSION_FILE = Regex("[0-9a-fA-F-]{36}\\.jsonl")
}
