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
    /** See [AgentChat]'s; the id is that of the conversation the message goes back to. */
    private val onNotSent: (id: String, text: String) -> Unit = { _, _ -> },
    private val onChange: () -> Unit = {},
) {
    @Volatile
    var current: AgentChat = newAgentChat()
        private set

    /** Held while the conversation on screen changes; never while [changed] runs. */
    private val switching = Any()

    private val background = CopyOnWriteArrayList<AgentChat>()

    /** A new chat that was left before its first message: the next new chat, so that its draft is not lost. */
    private var spare: AgentChat? = null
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

    fun currentFolder(): String? = current.folder()

    fun send(text: String): Boolean {
        if (atLimit) return false
        current.send(text)
        return true
    }

    fun newChat() = synchronized(switching) {
        if (current.unstarted) return
        leave(takeSpare() ?: newAgentChat())
    }

    private fun takeSpare(): AgentChat? = spare?.also {
        spare = null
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
        for (chat in all() + listOfNotNull(spare)) {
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
                previous.state.working -> background.add(previous)
                previous.unstarted -> {
                    spare?.close()
                    spare = previous
                }
                else -> previous.close()
            }
        }
        onChange()
    }

    private fun newAgentChat(chatOptions: ChatOptions = options()): AgentChat {
        lateinit var chat: AgentChat
        chat = AgentChat(shell, chatOptions, harness, onUsage, onNotSent = { id, text -> onNotSent(returnTo(chat, id), text) }) { state ->
            changed(chat, state)
        }
        return chat
    }

    /**
     * A message goes back to its own conversation. One that never started and was left cannot be shown again: the
     * message goes to the next new conversation instead, which has nothing in it yet.
     */
    private fun returnTo(chat: AgentChat, id: String): String = synchronized(switching) {
        if (chat === current || chat.state.sessionId != null) return id
        background.remove(chat)
        unseen.remove(chat)
        chat.close()
        val next = current.takeIf { it.unstarted } ?: spare ?: newAgentChat().also { spare = it }
        next.id
    }

    /** Called by [chat] after each change, while it holds its own lock: takes no lock here. */
    private fun changed(chat: AgentChat, state: ChatState) {
        if (chat !== current && chat in background && !state.working) {
            // A background turn ended: its process is not needed until the conversation is opened again.
            chat.close()
            if (chat !in unseen) unseen.add(chat)
        }
        onChange()
    }

    companion object {
        const val MAX_WORKING = 3
    }
}
