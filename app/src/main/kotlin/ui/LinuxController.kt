package io.github.xlulx.pagurus.ui

import android.annotation.SuppressLint
import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import io.github.xlulx.pagurus.DesktopEntry
import io.github.xlulx.pagurus.runtime.DiskUsage
import io.github.xlulx.pagurus.runtime.Downloader
import io.github.xlulx.pagurus.runtime.FastPathStatus
import io.github.xlulx.pagurus.runtime.HomeBackup
import io.github.xlulx.pagurus.runtime.LinuxEnvironment
import io.github.xlulx.pagurus.runtime.LinuxGate
import io.github.xlulx.pagurus.runtime.RootfsArchive
import io.github.xlulx.pagurus.storage.HomeDocumentsProvider
import io.github.xlulx.pagurus.terminal.TerminalTabs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.time.LocalDate
import java.util.Locale
import java.util.concurrent.TimeUnit

sealed interface Busy {
    data object Checking : Busy
    data class Downloading(val done: Long, val total: Long) : Busy
    data object Copying : Busy
    /** [read] of the archive's [total] bytes; [total] 0 when not known. */
    data class Unpacking(val files: Int, val read: Long = 0, val total: Long = 0) : Busy
    data object Running : Busy
    data object Removing : Busy
    data object Cleaning : Busy
    data class BackingUp(val bytes: Long) : Busy
    /** [checking]: the backup is read once to check it before anything is written. */
    data class Restoring(val bytes: Long, val checking: Boolean = false) : Busy
}

/** The defaults do nothing, for previews and tests. */
data class LinuxActions(
    val install: () -> Unit = {},
    val installFromFile: () -> Unit = {},
    val runTest: () -> Unit = {},
    val reset: () -> Unit = {},
    val remove: () -> Unit = {},
    val cleanUp: () -> Unit = {},
    val update: () -> Unit = {},
    val backUp: () -> Unit = {},
    val restore: () -> Unit = {},
    val stopInstall: () -> Unit = {},
)

/** One figure for an install from the network: the download, then the unpacking. Null when no install runs. */
fun linuxInstallPercent(busy: Busy?): Int? = when (busy) {
    Busy.Checking, Busy.Copying -> 0
    is Busy.Downloading -> share(busy.done, busy.total, 0, DOWNLOAD_SHARE)
    is Busy.Unpacking -> share(busy.read, busy.total, DOWNLOAD_SHARE, 100)
    else -> null
}

/** The download's part of the bar; the unpacking takes less on most connections. */
private const val DOWNLOAD_SHARE = 70

/** 100 only once Linux is there: until then it can still fail. */
private fun share(done: Long, total: Long, from: Int, to: Int): Int =
    if (total <= 0) from else (from + done.coerceIn(0, total) * (to - from) / total).toInt().coerceAtMost(99)

data class LinuxUiState(
    val installedVersion: String? = null,
    val update: String? = null,
    val fastPath: FastPathStatus? = null,
    val home: String? = null,
    val diskUsage: DiskUsage? = null,
    val busy: Busy? = null,
    val output: String = "",
    val backupOutput: String = "",
    /** Asked to stop: it stops at the next step it reports. */
    val stopping: Boolean = false,
)

