package io.github.xlulx.pagurus.agent

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * What Claude Code reports on stdout with `--output-format stream-json`,
 * one event per line. Only what the chat shows is read; everything else is
 * [Ignored], so new fields and message types do not break the app.
 *
 * The format was recorded from Claude Code 2.1 (see the test fixtures). It is
 * the format the Agent SDKs read, but it is not documented as a stable
 * interface, so the parser is lenient: a missing field means "unknown".
 */
sealed interface AgentEvent {
    /** The session started or restarted (Claude Code sends this at every turn). */
    data class SessionStarted(
        val sessionId: String,
        val model: String?,
        val permissionMode: PermissionMode?,
        val cwd: String?,
        val version: String?,
    ) : AgentEvent

    /** A content block of an assistant message began streaming. */
    data class BlockStarted(
        val messageId: String,
        val index: Int,
        val block: Block,
        val parentToolUseId: String?,
    ) : AgentEvent

    /** More text, or thinking, for the block at [index] of [messageId]. */
    data class Delta(
        val messageId: String,
        val index: Int,
        val kind: Block.Kind,
        val text: String,
        val parentToolUseId: String?,
    ) : AgentEvent

    /**
     * A complete assistant message, or part of one: Claude Code sends one
     * of these per content block, all with the same [messageId].
     */
    data class AssistantMessage(
        val messageId: String,
        val blocks: List<Block>,
        val parentToolUseId: String?,
    ) : AgentEvent

    /**
     * A tool finished. [output] is its text output; images are left out.
     * [data] is Claude Code's structured result when it gives one, e.g. the
     * new task of TaskCreate.
     */
    data class ToolResult(
        val toolUseId: String,
        val output: String,
        val isError: Boolean,
        val parentToolUseId: String?,
        val data: JSONObject? = null,
    ) : AgentEvent

    /**
     * Claude Code took a message the app sent and gave it to the agent
     * (`--replay-user-messages`): at once when idle, or at the next tool step
     * when it was sent while the agent worked.
     */
    data class UserReplayed(val text: String) : AgentEvent

    /** Text Claude Code put in the user's place, e.g. "[Request interrupted by user]". */
    data class UserText(val text: String, val parentToolUseId: String?) : AgentEvent

    /** Claude Code asks whether a tool may run. Answer with [AgentInput.allow] or [AgentInput.deny]. */
    data class PermissionRequest(
        val requestId: String,
        val toolName: String,
        val toolUseId: String?,
        /** The tool's input as JSON; [AgentInput.allow] sends it back. */
        val input: JSONObject,
        /** Claude Code's one-line summary of the call, when it gives one. */
        val description: String?,
        /** Rules Claude Code proposes to stop asking, as JSON; see [AgentInput.allow]. */
        val suggestions: JSONArray?,
    ) : AgentEvent

    /** Claude Code no longer waits for the answer to [requestId], e.g. after an interrupt. */
    data class PermissionCancelled(val requestId: String) : AgentEvent

    /** Claude Code answered a request the app sent, e.g. an interrupt. */
    data class ControlResponse(val requestId: String, val error: String?) : AgentEvent

    /** e.g. "requesting" while waiting for the model. */
    data class Status(val status: String) : AgentEvent

    /**
     * The account's usage limit; [status] is "allowed" unless the limit was
     * hit. [windows] are the account's usage windows (5-hour, weekly, …) when
     * Claude Code reports them.
     */
    data class RateLimit(
        val status: String,
        val resetsAtEpochSeconds: Long?,
        val kind: String?,
        val windows: List<UsageWindow> = emptyList(),
    ) : AgentEvent

    /** A turn ended; Claude Code waits for the next message. */
    data class TurnEnded(
        /** "success", or an error such as "error_during_execution" or "error_max_turns". */
        val subtype: String,
        val isError: Boolean,
        val result: String?,
        val sessionId: String?,
        val durationMs: Long?,
        /** Tokens in the context after the turn's last request, when reported. */
        val contextTokens: Long? = null,
        /** The context window of each model used, by model name. */
        val contextWindows: Map<String, Long> = emptyMap(),
    ) : AgentEvent

    /** A line that is not JSON, e.g. an error Claude Code printed before starting. */
    data class Output(val line: String) : AgentEvent

    /** A message the chat does not show. */
    data class Ignored(val type: String) : AgentEvent

    /** The Claude Code process ended. Sent by [AgentSession], not Claude Code. */
    data class Exited(val code: Int, val lastOutput: List<String>) : AgentEvent

