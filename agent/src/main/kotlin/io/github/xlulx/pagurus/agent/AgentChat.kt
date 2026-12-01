package io.github.xlulx.pagurus.agent

import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * One conversation with the agent: starts Claude Code on the first message,
 * keeps the [ChatState] and passes the user's answers on. After Claude Code
 * exits, the next message continues the same conversation with `--resume`.
 * Its [options] belong to this conversation; [onUsage] gets the account's
 * usage windows whenever Claude Code reports them.
 *
 * Safe to call from any thread. Starting Claude Code and writing to it run
 * on a background thread. [onChange] gets every new state, in order, on
 * whichever thread changed it, while a lock is held: it must not block, so
 * post to the UI thread.
 */
class AgentChat(
    private val shell: GuestShell,
    options: ChatOptions = ChatOptions(),
    private val onUsage: (List<UsageWindow>) -> Unit = {},
    private val onChange: (ChatState) -> Unit = {},
) {
    private val lock = Any()
    private val io: ExecutorService = Executors.newSingleThreadExecutor { Thread(it, "agent-chat").apply { isDaemon = true } }
    private var session: AgentSession? = null

    /** Bumped by [newChat], so events of a closed session are dropped. */
    private var generation = 0

    @Volatile
    var state = ChatState(running = false)
        private set

    /** The model, effort and permission mode of this conversation; see [setOptions]. */
    @Volatile
    var options: ChatOptions = options
        private set

    /** Set when the effort changed while Claude Code ran: it takes effect when Claude Code starts again. */
    @Volatile
    private var restartForEffort = false

    fun send(text: String) {
        val message = text.trim()
        if (message.isEmpty()) return
        val wasWorking = state.working
        update { it.userSent(message) }
        io.execute {
            var running = synchronized(lock) { session?.takeIf { it.isRunning } }
            if (running != null && restartForEffort && !wasWorking) {
                restart(running)
                running = null
            }
            val current = running ?: start() ?: return@execute
            write { current.send(message) }
        }
    }

    /** Lets the tool run; with [forSession], Claude Code stops asking for calls like it this session. */
    fun allow(request: AgentEvent.PermissionRequest, forSession: Boolean = false) {
        update { it.permissionAnswered(request.requestId, allowed = true) }
        io.execute { write { session?.allow(request, forSession) } }
    }

    fun deny(request: AgentEvent.PermissionRequest, reason: String? = null) {
        update { it.permissionAnswered(request.requestId, allowed = false) }
        io.execute { write { session?.deny(request, reason) } }
    }

    /**
     * Changes this conversation's options. The model and permission mode
     * apply at once to a running Claude Code. The effort is only taken at
     * start: with Claude Code running, it is restarted (with `--resume`) at
     * the next message that does not go into a working turn.
     */
    fun setOptions(next: ChatOptions) {
        val previous = synchronized(lock) { options.also { options = next } }
        if (next.effort != previous.effort) restartForEffort = true
        if (next.permissionMode != previous.permissionMode) update { it.permissionModeChanged(next.permissionMode) }
        io.execute {
            val running = synchronized(lock) { session?.takeIf { it.isRunning } } ?: return@execute
            write {
                if (next.model != previous.model) running.setModel(next.model)
                if (next.permissionMode != previous.permissionMode) running.setPermissionMode(next.permissionMode)
            }
        }
    }

    /** Stops the turn in progress. */
    fun interrupt() {
        io.execute { write { session?.interrupt() } }
    }

    /** Ends the session and starts over with an empty chat. */
    fun newChat() = replace(ChatState(running = false))

    /**
     * Ends the session and shows an earlier conversation, e.g. one read by
     * [Transcripts.load]; the next message continues it with `--resume`.
     */
    fun open(history: ChatState) {
        require(history.sessionId != null) { "a conversation to open needs its session id" }
        replace(history.copy(working = false, running = false, permissions = emptyList()))
    }

    private fun replace(next: ChatState) {
        val old = synchronized(lock) {
            generation++
            session.also { session = null }
        }
        update { next }
        io.execute { old?.close() }
    }

    /** Ends the session; the chat stays and the next message resumes it. */
    fun close() {
        val old = synchronized(lock) { session }
        io.execute { old?.close() }
    }

    /** Ends [running] without reporting it, so the next [start] takes the new effort. Runs on [io]. */
    private fun restart(running: AgentSession) {
        synchronized(lock) {
            // Its exit is not news: the conversation goes on in the next process.
            generation++
            if (session === running) session = null
        }
        running.close()
        running.join(RESTART_WAIT_MS)
    }

    /** Starts Claude Code, resuming the conversation if there is one. Runs on [io]. */
    private fun start(): AgentSession? {
        val myGeneration = synchronized(lock) { generation }
        val resume = state.sessionId
        restartForEffort = false
        return try {
            val started = AgentSession.start(shell, options.copy(resume = resume)) { event ->
                if (event is AgentEvent.RateLimit && event.windows.isNotEmpty()) onUsage(event.windows)
                update(myGeneration) { it.reduce(event) }
            }
            synchronized(lock) {
                if (generation != myGeneration) {
                    started.close()
                    return null
                }
                session = started
            }
            started
        } catch (e: Exception) {
            update(myGeneration) { it.failed("Could not start Claude Code: ${e.message ?: e.javaClass.simpleName}") }
            null
        }
    }

    /** Writes to Claude Code; a write to a process that has exited is reported by its Exited event. */
    private inline fun write(block: () -> Unit) {
        try {
            block()
        } catch (e: java.io.IOException) {
            // Claude Code exited; AgentSession reports it with an Exited event.
        }
    }

    private fun update(change: (ChatState) -> ChatState) = update(null, change)

    private fun update(forGeneration: Int?, change: (ChatState) -> ChatState) {
        synchronized(lock) {
            if (forGeneration != null && forGeneration != generation) return
            state = change(state)
            onChange(state)
        }
    }

    private companion object {
        /** How long a restart waits for the old Claude Code to exit (it is stopped after 5 s). */
        const val RESTART_WAIT_MS = 7_000L
    }

    /** Waits until queued work has run; for tests. */
    internal fun drain() {
        io.submit {}.get()
    }
}
