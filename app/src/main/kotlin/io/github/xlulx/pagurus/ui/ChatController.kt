package io.github.xlulx.pagurus.ui

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import io.github.xlulx.pagurus.BuildConfig
import io.github.xlulx.pagurus.SessionService
import io.github.xlulx.pagurus.agent.AgentEvent
import io.github.xlulx.pagurus.agent.ChatOptions
import io.github.xlulx.pagurus.agent.ChatState
import io.github.xlulx.pagurus.agent.ConversationStatus
import io.github.xlulx.pagurus.agent.Conversations
import io.github.xlulx.pagurus.agent.EnvironmentPrompt
import io.github.xlulx.pagurus.agent.GuestShell
import io.github.xlulx.pagurus.agent.PermissionMode
import io.github.xlulx.pagurus.agent.SessionSummary
import io.github.xlulx.pagurus.agent.Transcripts
import io.github.xlulx.pagurus.agent.UsageWindow
import io.github.xlulx.pagurus.runtime.FileTrees
import io.github.xlulx.pagurus.runtime.GuestUser
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.util.concurrent.Executors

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
    /** Shows the conversation with this session id. */
    val openConversation: (String) -> Unit = {},
    /** Reads the conversation list again. */
    val refreshConversations: () -> Unit = {},
    /** New model, effort or permission mode for the conversation on screen. */
    val setOptions: (ChatOptions) -> Unit = {},
    /** Gives the conversation with this session id a new title. */
    val renameConversation: (String, String) -> Unit = { _, _ -> },
    /** Deletes the conversation with this session id for good. */
    val deleteConversation: (String) -> Unit = {},
)

/** The conversations for the side menu: Claude Code's transcripts, and the status of those that have one. */
data class ConversationList(
    val items: List<SessionSummary> = emptyList(),
    val statuses: Map<String, ConversationStatus> = emptyMap(),
)

/** The chat for the whole process (it outlives the activity), backed by [Conversations]. */
class ChatController private constructor(private val context: Context) {
    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor { Thread(it, "chat-io").apply { isDaemon = true } }
    private val prefs = context.getSharedPreferences("chat", Context.MODE_PRIVATE)

    private val environment by lazy { linuxEnvironment(context) }

    private val conversations = Conversations(
        GuestShell { environment.start(it) },
        options = ::chatOptions,
        onUsage = { windows -> main.post { usageReported(windows) } },
        onChange = { main.post { publish() } },
    )

    /** The last choices of model, effort and permission mode, and what the agent is told about the environment. */
    private fun chatOptions(): ChatOptions =
        environment.guestUser().let { user ->
            val saved = AppSettings.chatOptions(context)
            val bypassAllowed = !user.isRoot
            saved.copy(
                appendSystemPrompt = EnvironmentPrompt.text(environmentInfo(environment.sharedStorageAvailable(), user)),
                home = user.home,
                bypassAllowed = bypassAllowed,
                permissionMode = saved.permissionMode.takeIf { it != PermissionMode.BYPASS || bypassAllowed } ?: PermissionMode.MANUAL,
            )
        }

    /** The conversation on screen. */
    var state by mutableStateOf(conversations.state)
        private set

    /** True when the conversation on screen cannot start a turn because three others work. */
    var atLimit by mutableStateOf(false)
        private set

    var conversationList by mutableStateOf(ConversationList())
        private set

    /** The model, effort and permission mode of the conversation on screen. */
    var options by mutableStateOf(conversations.currentOptions)
        private set

    /** Whether the user has seen the warning about "Accept everything"; see [AppSettings.bypassWarned]. */
    var bypassWarned by mutableStateOf(AppSettings.bypassWarned(context))
        private set

    /** The account's usage as last reported by any conversation, kept across app starts. */
    var usage by mutableStateOf(AccountUsage.fromJson(prefs.getString(KEY_USAGE, null)))
        private set

    /** Unsent text of each conversation ("" for one not started yet), while the process lives. */
    private val drafts = mutableStateMapOf<String, String>()

    /** The unsent text of the conversation on screen. */
    val draft: String get() = drafts[state.sessionId.orEmpty()].orEmpty()

    private val _working = MutableStateFlow(false)

    /** True while any conversation works; the session service keeps the app alive meanwhile. */
    val working: StateFlow<Boolean> = _working.asStateFlow()

    private val _waiting = MutableStateFlow(false)

    /** True while any conversation waits for a permission answer; the notification says so. */
    val waiting: StateFlow<Boolean> = _waiting.asStateFlow()

    val actions = ChatActions(
        send = ::send,
        allow = { conversations.current.allow(it) },
        allowForSession = { conversations.current.allow(it, forSession = true) },
        deny = { request, reason -> conversations.current.deny(request, reason) },
        stop = { conversations.current.interrupt() },
        sendNow = { conversations.current.interrupt() },
        newChat = { conversations.newChat() },
        editDraft = { drafts[state.sessionId.orEmpty()] = it },
        openConversation = ::open,
        refreshConversations = ::refreshList,
        setOptions = ::changeOptions,
        renameConversation = ::rename,
        deleteConversation = ::delete,
    )