    companion object {
        /** Parses one line of Claude Code's output. Never throws. */
        fun parse(line: String): AgentEvent {
            val text = line.trim()
            if (!text.startsWith("{")) return Output(line)
            val json = try {
                JSONObject(text)
            } catch (e: JSONException) {
                return Output(line)
            }
            return try {
                parse(json)
            } catch (e: JSONException) {
                Ignored(json.optString("type"))
            }
        }

        private fun parse(json: JSONObject): AgentEvent {
            val type = json.optString("type")
            val parent = json.optStringOrNull("parent_tool_use_id")
            return when (type) {
                "system" -> when (json.optString("subtype")) {
                    "init" -> SessionStarted(
                        sessionId = json.getString("session_id"),
                        model = json.optStringOrNull("model"),
                        permissionMode = json.optStringOrNull("permissionMode")?.let(PermissionMode::fromName),
                        cwd = json.optStringOrNull("cwd"),
                        version = json.optStringOrNull("claude_code_version"),
                    )
                    "status" -> json.optStringOrNull("status")?.let(::Status) ?: Ignored("system")
                    else -> Ignored("system")
                }
                "stream_event" -> streamEvent(json.getJSONObject("event"), json.optStringOrNull("api_message_id"), parent)
                "assistant" -> {
                    val message = json.getJSONObject("message")
                    val content = message.optJSONArray("content") ?: JSONArray()
                    AssistantMessage(
                        messageId = message.optString("id"),
                        blocks = (0 until content.length()).mapNotNull { Block.parse(content.getJSONObject(it)) },
                        parentToolUseId = parent,
                    )
                }
                "user" -> if (json.optBoolean("isReplay")) {
                    UserReplayed(replayedText(json.getJSONObject("message")))
                } else {
                    // stream-json calls it tool_use_result, transcripts toolUseResult.
                    val data = json.optJSONObject("tool_use_result") ?: json.optJSONObject("toolUseResult")
                    userMessage(json.getJSONObject("message"), parent, data)
                }
                "control_request" -> {
                    val request = json.getJSONObject("request")
                    if (request.optString("subtype") != "can_use_tool") return Ignored("control_request")
                    PermissionRequest(
                        requestId = json.getString("request_id"),
                        toolName = request.getString("tool_name"),
                        toolUseId = request.optStringOrNull("tool_use_id"),
                        input = request.optJSONObject("input") ?: JSONObject(),
                        description = request.optStringOrNull("description"),
                        suggestions = request.optJSONArray("permission_suggestions"),
                    )
                }
                "control_cancel_request" -> PermissionCancelled(json.getString("request_id"))
                "control_response" -> {
                    val response = json.getJSONObject("response")
                    ControlResponse(
                        requestId = response.getString("request_id"),
                        error = if (response.optString("subtype") == "error") response.optString("error", "error") else null,
                    )
                }
                "rate_limit_event" -> {
                    val info = json.getJSONObject("rate_limit_info")
                    RateLimit(
                        status = info.optString("status"),
                        resetsAtEpochSeconds = if (info.has("resetsAt")) info.optLong("resetsAt") else null,
                        kind = info.optStringOrNull("rateLimitType"),
                        windows = usageWindows(info.optJSONObject("unifiedWindows")),
                    )
                }
                "result" -> TurnEnded(
                    subtype = json.optString("subtype"),
                    isError = json.optBoolean("is_error"),
                    result = json.optStringOrNull("result"),
                    sessionId = json.optStringOrNull("session_id"),
                    durationMs = if (json.has("duration_ms")) json.optLong("duration_ms") else null,
                    contextTokens = contextTokens(json.optJSONObject("usage")),
                    contextWindows = contextWindows(json.optJSONObject("modelUsage")),
                )
                else -> Ignored(type)
            }
        }

        private fun streamEvent(event: JSONObject, messageId: String?, parent: String?): AgentEvent {
            val type = event.optString("type")
            val id = messageId ?: return Ignored("stream_event")
            return when (type) {
                "content_block_start" -> {
                    val block = Block.parse(event.getJSONObject("content_block")) ?: return Ignored("stream_event")
                    BlockStarted(id, event.getInt("index"), block, parent)
                }
                "content_block_delta" -> {
                    val delta = event.getJSONObject("delta")
                    when (delta.optString("type")) {
                        "text_delta" -> Delta(id, event.getInt("index"), Block.Kind.TEXT, delta.getString("text"), parent)
                        "thinking_delta" -> Delta(id, event.getInt("index"), Block.Kind.THINKING, delta.getString("thinking"), parent)
                        else -> Ignored("stream_event")
                    }
                }
                else -> Ignored("stream_event")
            }
        }

        private fun userMessage(message: JSONObject, parent: String?, data: JSONObject?): AgentEvent {
            val content = message.opt("content")
            if (content is String) return UserText(content, parent)
            if (content !is JSONArray) return Ignored("user")
            for (i in 0 until content.length()) {
                val block = content.getJSONObject(i)
                when (block.optString("type")) {
                    // Claude Code sends one tool result per message.
                    "tool_result" -> return ToolResult(
                        toolUseId = block.getString("tool_use_id"),
                        output = toolOutput(block.opt("content")),
                        isError = block.optBoolean("is_error"),
                        parentToolUseId = parent,
                        data = data,
                    )
                    "text" -> return UserText(block.getString("text"), parent)
                }
            }
            return Ignored("user")
        }

        private fun usageWindows(windows: JSONObject?): List<UsageWindow> {
            if (windows == null) return emptyList()
            return windows.keys().asSequence().sorted().mapNotNull { name ->
                val window = windows.optJSONObject(name) ?: return@mapNotNull null
                UsageWindow(
                    name = name,
                    utilization = if (window.has("utilization")) window.optDouble("utilization").takeIf { !it.isNaN() } else null,
                    resetsAtEpochSeconds = if (window.has("resetsAt")) window.optLong("resetsAt") else null,
                    status = window.optStringOrNull("status"),
                )
            }.toList()
        }

        /** Input, cached and output tokens of the turn's last request: what the context holds now. */
        private fun contextTokens(usage: JSONObject?): Long? {
            if (usage == null) return null
            val last = usage.optJSONArray("iterations")?.let { it.optJSONObject(it.length() - 1) } ?: usage
            val keys = listOf("input_tokens", "cache_creation_input_tokens", "cache_read_input_tokens", "output_tokens")
            if (keys.none { last.has(it) }) return null
            return keys.sumOf { last.optLong(it) }
        }

        private fun contextWindows(models: JSONObject?): Map<String, Long> {
            if (models == null) return emptyMap()
            return models.keys().asSequence().mapNotNull { name ->
                models.optJSONObject(name)?.optLong("contextWindow")?.takeIf { it > 0 }?.let { name to it }
            }.toMap()
        }

        private fun replayedText(message: JSONObject): String = when (val content = message.opt("content")) {
            is String -> content
            is JSONArray -> (0 until content.length())
                .mapNotNull { content.optJSONObject(it)?.takeIf { block -> block.optString("type") == "text" }?.optString("text") }
                .joinToString("\n")
            else -> ""
        }

        /** A tool result's content is a string or a list of blocks. */
        private fun toolOutput(content: Any?): String = when (content) {
            is String -> content
            is JSONArray -> (0 until content.length())
                .mapNotNull { content.optJSONObject(it)?.takeIf { block -> block.optString("type") == "text" }?.optString("text") }
                .joinToString("\n")
            else -> ""
        }
    }
}

