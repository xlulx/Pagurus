package io.github.xlulx.pagurus.agent

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Claude Code in the guest: paths and commands (checked against 2.1). */
object ClaudeCode : AgentHarness {
    override val name = "Claude Code"

    override val efforts = listOf("low", "medium", "high", "xhigh", "max")

    /** Where the official installer puts it: ~/.local/bin of the guest user (root's or pagurus'), for a shell. */
    const val BINARY = "\$HOME/.local/bin/claude"

    val LAUNCH: List<String> = listOf("/bin/sh", "-c", "exec \"$BINARY\" \"\$@\"", "claude")

    val IN_FOLDER: List<String> = listOf("/bin/sh", "-c", "mkdir -p -- \"\$1\" && cd -- \"\$1\" && shift && exec \"\$@\"", "sh")

    /** The installer downloads here silently (~200 MB), in the home; the app shows the size as progress. */
    const val DOWNLOADS_DIR = ".claude/downloads"

    override fun downloadedBytes(rootfs: File, home: String): Long =
        File(rootfs, "${home.removePrefix("/")}/$DOWNLOADS_DIR").listFiles()?.filter { it.isFile }?.sumOf { it.length() } ?: 0

    const val SETTINGS = """{"showThinkingSummaries":true}"""

    const val TODO_TOOLS_VARIABLE = "CLAUDE_CODE_ENABLE_TODO_TOOLS"

    /** The official installer. Updates are left to Claude Code itself. */
    const val INSTALL_URL = "https://claude.ai/install.sh"

    internal const val NOT_INSTALLED = "PAGURUS_AGENT_NOT_INSTALLED"
    internal const val VERSION_PREFIX = "PAGURUS_AGENT_VERSION "

    val installCommand: List<String> =
        listOf("/bin/bash", "-c", "set -o pipefail; curl -fsSL $INSTALL_URL | bash")

    val statusCommand: List<String> = listOf(
        "/bin/sh", "-c",
        "if [ -x \"$BINARY\" ]; then echo \"$VERSION_PREFIX\$(\"$BINARY\" --version 2>/dev/null)\"; " +
            "\"$BINARY\" auth status --json 2>/dev/null; else echo $NOT_INSTALLED; fi",
    )

    val signInCommand: List<String> = LAUNCH + listOf("auth", "login", "--claudeai")

    val signOutCommand: List<String> = LAUNCH + listOf("auth", "logout")

    override fun status(shell: GuestShell): AgentStatus = AgentSetup(shell).status()

    override fun install(shell: GuestShell, onLine: (String) -> Unit): Int = AgentSetup(shell).install(onLine)

    override fun signIn(shell: GuestShell, onUrl: (String) -> Unit, onLine: (String) -> Unit): AgentSignIn =
        AgentSetup(shell).signIn(onUrl, onLine)

    override fun signOut(shell: GuestShell, onLine: (String) -> Unit): Int = AgentSetup(shell).signOut(onLine)

    override fun startChat(shell: GuestShell, options: ChatOptions, onEvent: (AgentEvent) -> Unit): AgentConnection =
        AgentSession.start(shell, options, onEvent)

    override fun isConversationId(id: String): Boolean = Transcripts.isSessionId(id)

    override fun conversationFolder(home: String, id: String): String = Transcripts.folder(home, id)

    override fun conversations(rootfs: File, home: String): List<SessionSummary> = Transcripts.listAll(rootfs, home)

    override fun loadConversation(rootfs: File, home: String, id: String): ChatState? {
        val directory = Transcripts.directoryOf(rootfs, home, id) ?: return null
        return Transcripts.load(directory, id)?.copy(cwd = Transcripts.cwdOf(rootfs, home, id))
    }

    override fun renameConversation(rootfs: File, home: String, id: String, title: String): Boolean =
        Transcripts.directoryOf(rootfs, home, id)?.let { Transcripts.rename(it, id, title) } ?: false

