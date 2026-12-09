package io.github.xlulx.pagurus.ui

import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import io.github.xlulx.pagurus.runtime.DiskUsage
import io.github.xlulx.pagurus.runtime.FastPathStatus
import io.github.xlulx.pagurus.runtime.HomeBackup
import io.github.xlulx.pagurus.runtime.LinuxEnvironment
import io.github.xlulx.pagurus.storage.HomeDocumentsProvider
import io.github.xlulx.pagurus.terminal.TerminalTabs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import java.io.IOException
import java.time.LocalDate
import java.util.Locale
import java.util.concurrent.TimeUnit

sealed interface Busy {
    data object Checking : Busy
    data class Downloading(val done: Long, val total: Long) : Busy
    data object Copying : Busy
    data class Unpacking(val files: Int) : Busy
    data object Running : Busy
    data object Removing : Busy
    data object Cleaning : Busy
    data class BackingUp(val bytes: Long) : Busy
    data class Restoring(val bytes: Long) : Busy
}

/** What the Linux section of Settings can do. The defaults do nothing, for previews and tests. */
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
)

data class LinuxUiState(
    val installedVersion: String? = null,
    val update: String? = null,
    /** Null until Settings asks. */
    val fastPath: FastPathStatus? = null,
    /** The guest user's home folder; null while Linux is not installed. */
    val home: String? = null,
    /** Null until measured. */
    val diskUsage: DiskUsage? = null,
    val busy: Busy? = null,
    val output: String = "",
    /** The last backup's or restore's result, shown on its own card. */
    val backupOutput: String = "",
)

class LinuxController(val environment: LinuxEnvironment, private val scope: CoroutineScope) {
    var state by mutableStateOf(LinuxUiState(environment.installer.installed()?.version, home = home()))
        private set

    private var measuring: Job? = null

    /** Set by [rememberLinuxController]: opens the system file picker. */
    internal var pickArchive: () -> Unit = {}

    /** Set by [rememberLinuxController]: the system's "save as" for a backup with this name. */
    internal var pickBackupTarget: (String) -> Unit = {}

    /** Set by [rememberLinuxController]: the system file picker, for a backup. */
    internal var pickBackup: () -> Unit = {}

    /** Set by [rememberLinuxController]. Main thread. */
    internal var stopSessions: () -> Unit = {}

    /** Set by [rememberLinuxController]: Linux was installed, replaced or removed. */
    internal var rootfsChanged: () -> Unit = {}

    private var checkedForUpdate = false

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

