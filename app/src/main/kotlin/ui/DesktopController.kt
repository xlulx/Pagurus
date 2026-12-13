package io.github.xlulx.pagurus.ui

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import io.github.xlulx.pagurus.DesktopEntry
import io.github.xlulx.pagurus.R
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** The desktop started from the Desktop tab. One per app process, like the compositor it draws on. */
class DesktopSession {
    private val _running = MutableStateFlow(false)
    val running: StateFlow<Boolean> = _running.asStateFlow()
    private var process: Process? = null
    private var blocked = false

    /**
     * Launches it, unless Linux files are being changed: then false. [onExit] gets its exit status and the last line
     * it printed.
     */
    @Synchronized
    fun start(launch: () -> Process, onExit: (Int, String?) -> Unit): Boolean {
        if (blocked) return false
        // Launched under the lock, so that blockAndStop() also stops one being launched.
        val process = launch()
        this.process = process
        _running.value = true
        process.outputStream.close()
        // Read to the end, or the desktop would stop once the pipe is full.
        thread(isDaemon = true, name = "desktop") {
            var last: String? = null
            process.inputStream.bufferedReader().forEachLine { if (it.isNotBlank()) last = it }
            val status = process.waitFor()
            synchronized(this) {
                if (this.process === process) {
                    this.process = null
                    _running.value = false
                }
            }
            onExit(status, last)
        }
        return true
    }

    @Synchronized
    fun kill() {
        process?.destroy()
    }

    /**
     * Before Linux files change: no desktop starts until [unblock], and the running one is killed. Waits until it has
     * ended, and throws if it does not. Not on the main thread.
     */
    fun blockAndStop(timeoutSeconds: Long = STOP_SECONDS) {
        val process = synchronized(this) {
            blocked = true
            process
        } ?: return
        process.destroy()
        if (process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) return
        process.destroyForcibly()
        check(process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) { "the desktop did not stop" }
    }

    @Synchronized
    fun unblock() {
        blocked = false
    }

    companion object {
        val shared = DesktopSession()
        private const val STOP_SECONDS = 5L
    }
}

/** What `pagurus-desktop` printed and how it ended; [exit] is null if it did not end in time. */
data class DesktopCommandResult(val exit: Int?, val output: String)

/** `pagurus-desktop status`: the state and the kept scale. Null if it is not that. */
internal fun parseDesktopStatus(output: String): Pair<DesktopStatus, Float?>? {
    val words = output.trim().lines().lastOrNull()?.split(' ') ?: return null
    if (words.size != 2) return null
    val status = when (words[0]) {
        "missing" -> DesktopStatus.NOT_INSTALLED
        "stopped" -> DesktopStatus.INSTALLED
        "running" -> DesktopStatus.RUNNING
        else -> return null
    }
    return status to words[1].toFloatOrNull()
}

internal fun desktopScaleArgument(scale: Float?): String =
    when {
        scale == null -> "auto"
        scale % 1f == 0f -> scale.toInt().toString()
        else -> scale.toString()
    }

/**
 * The Desktop tab. [command] runs `pagurus-desktop` with arguments in Linux, [launch] starts the desktop,
 * [prepare] starts the compositor it draws on and [show] puts it on screen.
 */
