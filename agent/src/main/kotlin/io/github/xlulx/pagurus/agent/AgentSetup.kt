package io.github.xlulx.pagurus.agent

import java.io.IOException
import java.util.concurrent.TimeUnit

/** stdout and stderr merged. */
fun interface GuestShell {
    fun start(command: List<String>): Process
}

internal class AgentSetup(private val shell: GuestShell) {
    fun status(): AgentStatus {
        val process = shell.start(ClaudeCode.statusCommand)
        process.outputStream.close()
        val output = StringBuilder()
        val reader = Thread({ output.append(process.inputStream.bufferedReader().readText()) }, "agent-status")
        reader.isDaemon = true
        reader.start()
        if (!process.waitFor(STATUS_TIMEOUT_S, TimeUnit.SECONDS)) {
            process.destroyForcibly()
            throw IOException("the agent did not answer in $STATUS_TIMEOUT_S s")
        }
        reader.join(2_000)
        return AgentStatus.parse(output.toString())
    }

    fun install(onLine: (String) -> Unit): Int = run(ClaudeCode.installCommand, onLine)

    fun signOut(onLine: (String) -> Unit = {}): Int = run(ClaudeCode.signOutCommand, onLine)

    /**
     * Starts sign-in: [onUrl] gets the page to open; the page completes sign-in or shows a code for
     * [SignIn.submitCode].
     */
    fun signIn(onUrl: (String) -> Unit, onLine: (String) -> Unit = {}): SignIn =
        SignIn(shell.start(ClaudeCode.signInCommand), onUrl, onLine)

    private fun run(command: List<String>, onLine: (String) -> Unit): Int {
        val process = shell.start(command)
        process.outputStream.close()
        process.inputStream.bufferedReader().forEachLine { line -> line.trim().takeIf { it.isNotEmpty() }?.let(onLine) }
        return process.waitFor()
    }

    class SignIn internal constructor(
        private val process: Process,
        onUrl: (String) -> Unit,
        onLine: (String) -> Unit,
    ) : AgentSignIn {
        private val reader = Thread({
            val seen = mutableSetOf<String>()
            // The prompt for a code has no line end, so read characters, not lines.
            val input = process.inputStream.bufferedReader()
            val line = StringBuilder()
            fun flush() {
                val text = line.toString().trim()
                line.setLength(0)
                if (text.isEmpty()) return
                onLine(text)
                SignInOutput.url(text)?.let { if (seen.add(it)) onUrl(it) }
            }
            while (true) {
                val c = input.read()
                if (c < 0) break
                if (c == '\n'.code || c == '\r'.code) flush() else line.append(c.toChar())
                if (line.endsWith("> ")) flush()
            }
            flush()
        }, "agent-sign-in").apply { isDaemon = true; start() }

        /** Passes the code shown by claude.ai, for when it does not reach Claude Code by itself. */
        override fun submitCode(code: String) {
            val writer = process.outputStream.bufferedWriter()
            writer.write(code.trim())
            writer.newLine()
            writer.flush()
        }

        override fun cancel() {
            process.destroy()
        }

        override fun await(): Int {
            val exit = process.waitFor()
            reader.join(2_000)
            return exit
        }
    }

    private companion object {
        const val STATUS_TIMEOUT_S = 60L
    }
}
