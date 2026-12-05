package io.github.xlulx.pagurus.agent

import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

data class ChatOptions(
    /** A model alias such as "sonnet", or a full model name; null for Claude Code's default. */
    val model: String? = null,
    val permissionMode: PermissionMode = PermissionMode.MANUAL,
    /** One of [AgentHarness.efforts]; null for the model's default. Only taken at start. */
    val effort: String? = null,
    val resume: String? = null,
    val appendSystemPrompt: String? = null,
    /**
     * Whether [PermissionMode.BYPASS] may be used: Claude Code refuses it as root, so only where the agent runs as a
     * user. Otherwise bypass starts as [PermissionMode.MANUAL].
     */
    val bypassAllowed: Boolean = false,
    /** The guest user's home; with it, each conversation runs in its own folder ([AgentHarness.conversationFolder]). */
    val home: String? = null,
    val sessionId: String? = null,
    /** Where Claude Code runs, made if missing; null for the guest's default. */
    val cwd: String? = null,
    /** Served by the app; the user approves each call unless the mode is [PermissionMode.BYPASS]. */
    val appTools: List<AppTool> = emptyList(),
)

/**
 * A running Claude Code: writes [AgentInput] lines and parses its output on a reader thread; the last event is
 * always [AgentEvent.Exited].
 */
