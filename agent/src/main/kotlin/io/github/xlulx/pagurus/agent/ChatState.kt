package io.github.xlulx.pagurus.agent

import org.json.JSONObject

/** One entry in the chat. */
sealed interface ChatItem {
    /** Stable within a chat; used as the list key. */
    val key: String

    /** Set for what a subagent did inside the tool call with this id. */
    val parentToolUseId: String?

    data class UserMessage(
        override val key: String,
        val text: String,
        /** Sent while the agent was working. */
        val sentWhileWorking: Boolean = false,
        /** Claude Code has given it to the agent. */
        val delivered: Boolean = true,
    ) : ChatItem {
        override val parentToolUseId: String? get() = null

        /** Waits in Claude Code's queue for the agent's next step. */
        val queued: Boolean get() = sentWhileWorking && !delivered
    }

    /** Assistant text; [streaming] until Claude Code sends the whole block. */
    data class AssistantText(
        override val key: String,
        val messageId: String,
        val text: String,
        val streaming: Boolean,
        override val parentToolUseId: String?,
    ) : ChatItem

    data class Thinking(
        override val key: String,
        val messageId: String,
        val text: String,
        val streaming: Boolean,
        override val parentToolUseId: String?,
    ) : ChatItem

    data class ToolCall(
        override val key: String,
        val toolUseId: String,
        val name: String,
        /** Null while the input is streaming. */
        val input: JSONObject?,
        val state: ToolState,
        val output: String? = null,
        override val parentToolUseId: String?,
    ) : ChatItem

    /** A line from Claude Code itself, e.g. that the turn was interrupted or failed. */
    data class Notice(override val key: String, val text: String, val isError: Boolean) : ChatItem {
        override val parentToolUseId: String? get() = null
    }
}

enum class ToolState { RUNNING, DONE, FAILED, DENIED }

enum class TaskStatus { PENDING, IN_PROGRESS, COMPLETED }

/** A task of the agent's task list; [activeForm] is what it shows while in progress, e.g. "Running tests". */
data class AgentTask(val id: String, val subject: String, val activeForm: String?, val status: TaskStatus)

/**
 * A chat with Claude Code, built from [AgentEvent]s by [reduce] and from
 * what the user does. Immutable; every change returns a new state.
 */
