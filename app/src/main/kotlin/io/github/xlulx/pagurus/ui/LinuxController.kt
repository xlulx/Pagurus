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
import io.github.xlulx.pagurus.runtime.LinuxEnvironment
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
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
        val installed = environment.installFromDocument(uri, expected) { count ->
            state = state.copy(busy = Busy.Unpacking(count))
        }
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
            state = state.copy(busy = null, output = output, installedVersion = environment.installer.installed()?.version)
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
    LinuxEnvironment(context) { AppSettings.sharedStorage(context) }

@Composable
fun rememberLinuxController(): LinuxController {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val controller = remember { LinuxController(linuxEnvironment(context.applicationContext), scope) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) controller.installFromDocument(uri)
    }
    controller.pickArchive = { picker.launch(arrayOf("application/x-xz", "application/octet-stream", "*/*")) }
    return controller
}
