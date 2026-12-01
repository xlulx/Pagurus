package io.github.xlulx.pagurus.agent

import org.json.JSONObject

/** How a tool call reads in the chat: its target on one line, and its details. */
object ToolSummary {
    /** What the call acts on: a command, a file, a pattern, a URL. Null when unknown. */
    fun target(name: String, input: JSONObject?): String? {
        if (input == null) return null
        val key = TARGET_KEYS[name] ?: TARGET_KEYS.values.firstOrNull { input.has(it) }
        val value = key?.let { input.optString(it) }?.takeIf { it.isNotBlank() } ?: return null
        return value.lineSequence().first().let { if (it.length < value.length) "$it …" else it }
    }

    /**
     * The lines to show when the card is opened. An edit shows its change
     * as a diff ("- " old, "+ " new), a new file its content, a command its
     * full text and output, anything else its output.
     */
    fun details(name: String, input: JSONObject?, output: String?): List<DetailLine> = buildList {
        when (name) {
            "Edit" -> if (input != null) addDiff(input.optString("old_string"), input.optString("new_string"))
            "MultiEdit" -> {
                val edits = input?.optJSONArray("edits")
                if (edits != null) {
                    for (i in 0 until edits.length()) {
                        val edit = edits.optJSONObject(i) ?: continue
                        if (i > 0) add(DetailLine("", DetailLine.Kind.PLAIN))
                        addDiff(edit.optString("old_string"), edit.optString("new_string"))
                    }
                }
            }
            "Write" -> input?.optString("content")?.lines()?.forEach { add(DetailLine("+ $it", DetailLine.Kind.ADDED)) }
            "Bash" -> {
                val command = input?.optString("command").orEmpty()
                if (command.contains('\n')) command.lines().forEach { add(DetailLine("$ $it", DetailLine.Kind.COMMAND)) }
                output?.takeIf { it.isNotEmpty() }?.lines()?.forEach { add(DetailLine(it, DetailLine.Kind.PLAIN)) }
            }
            else -> output?.takeIf { it.isNotEmpty() }?.lines()?.forEach { add(DetailLine(it, DetailLine.Kind.PLAIN)) }
        }
        // Edits and writes print a confirmation; show it only when it failed.
        if (name in setOf("Edit", "MultiEdit", "Write") && output != null && isEmpty()) {
            output.lines().forEach { add(DetailLine(it, DetailLine.Kind.PLAIN)) }
        }
    }.let { if (it.size > MAX_LINES) it.take(MAX_LINES) + DetailLine("… ${it.size - MAX_LINES} more lines", DetailLine.Kind.PLAIN) else it }

    private fun MutableList<DetailLine>.addDiff(old: String, new: String) {
        if (old.isNotEmpty()) old.lines().forEach { add(DetailLine("- $it", DetailLine.Kind.REMOVED)) }
        if (new.isNotEmpty()) new.lines().forEach { add(DetailLine("+ $it", DetailLine.Kind.ADDED)) }
    }

    /** Lines past this are cut, so a long output does not slow the chat down. */
    const val MAX_LINES = 400

    private val TARGET_KEYS = mapOf(
        "Bash" to "command",
        "Read" to "file_path",
        "Edit" to "file_path",
        "MultiEdit" to "file_path",
        "Write" to "file_path",
        "NotebookEdit" to "notebook_path",
        "Glob" to "pattern",
        "Grep" to "pattern",
        "WebFetch" to "url",
        "WebSearch" to "query",
        "Task" to "description",
        "Agent" to "description",
        "TodoWrite" to "todos",
        "Skill" to "skill",
    )
}

data class DetailLine(val text: String, val kind: Kind) {
    enum class Kind { PLAIN, COMMAND, ADDED, REMOVED }
}
