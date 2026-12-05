package io.github.xlulx.pagurus.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Runs AgentSetup against shell scripts that print what Claude Code 2.1 prints, instead of a real Linux
 * environment.
 */
class AgentSetupTest {
    /** A shell that answers each Claude Code command with a script. */
    private class FakeShell(private val scripts: Map<List<String>, String>) : GuestShell {
        val started = CopyOnWriteArrayList<List<String>>()
        override fun start(command: List<String>): Process {
            started += command
            val script = scripts[command] ?: error("unexpected command $command")
            return ProcessBuilder("sh", "-c", script).redirectErrorStream(true).start()
        }
    }

    @Test
    fun `status parses version and auth status`() {
        val output = """
            PAGURUS_AGENT_VERSION 2.1.333 (Claude Code)
            {
              "loggedIn": true,
              "authMethod": "claude.ai",
              "apiProvider": "firstParty"
            }
        """.trimIndent()
        assertEquals(AgentStatus(true, "2.1.333 (Claude Code)", true, "claude.ai"), AgentStatus.parse(output))
    }

    @Test
    fun `status when not installed or not signed in`() {
        assertEquals(AgentStatus.NOT_INSTALLED, AgentStatus.parse("PAGURUS_AGENT_NOT_INSTALLED\n"))
        val signedOut = AgentStatus.parse("PAGURUS_AGENT_VERSION 2.1.333 (Claude Code)\n{\"loggedIn\": false}\n")
        assertTrue(signedOut.installed)
        assertFalse(signedOut.signedIn)
        // A Claude Code that prints no JSON is installed but not known to be signed in.
        assertEquals(AgentStatus(true, "2.1.333 (Claude Code)"), AgentStatus.parse("PAGURUS_AGENT_VERSION 2.1.333 (Claude Code)\n"))
    }

    @Test
    fun `status runs the status command`() {
        val shell = FakeShell(mapOf(ClaudeCode.statusCommand to "echo 'PAGURUS_AGENT_VERSION 2.0.1'; echo '{\"loggedIn\":true}'"))
        val status = AgentSetup(shell).status()
        assertEquals("2.0.1", status.version)
        assertTrue(status.signedIn)
    }

    @Test
    fun `install streams the installer output and returns its exit code`() {
        val shell = FakeShell(mapOf(ClaudeCode.installCommand to "echo 'Setting up Claude Code...'; echo; echo 'Claude Code installed'; exit 0"))
        val lines = mutableListOf<String>()
        assertEquals(0, AgentSetup(shell).install { lines += it })
        assertEquals(listOf("Setting up Claude Code...", "Claude Code installed"), lines)
    }

    @Test
    fun `sign-in finds the URL in the prompt and takes a pasted code`() {
        // What `claude auth login --claudeai` prints when no browser opens,
        // ending with a prompt that has no line end.
        val script = """
            echo 'Opening browser to sign in…'
            echo "If the browser didn't open, visit:"
            echo 'https://claude.ai/oauth/authorize?code=true&client_id=abc&state=xyz'
            printf 'Paste code here if prompted > '
            read code
            [ "${'$'}code" = "abc#123" ] && echo 'Login successful.' && exit 0
            exit 1
        """.trimIndent()
        val shell = FakeShell(mapOf(ClaudeCode.signInCommand to script))
        val urls = CopyOnWriteArrayList<String>()
        val prompted = CountDownLatch(1)
        val signIn = AgentSetup(shell).signIn(onUrl = { urls += it }, onLine = { if (it.startsWith("Paste code")) prompted.countDown() })

        assertTrue(prompted.await(10, TimeUnit.SECONDS))
        signIn.submitCode(" abc#123 ")

        assertEquals(0, signIn.await())
        assertEquals(listOf("https://claude.ai/oauth/authorize?code=true&client_id=abc&state=xyz"), urls)
    }

    @Test
    fun `a cancelled sign-in ends`() {
        val shell = FakeShell(mapOf(ClaudeCode.signInCommand to "echo https://claude.ai/oauth/authorize?x=1; sleep 30"))
        val signIn = AgentSetup(shell).signIn(onUrl = {})
        signIn.cancel()
        assertTrue(signIn.await() != 0)
    }

    @Test
    fun `downloadedBytes sums the installer's downloads`() {
        val rootfs = kotlin.io.path.createTempDirectory("rootfs").toFile()
        try {
            assertEquals(0L, ClaudeCode.downloadedBytes(rootfs, "/home/pagurus"))
            val dir = java.io.File(rootfs, "home/pagurus/.claude/downloads").apply { mkdirs() }
            java.io.File(dir, "claude-2.1.333-linux-arm64").writeBytes(ByteArray(3000))
            assertEquals(3000L, ClaudeCode.downloadedBytes(rootfs, "/home/pagurus"))
            assertEquals(0L, ClaudeCode.downloadedBytes(rootfs, "/root"))
        } finally {
            rootfs.deleteRecursively()
        }
    }

    @Test
    fun `url finds claude ai and console pages only`() {
        assertEquals("https://claude.ai/oauth/authorize?a=1", SignInOutput.url("visit: https://claude.ai/oauth/authorize?a=1."))
        assertEquals("https://console.anthropic.com/oauth/x", SignInOutput.url("https://console.anthropic.com/oauth/x"))
        assertNull(SignInOutput.url("see https://example.com/phish"))
    }
}