class LinuxController(
    val environment: LinuxEnvironment,
    private val scope: CoroutineScope,
    private val gate: LinuxGate = LinuxGate.shared,
) {
    var state by mutableStateOf(LinuxUiState(environment.installer.installed()?.version, home = home()))
        private set

    private var measuring: Job? = null

    /** Set by [rememberLinuxController]. */
    internal var pickArchive: () -> Unit = {}

    /** Set by [rememberLinuxController]. */
    internal var pickBackupTarget: (String) -> Unit = {}

    /** Set by [rememberLinuxController]. */
    internal var pickBackup: () -> Unit = {}

    /** Main thread. */
    internal var stopSessions: () -> Unit = {}

    internal var rootfsChanged: () -> Unit = {}

    /** The file behind a backup picked from Linux's own documents. */
    internal var backupInLinux: (Uri) -> InputStream? = { null }

    private var checkedForUpdate = false

    /** Held from [maintain] until [work] ends. */
    @Volatile private var maintenance: LinuxGate.Maintenance? = null

    @Volatile private var desktopBlock: AutoCloseable? = null

    init {
        setUpUser()
    }

    /** In the background, so a terminal doesn't wait for it (the first time, root's home moves into the user's). */
    private fun setUpUser() {
        if (environment.installer.installed() == null) return
        scope.launch(Dispatchers.IO) {
            try {
                environment.setUpUser()
            } catch (e: Exception) {
                // Tried again when a process starts, which reports the error.
            }
        }
    }

    fun checkForUpdate() {
        if (checkedForUpdate || state.installedVersion == null) return
        checkedForUpdate = true
        scope.launch {
            val installed = environment.installer.installed() ?: return@launch
            val latest = withContext(Dispatchers.IO) { environment.latestRootfs() } ?: return@launch
            if (LinuxEnvironment.updateAvailable(installed, latest)) state = state.copy(update = latest.version)
        }
    }

    /** In the background: a rootfs has tens of thousands of files. */
    fun refreshDiskUsage() {
        measuring?.cancel()
        if (state.installedVersion == null) return
        measuring = scope.launch {
            val usage = withContext(Dispatchers.IO) { runCatching { environment.diskUsage() }.getOrNull() }
            state = state.copy(diskUsage = usage)
        }
    }

    fun refreshFastPath(recheck: Boolean = false) {
        if (state.installedVersion == null) return
        state = state.copy(fastPath = if (recheck) FastPathStatus.Checking else environment.fastPathStatus())
        scope.launch {
            val status = try {
                withContext(Dispatchers.IO) {
                    if (recheck) environment.recheckFastPath()
                    environment.checkFastPath()
                }
            } catch (e: Exception) {
                FastPathStatus.Failed(e.message ?: e.javaClass.simpleName)
            }
            state = state.copy(fastPath = status)
        }
    }

    fun fastPathChanged(enabled: Boolean) = refreshFastPath(recheck = enabled)

    /** The home folder stays; terminals and conversations close just before the swap. */
    fun update() = work(Busy.Checking) {
        val rootfs = environment.latestRootfs() ?: throw IOException("the components catalog cannot be read")
        state = state.copy(busy = Busy.Downloading(0, rootfs.size))
        val installed = environment.downloadAndInstall(
            rootfs,
            download = downloading,
            unpack = unpacking(rootfs.size),
            beforeReplace = ::maintain,
        )
        "Updated to rootfs ${installed.version} (${installed.sha256.take(12)}…)"
    }

    fun reset() = work(Busy.Checking) {
        val rootfs = environment.rootfsComponent()
        state = state.copy(busy = Busy.Downloading(0, rootfs.size))
        val installed = environment.downloadAndInstall(
            rootfs,
            download = downloading,
            unpack = unpacking(rootfs.size),
            beforeReplace = ::maintain,
        )
        "Reset to rootfs ${installed.version} (${installed.sha256.take(12)}…)"
    }

    fun cleanUp() = work(Busy.Cleaning) {
        environment.cleanUp()
        "Cleaned up."
    }

    val actions: LinuxActions
        get() = LinuxActions(
            ::install, ::installFromFile, ::runTest, ::reset, ::remove, ::cleanUp, ::update, ::backUp, ::restore, ::stopInstall,
        )

    fun backUp() = pickBackupTarget(HomeBackup.fileName(LocalDate.now()))

    internal fun backUpTo(uri: Uri) = work(Busy.BackingUp(0), backup = true) {
        val bytes = environment.backUpHome(uri) { state = state.copy(busy = Busy.BackingUp(it)) }
        "Backed up: ${megabytes(bytes)} MB."
    }

    fun restore() = pickBackup()

    internal fun restoreFrom(uri: Uri) = work(Busy.Restoring(0, checking = true), backup = true) {
        val bytes = environment.restoreHome(
            uri, ::maintain, backupInLinux,
            checking = { state = state.copy(busy = Busy.Restoring(it, checking = true)) },
        ) { state = state.copy(busy = Busy.Restoring(it)) }
        "Restored: ${megabytes(bytes)} MB."
    }

    /** Terminals, conversations and the desktop; off the main thread. No desktop starts until work() ends. */
    private fun megabytes(bytes: Long) = String.format(Locale.ROOT, "%.1f", bytes / 1_048_576.0)

    fun install() = work(Busy.Checking) {
        val rootfs = environment.rootfsComponent()
        state = state.copy(busy = Busy.Downloading(0, rootfs.size))
        val installed = environment.downloadAndInstall(
            rootfs,
            download = downloading,
            unpack = unpacking(rootfs.size),
            beforeReplace = ::maintain,
        )
        "Installed rootfs ${installed.version} (${installed.sha256.take(12)}…)"
    }

    fun installFromFile() = pickArchive()

    /** Checked as the download and the unpacking report progress: both leave the old rootfs as it was. */
    @Volatile private var stopping = false

    private class Stopped : IOException("stopped")

    fun stopInstall() {
        if (linuxInstallPercent(state.busy) == null) return
        stopping = true
        state = state.copy(stopping = true)
    }

    private val downloading = Downloader.Progress { done, total ->
        if (stopping) throw Stopped()
        state = state.copy(busy = Busy.Downloading(done, total))
    }

    private fun unpacking(total: Long) = RootfsArchive.Progress { count, read ->
        if (stopping) throw Stopped()
        state = state.copy(busy = Busy.Unpacking(count, read, total))
    }

    internal fun installFromDocument(uri: Uri) = work(Busy.Checking) {
        val expected = environment.rootfsComponent()
        state = state.copy(busy = Busy.Copying)
        val installed = environment.installFromDocument(
            uri,
            expected,
            progress = unpacking(expected.size),
            copying = { if (stopping) throw Stopped() },
            beforeReplace = ::maintain,
        )
        "Installed rootfs ${installed.version} (${installed.sha256.take(12)}…)"
    }

    fun runTest() = work(Busy.Running) {
        val process = environment.start(listOf(SelftestReport.COMMAND))
        process.outputStream.close()
        val output = StringBuilder()
        val reader = Thread({ output.append(process.inputStream.bufferedReader().readText()) }, "selftest")
        reader.isDaemon = true
        reader.start()
        val finished = process.waitFor(SelftestReport.TIMEOUT_SECONDS, TimeUnit.SECONDS)
        if (!finished) process.destroyForcibly()
        reader.join(2_000)
        SelftestReport.summary(output.toString(), if (finished) process.exitValue() else null)
    }

    fun remove() = work(Busy.Removing) {
        maintain()
        environment.installer.uninstall()
        "Removed."
    }

    /**
     * Before Linux files are replaced or removed: terminals, conversations and every other use end first, and none
     * starts until [work] ends. Off the main thread.
     */
    /** Terminals, conversations and the desktop stop first: they could write over what changes. */
    private fun maintain(): LinuxGate.Maintenance =
        gate.maintain {
            runBlocking(Dispatchers.Main) { stopSessions() }
            desktopBlock = DesktopSession.shared.blockAndStop()
        }.also { maintenance = it }

    private fun home(): String? = if (environment.installer.installed() == null) null else environment.guestUser().home

    private fun work(step: Busy, backup: Boolean = false, block: suspend () -> String) {
        if (state.busy != null) return
        stopping = false
        state = state.copy(busy = step)
        scope.launch {
            val output = try {
                withContext(Dispatchers.IO) {
                    try {
                        block()
                    } finally {
                        maintenance?.close()
                        maintenance = null
                        desktopBlock?.close()
                        desktopBlock = null
                    }
                }
            } catch (e: Stopped) {
                "Stopped."
            } catch (e: Exception) {
                "Failed: ${e.message ?: e.javaClass.simpleName}"
            }
            val version = environment.installer.installed()?.version
            state = state.copy(
                busy = null,
                stopping = false,
                output = if (backup) state.output else output,
                backupOutput = if (backup) output else state.backupOutput,
                installedVersion = version,
                update = state.update?.takeIf { it != version },
                fastPath = if (version == null) null else state.fastPath,
                home = home(),
                diskUsage = null,
            )
            refreshDiskUsage()
            // A new rootfs has its own check.
            refreshFastPath()
            rootfsChanged()
            setUpUser()
        }
    }

    companion object {
        // The application context lives as long as the process.
        @SuppressLint("StaticFieldLeak")
        @Volatile private var instance: Pair<Context, LinuxController>? = null

        /** One per process, like Linux: its work outlives any screen, and two never run at once. */
        fun get(context: Context): LinuxController {
            val app = context.applicationContext
            // Only tests have more than one application.
            instance?.takeIf { it.first === app }?.let { return it.second }
            return synchronized(this) {
                instance?.takeIf { it.first === app }?.second ?: create(app).also { instance = app to it }
            }
        }

        private fun create(context: Context) =
            LinuxController(linuxEnvironment(context), CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)).apply {
                stopSessions = {
                    TerminalTabs.closeAll()
                    ChatController.existing()?.close()
                }
                rootfsChanged = { HomeDocumentsProvider.rootsChanged(context) }
                backupInLinux = { HomeDocumentsProvider.read(context, it) }
            }
    }
}