internal class AgentSession private constructor(
    private val process: Process,
    private val onEvent: (AgentEvent) -> Unit,
    appTools: List<AppTool> = emptyList(),
    @Volatile private var mode: PermissionMode = PermissionMode.MANUAL,
) : AgentConnection {
    private val writer = process.outputStream.bufferedWriter()
    private val requestIds = AtomicInteger()
    private val toolServer = appTools.takeIf { it.isNotEmpty() }?.let(::AppToolServer)

    /** App tool calls waiting for the user, by the permission request shown for each. */
    private val approvals = ConcurrentHashMap<String, Approval>()

    private class Approval(val mcpRequestId: String, val answer: CompletableFuture<String?> = CompletableFuture())

    /** Non-JSON lines, kept to explain an unexpected exit. */
    private val lastOutput = ArrayDeque<String>()

    private val reader = Thread({
        try {
            process.inputStream.bufferedReader().forEachLine { line ->
                if (line.isBlank()) return@forEachLine
                val event = AgentEvent.parse(line)
                if (event is AgentEvent.Output) {
                    synchronized(lastOutput) {
                        lastOutput.addLast(line)
                        while (lastOutput.size > KEPT_LINES) lastOutput.removeFirst()
                    }
                }
                when (event) {
                    is AgentEvent.McpMessage -> serve(event)
                    is AgentEvent.PermissionCancelled -> {
                        cancelApprovals { it.mcpRequestId == event.requestId }
                        onEvent(event)
                    }
                    is AgentEvent.SessionStarted -> {
                        event.permissionMode?.let { mode = it }
                        onEvent(event)
                    }
                    else -> onEvent(event)
                }
            }
        } catch (e: IOException) {
            // The process ended or was stopped; its exit code says which.
        }
        cancelApprovals { true }
        val code = process.waitFor()
        onEvent(AgentEvent.Exited(code, synchronized(lastOutput) { lastOutput.toList() }))
    }, "agent-session")

    init {
        if (toolServer != null) write(AgentInput.initialize(nextRequestId(), listOf(AppTools.SERVER)))
        reader.isDaemon = true
        reader.start()
    }

    override val isRunning: Boolean get() = process.isAlive

    override fun send(text: String) = write(AgentInput.userMessage(text))

    override fun allow(request: AgentEvent.PermissionRequest, forSession: Boolean) {
        val approval = approvals.remove(request.requestId)
        if (approval != null) {
            approval.answer.complete(null)
        } else {
            write(AgentInput.allow(request.requestId, request.input, if (forSession) AgentInput.sessionRules(request.suggestions) else null))
        }
    }

    override fun deny(request: AgentEvent.PermissionRequest, reason: String?) {
        val message = reason?.trim()?.takeIf { it.isNotEmpty() }?.let { "${AgentInput.DENIED} $it" } ?: AgentInput.DENIED
        val approval = approvals.remove(request.requestId)
        if (approval != null) approval.answer.complete(message) else write(AgentInput.deny(request.requestId, message))
    }

    override fun interrupt() = write(AgentInput.interrupt(nextRequestId()))

    override fun setPermissionMode(mode: PermissionMode) {
        write(AgentInput.setPermissionMode(nextRequestId(), mode))
        this.mode = mode
    }

    override fun setModel(model: String?) = write(AgentInput.setModel(nextRequestId(), model))

    /** Ends the session: closes stdin, which makes Claude Code exit, and stops it if it does not. */
    override fun close() {
        cancelApprovals { true }
        runCatching { synchronized(writer) { writer.close() } }
        if (!reader.isAlive) return
        Thread({
            reader.join(CLOSE_GRACE_MS)
            if (process.isAlive) process.destroy()
        }, "agent-session-close").apply { isDaemon = true }.start()
    }

    override fun awaitExit(timeoutMs: Long) = reader.join(timeoutMs)

    private fun nextRequestId() = "pagurus-${requestIds.incrementAndGet()}"

    /** Answers on a thread of its own: a tool call waits for the user and then runs. */
    private fun serve(event: AgentEvent.McpMessage) {
        val server = toolServer
        Thread({
            val reply = when {
                server == null || event.server != AppTools.SERVER -> AppToolServer(emptyList()).answer(event.message)
                else -> server.toolCall(event.message)?.let { (tool, arguments) ->
                    server.result(event.message, call(event, tool, arguments))
                } ?: server.answer(event.message)
            }
            runCatching { write(AgentInput.mcpResponse(event.requestId, reply)) }
        }, "agent-app-tool").apply { isDaemon = true }.start()
    }

    private fun call(event: AgentEvent.McpMessage, tool: AppTool?, arguments: JSONObject): AppToolResult {
        if (tool == null) return AppToolResult("No such tool.", isError = true)
        if (mode != PermissionMode.BYPASS) {
            val approval = Approval(event.requestId)
            val requestId = "pagurus-tool-${requestIds.incrementAndGet()}"
            approvals[requestId] = approval
            onEvent(
                AgentEvent.PermissionRequest(
                    requestId = requestId,
                    toolName = AppTools.qualifiedName(tool.name),
                    toolUseId = AppToolServer.toolUseId(event.message),
                    input = arguments,
                    description = null,
                    suggestions = null,
                ),
            )
            approval.answer.get()?.let { return AppToolResult(it, isError = true) }
        }
        return runCatching { tool.call(arguments) }
            .getOrElse { AppToolResult(it.message ?: it.javaClass.simpleName, isError = true) }
    }

    private fun cancelApprovals(which: (Approval) -> Boolean) {
        approvals.entries.filter { which(it.value) }.forEach { (requestId, approval) ->
            if (approvals.remove(requestId) != null) {
                approval.answer.complete(AgentInput.DENIED)
                onEvent(AgentEvent.PermissionCancelled(requestId))
            }
        }
    }

    /** Writes one line. Throws IOException when Claude Code has exited. */
    private fun write(line: String) {
        synchronized(writer) {
            writer.write(line)
            writer.newLine()
            writer.flush()
        }
    }

    companion object {
        private const val KEPT_LINES = 20
        private const val CLOSE_GRACE_MS = 5_000L

        fun start(shell: GuestShell, options: ChatOptions, onEvent: (AgentEvent) -> Unit): AgentSession =
            AgentSession(shell.start(ClaudeCode.chatCommand(options)), onEvent, options.appTools, ClaudeCode.startMode(options))
    }
}
