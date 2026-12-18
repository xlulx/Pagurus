package io.github.xlulx.pagurus.agent

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.File

data class SessionSummary(
    val id: String,
    val title: String,
    val lastActivity: Long,
)

/**
 * Claude Code's transcripts (`~/.claude/projects/<cwd>/<id>.jsonl`): undocumented, read leniently, in file order
 * (rewound branches show too). The app keeps no copy.
 */
internal object Transcripts {
    fun directory(rootfs: File, home: String, cwd: String = home): File =
        File(rootfs, "${home.removePrefix("/")}/.claude/projects/${projectKey(cwd)}")

    fun folder(home: String, id: String): String = "$home/$FOLDERS/$id"

    fun isSessionId(id: String): Boolean = SESSION_FILE.matches("$id.jsonl")

    /** Its folder's project, or the home's for conversations from before folders. */
    fun directoryOf(rootfs: File, home: String, id: String): File? =
        listOf(directory(rootfs, home, folder(home, id)), directory(rootfs, home)).firstOrNull { File(it, "$id.jsonl").isFile }

    fun cwdOf(rootfs: File, home: String, id: String): String =
        if (File(directory(rootfs, home, folder(home, id)), "$id.jsonl").isFile) folder(home, id) else home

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

    /** Claude Code's name for a working directory. */
    fun projectKey(cwd: String): String = cwd.replace(NOT_ALPHANUMERIC, "-")

    fun list(directory: File): List<SessionSummary> {
        val files = directory.listFiles { file -> file.isFile && SESSION_FILE.matches(file.name) } ?: return emptyList()
        return files.mapNotNull(::summary).sortedByDescending { it.lastActivity }
    }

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
        val (text, files) = Attachments.split(message)
        val written = text.ifBlank { files.joinToString(", ") { it.substringAfterLast('/') } }
        val title = customTitle ?: aiTitle ?: firstLine(written) ?: firstLine(message) ?: return null
        return SessionSummary(file.name.removeSuffix(".jsonl"), title.take(MAX_TITLE), file.lastModified())
    }

    private fun modeOf(json: JSONObject): PermissionMode? = json.optStringOrNull("permissionMode")?.let(PermissionMode::fromName)

    private fun firstLine(text: String): String? = text.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }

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

    /** As Claude Code does: a `custom-title` line appended to the transcript. */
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

    /**
     * The conversation's last [MAX_LINES] lines: going through every line of a long one would take long. The mode is
     * the last one set in any line, and the tasks are those all of them leave.
     */
    fun read(lines: Sequence<String>, id: String): ChatState {
        val kept = ArrayDeque<String>()
        var cut = false
        var mode: PermissionMode? = null
        // Of the lines not shown, only their tasks, and the task tools still waiting for a result.
        var earlier = ChatState()
        for (line in lines) {
            kept.addLast(line)
            if (kept.size <= MAX_LINES) continue
            val dropped = kept.removeFirst()
            cut = true
            if (dropped.contains("\"permissionMode\"")) dropped.json()?.let(::modeOf)?.let { mode = it }
            val waiting = earlier.items.any { it is ChatItem.ToolCall && dropped.contains(it.toolUseId) }
            if (!waiting && TASK_TOOLS.none(dropped::contains)) continue
            val json = dropped.json() ?: continue
            earlier = earlier.withLine(json, dropped).let { state ->
                state.copy(items = state.items.filter { it is ChatItem.ToolCall && it.name in TASK_TOOLS && it.state == ToolState.RUNNING }
                    .takeLast(MAX_WAITING_TASK_TOOLS))
            }
        }
        var state = if (cut) ChatState(tasks = earlier.tasks).noted(EARLIER_NOT_SHOWN) else ChatState()
        var model: String? = null
        var effort: String? = null
        for (line in kept) {
            val json = line.json() ?: continue
            modeOf(json)?.let { mode = it }
            if (json.optString("type") == "assistant" && !hidden(json)) {
                json.optJSONObject("message")?.optStringOrNull("model")?.let { model = it }
                json.optStringOrNull("effort")?.let { effort = it }
            }
            state = state.withLine(json, line)
        }
        return state.closed(id, model, effort, mode)
    }

    private fun hidden(json: JSONObject): Boolean =
        json.optBoolean("isSidechain") || json.optBoolean("isMeta") || json.optBoolean("isCompactSummary")

    private fun ChatState.withLine(json: JSONObject, line: String): ChatState {
        if (hidden(json)) return this
        return when (json.optString("type")) {
            "user" -> {
                val prompt = userPrompt(json)
                when {
                    prompt != null -> userSent(prompt)
                    else -> when (val event = AgentEvent.parse(line)) {
                        is AgentEvent.ToolResult ->
                            (if (event.output.startsWith(AgentInput.DENIED)) toolDenied(event.toolUseId) else this).reduce(event)
                        is AgentEvent.UserText -> if (event.text.contains(COMMAND_TAG)) this else reduce(event)
                        else -> this
                    }
                }
            }
            "assistant" -> reduce(AgentEvent.parse(line))
            else -> this
        }
    }

    /** Tool results, notices and command output are user lines too. */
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
    const val MAX_LINES = 5000
    private const val MAX_WAITING_TASK_TOOLS = 100
    private val TASK_TOOLS = listOf("TaskCreate", "TaskUpdate", "TodoWrite")
    const val EARLIER_NOT_SHOWN = "Earlier messages of this conversation are not shown here."
    private const val COMMAND_TAG = "<command-"
    private const val LOCAL_COMMAND_TAG = "<local-command-"
    private val NOT_ALPHANUMERIC = Regex("[^A-Za-z0-9]")
    private val WHITESPACE = Regex("\\s+")
    private val SESSION_FILE = Regex("[0-9a-fA-F-]{36}\\.jsonl")
}
