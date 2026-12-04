package io.github.xlulx.pagurus.agent

import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

/** How to start a chat session; see [ClaudeCode.chatCommand]. */
data class ChatOptions(
    /** A model alias such as "sonnet", or a full model name; null for Claude Code's default. */
    val model: String? = null,
    val permissionMode: PermissionMode = PermissionMode.MANUAL,
    /** One of [ClaudeCode.EFFORTS]; null for the model's default. Only taken at start. */
    val effort: String? = null,
    /** A session to continue, from [AgentEvent.SessionStarted.sessionId]. */
    val resume: String? = null,
    /** Added to the end of Claude Code's own system prompt, e.g. [EnvironmentPrompt.text]. */
    val appendSystemPrompt: String? = null,
    /**
     * Whether [PermissionMode.BYPASS] may be used: Claude Code refuses it as root, so only where the agent runs as a
     * user. Otherwise bypass starts as [PermissionMode.MANUAL].
     */
    val bypassAllowed: Boolean = false,
    /** The guest user's home; with it, each conversation runs in its own folder ([Transcripts.folder]). */
    val home: String? = null,
    /** The id a new conversation starts with (`--session-id`). */
    val sessionId: String? = null,
    /** Where Claude Code runs, made if missing; null for the guest's default. */
    val cwd: String? = null,
)

/**
 * A running Claude Code: writes [AgentInput] lines and parses its output on a reader thread; the last event is
 * always [AgentEvent.Exited].
 */
class AgentSession private constructor(
    private val process: Process,
    private val onEvent: (AgentEvent) -> Unit,
) {
    private val writer = process.outputStream.bufferedWriter()
    private val requestIds = AtomicInteger()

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
                onEvent(event)
            }
        } catch (e: IOException) {
            // The process ended or was stopped; its exit code says which.
        }
        val code = process.waitFor()
        onEvent(AgentEvent.Exited(code, synchronized(lastOutput) { lastOutput.toList() }))
    }, "agent-session")

    init {
        reader.isDaemon = true
        reader.start()
    }

    val isRunning: Boolean get() = process.isAlive

    fun send(text: String) = write(AgentInput.userMessage(text))

    /** Lets the tool run; with [forSession], also for calls like it for the rest of the session. */
    fun allow(request: AgentEvent.PermissionRequest, forSession: Boolean = false) = write(
        AgentInput.allow(request.requestId, request.input, if (forSession) AgentInput.sessionRules(request.suggestions) else null),
    )

    /** Refuses the tool call; [reason] goes to the model, so it can do something else. */
    fun deny(request: AgentEvent.PermissionRequest, reason: String? = null) = write(
        AgentInput.deny(request.requestId, reason?.trim()?.takeIf { it.isNotEmpty() }?.let { "${AgentInput.DENIED} $it" } ?: AgentInput.DENIED),
    )

    /** Stops the current turn; the session stays open for the next message. */
    fun interrupt() = write(AgentInput.interrupt(nextRequestId()))

    fun setPermissionMode(mode: PermissionMode) = write(AgentInput.setPermissionMode(nextRequestId(), mode))

    fun setModel(model: String?) = write(AgentInput.setModel(nextRequestId(), model))

    /** Ends the session: closes stdin, which makes Claude Code exit, and stops it if it does not. */
    fun close() {
        runCatching { synchronized(writer) { writer.close() } }
        if (!reader.isAlive) return
        Thread({
            reader.join(CLOSE_GRACE_MS)
            if (process.isAlive) process.destroy()
        }, "agent-session-close").apply { isDaemon = true }.start()
    }

    /** Waits for the session to end; for tests. */
    internal fun join(timeoutMs: Long) = reader.join(timeoutMs)

    private fun nextRequestId() = "pagurus-${requestIds.incrementAndGet()}"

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

        /** Starts Claude Code through [shell]. Blocks while the process starts. */
        fun start(shell: GuestShell, options: ChatOptions, onEvent: (AgentEvent) -> Unit): AgentSession =
            AgentSession(shell.start(ClaudeCode.chatCommand(options)), onEvent)
    }
}
