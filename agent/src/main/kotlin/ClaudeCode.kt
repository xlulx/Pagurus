package io.github.xlulx.pagurus.agent

import io.github.xlulx.pagurus.runtime.FileTrees
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** Checked against Claude Code 2.1. */
object ClaudeCode : AgentHarness {
    override val name = "Claude Code"

    override val efforts = listOf("low", "medium", "high", "xhigh", "max")

    /** Where the official installer puts it. */
    const val BINARY = "\$HOME/.local/bin/claude"

    val LAUNCH: List<String> = listOf("/bin/sh", "-c", "exec \"$BINARY\" \"\$@\"", "claude")

    val IN_FOLDER: List<String> = listOf("/bin/sh", "-c", "mkdir -p -- \"\$1\" && cd -- \"\$1\" && shift && exec \"\$@\"", "sh")

    /** The installer downloads here silently. */
    const val DOWNLOADS_DIR = ".claude/downloads"

    private fun downloads(rootfs: File, home: String) = File(rootfs, "${home.removePrefix("/")}/$DOWNLOADS_DIR")

    override fun downloadedBytes(rootfs: File, home: String): Long =
        downloads(rootfs, home).listFiles()?.filter { it.isFile }?.sumOf { it.length() } ?: 0

    /** Where the installer downloads from: `latest` names the version, and its manifest each build's size. */
    const val RELEASES_URL =
        "https://storage.googleapis.com/claude-code-dist-86c565f3-f756-42ad-8dfa-d59b1c096819/claude-code-releases"

    override fun downloadSize(arch: String): Long? = try {
        val version = fetch("$RELEASES_URL/latest").trim()
        if (VERSION.matches(version)) manifestSize(fetch("$RELEASES_URL/$version/manifest.json"), arch) else null
    } catch (e: Exception) {
        null
    }

    /** Debian's glibc build for [arch]. */
    internal fun manifestSize(manifest: String, arch: String): Long? {
        val platform = when (arch) {
            "aarch64", "arm64" -> "linux-arm64"
            "x86_64", "amd64" -> "linux-x64"
            else -> return null
        }
        return JSONObject(manifest).optJSONObject("platforms")?.optJSONObject(platform)?.optLong("size")?.takeIf { it > 0 }
    }

    private val VERSION = Regex("[0-9]+(\\.[0-9A-Za-z-]+)+")

    private fun fetch(url: String): String {
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 10_000
            connection.readTimeout = 10_000
            if (connection.responseCode != HttpURLConnection.HTTP_OK) throw IOException("HTTP ${connection.responseCode}")
            return connection.inputStream.bufferedReader().use { it.readText() }
        } finally {
            connection.disconnect()
        }
    }

    const val SETTINGS = """{"showThinkingSummaries":true}"""

    const val TODO_TOOLS_VARIABLE = "CLAUDE_CODE_ENABLE_TODO_TOOLS"

    /** Updates are left to Claude Code itself. */
    const val INSTALL_URL = "https://claude.ai/install.sh"

    internal const val NOT_INSTALLED = "PAGURUS_AGENT_NOT_INSTALLED"
    internal const val VERSION_PREFIX = "PAGURUS_AGENT_VERSION "

    val installCommand: List<String> = stoppable("curl -fsSL $INSTALL_URL | bash")

    /**
     * Runs [install] until it ends or its standard input closes. proot ignores SIGTERM, so the guest ends it: its
     * whole process group, then what it downloaded since it started, before Linux is let go.
     */
    fun stoppable(install: String): List<String> = listOf("/bin/bash", "-c", STOPPABLE, "install", install)

    private const val STOPPABLE = """
marks=${'$'}(mktemp -d) || exit
touch "${'$'}marks/since"
exec 3<&0
set -m
/bin/bash -c "set -o pipefail; ${'$'}1" </dev/null 3<&- &
child=${'$'}!
set +m
{ while read -r -u 3 _; do :; done; touch "${'$'}marks/stopped"; kill -TERM -- -"${'$'}child" 2>/dev/null; } &
watcher=${'$'}!
exec 3<&-
status=0
wait "${'$'}child" || status=${'$'}?
kill "${'$'}watcher" 2>/dev/null
if [ -e "${'$'}marks/stopped" ]; then
  status=0
  downloads="${'$'}HOME/$DOWNLOADS_DIR"
  find "${'$'}downloads" -maxdepth 1 -type f -newer "${'$'}marks/since" -delete 2>/dev/null
  if [ -n "${'$'}(find "${'$'}downloads" -maxdepth 1 -type f -newer "${'$'}marks/since" 2>/dev/null)" ]; then
    echo "Could not delete the partial download in ~/$DOWNLOADS_DIR"
    status=1
  fi
fi
rm -rf -- "${'$'}marks"
exit "${'$'}status"
"""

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
        val cwd = conversationFolder(home, id)
        val projects = listOf(cwd, home).map { ".claude/projects/${Transcripts.projectKey(it)}" }
        FileTrees.withGuestHome(rootfs, home) { directory ->
            fun remove(working: () -> Boolean) {
                for (project in projects) {
                    val removed = directory.withParent("$project/$id.jsonl") { transcript ->
                        val entry = FileTrees.entryAttributes(transcript) ?: return@withParent false
                        if (entry.isDirectory) throw IOException("Transcript is a directory: $id.jsonl")
                        val sidecar = File(transcript.parentFile!!, id)
                        FileTrees.withDeletion(transcript) { removeTranscript ->
                            FileTrees.withDeletion(sidecar) { removeSidecar ->
                                working()
                                removeSidecar()
                                removeTranscript()
                            }
                        }
                        true
                    }
                    if (removed == true) {
                        // The transcript is already gone. Empty-project cleanup is best-effort.
                        runCatching { directory.withParent(project) { Files.deleteIfExists(it.toPath()) } }
                        return
                    }
                }
                working()
            }
            val visited = directory.withParent(cwd.removePrefix("$home/")) { folder ->
                FileTrees.withDeletion(folder, ::remove)
            }
            if (visited == null) remove { false }
        }
    }

    /** `--permission-prompt-tool stdio` is used by the SDKs and not in `--help`. */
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
        // Newer models send thinking empty unless summaries are asked for. A setting, not the hidden
        // --thinking-display flag: a version without it ignores the setting instead of refusing to start.
        add("--settings"); add(SETTINGS)
    }
}

data class AgentStatus(
    val installed: Boolean,
    val version: String? = null,
    val signedIn: Boolean = false,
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
