package io.github.xlulx.pagurus.ui

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.xlulx.pagurus.BuildConfig
import io.github.xlulx.pagurus.SessionService
import io.github.xlulx.pagurus.agent.AgentChat
import io.github.xlulx.pagurus.agent.AgentEvent
import io.github.xlulx.pagurus.agent.ChatOptions
import io.github.xlulx.pagurus.agent.ChatState
import io.github.xlulx.pagurus.agent.EnvironmentPrompt
import io.github.xlulx.pagurus.agent.GuestShell
import io.github.xlulx.pagurus.runtime.LinuxEnvironment
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** What the chat screen can do; all no-ops by default for previews. */
data class ChatActions(
    val send: (String) -> Unit = {},
    val allow: (AgentEvent.PermissionRequest) -> Unit = {},
    val allowForSession: (AgentEvent.PermissionRequest) -> Unit = {},
    val deny: (AgentEvent.PermissionRequest, String?) -> Unit = { _, _ -> },
    val stop: () -> Unit = {},
    /** Stops the turn so Claude Code starts the next one with the queued messages. */
    val sendNow: () -> Unit = {},
    val newChat: () -> Unit = {},
    /** The text in the message box changed. */
    val editDraft: (String) -> Unit = {},
)

/**
 * The chat with the agent, for the whole app process: it outlives the
 * activity, so turning the device or resizing the window keeps the
 * conversation and Claude Code running.
 */
class ChatController private constructor(private val context: Context) {
    private val main = Handler(Looper.getMainLooper())

    private val environment by lazy { LinuxEnvironment(context) }

    private val chat: AgentChat = AgentChat(GuestShell { environment.start(it) }, ::chatOptions) {
        main.post { publish() }
    }

    /** The saved model and permission mode, and what the agent is told about the environment. */
    private fun chatOptions(): ChatOptions =
        AppSettings.chatOptions(context).copy(appendSystemPrompt = EnvironmentPrompt.text(environmentInfo()))

    var state by mutableStateOf(chat.state)
        private set

    /** Unsent text of each conversation ("" for one not started yet), while the process lives. */
    private val drafts = mutableStateMapOf<String, String>()

    /** The unsent text of the conversation on screen. */
    val draft: String get() = drafts[state.sessionId.orEmpty()].orEmpty()

    private val _working = MutableStateFlow(false)

    /** True while a turn runs; the session service keeps the app alive meanwhile. */
    val working: StateFlow<Boolean> = _working.asStateFlow()

    val actions = ChatActions(
        send = ::send,
        allow = { chat.allow(it) },
        allowForSession = { chat.allow(it, forSession = true) },
        deny = { request, reason -> chat.deny(request, reason) },
        stop = { chat.interrupt() },
        sendNow = { chat.interrupt() },
        newChat = { chat.newChat() },
        editDraft = { drafts[state.sessionId.orEmpty()] = it },
    )

    private fun send(text: String) {
        drafts.remove(state.sessionId.orEmpty())
        chat.send(text)
        publish()
        // Android may stop a background app mid-turn; the service keeps it running.
        SessionService.ensureRunning(context)
    }

    /** Applies a new model or permission mode to the running session. */
    fun optionsChanged(previous: ChatOptions, current: ChatOptions) {
        chat.optionsChanged(previous, current)
        publish()
    }

    /** Ends Claude Code, e.g. when the user exits from the notification. */
    fun close() = chat.close()

    private fun publish() {
        state = chat.state
        _working.value = state.working
    }

    companion object {
        private fun environmentInfo() = EnvironmentPrompt.Info(
            appVersion = BuildConfig.VERSION_NAME,
            androidVersion = "${android.os.Build.VERSION.RELEASE} (API ${android.os.Build.VERSION.SDK_INT})",
        )

        // Holds the application context only, which lives as long as the process.
        @SuppressLint("StaticFieldLeak")
        @Volatile private var instance: ChatController? = null

        fun get(context: Context): ChatController =
            instance ?: synchronized(this) { instance ?: ChatController(context.applicationContext).also { instance = it } }

        /** The chat if it was opened, without creating it. */
        fun existing(): ChatController? = instance
    }
}
