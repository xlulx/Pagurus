package io.github.xlulx.pagurus.ui

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.net.toUri
import io.github.xlulx.pagurus.agent.AgentHarness
import io.github.xlulx.pagurus.agent.AgentSignIn
import io.github.xlulx.pagurus.agent.AgentStatus
import io.github.xlulx.pagurus.agent.ClaudeCode
import io.github.xlulx.pagurus.agent.GuestShell
import io.github.xlulx.pagurus.runtime.LinuxEnvironment
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

val defaultAgent: AgentHarness get() = ClaudeCode

enum class AgentBusy { CHECKING, INSTALLING, SIGNING_IN, SIGNING_OUT }

data class AgentUiState(
    val status: AgentStatus? = null,
    val busy: AgentBusy? = null,
    val lastLine: String? = null,
    val downloaded: Long? = null,
    /** What the install downloads in all, from the installer's own list. */
    val downloadTotal: Long? = null,
    val signInUrl: String? = null,
    val error: String? = null,
)

class AgentController(
    private val environment: LinuxEnvironment,
    private val scope: CoroutineScope,
    private val harness: AgentHarness = defaultAgent,
    private val shell: GuestShell = GuestShell { environment.start(it) },
    private val openUrl: (String) -> Unit,
) {
    private var signIn: AgentSignIn? = null

    var state by mutableStateOf(AgentUiState())
        private set

    fun refresh() {
        if (environment.installer.installed() == null) {
            state = AgentUiState()
            return
        }
        work(AgentBusy.CHECKING) { }
    }

    /** The install's own process: it stops once its input closes. */
    @Volatile private var installing: Process? = null

    fun install() = work(AgentBusy.INSTALLING) {
        val home = environment.guestUser().home
        // The installer is silent while it downloads: the bar follows the download's size.
        val watcher = scope.launch(Dispatchers.IO) {
            harness.downloadSize(System.getProperty("os.arch").orEmpty())?.let { state = state.copy(downloadTotal = it) }
            while (true) {
                val bytes = harness.downloadedBytes(environment.installer.rootfsDir, home)
                if (bytes > 0) state = state.copy(downloaded = bytes)
                delay(1_000)
            }
        }
        val tracked = GuestShell { command ->
            shell.start(command).also {
                installing = it
                if (cancelled) it.stopInstaller()
            }
        }
        try {
            val exit = harness.install(tracked) { line -> state = state.copy(lastLine = line) }
            if (cancelled) {
                if (exit != 0) error("Stopping the install did not finish (exit $exit): ${state.lastLine ?: "no output"}")
                return@work
            }
            if (exit != 0) error("The installer stopped (exit $exit): ${state.lastLine ?: "no output"}")
        } finally {
            installing = null
            watcher.cancel()
        }
    }

    fun stopInstall() {
        if (state.busy != AgentBusy.INSTALLING) return
        cancelled = true
        installing?.stopInstaller()
    }

    private fun Process.stopInstaller() {
        runCatching { outputStream.close() }
    }

    fun signIn() = work(AgentBusy.SIGNING_IN) {
        val session = harness.signIn(
            shell,
            onUrl = { url ->
                state = state.copy(signInUrl = url)
                scope.launch { openUrl(url) }
            },
            onLine = { line -> state = state.copy(lastLine = line) },
        )
        signIn = session
        val exit = try {
            session.await()
        } finally {
            signIn = null
        }
        if (exit != 0 && !cancelled) error("Signing in did not finish (exit $exit): ${state.lastLine ?: "no output"}")
    }

    fun reopenSignInPage() {
        state.signInUrl?.let(openUrl)
    }

    fun submitCode(code: String) {
        val session = signIn ?: return
        if (code.isBlank()) return
        scope.launch(Dispatchers.IO) { runCatching { session.submitCode(code) } }
    }

    @Volatile private var cancelled = false

    fun cancelSignIn() {
        cancelled = true
        signIn?.cancel()
    }

    fun signOut() = work(AgentBusy.SIGNING_OUT) {
        harness.signOut(shell) { line -> state = state.copy(lastLine = line) }
    }

    private fun work(step: AgentBusy, block: suspend () -> Unit) {
        if (state.busy != null) return
        cancelled = false
        state = state.copy(busy = step, lastLine = null, downloaded = null, downloadTotal = null, signInUrl = null, error = null)
        scope.launch {
            val error = try {
                withContext(Dispatchers.IO) { block() }
                null
            } catch (e: Exception) {
                e.message ?: e.javaClass.simpleName
            }
            val status = try {
                withContext(Dispatchers.IO) { harness.status(shell) }
            } catch (e: Exception) {
                state.status
            }
            state = state.copy(status = status, busy = null, downloaded = null, downloadTotal = null, signInUrl = null, error = error)
        }
    }

    companion object {
        @SuppressLint("StaticFieldLeak")
        @Volatile private var instance: Pair<Context, AgentController>? = null

        /** One per process, like [LinuxController]: an install or sign-in outlives any screen. */
        fun get(context: Context): AgentController {
            val app = context.applicationContext
            instance?.takeIf { it.first === app }?.let { return it.second }
            return synchronized(this) {
                instance?.takeIf { it.first === app }?.second ?: create(app).also { instance = app to it }
            }
        }

        private fun create(context: Context) = AgentController(
            LinuxController.get(context).environment,
            CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
        ) { url -> openInBrowser(context, url) }
    }
}

@Composable
fun rememberAgentController(): AgentController {
    val context = LocalContext.current
    return remember { AgentController.get(context) }
}

private fun openInBrowser(context: Context, url: String) {
    context.startActivity(Intent(Intent.ACTION_VIEW, url.toUri()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}
