package io.github.xlulx.pagurus.agent

import org.json.JSONObject

sealed interface ChatItem {
    val key: String

    val parentToolUseId: String?

    data class UserMessage(
        override val key: String,
        val text: String,
        val sentWhileWorking: Boolean = false,
        val delivered: Boolean = true,
    ) : ChatItem {
        override val parentToolUseId: String? get() = null

        val queued: Boolean get() = sentWhileWorking && !delivered
    }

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
        val input: JSONObject?,
        val state: ToolState,
        val output: String? = null,
        override val parentToolUseId: String?,
    ) : ChatItem

    data class Notice(override val key: String, val text: String, val isError: Boolean) : ChatItem {
        override val parentToolUseId: String? get() = null
    }
}

enum class ToolState { RUNNING, DONE, FAILED, DENIED }

enum class TaskStatus { PENDING, IN_PROGRESS, COMPLETED }

data class AgentTask(val id: String, val subject: String, val activeForm: String?, val status: TaskStatus)

data class ChatState(
    val items: List<ChatItem> = emptyList(),
    /** Oldest first. */
    val permissions: List<AgentEvent.PermissionRequest> = emptyList(),
    val working: Boolean = false,
    val sessionId: String? = null,
    /** Claude Code resumes the conversation there. */
    val cwd: String? = null,
    val model: String? = null,
    val permissionMode: PermissionMode? = null,
    val effort: String? = null,
    val context: ContextUsage? = null,
    val tasks: List<AgentTask> = emptyList(),
    val rateLimited: AgentEvent.RateLimit? = null,
    val running: Boolean = true,
    /** From a replayed message to the end of its turn. */
    val turnRunning: Boolean = false,
    /** Accepted sends still owned by the writer, including any attachment copies. */
    internal val preparing: Set<String> = emptySet(),
    private val nextKey: Int = 0,
) {
    val topLevel: List<ChatItem>
        get() = items.filter {
            it.parentToolUseId == null &&
                !(it is ChatItem.Thinking && !it.streaming && it.text.isBlank()) &&
                !(it is ChatItem.ToolCall && it.name in HIDDEN_TOOLS)
        }

    fun userSent(text: String): ChatState =
        add(ChatItem.UserMessage(key(), text, sentWhileWorking = working, delivered = false)).copy(
            working = true,
            rateLimited = null,
            tasks = if (tasks.isNotEmpty() && tasks.all { it.status == TaskStatus.COMPLETED }) emptyList() else tasks,
        )

    val queued: List<ChatItem.UserMessage> get() = items.filterIsInstance<ChatItem.UserMessage>().filter { it.queued }

    fun permissionModeChanged(mode: PermissionMode): ChatState = copy(permissionMode = mode)

    /**
     * The message [key] was not given to the agent after all, and goes back to who wrote it. A running turn goes on, and
     * so does a message sent after it, still on its way.
     */
    fun withdrawn(key: String): ChatState {
        val left = items.filterNot { it.key == key }
        val pending = left.any { it is ChatItem.UserMessage && !it.delivered }
        return copy(items = left, preparing = preparing - key, working = working && (turnRunning || pending))
    }

    /** Claude Code did not start: a message sent since still waits for it. */
    fun failed(message: String): ChatState =
        finishStreaming().copy(working = items.any { it is ChatItem.UserMessage && !it.delivered }, turnRunning = false, permissions = emptyList()).let { it.add(ChatItem.Notice(it.key(), message, isError = true)) }

    fun permissionAnswered(requestId: String, allowed: Boolean): ChatState {
        val request = permissions.firstOrNull { it.requestId == requestId } ?: return this
        val next = copy(permissions = permissions - request)
        if (allowed || request.toolUseId == null) return next
        return next.updateTool(request.toolUseId) { it.copy(state = ToolState.DENIED) }
    }

    internal fun noted(text: String): ChatState = add(ChatItem.Notice(key(), text, isError = false))

    internal fun toolDenied(toolUseId: String): ChatState = updateTool(toolUseId) { it.copy(state = ToolState.DENIED) }

    internal fun closed(id: String, model: String?, effort: String? = null, permissionMode: PermissionMode? = null): ChatState =
        finishStreaming().allDelivered().copy(
            working = false,
            turnRunning = false,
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
            cwd = event.cwd ?: cwd,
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
            val delivered = if (index < 0) this else copy(items = items.toMutableList().apply {
                set(index, (items[index] as ChatItem.UserMessage).copy(delivered = true))
            })
            delivered.copy(working = true, turnRunning = true)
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
                working = preparing.isNotEmpty() || queued.isNotEmpty(),
                turnRunning = false,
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
            val ended = processEnded()
            if (event.code == 0) ended else ended.add(ChatItem.Notice(ended.key(), exitText(event), isError = true))
        }
        is AgentEvent.ControlResponse -> if (event.error == null) this else add(ChatItem.Notice(key(), event.error, isError = true))
        is AgentEvent.Status,
        is AgentEvent.Output,
        is AgentEvent.Ignored,
        is AgentEvent.McpMessage,
        -> this
    }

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

    private fun processEnded(): ChatState = finishStreaming().allDelivered().copy(
        working = preparing.isNotEmpty(),
        turnRunning = false,
        permissions = emptyList(),
        running = false,
    )

    private fun allDelivered(): ChatState =
        copy(items = items.map {
            if (it is ChatItem.UserMessage && !it.delivered && it.key !in preparing) it.copy(delivered = true) else it
        })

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
     * Claude Code puts some output in user-text tags (e.g. `<local-command-stdout>`), with caveats meant for the model.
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
        val TASK_TOOLS = setOf("TaskCreate", "TaskUpdate", "TaskList", "TaskGet", "TodoWrite")

        /** ToolSearch only loads other tools. */
        val HIDDEN_TOOLS = TASK_TOOLS + "ToolSearch"

        private val CREATED_TASK = Regex("""Task #(\w+) created""")
        private val LOCAL_COMMAND_TAG = Regex("</?local-command-(?:stdout|stderr)>")
    }
}
