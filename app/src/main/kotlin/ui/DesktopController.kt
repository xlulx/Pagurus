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
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

enum class DesktopRun { STOPPED, RUNNING, STOPPING }

/** How a desktop ended: its exit status, the last line it printed, and whether it was asked to stop. */
data class DesktopEnd(val id: Long, val status: Int, val lastLine: String?, val requested: Boolean)

/**
 * The only owner of the desktop, one per app process like the compositor it draws on. The desktop runs while the
 * standard input of the process that started it is open (`pagurus-desktop run`): proot ignores SIGTERM, and SIGKILL
 * leaves the Linux processes running untraced, so it is never killed.
 */
class DesktopSession {
    enum class Start { STARTED, ALREADY_RUNNING, BLOCKED, STOPPED_SINCE }

    private val _run = MutableStateFlow(DesktopRun.STOPPED)
    val run: StateFlow<DesktopRun> = _run.asStateFlow()

    private val _ended = MutableStateFlow<DesktopEnd?>(null)

    /** The last end, set before [run] becomes STOPPED. */
    val ended: StateFlow<DesktopEnd?> = _ended.asStateFlow()

    /** Called once it runs, for the session notification; app-wide, so that no screen can miss it. */
    @Volatile var onStart: () -> Unit = {}

    private var process: Process? = null
    private var blocks = 0
    private var ends = 0L

    /** Every stop asked for, even with none running: one asked for while a start was on its way cancels that start. */
    @get:Synchronized
    var stops = 0L
        private set

    /** [stopsBefore]: [stops] when the start was asked for; none starts if a stop was asked for since. */
    @Synchronized
    fun start(stopsBefore: Long = stops, launch: () -> Process): Start {
        if (blocks > 0) return Start.BLOCKED
        if (stops != stopsBefore) return Start.STOPPED_SINCE
        if (_run.value != DesktopRun.STOPPED) return Start.ALREADY_RUNNING
        // Launched under the lock, so that blockAndStop() also stops one being launched.
        val process = launch()
        this.process = process
        _run.value = DesktopRun.RUNNING
        thread(isDaemon = true, name = "desktop") { watch(process) }
        onStart()
        return Start.STARTED
    }

    private fun watch(process: Process) {
        var last: String? = null
        // Read to the end, or the desktop would stop once the pipe is full.
        process.inputStream.bufferedReader().forEachLine { if (it.isNotBlank()) last = it }
        val status = process.waitFor()
        synchronized(this) {
            _ended.value = DesktopEnd(++ends, status, last, requested = _run.value == DesktopRun.STOPPING)
            this.process = null
            _run.value = DesktopRun.STOPPED
        }
    }

    /** Asks it to stop; [run] says when it has. */
    @Synchronized
    fun stop() {
        stops++
        val process = process ?: return
        if (_run.value != DesktopRun.RUNNING) return
        _run.value = DesktopRun.STOPPING
        try {
            process.outputStream.close()
        } catch (_: IOException) {
            // Already ended.
        }
    }

    /**
     * Before Linux files change: the running desktop stops, and none starts until the returned block is closed.
     * Waits until it has ended, and throws if it does not. Not on the main thread.
     */
    fun blockAndStop(timeoutSeconds: Long = STOP_SECONDS): AutoCloseable {
        val process = synchronized(this) {
            blocks++
            stop()
            process
        }
        val block = Block()
        if (process != null && !process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
            block.close()
            throw IllegalStateException("the desktop did not stop")
        }
        return block
    }

    private inner class Block : AutoCloseable {
        private var closed = false

        override fun close() = synchronized(this@DesktopSession) {
            if (!closed) {
                closed = true
                blocks--
            }
        }
    }

    companion object {
        val shared = DesktopSession()
        private const val STOP_SECONDS = 10L
    }
}

/** What `pagurus-desktop` printed and how it ended; [exit] is null if it did not end in time. */
data class DesktopCommandResult(val exit: Int?, val output: String)

/** `pagurus-desktop status`: whether it is installed, and the kept scale. Null if it is not that. */
internal fun parseDesktopStatus(output: String): Pair<Boolean, Float?>? {
    val words = output.trim().lines().lastOrNull()?.split(' ') ?: return null
    if (words.size != 2) return null
    val installed = when (words[0]) {
        "installed" -> true
        "missing" -> false
        else -> return null
    }
    return installed to words[1].toFloatOrNull()
}

internal fun desktopScaleArgument(scale: Float?): String =
    when {
        scale == null -> "auto"
        scale % 1f == 0f -> scale.toInt().toString()
        else -> scale.toString()
    }