data class ChatState(
    val items: List<ChatItem> = emptyList(),
    /** Permission requests waiting for the user, oldest first. */
    val permissions: List<AgentEvent.PermissionRequest> = emptyList(),
    /** True from sending a message until the turn ends. */
    val working: Boolean = false,
    val sessionId: String? = null,
    val model: String? = null,
    val permissionMode: PermissionMode? = null,
    /** The effort the conversation last ran with, when known (from its transcript). */
    val effort: String? = null,
    /** How full the context window was after the last turn. */
    val context: ContextUsage? = null,
    /** The agent's task list, from its task tools; see [TASK_TOOLS]. */
    val tasks: List<AgentTask> = emptyList(),
    /** Set when the usage limit was hit, until the next turn starts. */
    val rateLimited: AgentEvent.RateLimit? = null,
    /** False once Claude Code has exited. */
    val running: Boolean = true,
    private val nextKey: Int = 0,
) {
    /**
     * What the main list shows: everything not done by a subagent, without
     * finished thinking blocks that have no text (some models hide it), and
     * without the calls of [HIDDEN_TOOLS].
     */
    val topLevel: List<ChatItem>
        get() = items.filter {
            it.parentToolUseId == null &&
                !(it is ChatItem.Thinking && !it.streaming && it.text.isBlank()) &&
                !(it is ChatItem.ToolCall && it.name in HIDDEN_TOOLS)
        }

    /**
     * The user sent [text]; while the agent works, Claude Code queues it. A
     * task list whose tasks are all done goes away.
     */
    fun userSent(text: String): ChatState =
        add(ChatItem.UserMessage(key(), text, sentWhileWorking = working, delivered = false)).copy(
            working = true,
            rateLimited = null,
            tasks = if (tasks.isNotEmpty() && tasks.all { it.status == TaskStatus.COMPLETED }) emptyList() else tasks,
        )

    /** Messages waiting in Claude Code's queue, oldest first. */
    val queued: List<ChatItem.UserMessage> get() = items.filterIsInstance<ChatItem.UserMessage>().filter { it.queued }

    fun permissionModeChanged(mode: PermissionMode): ChatState = copy(permissionMode = mode)

    /** Something went wrong outside Claude Code, e.g. it could not start. */
    fun failed(message: String): ChatState =
        finishStreaming().copy(working = false, permissions = emptyList()).let { it.add(ChatItem.Notice(it.key(), message, isError = true)) }

    /** The user answered [requestId]; a denied tool shows as such. */
    fun permissionAnswered(requestId: String, allowed: Boolean): ChatState {
        val request = permissions.firstOrNull { it.requestId == requestId } ?: return this
        val next = copy(permissions = permissions - request)
        if (allowed || request.toolUseId == null) return next
        return next.updateTool(request.toolUseId) { it.copy(state = ToolState.DENIED) }
    }

    /** Marks a tool call as denied, e.g. when reading it back from a transcript. */
    internal fun toolDenied(toolUseId: String): ChatState = updateTool(toolUseId) { it.copy(state = ToolState.DENIED) }

    /** A chat read back from session [id]'s transcript: nothing runs until the next message resumes it. */
    internal fun closed(id: String, model: String?, effort: String? = null, permissionMode: PermissionMode? = null): ChatState =
        finishStreaming().allDelivered().copy(
            working = false,
            permissions = emptyList(),
            running = false,
            sessionId = id,
            model = model ?: this.model,
            effort = effort ?: this.effort,
            permissionMode = permissionMode ?: this.permissionMode,
        )

    fun reduce(event: AgentEvent): ChatState = when (event) {
        is AgentEvent.SessionStarted -> copy(
            sessionId = event.sessionId,
            model = event.model ?: model,
            permissionMode = event.permissionMode ?: permissionMode,
            running = true,
        )
        is AgentEvent.BlockStarted -> when (val block = event.block) {
            is Block.Text -> add(ChatItem.AssistantText(key(), event.messageId, block.text, true, event.parentToolUseId))
            is Block.Thinking -> add(ChatItem.Thinking(key(), event.messageId, block.text, true, event.parentToolUseId))
            is Block.ToolUse -> addTool(block, event.parentToolUseId)
        }
        is AgentEvent.Delta -> appendDelta(event)
        is AgentEvent.AssistantMessage -> event.blocks.fold(this) { state, block -> state.finish(event, block) }
        is AgentEvent.ToolResult -> copy(tasks = tasksAfter(event)).updateTool(event.toolUseId) { tool ->
            tool.copy(
                state = when {
                    tool.state == ToolState.DENIED -> ToolState.DENIED
                    event.isError -> ToolState.FAILED
                    else -> ToolState.DONE
                },
                output = event.output,
            )
        }
        // The oldest message not yet given to the agent; a turn runs from here on.
        is AgentEvent.UserReplayed -> {
            val index = items.indexOfFirst { it is ChatItem.UserMessage && !it.delivered }
            val delivered = if (index < 0) this else copy(items = items.toMutableList().apply { set(index, (items[index] as ChatItem.UserMessage).copy(delivered = true)) })
            delivered.copy(working = true)
        }
        is AgentEvent.UserText -> {
            val text = noticeText(event.text)
            if (event.parentToolUseId == null && text != null) add(ChatItem.Notice(key(), text, isError = false)) else this
        }
        is AgentEvent.PermissionRequest -> copy(permissions = permissions + event)
        is AgentEvent.PermissionCancelled -> copy(permissions = permissions.filterNot { it.requestId == event.requestId })
        is AgentEvent.RateLimit -> copy(rateLimited = event.takeIf { it.status != "allowed" && it.status.isNotEmpty() })
        is AgentEvent.TurnEnded -> {
            val ended = finishStreaming().copy(
                working = false,
                permissions = emptyList(),
                sessionId = event.sessionId ?: sessionId,
                context = contextAfter(event) ?: context,
            )
            when {
                !event.isError -> ended
                // After an interrupt Claude Code has already said so in a UserText.
                event.subtype == "error_during_execution" && items.lastOrNull() is ChatItem.Notice -> ended
                else -> ended.add(ChatItem.Notice(ended.key(), event.result ?: event.subtype, isError = true))
            }
        }
        is AgentEvent.Exited -> {
            val ended = finishStreaming().allDelivered().copy(working = false, permissions = emptyList(), running = false)
            if (event.code == 0) ended else ended.add(ChatItem.Notice(ended.key(), exitText(event), isError = true))
        }
        // e.g. a model the account cannot use.
        is AgentEvent.ControlResponse -> if (event.error == null) this else add(ChatItem.Notice(key(), event.error, isError = true))
        is AgentEvent.Status,
        is AgentEvent.Output,
        is AgentEvent.Ignored,
        -> this
    }

    /** The task list after a task tool's [result]: TaskCreate, TaskUpdate, or the older TodoWrite. */
    private fun tasksAfter(result: AgentEvent.ToolResult): List<AgentTask> {
        if (result.isError) return tasks
        val tool = items.firstOrNull { it is ChatItem.ToolCall && it.toolUseId == result.toolUseId } as? ChatItem.ToolCall ?: return tasks
        val input = tool.input ?: return tasks
        return when (tool.name) {
            "TaskCreate" -> {
                val id = result.data?.optJSONObject("task")?.optStringOrNull("id")
                    ?: CREATED_TASK.find(result.output)?.groupValues?.get(1)
                    ?: return tasks
                tasks.filterNot { it.id == id } +
                    AgentTask(id, input.optString("subject"), input.optStringOrNull("activeForm"), TaskStatus.PENDING)
            }
            "TaskUpdate" -> {
                val id = input.optStringOrNull("taskId") ?: return tasks
                val status = input.optStringOrNull("status")
                if (status == "deleted") return tasks.filterNot { it.id == id }
                tasks.map { task ->
                    if (task.id != id) {
                        task
                    } else {
                        task.copy(
                            subject = input.optStringOrNull("subject") ?: task.subject,
                            activeForm = input.optStringOrNull("activeForm") ?: task.activeForm,
                            status = status?.let(::taskStatus) ?: task.status,
                        )
                    }
                }
            }
            "TodoWrite" -> {
                val todos = input.optJSONArray("todos") ?: return tasks
                (0 until todos.length()).mapNotNull { i ->
                    val todo = todos.optJSONObject(i) ?: return@mapNotNull null
                    AgentTask(
                        id = (i + 1).toString(),
                        subject = todo.optString("content"),
                        activeForm = todo.optStringOrNull("activeForm"),
                        status = taskStatus(todo.optString("status")) ?: TaskStatus.PENDING,
                    )
                }
            }
            else -> tasks
        }
    }

    private fun taskStatus(name: String): TaskStatus? = when (name) {
        "pending" -> TaskStatus.PENDING
        "in_progress" -> TaskStatus.IN_PROGRESS
        "completed" -> TaskStatus.COMPLETED
        else -> null
    }

    /** The context after [turn], against the window of this conversation's model (or the largest one reported). */
    private fun contextAfter(turn: AgentEvent.TurnEnded): ContextUsage? {
        val tokens = turn.contextTokens ?: return null
        val window = turn.contextWindows[model] ?: turn.contextWindows.values.maxOrNull()
        return ContextUsage(tokens, window)
    }

    private fun key(): String = "i$nextKey"

    private fun add(item: ChatItem): ChatState = copy(items = items + item, nextKey = nextKey + 1)

    private fun addTool(block: Block.ToolUse, parent: String?): ChatState =
        if (items.any { it is ChatItem.ToolCall && it.toolUseId == block.id }) {
            updateTool(block.id) { it.copy(input = block.input ?: it.input) }
        } else {
            add(ChatItem.ToolCall(key(), block.id, block.name, block.input, ToolState.RUNNING, parentToolUseId = parent))
        }

    private fun updateTool(toolUseId: String, change: (ChatItem.ToolCall) -> ChatItem.ToolCall): ChatState =
        copy(items = items.map { if (it is ChatItem.ToolCall && it.toolUseId == toolUseId) change(it) else it })

    /** Appends to the streaming block of the same kind of [Delta.messageId], or starts one. */
    private fun appendDelta(delta: AgentEvent.Delta): ChatState {
        val index = items.indexOfLast { it.isStreaming(delta.messageId, delta.kind) }
        if (index < 0) {
            val start = when (delta.kind) {
                Block.Kind.TEXT -> Block.Text("")
                Block.Kind.THINKING -> Block.Thinking("")
            }
            return reduce(AgentEvent.BlockStarted(delta.messageId, delta.index, start, delta.parentToolUseId)).appendDelta(delta)
        }
        val updated = when (val item = items[index]) {
            is ChatItem.AssistantText -> item.copy(text = item.text + delta.text)
            is ChatItem.Thinking -> item.copy(text = item.text + delta.text)
            else -> item
        }
        return copy(items = items.toMutableList().apply { set(index, updated) })
    }

    /** Replaces the oldest streaming block of [block]'s kind with the finished block, or adds it. */
    private fun finish(message: AgentEvent.AssistantMessage, block: Block): ChatState {
        val parent = message.parentToolUseId
        return when (block) {
            is Block.ToolUse -> addTool(block, parent)
            is Block.Text, is Block.Thinking -> {
                val kind = if (block is Block.Text) Block.Kind.TEXT else Block.Kind.THINKING
                val text = if (block is Block.Text) block.text else (block as Block.Thinking).text
                val index = items.indexOfFirst { it.isStreaming(message.messageId, kind) }
                if (index < 0) {
                    if (text.isEmpty()) return this
                    add(
                        if (kind == Block.Kind.TEXT) {
                            ChatItem.AssistantText(key(), message.messageId, text, false, parent)
                        } else {
                            ChatItem.Thinking(key(), message.messageId, text, false, parent)
                        },
                    )
                } else {
                    val updated = when (val item = items[index]) {
                        is ChatItem.AssistantText -> item.copy(text = text, streaming = false)
                        is ChatItem.Thinking -> item.copy(text = text.ifEmpty { item.text }, streaming = false)
                        else -> item
                    }
                    copy(items = items.toMutableList().apply { set(index, updated) })
                }
            }
        }
    }

    /** Nothing is waiting in a queue any more, e.g. once Claude Code has exited. */
    private fun allDelivered(): ChatState =
        copy(items = items.map { if (it is ChatItem.UserMessage && !it.delivered) it.copy(delivered = true) else it })

    /** Ends any streaming that will not finish, e.g. after an interrupt. */
    private fun finishStreaming(): ChatState = copy(
        items = items.map {
            when (it) {
                is ChatItem.AssistantText -> if (it.streaming) it.copy(streaming = false) else it
                is ChatItem.Thinking -> if (it.streaming) it.copy(streaming = false) else it
                is ChatItem.ToolCall -> if (it.state == ToolState.RUNNING) it.copy(state = ToolState.FAILED) else it
                else -> it
            }
        },
    )

    private fun ChatItem.isStreaming(messageId: String, kind: Block.Kind): Boolean = when (this) {
        is ChatItem.AssistantText -> streaming && this.messageId == messageId && kind == Block.Kind.TEXT
        is ChatItem.Thinking -> streaming && this.messageId == messageId && kind == Block.Kind.THINKING
        else -> false
    }

    /**
     * Claude Code reports some things as user text in tags, e.g. a model
     * change as `<local-command-stdout>Set model to …</local-command-stdout>`.
     * Shows what is inside; drops caveats meant for the model.
     */
    private fun noticeText(text: String): String? {
        if (text.contains("<local-command-caveat>")) return null
        return LOCAL_COMMAND_TAG.replace(text, "").trim().takeIf { it.isNotEmpty() }
    }

    private fun exitText(event: AgentEvent.Exited): String {
        val output = event.lastOutput.joinToString("\n").trim()
        return if (output.isEmpty()) "Claude Code stopped (exit ${event.code})." else "Claude Code stopped (exit ${event.code}): $output"
    }

    companion object {
        /** Tools that keep the agent's task list; their calls show as [tasks], not as cards. */
        val TASK_TOOLS = setOf("TaskCreate", "TaskUpdate", "TaskList", "TaskGet", "TodoWrite")

        /** Tools whose calls are not shown as cards: the task tools, and ToolSearch, which only loads other tools. */
        val HIDDEN_TOOLS = TASK_TOOLS + "ToolSearch"

        private val CREATED_TASK = Regex("""Task #(\w+) created""")
        private val LOCAL_COMMAND_TAG = Regex("</?local-command-(?:stdout|stderr)>")
    }
}
