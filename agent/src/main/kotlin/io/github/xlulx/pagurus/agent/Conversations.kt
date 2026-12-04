package io.github.xlulx.pagurus.agent

import java.util.concurrent.CopyOnWriteArrayList

/** How a conversation shows in the list besides its title. */
enum class ConversationStatus {
    /** The agent is working in it. */
    WORKING,

    /** The agent waits for the user to answer a permission request. */
    WAITING,

    /** It finished in the background and has not been opened since. */
    UNSEEN,
}

/**
 * The chat's conversations: the one on screen and those still working off screen. Leaving a working one keeps it
 * running and closes its process when the turn ends; leaving an idle one closes and drops it (its transcript
 * remains). At most [maxWorking] work at once. Thread-safe; [onChange] must not block.
 */
class Conversations(
    private val shell: GuestShell,
    /** The options of a new conversation: the user's last choices. */
    private val options: () -> ChatOptions = { ChatOptions() },
    private val maxWorking: Int = MAX_WORKING,
    /** The account's usage windows, whenever any conversation reports them. */
    private val onUsage: (List<UsageWindow>) -> Unit = {},
    private val onChange: () -> Unit = {},
) {
    @Volatile
    var current: AgentChat = newAgentChat()
        private set

    /** Held while the conversation on screen changes; never while [changed] runs. */
    private val switching = Any()

    /** Conversations off screen that are working, or finished and not seen yet. */
    private val background = CopyOnWriteArrayList<AgentChat>()
    private val unseen = CopyOnWriteArrayList<AgentChat>()

    /** The conversation on screen. */
    val state: ChatState get() = current.state

    /** The options of the conversation on screen. */
    val currentOptions: ChatOptions get() = current.options

    /** Changes the options of the conversation on screen; see [AgentChat.setOptions]. */
    fun setOptions(next: ChatOptions) {
        current.setOptions(next)
        onChange()
    }

    /** True while any conversation is working, e.g. to keep the app alive. */
    val anyWorking: Boolean get() = all().any { it.state.working }

    /** True while any conversation waits for a permission answer. */
    val anyWaiting: Boolean get() = all().any { it.state.permissions.isNotEmpty() }

    /** True when the conversation on screen cannot start a turn, because [maxWorking] others work. */
    val atLimit: Boolean get() = !current.state.working && all().count { it.state.working } >= maxWorking

    /** The status of each conversation that has one, by session id. */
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

    /** Sends [text] in the conversation on screen; false when it would start a turn past the limit. */
    fun send(text: String): Boolean {
        if (atLimit) return false
        current.send(text)
        return true
    }

    /** Starts an empty conversation; the one on screen keeps working in the background if it works. */
    fun newChat() = synchronized(switching) {
        leave(newAgentChat())
    }

    /** Shows [sessionId] if still open; false otherwise (load it with [Transcripts.load] and [open] it). */
    fun switchTo(sessionId: String): Boolean = synchronized(switching) {
        if (current.state.sessionId == sessionId) return true
        val chat = background.firstOrNull { it.state.sessionId == sessionId } ?: return false
        background.remove(chat)
        unseen.remove(chat)
        leave(chat)
        return true
    }

    /** Opens a conversation read from its transcript, with its last model, effort and mode. */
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

    /** True while the agent works in conversation [sessionId] (or waits for a permission answer there). */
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

    /** Stops every turn and ends every Claude Code process, e.g. when the user exits the app. */
    fun closeAll() {
        for (chat in all()) {
            chat.interrupt()
            chat.close()
        }
    }

    private fun all(): List<AgentChat> = listOf(current) + background

    /** Puts [next] on screen; the conversation that was there goes to the background or is closed. */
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
        chat = AgentChat(shell, chatOptions, onUsage) { state -> changed(chat, state) }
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