/**
 * The Desktop tab. Whether the desktop runs comes from [session] alone; Linux says whether it is installed.
 * [command] runs `pagurus-desktop` with arguments, [launch] starts `pagurus-desktop run`, [prepare] starts the
 * compositor it draws on and [show] puts it on screen.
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

    /** Set by the screen: opens a terminal that installs the desktop. */
    var install: () -> Unit = {}

    /** Set by the screen: the desktop is about to run in the background. */
    var starting: () -> Unit = {}

    val actions = DesktopActions(
        install = { install() },
        open = ::open,
        refresh = ::refresh,
        stop = ::stop,
        scale = ::scale,
        reset = ::reset,
    )

    private var installed: Boolean? = null
    private var unreadable = false
    private var refreshAfter = false

    /** Counts forgotten statuses: one read before is not offered. */
    private var statusRead = 0
    private var run = session.run.value
    private var working = false

    init {
        scope.launch {
            session.run.collect { now ->
                run = now
                publish()
            }
        }
        scope.launch {
            // Ends before this screen are not its news.
            val before = session.ended.value?.id
            session.ended.collect { end ->
                if (end != null && end.id != before && !end.requested) {
                    state = state.copy(message = end.lastLine ?: messages.stopped)
                }
            }
        }
    }

    fun refresh() {
        // Asked for while other work runs, as on coming back to the tab: it follows that work.
        if (working) refreshAfter = true else work { readStatus() }
    }

    /** While Linux files change: what was read may be gone, so nothing is offered until it is read again. */
    fun forgetStatus() {
        statusRead++
        installed = null
        unreadable = false
        publish()
    }

    fun open() = work {
        if (session.run.value == DesktopRun.RUNNING) {
            show()
            return@work
        }
        val stops = session.stops
        if (!withContext(io) { prepare() }) {
            state = state.copy(message = messages.failed)
            return@work
        }
        // Before it starts: it can end, with its reason, before start() returns.
        state = state.copy(message = null)
        starting()
        when (withContext(io) { session.start(stops, launch) }) {
            DesktopSession.Start.BLOCKED -> {
                state = state.copy(message = messages.linuxBusy)
                return@work
            }
            DesktopSession.Start.STOPPED_SINCE -> return@work
            DesktopSession.Start.STARTED, DesktopSession.Start.ALREADY_RUNNING -> Unit
        }
        show()
    }

    fun stop() = session.stop()

    fun scale(scale: Float?) = work {
        state = state.copy(scale = scale)
        val now = if (session.run.value == DesktopRun.RUNNING) listOf("--now") else emptyList()
        val result = withContext(io) { command(listOf("scale") + now + desktopScaleArgument(scale), COMMAND_SECONDS) }
        state = state.copy(message = if (result.exit == 0) null else result.output.trim().ifEmpty { messages.scaleFailed })
    }

    fun reset() = work {
        val result = withContext(io) { command(listOf("reset"), COMMAND_SECONDS) }
        state = state.copy(message = result.output.trim().ifEmpty { null })
    }

    private suspend fun readStatus() {
        val read = statusRead
        val result = try {
            withContext(io) { command(listOf("status"), COMMAND_SECONDS) }
        } catch (e: IllegalStateException) {
            // Linux is not installed.
            DesktopCommandResult(null, e.message.orEmpty())
        }
        if (read != statusRead) return
        val parsed = parseDesktopStatus(result.output)
        val wasUnreadable = unreadable
        installed = parsed?.first
        unreadable = parsed == null
        state = if (parsed != null) {
            // Its own message goes with it; any other, such as why the desktop ended, stays.
            state.copy(scale = parsed.second, message = if (wasUnreadable) null else state.message)
        } else {
            state.copy(message = result.output.trim().lines().lastOrNull()?.ifBlank { null })
        }
    }

    private fun publish() {
        state = state.copy(
            status = when {
                run != DesktopRun.STOPPED -> DesktopStatus.RUNNING
                installed == true -> DesktopStatus.INSTALLED
                installed == false -> DesktopStatus.NOT_INSTALLED
                unreadable -> DesktopStatus.UNREADABLE
                else -> null
            },
            busy = working || run == DesktopRun.STOPPING,
        )
    }

    private fun work(block: suspend () -> Unit) {
        if (working) return
        working = true
        publish()
        scope.launch {
            try {
                block()
            } catch (e: Exception) {
                state = state.copy(message = e.message ?: e.javaClass.simpleName)
            } finally {
                working = false
                publish()
                if (refreshAfter) {
                    refreshAfter = false
                    refresh()
                }
            }
        }
    }

    private companion object {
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
            launch = { linux.environment.start(listOf(DESKTOP_SCRIPT, "run"), desktop = true) },
            prepare = { DesktopEntry.startCompositor(app) },
            show = { DesktopEntry.show(context) },
            messages = messages,
        )
    }
}
