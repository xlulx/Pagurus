package io.github.xlulx.pagurus.agent

import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/** Thread-safe; [onChange] runs under a lock and must not block. */
class AgentChat(
    private val shell: GuestShell,
    options: ChatOptions = ChatOptions(),
    private val harness: AgentHarness = ClaudeCode,
    private val onUsage: (List<UsageWindow>) -> Unit = {},
    private val onChange: (ChatState) -> Unit = {},
) {
    private val lock = Any()
    private val io: ExecutorService = Executors.newSingleThreadExecutor { Thread(it, "agent-chat").apply { isDaemon = true } }
    private var session: AgentConnection? = null

    /** Bumped by [newChat], so events of a closed session are dropped. */
    private var generation = 0

    @Volatile
    var state = ChatState(running = false)
        private set

    @Volatile
    var options: ChatOptions = options
        private set

    /** Kept until Claude Code reports it: a failed start reuses it. */
    private var newSessionId: String? = null

    /** Set when the effort changed while Claude Code ran: it takes effect when Claude Code starts again. */
    @Volatile
    private var restartForEffort = false

    /**
     * [held]: a use of Linux the caller took when the message was written, so that no maintenance begins before Claude
     * Code has started for it. Closed here once it is no longer needed.
     */
    fun send(text: String, held: AutoCloseable? = null) {
        val message = text.trim()
        if (message.isEmpty()) {
            held?.close()
            return
        }
        val wasWorking = state.working
        update { it.userSent(message) }
        io.execute {
            try {
                var running = synchronized(lock) { session?.takeIf { it.isRunning } }
                if (running != null && restartForEffort && !wasWorking) {
                    restart(running)
                    running = null
                }
                val current = running ?: start(held) ?: return@execute
                write { current.send(message) }
            } finally {
                held?.close()
            }
        }
    }

    fun allow(request: AgentEvent.PermissionRequest, forSession: Boolean = false) {
        update { it.permissionAnswered(request.requestId, allowed = true) }
        io.execute { write { session?.allow(request, forSession) } }
    }

    fun deny(request: AgentEvent.PermissionRequest, reason: String? = null) {
        update { it.permissionAnswered(request.requestId, allowed = false) }
        io.execute { write { session?.deny(request, reason) } }
    }

    /** Effort is only read at start, so Claude Code restarts with `--resume` at the next message outside a turn. */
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

    /** The conversation's id from the start: a new one gets the id Claude Code will be given. */
    val id: String get() = synchronized(lock) { state.sessionId ?: newId() }

    /** Nothing sent yet, nothing on its way. */
    val unstarted: Boolean get() = state.let { it.sessionId == null && it.items.isEmpty() && !it.working }

    /** Claude Code never started for it, so it is in no history: only kept, it can be shown again. */
    val neverStarted: Boolean get() = state.let { it.sessionId == null && !it.working }

    /** Null without a home. A new conversation gets its id here. */
    fun folder(): String? = synchronized(lock) {
        val home = options.home ?: return null
        if (state.sessionId != null) state.cwd ?: home else harness.conversationFolder(home, newId())
    }

    fun interrupt() {
        io.execute { write { session?.interrupt() } }
    }

    fun newChat() = replace(ChatState(running = false))

    fun open(history: ChatState) {
        require(history.sessionId != null) { "a conversation to open needs its session id" }
        replace(history.copy(working = false, running = false, permissions = emptyList()))
    }

    private fun replace(next: ChatState) {
        val old = synchronized(lock) {
            generation++
            newSessionId = null
            session.also { session = null }
        }
        update { next }
        io.execute { old?.close() }
    }

    /** Also closes a session that a send queued earlier is still starting. */
    fun close() {
        io.execute { synchronized(lock) { session }?.close() }
    }

    /** Runs on [io]. */
    private fun restart(running: AgentConnection) {
        synchronized(lock) {
            // Its exit is not news: the conversation goes on in the next process.
            generation++
            if (session === running) session = null
        }
        running.close()
        running.awaitExit(RESTART_WAIT_MS)
    }

    private fun start(held: AutoCloseable?): AgentConnection? {
        val myGeneration = synchronized(lock) { generation }
        restartForEffort = false
        val starting = if (held == null) shell else GuestShell.Holding(shell, held)
        return try {
            val started = harness.startChat(starting, startOptions()) { event ->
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
            update(myGeneration) { it.failed("Could not start ${harness.name}: ${e.message ?: e.javaClass.simpleName}") }
            null
        }
    }

    private fun startOptions(): ChatOptions {
        val home = options.home
        val resume = state.sessionId
        return when {
            resume != null -> options.copy(resume = resume, cwd = if (home != null) state.cwd ?: home else null)
            home == null -> options
            else -> {
                val id = synchronized(lock) { newId() }
                options.copy(sessionId = id, cwd = harness.conversationFolder(home, id))
            }
        }
    }

    private fun newId(): String = newSessionId ?: java.util.UUID.randomUUID().toString().also { newSessionId = it }

    /** A write to an exited process is reported by its Exited event. */
    private inline fun write(block: () -> Unit) {
        try {
            block()
        } catch (e: java.io.IOException) {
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
        /** The old Claude Code is stopped after 5 s. */
        const val RESTART_WAIT_MS = 7_000L
    }

    internal fun drain() {
        io.submit {}.get()
    }
}
