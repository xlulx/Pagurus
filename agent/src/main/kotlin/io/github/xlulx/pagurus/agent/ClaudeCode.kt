package io.github.xlulx.pagurus.agent

import org.json.JSONObject
import java.io.File

/**
 * Claude Code inside the Linux environment: where it lives and the commands
 * that install it, read its state and sign in and out. Checked against
 * Claude Code 2.1 (`claude auth login|logout|status`).
 */
object ClaudeCode {
    /** Where the official installer puts it (the guest's ~/.local/bin). */
    const val BINARY = "/root/.local/bin/claude"

    /**
     * Where the installer downloads Claude Code before installing it. It
     * prints nothing while downloading (about 200 MB), so the app shows the
     * size of what is there instead.
     */
    const val DOWNLOADS_DIR = "/root/.claude/downloads"

    /** Bytes downloaded so far into [DOWNLOADS_DIR] of [rootfs]. */
    fun downloadedBytes(rootfs: File): Long =
        File(rootfs, DOWNLOADS_DIR.removePrefix("/")).listFiles()?.filter { it.isFile }?.sumOf { it.length() } ?: 0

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
        "if [ -x $BINARY ]; then echo \"$VERSION_PREFIX\$($BINARY --version 2>/dev/null)\"; " +
            "$BINARY auth status --json 2>/dev/null; else echo $NOT_INSTALLED; fi",
    )

    /** Signs in with a Claude account (Pro/Max); prints a claude.ai URL to open. */
    val signInCommand: List<String> = listOf(BINARY, "auth", "login", "--claudeai")

    val signOutCommand: List<String> = listOf(BINARY, "auth", "logout")

    /**
     * A chat session that reads messages from stdin and reports events on
     * stdout as JSON lines ([AgentInput], [AgentEvent]). Permission requests
     * come as `control_request` events through `--permission-prompt-tool stdio`,
     * which is what the Agent SDKs use; it is not in `claude --help`.
     */
    fun chatCommand(options: ChatOptions): List<String> = buildList {
        // Turns on the task list tools (TaskCreate, TaskUpdate, ...), which -p mode leaves out; the chat
        // shows the list. Not documented: without it the agent just keeps no list.
        add("/usr/bin/env")
        add("$TODO_TOOLS_VARIABLE=1")
        add(BINARY)
        add("-p")
        add("--input-format"); add("stream-json")
        add("--output-format"); add("stream-json")
        add("--verbose")
        add("--include-partial-messages")
        // Tells when Claude Code hands a message to the agent, so a queued one can show as such.
        add("--replay-user-messages")
        add("--permission-mode"); add(options.permissionMode.cliName)
        add("--permission-prompt-tool"); add("stdio")
        options.model?.let { add("--model"); add(it) }
        options.effort?.let { add("--effort"); add(it) }
        options.resume?.let { add("--resume"); add(it) }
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
