package io.github.xlulx.pagurus.ui

import android.annotation.SuppressLint
import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import io.github.xlulx.pagurus.DesktopEntry
import io.github.xlulx.pagurus.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.ceil
import kotlin.math.roundToInt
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

    /** Called once it runs or installs, for the session notification; app-wide, so that no screen can miss it. */
    @Volatile var onStart: () -> Unit = {}

    private val _installing = MutableStateFlow(false)

    /** While `pagurus-desktop install` runs: the session notification keeps the app for it. */
    val installing: StateFlow<Boolean> = _installing.asStateFlow()

    private var process: Process? = null
    private var installProcess: Process? = null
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

    /**
     * `pagurus-desktop install`, as [start] starts the desktop: null when it is blocked, a stop was asked for since
     * [stopsBefore], or the desktop or another install runs. A stop ends it, as it ends the desktop; the next install
     * repairs what it left. Its caller reads its output, or it stops once the pipe is full.
     */
    @Synchronized
    fun install(stopsBefore: Long = stops, launch: () -> Process): Process? {
        if (blocks > 0 || stops != stopsBefore) return null
        if (_run.value != DesktopRun.STOPPED || installProcess != null) return null
        val process = launch()
        installProcess = process
        _installing.value = true
        thread(isDaemon = true, name = "desktop install") {
            process.waitFor()
            installEnded(process)
        }
        onStart()
        return process
    }

    @Synchronized
    private fun installEnded(process: Process) {
        if (installProcess !== process) return
        installProcess = null
        _installing.value = false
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
        installProcess?.let(::closeInput)
        val process = process ?: return
        if (_run.value != DesktopRun.RUNNING) return
        _run.value = DesktopRun.STOPPING
        closeInput(process)
    }

    private fun closeInput(process: Process) {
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
        val running = synchronized(this) {
            blocks++
            stop()
            listOfNotNull(process, installProcess)
        }
        val block = Block()
        if (running.any { !it.waitFor(timeoutSeconds, TimeUnit.SECONDS) }) {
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
/** What `pagurus-desktop status` says. [scale] null: fitted to the screen. */
internal data class DesktopReport(val installed: Boolean, val scale: Float?, val mobileShell: Boolean)

internal fun parseDesktopStatus(output: String): DesktopReport? {
    val words = output.trim().lines().lastOrNull()?.split(' ') ?: return null
    if (words.size != 3) return null
    val installed = when (words[0]) {
        "installed" -> true
        "missing" -> false
        else -> return null
    }
    val mobile = parseDesktopShell(words[2]) ?: return null
    return DesktopReport(installed, words[1].toFloatOrNull(), mobile)
}

/** true for the mobile shell, false for the desktop one. */
internal fun parseDesktopShell(word: String): Boolean? =
    when (word.trim()) {
        "mobile" -> true
        "desktop" -> false
        else -> null
    }

/**
 * The desktop's zoom when none is chosen: Android's own size ([density], pixels per dp) for the mobile shell and on a
 * tablet, and about 1280x720 on a phone's landscape screen for the desktop one; in quarters, at least 1.
 */
internal fun desktopAutoZoom(mobileShell: Boolean, density: Float, widthPx: Int, heightPx: Int): Float {
    val longer = maxOf(widthPx, heightPx)
    val shorter = minOf(widthPx, heightPx)
    val tablet = shorter / density >= TABLET_MIN_SHORTER_SIDE.value
    val zoom = if (mobileShell || tablet) density else minOf(longer / 1280f, shorter / 720f)
    return maxOf(1f, (zoom * 4).roundToInt() / 4f)
}

/** KWin draws sharp only at a whole scale: the one at or above the zoom, which the compositor then scales down. */
internal fun desktopOutputScale(zoom: Float): Int = ceil(zoom - 0.01f).toInt().coerceIn(1, 4)

internal fun desktopScaleArgument(scale: Float?): String =
    when {
        scale == null -> "auto"
        scale % 1f == 0f -> scale.toInt().toString()
        else -> scale.toString()
    }

/**
 * The Desktop tab. Whether the desktop runs comes from [session] alone; Linux says whether it is installed.
 * [command] runs `pagurus-desktop` with arguments, [startInstall] starts `pagurus-desktop install --yes --progress`,
 * [launch] starts `pagurus-desktop run`, [prepare] starts the compositor it draws on (for the mobile shell or not),
 * [zoom] sets the scale there (Compositor.setDesktopZoom), [autoZoom] gives the shell's own, [shellReady] says
 * whether its shell is up and [show] puts it on screen.
 */
class DesktopController(
    private val scope: CoroutineScope,
    private val command: (args: List<String>, timeoutSeconds: Long) -> DesktopCommandResult,
    private val startInstall: () -> Process,
    private val launch: () -> Process,
    private val prepare: (mobileShell: Boolean) -> Boolean,
    private val shellReady: () -> Boolean,
    private val show: () -> Unit,
    private val zoom: (Float) -> Unit = {},
    private val autoZoom: (mobileShell: Boolean) -> Float = { 1f },
    private val messages: DesktopMessages,
    private val session: DesktopSession = DesktopSession.shared,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val shellPollMs: Long = 250,
) {
    var state by mutableStateOf(DesktopUiState())
        private set

    /** Set by the screen: the desktop is about to run, or to install, in the background. */
    var starting: () -> Unit = {}

    val actions = DesktopActions(
        install = ::install,
        open = ::open,
        openCompositor = { openScreen(standalone = true) },
        refresh = ::refresh,
        stop = ::stop,
        scale = ::scale,
        reset = ::reset,
    )

    /** [CHECKING]: a known status read again, as on coming back to the tab; nothing waits for it, so it is not busy. */
    private enum class Work { IDLE, CHECKING, BUSY, REFRESH_PENDING }

    private var workState = Work.IDLE

    /** Asked for during [Work.CHECKING]: it follows the check. */
    private var queued: (suspend () -> Unit)? = null
    private var pendingScale: PendingScale? = null
    private var chosen: PendingScale? = null
    private var installation: DesktopStatus? = null
    private var revision = 0

    init {
        scope.launch {
            session.run.collect {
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
        when (workState) {
            Work.IDLE -> work(quiet = installation != null) { readStatus() }
            Work.CHECKING -> Unit
            else -> workState = Work.REFRESH_PENDING
        }
    }

    /** While Linux files change: what was read may be gone, so nothing is offered until it is read again. */
    fun forgetStatus() {
        revision++
        // Linux work asks again once it ends; a read in flight is for what may be gone, so it no longer stays quiet.
        if (workState == Work.REFRESH_PENDING || workState == Work.CHECKING) workState = Work.BUSY
        queued = null
        pendingScale = null
        chosen = null
        installation = null
        // An install still running is shown until it ends.
        state = DesktopUiState(installProgress = state.installProgress)
        publish()
    }

    fun open() = openScreen(standalone = false)

    private fun openScreen(standalone: Boolean) {
        val stops = session.stops
        work { startScreen(standalone, stops) }
    }

    private suspend fun startScreen(standalone: Boolean, stops: Long) {
        // Asked for before Linux changed: nothing of it applies to what is there now.
        if (session.stops != stops) return
        if (session.run.value == DesktopRun.RUNNING) {
            if (awaitShell(stops)) show()
            return
        }
        if (!withContext(io) { prepare(state.mobileShell) }) {
            state = state.copy(message = messages.failed)
            return
        }
        applyZoom()
        if (session.stops != stops) return
        if (standalone) {
            state = state.copy(message = null)
            show()
            return
        }
        // Before it starts: it can end, with its reason, before start() returns.
        state = state.copy(message = null)
        starting()
        when (withContext(io) { session.start(stops, launch) }) {
            DesktopSession.Start.BLOCKED -> {
                state = state.copy(message = messages.linuxBusy)
                return
            }
            DesktopSession.Start.STOPPED_SINCE -> return
            DesktopSession.Start.STARTED, DesktopSession.Start.ALREADY_RUNNING -> Unit
        }
        if (awaitShell(stops)) show()
    }

    /** Shown as loading until the shell is up; false if the desktop stopped first. */
    private suspend fun awaitShell(stops: Long): Boolean {
        state = state.copy(loading = true)
        try {
            while (session.run.value == DesktopRun.RUNNING && session.stops == stops) {
                if (withContext(io) { shellReady() }) return true
                delay(shellPollMs)
            }
            return false
        } finally {
            state = state.copy(loading = false)
        }
    }

    fun stop() = session.stop()

    /** The scale chosen last: one still to be applied, or else the kept one. */
    val chosenScale: Float?
        get() = chosen.let { if (it != null) it.scale else state.scale }

    /**
     * In the background, with its progress in the state; done, the desktop's status is read again. Exit and changes
     * to Linux files stop it ([DesktopSession.stop]).
     */
    fun install() {
        val stops = session.stops
        work {
            val before = revision
            state = state.copy(message = null, installProgress = 0)
            starting()
            try {
                var started = false
                var exit: Int? = null
                var last: String? = null
                flow {
                    val process = session.install(stops, startInstall) ?: return@flow
                    started = true
                    process.inputStream.bufferedReader().useLines { lines -> lines.forEach { emit(it) } }
                    exit = process.waitFor()
                }.flowOn(io).collect { line ->
                    val percent = desktopInstallProgress(line)
                    when {
                        percent != null -> state = state.copy(installProgress = maxOf(state.installProgress ?: 0, percent))
                        line.isNotBlank() -> last = line.trim()
                    }
                }
                state = state.copy(installProgress = null)
                val stopped = session.stops != stops
                when {
                    !started && !stopped -> state = state.copy(message = messages.linuxBusy)
                    exit != 0 && !stopped -> state = state.copy(message = last ?: messages.installFailed)
                    // Linux files changed meanwhile: the status is read once they are done.
                    revision == before -> readStatus()
                }
            } finally {
                if (state.installProgress != null) state = state.copy(installProgress = null)
            }
        }
    }

    /** Chosen while other work runs, as from the desktop's menu: it follows that work, the latest choice only. */
    fun scale(scale: Float?) {
        chosen = PendingScale(scale)
        if (workState == Work.IDLE) work { applyScale(scale) } else pendingScale = chosen
    }

    private suspend fun applyScale(scale: Float?) {
        val before = revision
        val result = execute(listOf("scale", desktopScaleArgument(scale)))
        if (revision != before) return
        if (result.exit == 0) {
            state = state.copy(scale = scale, message = null)
            applyZoom()
        } else {
            readStatus()
            if (revision == before) state = state.copy(message = result.output.trim().ifEmpty { messages.scaleFailed })
        }
    }

    /** The chosen scale, or the shell's own, on the compositor; KWin draws at the whole scale at or above it. */
    private suspend fun applyZoom() {
        val zoom = chosenScale ?: autoZoom(state.mobileShell)
        zoom(zoom)
        val result = execute(listOf("output-scale", desktopOutputScale(zoom).toString()))
        if (result.exit != 0) state = state.copy(message = result.output.trim().ifEmpty { messages.scaleFailed })
    }

    private suspend fun execute(args: List<String>): DesktopCommandResult = try {
        withContext(io) { command(args, COMMAND_SECONDS) }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        DesktopCommandResult(null, e.message.orEmpty())
    }

    /**
     * Plasma's shell, mobile or desktop, switched over on the running desktop, with its own scale when none is
     * chosen. [done] runs once it has switched, with [DesktopUiState.mobileShell] updated.
     */
    fun switchShell(done: () -> Unit = {}) = work {
        val before = revision
        val result = execute(listOf("shell", "toggle"))
        if (revision != before) return@work
        val mobile = if (result.exit == 0) parseDesktopShell(result.output.trim().lines().last()) else null
        if (mobile == null) {
            state = state.copy(message = result.output.trim().ifEmpty { null })
            return@work
        }
        state = state.copy(mobileShell = mobile)
        applyZoom()
        done()
    }

    fun reset() = work {
        val before = revision
        val result = execute(listOf("reset"))
        if (revision == before) state = state.copy(message = result.output.trim().ifEmpty { null })
    }

    private suspend fun readStatus() {
        val before = revision
        val result = execute(listOf("status"))
        if (revision != before) return
        val parsed = if (result.exit == 0) parseDesktopStatus(result.output) else null
        val recovered = installation == DesktopStatus.UNREADABLE
        installation = when (parsed?.installed) {
            true -> DesktopStatus.INSTALLED
            false -> DesktopStatus.NOT_INSTALLED
            null -> DesktopStatus.UNREADABLE
        }
        state = if (parsed != null) {
            state.copy(scale = parsed.scale, mobileShell = parsed.mobileShell, message = if (recovered) null else state.message)
        } else {
            state.copy(message = result.output.trim().lines().lastOrNull()?.ifBlank { null })
        }
    }

    private fun publish() {
        val run = session.run.value
        state = state.copy(
            status = if (run == DesktopRun.STOPPED) installation else DesktopStatus.RUNNING,
            busy = (workState != Work.IDLE && workState != Work.CHECKING) || run == DesktopRun.STOPPING,
        )
    }

    private fun work(quiet: Boolean = false, block: suspend () -> Unit) {
        if (workState == Work.CHECKING && !quiet) {
            queued = block
            workState = Work.BUSY
            publish()
            return
        }
        if (workState != Work.IDLE) return
        workState = if (quiet) Work.CHECKING else Work.BUSY
        publish()
        scope.launch {
            try {
                var next: (suspend () -> Unit)? = block
                while (next != null) {
                    try {
                        next()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        state = state.copy(message = e.message ?: e.javaClass.simpleName)
                    }
                    next = followingWork()
                }
            } finally {
                workState = Work.IDLE
                queued = null
                pendingScale = null
                chosen = null
                publish()
            }
        }
    }

    private fun followingWork(): (suspend () -> Unit)? {
        queued?.let {
            queued = null
            return it
        }
        if (workState == Work.REFRESH_PENDING) {
            workState = Work.BUSY
            return ::readStatus
        }
        val scale = pendingScale ?: return null
        pendingScale = null
        return { applyScale(scale.scale) }
    }

    private class PendingScale(val scale: Float?)

    companion object {
        private const val COMMAND_SECONDS = 15L

        // The application context lives as long as the process.
        @SuppressLint("StaticFieldLeak")
        @Volatile private var instance: Pair<Context, DesktopController>? = null

        /** One per process, as the desktop is: the desktop's own menu changes its scale too. */
        fun get(context: Context): DesktopController {
            val app = context.applicationContext
            // Only tests have more than one application.
            instance?.takeIf { it.first === app }?.let { return it.second }
            return synchronized(this) {
                instance?.takeIf { it.first === app }?.second ?: create(app).also { instance = app to it }
            }
        }

        private fun create(context: Context): DesktopController {
            val linux = LinuxController.get(context)
            return DesktopController(
                scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
                command = { args, seconds -> runDesktopScript(linux, args, seconds) },
                startInstall = { linux.environment.start(listOf(DESKTOP_SCRIPT, "install", "--yes", "--progress"), desktop = true) },
                launch = { linux.environment.start(listOf(DESKTOP_SCRIPT, "run"), desktop = true) },
                prepare = { DesktopEntry.startCompositor(context, mobileShell = it) },
                shellReady = { DesktopEntry.shellReady(context) },
                show = { DesktopEntry.show(context) },
                zoom = DesktopEntry::zoom,
                autoZoom = { DesktopEntry.autoZoom(context, mobileShell = it) },
                messages = DesktopMessages(
                    failed = context.getString(R.string.desktop_start_failed),
                    stopped = context.getString(R.string.desktop_ended),
                    scaleFailed = context.getString(R.string.desktop_scale_failed),
                    linuxBusy = context.getString(R.string.desktop_linux_busy),
                    installFailed = context.getString(R.string.desktop_install_failed),
                ),
            )
        }
    }
}

data class DesktopMessages(
    val failed: String,
    val stopped: String,
    val scaleFailed: String,
    val linuxBusy: String,
    val installFailed: String,
)

/** `pagurus-desktop install --progress`: "progress PERCENT" lines; null for any other. */
internal fun desktopInstallProgress(line: String): Int? =
    line.trim().removePrefix("progress ").takeIf { it != line.trim() }?.toIntOrNull()?.coerceIn(0, 100)

private const val DESKTOP_SCRIPT = "/usr/local/bin/pagurus-desktop"

private fun runDesktopScript(linux: LinuxController, args: List<String>, timeoutSeconds: Long): DesktopCommandResult {
    val process = linux.environment.start(listOf(DESKTOP_SCRIPT) + args, desktop = true)
    process.outputStream.close()
    var output = ""
    val reader = thread(isDaemon = true, name = "pagurus-desktop") {
        try {
            output = process.inputStream.bufferedReader().use { it.readText() }
        } catch (_: IOException) {
            // The process may have been stopped on timeout.
        }
    }
    val finished = process.waitFor(timeoutSeconds, TimeUnit.SECONDS)
    if (!finished) process.destroyForcibly()
    reader.join(READ_MS)
    if (reader.isAlive) return DesktopCommandResult(null, "")
    return DesktopCommandResult(if (finished) process.exitValue() else null, output)
}

private const val READ_MS = 2_000L

@Composable
fun rememberDesktopController(): DesktopController {
    val context = LocalContext.current
    return remember { DesktopController.get(context) }
}