    /** Once; offline it quietly does nothing. */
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
            download = { done, total -> state = state.copy(busy = Busy.Downloading(done, total)) },
            unpack = { count -> state = state.copy(busy = Busy.Unpacking(count)) },
            beforeReplace = { runBlocking(Dispatchers.Main) { stopSessions() } },
        )
        "Updated to rootfs ${installed.version} (${installed.sha256.take(12)}…)"
    }

    /** A fresh copy of the current rootfs (the latest one, if an update is waiting); the home folders stay. */
    fun reset() = work(Busy.Checking) {
        val rootfs = environment.rootfsComponent()
        state = state.copy(busy = Busy.Downloading(0, rootfs.size))
        val installed = environment.downloadAndInstall(
            rootfs,
            download = { done, total -> state = state.copy(busy = Busy.Downloading(done, total)) },
            unpack = { count -> state = state.copy(busy = Busy.Unpacking(count)) },
            beforeReplace = { runBlocking(Dispatchers.Main) { stopSessions() } },
        )
        "Reset to rootfs ${installed.version} (${installed.sha256.take(12)}…)"
    }

    fun cleanUp() = work(Busy.Cleaning) {
        environment.cleanUp()
        "Cleaned up."
    }

    val actions: LinuxActions
        get() = LinuxActions(
            ::install, ::installFromFile, ::runTest, ::reset, ::remove, ::cleanUp, ::update, ::backUp, ::restore,
        )

    fun backUp() = pickBackupTarget(HomeBackup.fileName(LocalDate.now()))

    internal fun backUpTo(uri: Uri) = work(Busy.BackingUp(0), backup = true) {
        val bytes = environment.backUpHome(uri) { state = state.copy(busy = Busy.BackingUp(it)) }
        "Backed up: ${megabytes(bytes)} MB."
    }

    fun restore() = pickBackup()

    /** Terminals and conversations close first: they could write over what is being restored. */
    internal fun restoreFrom(uri: Uri) = work(Busy.Restoring(0), backup = true) {
        runBlocking(Dispatchers.Main) { stopSessions() }
        val bytes = environment.restoreHome(uri) { state = state.copy(busy = Busy.Restoring(it)) }
        "Restored: ${megabytes(bytes)} MB."
    }

    private fun megabytes(bytes: Long) = String.format(Locale.ROOT, "%.1f", bytes / 1_048_576.0)

    fun install() = work(Busy.Checking) {
        val rootfs = environment.rootfsComponent()
        state = state.copy(busy = Busy.Downloading(0, rootfs.size))
        val installed = environment.downloadAndInstall(
            rootfs,
            download = { done, total -> state = state.copy(busy = Busy.Downloading(done, total)) },
            unpack = { count -> state = state.copy(busy = Busy.Unpacking(count)) },
        )
        "Installed rootfs ${installed.version} (${installed.sha256.take(12)}…)"
    }

    fun installFromFile() = pickArchive()

    internal fun installFromDocument(uri: Uri) = work(Busy.Checking) {
        val expected = environment.rootfsComponent()
        state = state.copy(busy = Busy.Copying)
        val installed = environment.installFromDocument(uri, expected, progress = { count ->
            state = state.copy(busy = Busy.Unpacking(count))
        })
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
        environment.installer.uninstall()
        "Removed."
    }

    private fun home(): String? = if (environment.installer.installed() == null) null else environment.guestUser().home

    private fun work(step: Busy, backup: Boolean = false, block: suspend () -> String) {
        if (state.busy != null) return
        state = state.copy(busy = step)
        scope.launch {
            val output = try {
                withContext(Dispatchers.IO) { block() }
            } catch (e: Exception) {
                "Failed: ${e.message ?: e.javaClass.simpleName}"
            }
            val version = environment.installer.installed()?.version
            state = state.copy(
                busy = null,
                output = if (backup) state.output else output,
                backupOutput = if (backup) output else state.backupOutput,
                installedVersion = version,
                update = state.update?.takeIf { it != version },
                fastPath = if (version == null) null else state.fastPath,
                home = home(),
                diskUsage = null,
            )
            refreshDiskUsage()
            rootfsChanged()
            setUpUser()
        }
    }
}

fun linuxEnvironment(context: Context): LinuxEnvironment =
    LinuxEnvironment(
        context,
        sharedStorageEnabled = { AppSettings.sharedStorage(context) },
        fastPathEnabled = { AppSettings.fastPath(context) },
    )

@Composable
fun rememberLinuxController(): LinuxController {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val controller = remember { LinuxController(linuxEnvironment(context.applicationContext), scope) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) controller.installFromDocument(uri)
    }
    controller.pickArchive = { picker.launch(arrayOf("application/x-xz", "application/octet-stream", "*/*")) }
    controller.rootfsChanged = { HomeDocumentsProvider.rootsChanged(context.applicationContext) }
    val backupTarget = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(HomeBackup.MIME_TYPE)) { uri ->
        if (uri != null) controller.backUpTo(uri)
    }
    val backup = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) controller.restoreFrom(uri)
    }
    controller.pickBackupTarget = { name -> backupTarget.launch(name) }
    controller.pickBackup = { backup.launch(arrayOf(HomeBackup.MIME_TYPE, "application/x-gzip", "application/octet-stream", "*/*")) }
    controller.stopSessions = {
        TerminalTabs.closeAll()
        ChatController.existing()?.close()
    }
    return controller
}
