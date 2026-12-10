package io.github.xlulx.pagurus.ui

import android.app.ActivityManager
import android.content.Context
import android.net.Uri
import android.os.Build
import android.system.Os
import android.system.OsConstants
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import io.github.xlulx.pagurus.BuildConfig
import io.github.xlulx.pagurus.adb.PhantomProcesses
import io.github.xlulx.pagurus.agent.AgentStatus
import io.github.xlulx.pagurus.runtime.FastPath
import io.github.xlulx.pagurus.runtime.LinuxEnvironment
import io.github.xlulx.pagurus.runtime.NativeInfo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.time.LocalDate
import java.time.ZonedDateTime
import java.util.concurrent.TimeUnit

/**
 * The diagnostics file: what it takes to understand a problem report. It never holds conversations, file contents,
 * the home folder's listing, environment variables, the adb key or account details.
 */
object Diagnostics {
    const val MIME_TYPE = "text/plain"
    const val LOG_LINES = 1000

    class Section(val title: String, val lines: List<String>)

    fun fileName(date: LocalDate): String = "pagurus-diagnostics-$date.txt"

    fun render(sections: List<Section>): String = buildString {
        for (section in sections) {
            append("## ").append(section.title).append('\n')
            section.lines.forEach { append(it).append('\n') }
            append('\n')
        }
    }.trimEnd() + "\n"

    /** Whether Claude Code is there and signed in; not how or as whom. */
    fun agentLines(status: AgentStatus?): List<String> = when {
        status == null -> listOf("not checked")
        !status.installed -> listOf("not installed")
        else -> listOf("version: ${status.version ?: "unknown"}", "signed in: ${status.signedIn}")
    }

    /** The last [max] lines of [text]. */
    fun tail(text: String, max: Int): List<String> = text.trimEnd().lines().takeLast(max)

    /** Runs the self-test and reads the app's log: up to a few minutes. */
    fun collect(context: Context, environment: LinuxEnvironment, agent: AgentStatus?): String = render(
        listOf(
            Section("Pagurus", app()),
            Section("Device", device(context)),
            Section("Linux", linux(context, environment)),
            Section("Self-test", selftest(environment)),
            Section("Agent", agentLines(agent)),
            Section("App log (last $LOG_LINES lines)", log()),
        ),
    )

    private fun app() = listOf(
        "version: ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
        "build: ${BuildConfig.FLAVOR} ${BuildConfig.BUILD_TYPE}",
        "created: ${ZonedDateTime.now()}",
    )

    private fun device(context: Context): List<String> {
        val memory = ActivityManager.MemoryInfo().also {
            context.getSystemService(ActivityManager::class.java)?.getMemoryInfo(it)
        }
        return listOf(
            "model: ${Build.MANUFACTURER} ${Build.MODEL}",
            "android: ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})",
            "kernel: ${System.getProperty("os.version")}",
            "abis: ${Build.SUPPORTED_ABIS.joinToString()}",
            "page size: ${Os.sysconf(OsConstants._SC_PAGESIZE)}",
            "memory: ${memory.totalMem / MB} MB total, ${memory.availMem / MB} MB available",
            "phantom process limit: ${PhantomProcesses.status(context)}",
            "native: ${NativeInfo.describe()}",
        )
    }

    private fun linux(context: Context, environment: LinuxEnvironment): List<String> {
        val installed = environment.installer.installed() ?: return listOf("not installed")
        val rootfs = environment.installer.rootfsDir
        val lines = mutableListOf(
            "rootfs: ${installed.version} (format ${installed.format}, sha256 ${installed.sha256.take(12)}…)",
            "user: ${environment.guestUser().name}",
            "shared storage: ${AppSettings.sharedStorage(context)}",
            "fast path: ${AppSettings.fastPath(context)}, ${environment.fastPathStatus()}",
            environment.dns().let { "dns: ${it.servers.joinToString()} (${it.note})" },
        )
        runCatching { environment.diskUsage() }.getOrNull()?.let {
            lines += "disk: system ${it.system / MB} MB, home ${it.home / MB} MB, leftovers ${it.leftovers / MB} MB, " +
                "free ${it.free / MB} of ${it.total / MB} MB"
        }
        val check = File(rootfs, FastPath.GUEST_CHECK_LOG.removePrefix("/"))
        if (check.isFile) lines += listOf("fast path check:") + tail(check.readText(), 40).map { "  $it" }
        return lines
    }

    private fun selftest(environment: LinuxEnvironment): List<String> {
        if (environment.installer.installed() == null) return listOf("not run: Linux is not installed")
        return try {
            val (output, exit) = run(environment.start(listOf(SelftestReport.COMMAND)), SelftestReport.TIMEOUT_SECONDS)
            tail(output, 200) + "[exit: ${exit ?: "timed out"}]"
        } catch (e: Exception) {
            listOf("not run: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    /** Android shows an app only its own log lines. */
    private fun log(): List<String> = try {
        val process = ProcessBuilder("logcat", "-d", "-t", LOG_LINES.toString(), "-v", "threadtime")
            .redirectErrorStream(true).start()
        tail(run(process, LOG_SECONDS).first, LOG_LINES)
    } catch (e: IOException) {
        listOf("cannot read: ${e.message}")
    }

    /** Output and exit code, or null when [process] did not finish in [seconds]. */
    private fun run(process: Process, seconds: Long): Pair<String, Int?> {
        process.outputStream.close()
        val output = StringBuilder()
        val reader = Thread({ output.append(process.inputStream.bufferedReader().readText()) }, "diagnostics")
        reader.isDaemon = true
        reader.start()
        val finished = process.waitFor(seconds, TimeUnit.SECONDS)
        if (!finished) process.destroyForcibly()
        reader.join(2_000)
        return output.toString() to (if (finished) process.exitValue() else null)
    }

    private const val MB = 1024L * 1024L
    private const val LOG_SECONDS = 20L
}

data class DiagnosticsUiState(val busy: Boolean = false, val output: String = "")

class DiagnosticsController(
    private val context: Context,
    private val environment: LinuxEnvironment,
    private val scope: CoroutineScope,
) {
    var state by mutableStateOf(DiagnosticsUiState())
        private set

    /** Set by [rememberDiagnostics]: the system's "save as" for a file with this name. */
    internal var pickTarget: (String) -> Unit = {}

    /** Set by [rememberDiagnostics]. */
    internal var agentStatus: () -> AgentStatus? = { null }

    fun save() {
        if (!state.busy) pickTarget(Diagnostics.fileName(LocalDate.now()))
    }

    internal fun saveTo(uri: Uri) {
        if (state.busy) return
        state = DiagnosticsUiState(busy = true)
        val agent = agentStatus()
        scope.launch {
            val output = try {
                withContext(Dispatchers.IO) {
                    val text = Diagnostics.collect(context, environment, agent)
                    val stream = context.contentResolver.openOutputStream(uri, "wt") ?: throw IOException("cannot open $uri")
                    stream.use { it.write(text.toByteArray()) }
                }
                "Saved."
            } catch (e: Exception) {
                "Failed: ${e.message ?: e.javaClass.simpleName}"
            }
            state = DiagnosticsUiState(output = output)
        }
    }
}

@Composable
fun rememberDiagnostics(environment: LinuxEnvironment, agentStatus: () -> AgentStatus?): DiagnosticsController {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val controller = remember { DiagnosticsController(context, environment, scope) }
    val target = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(Diagnostics.MIME_TYPE)) { uri ->
        if (uri != null) controller.saveTo(uri)
    }
    controller.pickTarget = { name -> target.launch(name) }
    controller.agentStatus = agentStatus
    return controller
}
