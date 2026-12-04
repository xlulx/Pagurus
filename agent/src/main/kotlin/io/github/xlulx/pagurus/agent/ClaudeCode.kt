package io.github.xlulx.pagurus.agent

import org.json.JSONObject
import java.io.File

/** Claude Code in the guest: paths and commands (checked against 2.1). */
object ClaudeCode {
    /** Where the official installer puts it: ~/.local/bin of the guest user (root's or pagurus'), for a shell. */
    const val BINARY = "\$HOME/.local/bin/claude"

    /** Runs [BINARY] with the arguments that follow. */
    val LAUNCH: List<String> = listOf("/bin/sh", "-c", "exec \"$BINARY\" \"\$@\"", "claude")

    /** Makes the folder that follows, then runs the rest of the command in it. */
    val IN_FOLDER: List<String> = listOf("/bin/sh", "-c", "mkdir -p -- \"\$1\" && cd -- \"\$1\" && shift && exec \"\$@\"", "sh")

    /** The installer downloads here silently (~200 MB), in the home; the app shows the size as progress. */
    const val DOWNLOADS_DIR = ".claude/downloads"

    /** Bytes downloaded so far into [DOWNLOADS_DIR] of [home] in [rootfs]. */
    fun downloadedBytes(rootfs: File, home: String): Long =
        File(rootfs, "${home.removePrefix("/")}/$DOWNLOADS_DIR").listFiles()?.filter { it.isFile }?.sumOf { it.length() } ?: 0

    const val TODO_TOOLS_VARIABLE = "CLAUDE_CODE_ENABLE_TODO_TOOLS"

    /** Effort levels `--effort` takes, lowest first. */
    val EFFORTS = listOf("low", "medium", "high", "xhigh", "max")

    /** The official installer. Updates are left to Claude Code itself. */
    const val INSTALL_URL = "https://claude.ai/install.sh"

    internal const val NOT_INSTALLED = "PAGURUS_AGENT_NOT_INSTALLED"
    internal const val VERSION_PREFIX = "PAGURUS_AGENT_VERSION "

    val installCommand: List<String> =
        listOf("/bin/bash", "-c", "set -o pipefail; curl -fsSL $INSTALL_URL | bash")

    /** Prints the version and `auth status --json`, or a marker when not installed. */
    val statusCommand: List<String> = listOf(
        "/bin/sh", "-c",
        "if [ -x \"$BINARY\" ]; then echo \"$VERSION_PREFIX\$(\"$BINARY\" --version 2>/dev/null)\"; " +
            "\"$BINARY\" auth status --json 2>/dev/null; else echo $NOT_INSTALLED; fi",
    )

    /** Signs in with a Claude account (Pro/Max); prints a claude.ai URL to open. */
    val signInCommand: List<String> = LAUNCH + listOf("auth", "login", "--claudeai")

    val signOutCommand: List<String> = LAUNCH + listOf("auth", "logout")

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
        val mode = options.permissionMode.takeIf { it != PermissionMode.BYPASS || options.bypassAllowed } ?: PermissionMode.MANUAL
        add("--permission-mode"); add(mode.cliName)
        // Lets set_permission_mode switch to bypass later in the session. As root Claude Code exits with it.
        if (options.bypassAllowed) add("--allow-dangerously-skip-permissions")
        add("--permission-prompt-tool"); add("stdio")
        options.model?.let { add("--model"); add(it) }
        options.effort?.let { add("--effort"); add(it) }
        options.resume?.let { add("--resume"); add(it) }
        options.sessionId?.let { add("--session-id"); add(it) }
        options.appendSystemPrompt?.let { add("--append-system-prompt"); add(it) }
    }
}

/** What the app knows about the agent in the Linux environment. */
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

        /** Parses the output of [ClaudeCode.statusCommand]. Unknown fields are ignored. */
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

/** Reads the sign-in command's output. */
object SignInOutput {
    private val URL = Regex("""https://(?:claude\.ai|console\.anthropic\.com)/\S+""")

    /** The sign-in page to open, if [line] holds one. */
    fun url(line: String): String? = URL.find(line)?.value?.trimEnd('.', ',', ')', '"', '\'')
}
