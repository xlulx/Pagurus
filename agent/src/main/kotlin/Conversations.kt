package io.github.xlulx.pagurus.agent

import java.util.concurrent.CopyOnWriteArrayList

enum class ConversationStatus {
    WORKING,
    WAITING,
    UNSEEN,
}

/** At most [maxWorking] work at once. Thread-safe; [onChange] must not block. */
class Conversations(
    private val shell: GuestShell,
    private val options: () -> ChatOptions = { ChatOptions() },
    private val harness: AgentHarness = ClaudeCode,
    private val maxWorking: Int = MAX_WORKING,
    private val onUsage: (List<UsageWindow>) -> Unit = {},
    private val onChange: () -> Unit = {},
) {
    @Volatile
    var current: AgentChat = newAgentChat()
        private set

    /** Held while the conversation on screen changes; never while [changed] runs. */
    private val switching = Any()

    private val background = CopyOnWriteArrayList<AgentChat>()

    /**
     * New chats left before Claude Code started for them, none closed: the next new chats, oldest first, so that no
     * draft or message that could not start is lost.
     */
    private val spares = CopyOnWriteArrayList<AgentChat>()
    private val unseen = CopyOnWriteArrayList<AgentChat>()

    val state: ChatState get() = current.state

    val currentOptions: ChatOptions get() = current.options

    fun setOptions(next: ChatOptions) {
        current.setOptions(next)
        onChange()
    }

    val anyWorking: Boolean get() = all().any { it.state.working }

    val anyWaiting: Boolean get() = all().any { it.state.permissions.isNotEmpty() }

    val atLimit: Boolean get() = !current.state.working && all().count { it.state.working } >= maxWorking

    fun statuses(): Map<String, ConversationStatus> = buildMap {
        for (chat in all()) {
            val state = chat.state
            val id = state.sessionId ?: continue
            when {
                state.permissions.isNotEmpty() -> put(id, ConversationStatus.WAITING)
                state.working -> put(id, ConversationStatus.WORKING)
                chat in unseen -> put(id, ConversationStatus.UNSEEN)
            }
        }
    }

    /**
     * False if [to] is no longer the conversation on screen, or past the limit, with [held] and [preparation] left to
     * the caller. See [AgentChat.send].
     */
    fun send(
        text: String,
        to: AgentChat = current,
        held: AutoCloseable? = null,
        preparation: Preparation? = null,
    ): Boolean = synchronized(switching) {
        if (to !== current || atLimit) return false
        current.send(text, held, preparation)
        return true
    }

    /** A chat that could not start waits: a new chat shows it, even from an empty one. */
    val hasSpare: Boolean get() = spares.isNotEmpty()

    fun newChat() = synchronized(switching) {
        if (current.unstarted && spares.isEmpty()) return
        leave(takeSpare() ?: newAgentChat())
    }

    private fun takeSpare(): AgentChat? = spares.firstOrNull()?.also {
        spares.remove(it)
        it.setOptions(options())
    }

    fun switchTo(sessionId: String): Boolean = synchronized(switching) {
        if (current.state.sessionId == sessionId) return true
        val chat = background.firstOrNull { it.state.sessionId == sessionId } ?: return false
        background.remove(chat)
        unseen.remove(chat)
        leave(chat)
        return true
    }

    fun open(history: ChatState) = synchronized(switching) {
        val id = history.sessionId ?: return
        if (switchTo(id)) return
        val defaults = options()
        val chat = newAgentChat(
            defaults.copy(
                model = history.model ?: defaults.model,
                effort = history.effort ?: defaults.effort,
                // Claude Code refuses bypass mode as root.
                permissionMode = history.permissionMode?.takeIf { it != PermissionMode.BYPASS || defaults.bypassAllowed }
                    ?: defaults.permissionMode,
            ),
        )
        chat.open(history)
        leave(chat)
    }

    fun isWorking(sessionId: String): Boolean = all().any { it.state.sessionId == sessionId && it.state.working }

    fun forget(sessionId: String): Boolean = synchronized(switching) {
        val chat = all().firstOrNull { it.state.sessionId == sessionId } ?: return true
        if (chat.state.working) return false
        if (chat === current) {
            current = takeSpare() ?: newAgentChat()
        } else {
            background.remove(chat)
            unseen.remove(chat)
        }
        chat.close()
        onChange()
        true
    }

    fun closeAll() {
        for (chat in all() + spares) {
            chat.interrupt()
            chat.close()
        }
    }

    private fun all(): List<AgentChat> = listOf(current) + background

    private fun leave(next: AgentChat) {
        val previous = current
        current = next
        if (previous !== next) {
            when {
                previous.state.working -> {
                    background.add(previous)
                    // Its start may have failed before it was added, unseen by [changed].
                    if (previous.neverStarted) park(previous)
                }
                previous.neverStarted -> spares.add(previous)
                else -> previous.close()
            }
        }
        onChange()
    }

    private fun newAgentChat(chatOptions: ChatOptions = options()): AgentChat {
        lateinit var chat: AgentChat
        chat = AgentChat(shell, chatOptions, harness, onUsage) { state -> changed(chat, state) }
        return chat
    }

    /** It could not start, so no history has it: it waits for a new chat instead. Once, whoever calls first. */
    private fun park(chat: AgentChat) {
        if (background.remove(chat)) spares.addIfAbsent(chat)
    }

    /** Called by [chat] after each change, while it holds its own lock: takes no lock here. */
    private fun changed(chat: AgentChat, state: ChatState) {
        if (chat !== current && chat in background && !state.working) {
            if (state.sessionId == null) {
                park(chat)
            } else {
                // A background turn ended: its process is not needed until the conversation is opened again.
                chat.closeIdleSession()
                if (chat !in unseen) unseen.add(chat)
            }
        }
        onChange()
    }

    companion object {
        const val MAX_WORKING = 3
    }
}
