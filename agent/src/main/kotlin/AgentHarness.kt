package io.github.xlulx.pagurus.agent

import java.io.File

/**
 * A coding agent that runs in the Linux environment. The app installs it, signs it in, chats with it and lists
 * the conversations it keeps; screens and [Conversations] know agents only through this.
 */
interface AgentHarness {
    val name: String

    /** Effort levels, lowest first; empty when the agent has none. */
    val efforts: List<String>

    fun status(shell: GuestShell): AgentStatus

    /** Returns the installer's exit code. */
    fun install(shell: GuestShell, onLine: (String) -> Unit): Int

    /** For progress while [install] runs; 0 when unknown. */
    fun downloadedBytes(rootfs: File, home: String): Long

    /** [onUrl] gets the page to open; the page completes sign-in or shows a code for [AgentSignIn.submitCode]. */
    fun signIn(shell: GuestShell, onUrl: (String) -> Unit, onLine: (String) -> Unit = {}): AgentSignIn

    fun signOut(shell: GuestShell, onLine: (String) -> Unit = {}): Int

    /** The last event is always [AgentEvent.Exited]. Blocks while the process starts. */
    fun startChat(shell: GuestShell, options: ChatOptions, onEvent: (AgentEvent) -> Unit): AgentConnection

    /** Whether [id] can name a conversation: no path in it. */
    fun isConversationId(id: String): Boolean

    /** Where conversation [id] runs in the guest; deleted with it. */
    fun conversationFolder(home: String, id: String): String

    /** Most recent first, as the agent keeps them in [home] of [rootfs]. */
    fun conversations(rootfs: File, home: String): List<SessionSummary>

    /** Ready to continue, or null when there is none. */
    fun loadConversation(rootfs: File, home: String, id: String): ChatState?

    fun renameConversation(rootfs: File, home: String, id: String, title: String): Boolean

    /** Deletes the agent's record of [id], not its [conversationFolder]. */
    fun deleteConversation(rootfs: File, home: String, id: String)
}

/** A running chat process. Writes throw IOException once it has exited; its Exited event reports that. */
interface AgentConnection {
    val isRunning: Boolean

    fun send(text: String)

    /** With [forSession], calls like it are allowed for the rest of the session. */
    fun allow(request: AgentEvent.PermissionRequest, forSession: Boolean = false)

    /** [reason] goes to the model, so it can do something else. */
    fun deny(request: AgentEvent.PermissionRequest, reason: String? = null)

    /** Stops the current turn; the process stays for the next message. */
    fun interrupt()

    fun setPermissionMode(mode: PermissionMode)

    fun setModel(model: String?)

    fun close()

    fun awaitExit(timeoutMs: Long)
}

interface AgentSignIn {
    fun submitCode(code: String)

    fun cancel()

    /** 0 when sign-in worked. */
    fun await(): Int
}