fun linuxEnvironment(context: Context): LinuxEnvironment =
    LinuxEnvironment(
        context,
        sharedStorageEnabled = { AppSettings.sharedStorage(context) },
        fastPathEnabled = { AppSettings.fastPath(context) },
        desktopRuntimeDir = { DesktopEntry.runtimeDir(context) },
    )

@Composable
fun rememberLinuxController(): LinuxController {
    val context = LocalContext.current
    val controller = remember { LinuxController.get(context) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) controller.installFromDocument(uri)
    }
    val pickArchive = { picker.launch(arrayOf("application/x-xz", "application/octet-stream", "*/*")) }
    val backupTarget = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(HomeBackup.MIME_TYPE)) { uri ->
        if (uri != null) controller.backUpTo(uri)
    }
    val backup = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) controller.restoreFrom(uri)
    }
    val pickBackupTarget = { name: String -> backupTarget.launch(name) }
    val pickBackup = { backup.launch(arrayOf(HomeBackup.MIME_TYPE, "application/x-gzip", "application/octet-stream", "*/*")) }
    controller.pickArchive = pickArchive
    controller.pickBackupTarget = pickBackupTarget
    controller.pickBackup = pickBackup
    DisposableEffect(controller) {
        onDispose {
            // The controller outlives this screen; a newer one may have set its own already.
            if (controller.pickArchive === pickArchive) controller.pickArchive = {}
            if (controller.pickBackupTarget === pickBackupTarget) controller.pickBackupTarget = {}
            if (controller.pickBackup === pickBackup) controller.pickBackup = {}
        }
    }
    return controller
}
