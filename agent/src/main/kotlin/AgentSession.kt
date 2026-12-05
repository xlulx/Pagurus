package io.github.xlulx.pagurus.agent

import java.io.IOException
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
    /** Served by the app; Claude Code asks the user before each call as for its own tools. */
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
) : AgentConnection {
    private val writer = process.outputStream.bufferedWriter()
    private val requestIds = AtomicInteger()
    private val toolServer = appTools.takeIf { it.isNotEmpty() }?.let(::AppToolServer)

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
                if (event is AgentEvent.McpMessage) serve(event) else onEvent(event)
            }
        } catch (e: IOException) {
            // The process ended or was stopped; its exit code says which.
        }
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

    override fun allow(request: AgentEvent.PermissionRequest, forSession: Boolean) = write(
        AgentInput.allow(request.requestId, request.input, if (forSession) AgentInput.sessionRules(request.suggestions) else null),
    )

    override fun deny(request: AgentEvent.PermissionRequest, reason: String?) = write(
        AgentInput.deny(request.requestId, reason?.trim()?.takeIf { it.isNotEmpty() }?.let { "${AgentInput.DENIED} $it" } ?: AgentInput.DENIED),
    )

    override fun interrupt() = write(AgentInput.interrupt(nextRequestId()))

    override fun setPermissionMode(mode: PermissionMode) = write(AgentInput.setPermissionMode(nextRequestId(), mode))

    override fun setModel(model: String?) = write(AgentInput.setModel(nextRequestId(), model))

    /** Ends the session: closes stdin, which makes Claude Code exit, and stops it if it does not. */
    override fun close() {
        runCatching { synchronized(writer) { writer.close() } }
        if (!reader.isAlive) return
        Thread({
            reader.join(CLOSE_GRACE_MS)
            if (process.isAlive) process.destroy()
        }, "agent-session-close").apply { isDaemon = true }.start()
    }

    override fun awaitExit(timeoutMs: Long) = reader.join(timeoutMs)

    private fun nextRequestId() = "pagurus-${requestIds.incrementAndGet()}"

    /** Answers on a thread of its own, since a tool may take a while. Claude Code has asked the user already. */
    private fun serve(event: AgentEvent.McpMessage) {
        val server = toolServer?.takeIf { event.server == AppTools.SERVER } ?: AppToolServer(emptyList())
        Thread({
            val reply = server.toolCall(event.message)?.let { (tool, arguments) ->
                val result = if (tool == null) {
                    AppToolResult("No such tool.", isError = true)
                } else {
                    runCatching { tool.call(arguments) }.getOrElse { AppToolResult(it.message ?: it.javaClass.simpleName, isError = true) }
                }
                server.result(event.message, result)
            } ?: server.answer(event.message)
            runCatching { write(AgentInput.mcpResponse(event.requestId, reply)) }
        }, "agent-app-tool").apply { isDaemon = true }.start()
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
            AgentSession(shell.start(ClaudeCode.chatCommand(options)), onEvent, options.appTools)
    }
}
