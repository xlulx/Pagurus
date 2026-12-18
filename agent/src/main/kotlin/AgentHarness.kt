package io.github.xlulx.pagurus.agent

import java.io.File

interface AgentHarness {
    val name: String

    /** Lowest first; empty when the agent has none. */
    val efforts: List<String>

    fun status(shell: GuestShell): AgentStatus

    fun install(shell: GuestShell, onLine: (String) -> Unit): Int

    fun downloadedBytes(rootfs: File, home: String): Long

    /** What [install] downloads in all on this [arch] (`os.arch`), from the network; null when that cannot be known. */
    fun downloadSize(arch: String): Long? = null

    /** What a stopped [install] left half downloaded. */
    fun deleteDownloads(rootfs: File, home: String) {}

    fun signIn(shell: GuestShell, onUrl: (String) -> Unit, onLine: (String) -> Unit = {}): AgentSignIn

    fun signOut(shell: GuestShell, onLine: (String) -> Unit = {}): Int

    /** The last event is always [AgentEvent.Exited]. Blocks while the process starts. */
    fun startChat(shell: GuestShell, options: ChatOptions, onEvent: (AgentEvent) -> Unit): AgentConnection

    fun isConversationId(id: String): Boolean

    fun conversationFolder(home: String, id: String): String

    /** Most recent first. */
    fun conversations(rootfs: File, home: String): List<SessionSummary>

    fun loadConversation(rootfs: File, home: String, id: String): ChatState?

    fun renameConversation(rootfs: File, home: String, id: String, title: String): Boolean

    /** Deletes the working directory and persisted history for this conversation. */
    fun deleteConversation(rootfs: File, home: String, id: String)
}

/** Writes throw IOException once it has exited; its Exited event reports that. */
interface AgentConnection {
    val isRunning: Boolean

    fun send(text: String)

    fun allow(request: AgentEvent.PermissionRequest, forSession: Boolean = false)

    fun deny(request: AgentEvent.PermissionRequest, reason: String? = null)

    fun interrupt()

    fun setPermissionMode(mode: PermissionMode)

    fun setModel(model: String?)

    fun close()

    /** True once the reader has delivered its final event. */
    fun awaitExit(timeoutMs: Long): Boolean
}

interface AgentSignIn {
    fun submitCode(code: String)

    fun cancel()

    fun await(): Int
}