class DesktopController(
    private val scope: CoroutineScope,
    private val command: (args: List<String>, timeoutSeconds: Long) -> DesktopCommandResult,
    private val launch: () -> Process,
    private val prepare: () -> Boolean,
    private val show: () -> Unit,
    private val messages: DesktopMessages,
    private val session: DesktopSession = DesktopSession.shared,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    var state by mutableStateOf(DesktopUiState())
        private set

    @Volatile private var stopping = false

    /** Set by the screen: opens a terminal that installs the desktop. */
    var install: () -> Unit = {}

    /** Set by the screen: the desktop now runs in the background. */
    var started: () -> Unit = {}

    val actions = DesktopActions(
        install = { install() },
        open = ::open,
        stop = ::stop,
        scale = ::scale,
        reset = ::reset,
    )

    fun refresh() = work { readStatus() }

    fun open() = work {
        // It may have ended since the status was read, or have been started elsewhere.
        readStatus()
        if (!withContext(io) { prepare() }) {
            state = state.copy(message = messages.failed)
            return@work
        }
        if (session.running.value) {
            // Ours may not have started labwc yet.
            state = state.copy(status = DesktopStatus.RUNNING)
        } else if (state.status != DesktopStatus.RUNNING) {
            stopping = false
            if (!withContext(io) { session.start(launch, ::exited) }) {
                state = state.copy(message = messages.linuxBusy)
                return@work
            }
            state = state.copy(status = DesktopStatus.RUNNING, message = null)
            started()
        }
        show()
    }

    fun stop() = work {
        stopping = true
        withContext(io) { command(listOf("stop"), COMMAND_SECONDS) }
        session.kill()
        readStatus()
    }

    fun scale(scale: Float?) = work {
        state = state.copy(scale = scale)
        val result = withContext(io) { command(listOf("scale", desktopScaleArgument(scale)), COMMAND_SECONDS) }
        state = state.copy(message = if (result.exit == 0) null else result.output.trim().ifEmpty { messages.scaleFailed })
    }

    fun reset() = work {
        val result = withContext(io) { command(listOf("reset"), COMMAND_SECONDS) }
        state = state.copy(message = result.output.trim().ifEmpty { null })
    }

    private fun exited(status: Int, last: String?) {
        scope.launch {
            if (status != 0 && !stopping) state = state.copy(message = last ?: messages.stopped)
            readStatus()
        }
    }

    private suspend fun readStatus() {
        val result = try {
            withContext(io) { command(listOf("status"), COMMAND_SECONDS) }
        } catch (e: IllegalStateException) {
            // Linux is not installed.
            DesktopCommandResult(null, e.message.orEmpty())
        }
        val parsed = parseDesktopStatus(result.output)
        state = if (parsed == null) {
            state.copy(status = null)
        } else {
            state.copy(status = parsed.first, scale = parsed.second)
        }
    }

    private fun work(block: suspend () -> Unit) {
        if (state.busy) return
        state = state.copy(busy = true)
        scope.launch {
            try {
                block()
            } catch (e: Exception) {
                state = state.copy(message = e.message ?: e.javaClass.simpleName)
            } finally {
                state = state.copy(busy = false)
            }
        }
    }

    private companion object {
        // Setting the scale waits until the desktop is on screen.
        const val COMMAND_SECONDS = 15L
    }
}

data class DesktopMessages(val failed: String, val stopped: String, val scaleFailed: String, val linuxBusy: String)

private const val DESKTOP_SCRIPT = "/usr/local/bin/pagurus-desktop"

private fun runDesktopScript(linux: LinuxController, args: List<String>, timeoutSeconds: Long): DesktopCommandResult {
    val process = linux.environment.start(listOf(DESKTOP_SCRIPT) + args, desktop = true)
    process.outputStream.close()
    val output = StringBuilder()
    val reader = thread(isDaemon = true, name = "pagurus-desktop") {
        output.append(process.inputStream.bufferedReader().readText())
    }
    val finished = process.waitFor(timeoutSeconds, TimeUnit.SECONDS)
    if (!finished) process.destroyForcibly()
    reader.join(READ_MS)
    return DesktopCommandResult(if (finished) process.exitValue() else null, output.toString())
}

private const val READ_MS = 2_000L

@Composable
fun rememberDesktopController(linux: LinuxController): DesktopController {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val messages = DesktopMessages(
        failed = stringResource(R.string.desktop_start_failed),
        stopped = stringResource(R.string.desktop_ended),
        scaleFailed = stringResource(R.string.desktop_scale_failed),
        linuxBusy = stringResource(R.string.desktop_linux_busy),
    )
    return remember {
        val app: Context = context.applicationContext
        DesktopController(
            scope = scope,
            command = { args, seconds -> runDesktopScript(linux, args, seconds) },
            launch = { linux.environment.start(listOf(DESKTOP_SCRIPT), desktop = true) },
            prepare = { DesktopEntry.startCompositor(app) },
            show = { DesktopEntry.show(context) },
            messages = messages,
        )
    }
}
