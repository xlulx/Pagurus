package io.github.xlulx.pagurus.agent

import io.github.xlulx.pagurus.runtime.HardLinks
import io.github.xlulx.pagurus.runtime.LinuxFiles
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile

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
    /** The folder of [cwd]'s conversations, as a guest path. */
    fun project(home: String, cwd: String = home): String = "$home/$PROJECTS/${projectKey(cwd)}"

    fun folder(home: String, id: String): String = "$home/$FOLDERS/$id"

    fun isSessionId(id: String): Boolean = SESSION_FILE.matches("$id.jsonl")

    /** With where it ran: in its own folder, or in the home for conversations from before folders. */
    private fun find(linux: LinuxFiles, home: String, id: String): Pair<LinuxFiles.Entry, String>? {
        if (!isSessionId(id)) return null
        for (cwd in listOf(folder(home, id), home)) {
            val file = linux.find("${project(home, cwd)}/$id.jsonl")
            if (file?.isFile == true) return file to cwd
        }
        return null
    }

    fun listAll(rootfs: File, home: String): List<SessionSummary> = orNull(rootfs) { linux ->
        val inFolders = projectKey(folder(home, ""))
        val projects = linux.find("$home/$PROJECTS")?.takeIf { it.isFolder } ?: return@orNull null
        val inHome = linux.find(projectKey(home), from = projects)?.takeIf { it.isFolder }?.let { names(it) }.orEmpty()
            .filter(SESSION_FILE::matches).map { it.removeSuffix(".jsonl") to projectKey(home) }
        // Only the conversation the folder is for; others Claude Code may keep there are not the app's.
        val own = names(projects).filter { it.startsWith(inFolders) }.map { it.removePrefix(inFolders) to it }.filter { isSessionId(it.first) }
        (inHome + own).mapNotNull { (id, project) ->
            linux.scoped {
                val file = try {
                    linux.find("$project/$id.jsonl", from = projects)
                } catch (e: IOException) {
                    null
                }
                file?.takeIf { it.isFile }?.let { summary(it, id) }
            }
        }.sortedByDescending { it.lastActivity }
    }.orEmpty()

    private fun names(folder: LinuxFiles.Entry): List<String> = try {
        folder.names()
    } catch (e: IOException) {
        emptyList()
    }

    /** Null without a rootfs, or when its files cannot be read. */
    private fun <T> orNull(rootfs: File, block: (LinuxFiles) -> T?): T? = try {
        LinuxFiles(rootfs).use(block)
    } catch (e: IOException) {
        null
    }

    /** Claude Code's name for a working directory. */
    fun projectKey(cwd: String): String = cwd.replace(NOT_ALPHANUMERIC, "-")

    private fun summary(file: LinuxFiles.Entry, id: String): SessionSummary? {
        var customTitle: String? = null
        var aiTitle: String? = null
        var firstMessage: String? = null
        try {
            file.read().bufferedReader().useLines { lines ->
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
        } catch (e: IOException) {
            return null
        }
        val message = firstMessage ?: return null
        val (text, files) = Attachments.split(message)
        val written = text.ifBlank { files.joinToString(", ") { it.substringAfterLast('/') } }
        val title = customTitle ?: aiTitle ?: firstLine(written) ?: firstLine(message) ?: return null
        return SessionSummary(id, title.take(MAX_TITLE), file.lastModified)
    }

    private fun modeOf(json: JSONObject): PermissionMode? = json.optStringOrNull("permissionMode")?.let(PermissionMode::fromName)

    private fun firstLine(text: String): String? = text.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }

    fun load(rootfs: File, home: String, id: String): ChatState? = orNull(rootfs) { linux ->
        find(linux, home, id)?.let { (file, cwd) -> file.read().bufferedReader().useLines { read(it, id) }.copy(cwd = cwd) }
    }

    /** As Claude Code does: a `custom-title` line appended to the transcript. */
    fun rename(rootfs: File, home: String, id: String, title: String): Boolean = LinuxFiles(rootfs).use { linux ->
        val clean = title.trim().replace(WHITESPACE, " ").take(MAX_TITLE)
        if (clean.isEmpty()) return false
        val file = find(linux, home, id)?.first?.file ?: return false
        val line = JSONObject().put("type", "custom-title").put("customTitle", clean).put("sessionId", id).toString()
        // The new line must start on a line of its own.
        val endsWithNewline = file.length() == 0L || RandomAccessFile(file, "r").use { it.seek(it.length() - 1); it.read() == '\n'.code }
        file.appendText((if (endsWithNewline) "" else "\n") + line + "\n")
        return true
    }

    /**
     * With its folder and what Claude Code keeps beside it, and the file a transcript leads to. All of it is found first,
     * so a link that leads nowhere stops this before anything is gone. Transcripts go last: until then it can be tried
     * again.
     */
    fun delete(rootfs: File, home: String, id: String) {
        if (!isSessionId(id) || !rootfs.isDirectory) return
        LinuxFiles(rootfs).use { linux ->
            val working = existing(linux, "$home/$FOLDERS")?.let { linux.child(it, id) }
            val beside = ArrayList<LinuxFiles.Entry>()
            val transcripts = ArrayList<LinuxFiles.Entry>()
            val projects = ArrayList<LinuxFiles.Entry>()
            val linked = ArrayList<LinuxFiles.Entry>()
            for (path in listOf(folder(home, id), home).map { project(home, it) }) {
                val project = existing(linux, path) ?: continue
                val transcript = linux.child(project, "$id.jsonl") ?: continue
                val file = linux.find(transcript.name, from = project)
                if (file?.isFile != true) {
                    throw IOException("$path/${transcript.name} is not a file, or a link that leads to none in Linux.")
                }
                // A hard link is a link too, but its file has other names.
                if (transcript.isLink && !HardLinks.isHidden(file.name)) transcripts += file
                transcripts += transcript
                linux.child(project, id)?.let(beside::add)
                // Where a link leads is not Claude Code's own folder.
                (if (linux.find(path, followLast = false)?.isFolder == true) projects else linked) += project
            }
            val all = listOfNotNull(working) + beside + transcripts
            all.forEach(linux::checkDeletable)
            for (entry in all) {
                // With links, one can be in another that went before it.
                if (linux.child(entry.above!!, entry.name) != null) linux.delete(entry)
            }
            // The conversation is already gone: a project with others in it stays.
            for (project in projects.filter { linked.none(it::isSame) }) runCatching { linux.deleteEmptyFolder(project) }
        }
    }

    /** Null when there is no such folder; throws when a link on the way leads nowhere in Linux. */
    private fun existing(linux: LinuxFiles, path: String): LinuxFiles.Entry? {
        linux.find(path)?.let { return it.takeIf(LinuxFiles.Entry::isFolder) }
        var way = ""
        for (name in path.split('/').filter { it.isNotEmpty() }) {
            way += "/$name"
            if (linux.find(way) != null) continue
            if (linux.find(way, followLast = false) != null) throw IOException("$way is a link that leads nowhere in Linux.")
            break
        }
        return null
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

    private const val PROJECTS = ".claude/projects"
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