    override fun deleteConversation(rootfs: File, home: String, id: String) {
        if (!Transcripts.isSessionId(id)) return
        Transcripts.directoryOf(rootfs, home, id)?.let { directory ->
            Transcripts.delete(directory, id)
            if (directory.list()?.isEmpty() == true) directory.delete()
        }
    }

    /**
     * Chat over stream-json. Permission requests come through `--permission-prompt-tool stdio` (used by the
     * SDKs, not in `--help`).
     */
    fun chatCommand(options: ChatOptions): List<String> = buildList {
        options.cwd?.let { addAll(IN_FOLDER); add(it) }
        // Turns on the task list tools (TaskCreate, TaskUpdate, ...), which -p mode leaves out; the chat
        // shows the list. Not documented: without it the agent just keeps no list.
        add("/usr/bin/env")
        add("$TODO_TOOLS_VARIABLE=1")
        addAll(LAUNCH)
        add("-p")
        add("--input-format"); add("stream-json")
        add("--output-format"); add("stream-json")
        add("--verbose")
        add("--include-partial-messages")
        // Tells when Claude Code hands a message to the agent, so a queued one can show as such.
        add("--replay-user-messages")
        add("--permission-mode"); add(startMode(options).cliName)
        // Lets set_permission_mode switch to bypass later in the session. As root Claude Code exits with it.
        if (options.bypassAllowed) add("--allow-dangerously-skip-permissions")
        add("--permission-prompt-tool"); add("stdio")
        options.model?.let { add("--model"); add(it) }
        options.effort?.let { add("--effort"); add(it) }
        options.resume?.let { add("--resume"); add(it) }
        options.sessionId?.let { add("--session-id"); add(it) }
        options.appendSystemPrompt?.let { add("--append-system-prompt"); add(it) }
        // Newer models send thinking empty unless summaries are asked for. A setting, not the hidden
        // --thinking-display flag: a version without it ignores the setting instead of refusing to start.
        add("--settings"); add(settings(options))
    }

    fun startMode(options: ChatOptions): PermissionMode =
        options.permissionMode.takeIf { it != PermissionMode.BYPASS || options.bypassAllowed } ?: PermissionMode.MANUAL

    /** The app asks the user before each [AppTool] call itself, so Claude Code is told not to ask too. */
    fun settings(options: ChatOptions): String {
        if (options.appTools.isEmpty()) return SETTINGS
        val allow = JSONArray(options.appTools.map { AppTools.qualifiedName(it.name) })
        return JSONObject(SETTINGS).put("permissions", JSONObject().put("allow", allow)).toString()
    }
}

data class AgentStatus(
    val installed: Boolean,
    /** As Claude Code prints it, e.g. "2.1.333 (Claude Code)". */
    val version: String? = null,
    val signedIn: Boolean = false,
    /** e.g. "claude.ai" or "oauth_token"; null when unknown. */
    val authMethod: String? = null,
) {
    companion object {
        val NOT_INSTALLED = AgentStatus(installed = false)

        fun parse(output: String): AgentStatus {
            if (output.lines().any { it.trim() == ClaudeCode.NOT_INSTALLED }) return NOT_INSTALLED
            val version = output.lines()
                .firstOrNull { it.startsWith(ClaudeCode.VERSION_PREFIX) }
                ?.removePrefix(ClaudeCode.VERSION_PREFIX)?.trim()?.takeIf { it.isNotEmpty() }
            val start = output.indexOf('{')
            val end = output.lastIndexOf('}')
            val json = if (start in 0 until end) runCatching { JSONObject(output.substring(start, end + 1)) }.getOrNull() else null
            return AgentStatus(
                installed = true,
                version = version,
                signedIn = json?.optBoolean("loggedIn", false) ?: false,
                authMethod = json?.optString("authMethod")?.takeIf { it.isNotEmpty() },
            )
        }
    }
}

object SignInOutput {
    private val URL = Regex("""https://(?:claude\.ai|console\.anthropic\.com)/\S+""")

    fun url(line: String): String? = URL.find(line)?.value?.trimEnd('.', ',', ')', '"', '\'')
}
