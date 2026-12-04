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
import io.github.xlulx.pagurus.runtime.FastPathStatus
import io.github.xlulx.pagurus.runtime.LinuxEnvironment
import io.github.xlulx.pagurus.terminal.TerminalTabs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.concurrent.TimeUnit

/** A long-running step, shown while it runs. */
sealed interface Busy {
    data object Checking : Busy
    data class Downloading(val done: Long, val total: Long) : Busy
    data object Copying : Busy
    data class Unpacking(val files: Int) : Busy
    data object Running : Busy
    data object Removing : Busy
}

/** The Linux environment as the screens show it. */
data class LinuxUiState(
    val installedVersion: String? = null,
    /** A newer rootfs version in the catalog. */
    val update: String? = null,
    /** Null until Settings asks. */
    val fastPath: FastPathStatus? = null,
    val busy: Busy? = null,
    val output: String = "",
)

/**
 * Installing, testing and removing the Linux environment, shared by Settings and the terminal pane's "install
 * Linux" card.
 */
class LinuxController(val environment: LinuxEnvironment, private val scope: CoroutineScope) {
    var state by mutableStateOf(LinuxUiState(environment.installer.installed()?.version))
        private set

    /** Set by [rememberLinuxController]: opens the system file picker. */
    internal var pickArchive: () -> Unit = {}

    /** Set by [rememberLinuxController]: closes terminals and conversations, which use the rootfs. Main thread. */
    internal var stopSessions: () -> Unit = {}

    private var checkedForUpdate = false

    init {
        setUpUser()
    }

    /**
     * Gets the rootfs's user ready in the background (the first time, root's home moves into the user's), so that
     * opening a terminal does not wait for it.
     */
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

    /** Looks in the catalog for a newer rootfs, once; offline it quietly does nothing. */
    fun checkForUpdate() {
        if (checkedForUpdate || state.installedVersion == null) return
        checkedForUpdate = true
        scope.launch {
            val installed = environment.installer.installed() ?: return@launch
            val latest = withContext(Dispatchers.IO) { environment.latestRootfs() } ?: return@launch
            if (LinuxEnvironment.updateAvailable(installed, latest)) state = state.copy(update = latest.version)
        }
    }

    /**
     * Shows whether the fast path is used, running its check first if it has not run; [recheck] forgets the last
     * result first.
     */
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

    /** After the user turned the fast path on or off: turning it on checks it again. */
    fun fastPathChanged(enabled: Boolean) = refreshFastPath(recheck = enabled)

    /**
     * Replaces the rootfs with the catalog's newer one. The home folder stays; terminals and conversations are
     * closed just before the swap.
     */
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

    /** Downloads the current rootfs from the components catalog and installs it. */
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
        val process = environment.start(listOf("/bin/bash", "-c", TEST_SCRIPT.trimIndent()))
        val output = process.inputStream.bufferedReader().readText()
        val finished = process.waitFor(60, TimeUnit.SECONDS)
        if (!finished) process.destroyForcibly()
        "$output\n[exit: ${if (finished) process.exitValue() else "timeout"}]"
    }

    fun remove() = work(Busy.Removing) {
        environment.installer.uninstall()
        "Removed."
    }

    private fun work(step: Busy, block: suspend () -> String) {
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
                output = output,
                installedVersion = version,
                update = state.update?.takeIf { it != version },
                fastPath = if (version == null) null else state.fastPath,
            )
            setUpUser()
        }
    }

    private companion object {
        const val TEST_SCRIPT = """
echo "\$ uname -a"; uname -a
echo; echo "\$ head -2 /etc/os-release"; head -2 /etc/os-release
echo; echo "\$ id"; id
echo; echo "\$ apt-get --version | head -1"; apt-get --version | head -1
echo; echo "\$ getent hosts deb.debian.org"; getent hosts deb.debian.org || echo "(no DNS answer)"
"""
    }
}

/** The Linux environment with the user's settings. */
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
    controller.stopSessions = {
        TerminalTabs.closeAll()
        ChatController.existing()?.close()
    }
    return controller
}
