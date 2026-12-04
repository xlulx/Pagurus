package io.github.xlulx.pagurus.ui

import android.content.Context
import android.content.Intent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.net.toUri
import io.github.xlulx.pagurus.agent.AgentSetup
import io.github.xlulx.pagurus.agent.AgentStatus
import io.github.xlulx.pagurus.agent.ClaudeCode
import io.github.xlulx.pagurus.agent.GuestShell
import io.github.xlulx.pagurus.runtime.LinuxEnvironment
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** A long-running agent step, shown while it runs. */
enum class AgentBusy { CHECKING, INSTALLING, SIGNING_IN, SIGNING_OUT }

/** The agent as the screens show it. */
data class AgentUiState(
    /** Null until checked, or while there is no Linux environment. */
    val status: AgentStatus? = null,
    val busy: AgentBusy? = null,
    /** The last line a step printed, to show progress. */
    val lastLine: String? = null,
    /** Bytes of Claude Code downloaded so far, while installing. */
    val downloaded: Long? = null,
    /** The sign-in page, while signing in. */
    val signInUrl: String? = null,
    val error: String? = null,
)

/** Installing Claude Code in the Linux environment and signing it in and out, for the chat pane and Settings. */
class AgentController(
    private val environment: LinuxEnvironment,
    private val scope: CoroutineScope,
    private val openUrl: (String) -> Unit,
) {
    private val setup = AgentSetup(GuestShell { environment.start(it) })
    private var signIn: AgentSetup.SignIn? = null

    var state by mutableStateOf(AgentUiState())
        private set

    /** Reads the agent's state again; call when the Linux environment changes. */
    fun refresh() {
        if (environment.installer.installed() == null) {
            state = AgentUiState()
            return
        }
        work(AgentBusy.CHECKING) { }
    }

    fun install() = work(AgentBusy.INSTALLING) {
        // The installer is silent while it downloads; show the download's size.
        val watcher = scope.launch(Dispatchers.IO) {
            val home = environment.guestUser().home
            while (true) {
                val bytes = ClaudeCode.downloadedBytes(environment.installer.rootfsDir, home)
                if (bytes > 0) state = state.copy(downloaded = bytes)
                delay(1_000)
            }
        }
        try {
            val exit = setup.install { line -> state = state.copy(lastLine = line) }
            if (exit != 0) error("The installer stopped (exit $exit): ${state.lastLine ?: "no output"}")
        } finally {
            watcher.cancel()
        }
    }

    fun signIn() = work(AgentBusy.SIGNING_IN) {
        val session = setup.signIn(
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

    /** Opens the sign-in page again, e.g. after the browser was closed. */
    fun reopenSignInPage() {
        state.signInUrl?.let(openUrl)
    }

    /** Passes the code claude.ai shows, when the page asks to paste it. */
    fun submitCode(code: String) {
        val session = signIn ?: return
        if (code.isBlank()) return
        scope.launch(Dispatchers.IO) { runCatching { session.submitCode(code) } }
    }

    private var cancelled = false

    fun cancelSignIn() {
        cancelled = true
        signIn?.cancel()
    }

    fun signOut() = work(AgentBusy.SIGNING_OUT) {
        setup.signOut { line -> state = state.copy(lastLine = line) }
    }

    /** Runs [block] off the main thread as [step], then reads the agent's state. */
    private fun work(step: AgentBusy, block: suspend () -> Unit) {
        if (state.busy != null) return
        cancelled = false
        state = state.copy(busy = step, lastLine = null, downloaded = null, signInUrl = null, error = null)
        scope.launch {
            val error = try {
                withContext(Dispatchers.IO) { block() }
                null
            } catch (e: Exception) {
                e.message ?: e.javaClass.simpleName
            }
            val status = try {
                withContext(Dispatchers.IO) { setup.status() }
            } catch (e: Exception) {
                state.status
            }
            state = state.copy(status = status, busy = null, downloaded = null, signInUrl = null, error = error)
        }
    }
}

@Composable
fun rememberAgentController(linux: LinuxController): AgentController {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    return remember { AgentController(linux.environment, scope) { url -> openInBrowser(context, url) } }
}

private fun openInBrowser(context: Context, url: String) {
    context.startActivity(Intent(Intent.ACTION_VIEW, url.toUri()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}
