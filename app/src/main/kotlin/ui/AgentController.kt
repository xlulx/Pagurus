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
import io.github.xlulx.pagurus.agent.AgentHarness
import io.github.xlulx.pagurus.agent.AgentSignIn
import io.github.xlulx.pagurus.agent.AgentStatus
import io.github.xlulx.pagurus.agent.ClaudeCode
import io.github.xlulx.pagurus.agent.GuestShell
import io.github.xlulx.pagurus.runtime.LinuxEnvironment
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The agent the app offers; the only one so far. */
val defaultAgent: AgentHarness get() = ClaudeCode

enum class AgentBusy { CHECKING, INSTALLING, SIGNING_IN, SIGNING_OUT }

data class AgentUiState(
    /** Null until checked, or while there is no Linux environment. */
    val status: AgentStatus? = null,
    val busy: AgentBusy? = null,
    val lastLine: String? = null,
    val downloaded: Long? = null,
    val signInUrl: String? = null,
    val error: String? = null,
)

class AgentController(
    private val environment: LinuxEnvironment,
    private val scope: CoroutineScope,
    private val harness: AgentHarness = defaultAgent,
    private val openUrl: (String) -> Unit,
) {
    private val shell = GuestShell { environment.start(it) }
    private var signIn: AgentSignIn? = null

    var state by mutableStateOf(AgentUiState())
        private set

    /** Call when the Linux environment changes. */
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
                val bytes = harness.downloadedBytes(environment.installer.rootfsDir, home)
                if (bytes > 0) state = state.copy(downloaded = bytes)
                delay(1_000)
            }
        }
        try {
            val exit = harness.install(shell) { line -> state = state.copy(lastLine = line) }
            if (exit != 0) error("The installer stopped (exit $exit): ${state.lastLine ?: "no output"}")
        } finally {
            watcher.cancel()
        }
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

    private var cancelled = false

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
        state = state.copy(busy = step, lastLine = null, downloaded = null, signInUrl = null, error = null)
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
