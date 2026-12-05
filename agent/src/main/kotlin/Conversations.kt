package io.github.xlulx.pagurus.agent

import java.util.concurrent.CopyOnWriteArrayList

enum class ConversationStatus {
    WORKING,
    WAITING,
    UNSEEN,
}

/**
 * The chat's conversations: the one on screen and those still working off screen. Leaving a working one keeps it
 * running and closes its process when the turn ends; leaving an idle one closes and drops it (its transcript
 * remains). At most [maxWorking] work at once. Thread-safe; [onChange] must not block.
 */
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

    /** False when it would start a turn past the limit. */
    fun currentFolder(): String? = current.folder()

    fun send(text: String): Boolean {
        if (atLimit) return false
        current.send(text)
        return true
    }

    fun newChat() = synchronized(switching) {
        leave(newAgentChat())
    }

    /** Shows [sessionId] if still open; false otherwise (load it with [AgentHarness.loadConversation] and [open] it). */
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

    /** Releases [sessionId] before it is deleted (a new chat replaces it on screen). False while it works. */
    fun forget(sessionId: String): Boolean = synchronized(switching) {
        val chat = all().firstOrNull { it.state.sessionId == sessionId } ?: return true
        if (chat.state.working) return false
        if (chat === current) {
            current = newAgentChat()
        } else {
            background.remove(chat)
            unseen.remove(chat)
        }
        chat.close()
        onChange()
        true
    }

    fun closeAll() {
        for (chat in all()) {
            chat.interrupt()
            chat.close()
        }
    }

    private fun all(): List<AgentChat> = listOf(current) + background

    private fun leave(next: AgentChat) {
        val previous = current
        current = next
        if (previous !== next) {
            if (previous.state.working) background.add(previous) else previous.close()
        }
        onChange()
    }

    private fun newAgentChat(chatOptions: ChatOptions = options()): AgentChat {
        lateinit var chat: AgentChat
        chat = AgentChat(shell, chatOptions, harness, onUsage) { state -> changed(chat, state) }
        return chat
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