/** One of the account's usage windows, e.g. "five_hour" or "seven_day". */
data class UsageWindow(
    val name: String,
    /** How much of it is used, 0 to 1; null when not reported. */
    val utilization: Double?,
    val resetsAtEpochSeconds: Long?,
    /** "allowed" unless the limit was hit. */
    val status: String?,
)

/** How full a conversation's context window is. */
data class ContextUsage(val tokens: Long, val window: Long?)

/** A block of an assistant message. */
sealed interface Block {
    enum class Kind { TEXT, THINKING }

    data class Text(val text: String) : Block

    data class Thinking(val text: String) : Block

    /** [input] is null while it is still streaming. */
    data class ToolUse(val id: String, val name: String, val input: JSONObject?) : Block

    companion object {
        internal fun parse(json: JSONObject): Block? = when (json.optString("type")) {
            "text" -> Text(json.optString("text"))
            "thinking" -> Thinking(json.optString("thinking"))
            "tool_use", "server_tool_use" -> ToolUse(
                id = json.getString("id"),
                name = json.getString("name"),
                // While streaming, content_block_start carries an empty input.
                input = json.optJSONObject("input")?.takeIf { it.length() > 0 },
            )
            else -> null
        }
    }
}

/**
 * Claude Code's permission modes: [cliName] as `--permission-mode` takes it,
 * [protocolName] as Claude Code reports it and takes it in a control request.
 */
enum class PermissionMode(val cliName: String, val protocolName: String = cliName) {
    /** Asks before edits and commands (Claude Code's default). */
    MANUAL("manual", "default"),
    ACCEPT_EDITS("acceptEdits"),
    PLAN("plan"),
    AUTO("auto"),
    DONT_ASK("dontAsk"),
    BYPASS("bypassPermissions"),
    ;

    companion object {
        /** Reads a mode by either name. */
        fun fromName(name: String): PermissionMode? =
            entries.firstOrNull { it.protocolName == name || it.cliName == name }
    }
}

internal fun JSONObject.optStringOrNull(name: String): String? =
    if (isNull(name)) null else optString(name).takeIf { it.isNotEmpty() }