    init {
        restoreLast()
    }

    private fun send(text: String) {
        if (!conversations.send(text)) return
        drafts.remove(state.sessionId.orEmpty())
        publish()
        // Android may stop a background app mid-turn; the service keeps it running.
        SessionService.ensureRunning(context)
    }

    /** Shows conversation [id]: still open in the background, or read back from its transcript. */
    private fun open(id: String) {
        if (conversations.switchTo(id)) return
        io.execute {
            val history = load(id) ?: return@execute
            main.post { conversations.open(history) }
        }
    }

    /** Reads the conversation list again, e.g. when the side menu opens. */
    private fun refreshList() {
        io.execute {
            val items = Transcripts.listAll(rootfs(), home())
            main.post { conversationList = ConversationList(items, conversations.statuses()) }
        }
    }

    private fun rename(id: String, title: String) {
        if (conversations.isWorking(id)) return
        io.execute {
            Transcripts.directoryOf(rootfs(), home(), id)?.let { Transcripts.rename(it, id, title) }
            refreshList()
        }
    }

    /** Deletes conversation [id] (not while the agent works in it); one on screen is replaced by a new chat. */
    private fun delete(id: String) {
        if (!conversations.forget(id)) return
        drafts.remove(id)
        if (prefs.getString(KEY_LAST, null) == id) prefs.edit { remove(KEY_LAST) }
        io.execute {
            deleteFiles(id)
            refreshList()
        }
    }

    /** Opens the conversation that was on screen when the app last ran, unless one was started since. */
    private fun restoreLast() {
        val id = prefs.getString(KEY_LAST, null) ?: return
        io.execute {
            val history = load(id) ?: return@execute
            main.post {
                if (state.sessionId == null && state.items.isEmpty()) conversations.open(history)
            }
        }
    }

    private fun rootfs(): File = environment.installer.rootfsDir

    private fun home(): String = environment.guestUser().home

    /** Conversation [id] from its transcript, to continue where it ran. */
    private fun load(id: String): ChatState? {
        val rootfs = rootfs()
        val home = home()
        val directory = Transcripts.directoryOf(rootfs, home, id) ?: return null
        return Transcripts.load(directory, id)?.copy(cwd = Transcripts.cwdOf(rootfs, home, id))
    }

    /** Deletes [id]'s transcript and its folder, with everything in it (links are removed, not followed). */
    private fun deleteFiles(id: String) {
        if (!Transcripts.isSessionId(id)) return
        val rootfs = rootfs()
        val home = home()
        Transcripts.directoryOf(rootfs, home, id)?.let { directory ->
            Transcripts.delete(directory, id)
            if (directory.list()?.isEmpty() == true) directory.delete()
        }
        FileTrees.deleteRecursively(File(rootfs, Transcripts.folder(home, id).removePrefix("/")))
    }

    /** Changes the conversation on screen; what changed is also what new conversations start with. */
    private fun changeOptions(next: ChatOptions) {
        if (next.permissionMode == PermissionMode.BYPASS && !bypassWarned) {
            AppSettings.setBypassWarned(context)
            bypassWarned = true
        }
        AppSettings.saveChatChoices(context, conversations.currentOptions, next)
        conversations.setOptions(next)
        // Model and effort do not change the chat's state, so nothing else publishes them.
        options = conversations.currentOptions
    }

    private fun usageReported(windows: List<UsageWindow>) {
        val reported = AccountUsage(windows, System.currentTimeMillis())
        usage = reported
        prefs.edit { putString(KEY_USAGE, reported.toJson()) }
    }

    /** Stops every turn and ends every Claude Code process, e.g. when the user exits from the notification. */
    fun close() = conversations.closeAll()

    private fun publish() {
        state = conversations.state
        options = conversations.currentOptions
        atLimit = conversations.atLimit
        conversationList = conversationList.copy(statuses = conversations.statuses())
        _working.value = conversations.anyWorking
        _waiting.value = conversations.anyWaiting
        val id = state.sessionId
        if (id != null && id != prefs.getString(KEY_LAST, null)) prefs.edit { putString(KEY_LAST, id) }
    }

    companion object {
        private const val KEY_LAST = "last_conversation"
        private const val KEY_USAGE = "usage"

        private fun environmentInfo(sharedStorage: Boolean, user: GuestUser) = EnvironmentPrompt.Info(
            appVersion = BuildConfig.VERSION_NAME,
            androidVersion = "${android.os.Build.VERSION.RELEASE} (API ${android.os.Build.VERSION.SDK_INT})",
            sharedStorage = sharedStorage,
            user = user.name,
            home = user.home,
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
