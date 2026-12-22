package io.github.xlulx.pagurus.ui

import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import android.net.Uri
import android.os.Build
import android.os.CancellationSignal
import android.provider.OpenableColumns
import android.widget.Toast
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import io.github.xlulx.pagurus.BuildConfig
import io.github.xlulx.pagurus.R
import io.github.xlulx.pagurus.SessionService
import io.github.xlulx.pagurus.agent.AgentEvent
import io.github.xlulx.pagurus.agent.AppTools
import io.github.xlulx.pagurus.agent.Attachments
import io.github.xlulx.pagurus.agent.FileLinks
import io.github.xlulx.pagurus.agent.ChatOptions
import io.github.xlulx.pagurus.agent.ChatState
import io.github.xlulx.pagurus.agent.ConversationStatus
import io.github.xlulx.pagurus.agent.Conversations
import io.github.xlulx.pagurus.agent.EnvironmentPrompt
import io.github.xlulx.pagurus.agent.GuestShell
import io.github.xlulx.pagurus.agent.PermissionMode
import io.github.xlulx.pagurus.agent.Preparation
import io.github.xlulx.pagurus.agent.SessionSummary
import io.github.xlulx.pagurus.agent.UsageWindow
import io.github.xlulx.pagurus.runtime.GuestUser
import io.github.xlulx.pagurus.runtime.SpaceKept
import io.github.xlulx.pagurus.runtime.StalledInput
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.Executors

/** No-ops by default, for previews. */
data class ChatActions(
    val send: (String) -> Unit = {},
    val allow: (AgentEvent.PermissionRequest) -> Unit = {},
    val allowForSession: (AgentEvent.PermissionRequest) -> Unit = {},
    val deny: (AgentEvent.PermissionRequest, String?) -> Unit = { _, _ -> },
    val stop: () -> Unit = {},
    /** Stops the turn so Claude Code starts the next one with the queued messages. */
    val sendNow: () -> Unit = {},
    val newChat: () -> Unit = {},
    val editDraft: (String) -> Unit = {},
    val openConversation: (String) -> Unit = {},
    val refreshConversations: () -> Unit = {},
    val setOptions: (ChatOptions) -> Unit = {},
    val renameConversation: (String, String) -> Unit = { _, _ -> },
    val deleteConversation: (String) -> Unit = {},
    val attach: () -> Unit = {},
    val removeAttachment: (Int) -> Unit = {},
    /** Blocking. */
    val fileSize: (String) -> Long? = { null },
    val openFile: (String) -> Unit = {},
    val shareFile: (String) -> Unit = {},
    val saveFile: (String) -> Unit = {},
)

data class PendingAttachment(val uri: Uri, val name: String)

data class ConversationList(
    val items: List<SessionSummary> = emptyList(),
    val statuses: Map<String, ConversationStatus> = emptyMap(),
)

/** Outlives the activity: lives as long as the process. */
class ChatController private constructor(private val context: Context) {
    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor { Thread(it, "chat-io").apply { isDaemon = true } }

    /** For files other apps give, which may take any time. */
    private val reading = Executors.newCachedThreadPool { Thread(it, "chat-attachments").apply { isDaemon = true } }
    private val clearStaging = reading.submit { File(context.cacheDir, STAGING_DIR).deleteRecursively() }
    private val deleting = mutableSetOf<String>()
    private val prefs = context.getSharedPreferences("chat", Context.MODE_PRIVATE)

    private val environment by lazy { linuxEnvironment(context) }
    private val harness = defaultAgent

    // Before conversations, which asks for chat options as it starts.
    private val deviceTool by lazy { DeviceTool(DeviceControl.get(context)) }

    private val shell = object : GuestShell {
        override fun start(command: List<String>): Process = environment.start(command)

        override fun start(command: List<String>, held: AutoCloseable): Process = environment.start(command, holds = held)
    }

    private val conversations = Conversations(
        shell,
        options = ::chatOptions,
        harness = harness,
        onUsage = { windows -> main.post { usageReported(windows) } },
        onChange = { main.post { publish() } },
    )

    private fun chatOptions(): ChatOptions =
        environment.guestUser().let { user ->
            val saved = AppSettings.chatOptions(context)
            val bypassAllowed = !user.isRoot
            // Always there where it can work, so that turning device control on later reaches open conversations.
            val device = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
            saved.copy(
                appendSystemPrompt = EnvironmentPrompt.text(environmentInfo(environment.sharedStorageAvailable(), user, device)),
                appTools = if (device) listOf(deviceTool) else emptyList(),
                home = user.home,
                bypassAllowed = bypassAllowed,
                permissionMode = saved.permissionMode.takeIf { it != PermissionMode.BYPASS || bypassAllowed } ?: PermissionMode.MANUAL,
            )
        }

    var state by mutableStateOf(conversations.state)
        private set

    var atLimit by mutableStateOf(false)
        private set

    var hasSpare by mutableStateOf(false)
        private set

    var conversationList by mutableStateOf(ConversationList())
        private set

    var options by mutableStateOf(conversations.currentOptions)
        private set

    var bypassWarned by mutableStateOf(AppSettings.bypassWarned(context))
        private set

    var usage by mutableStateOf(AccountUsage.fromJson(prefs.getString(KEY_USAGE, null)))
        private set

    private val outbox = Outbox(
        background = { work ->
            reading.execute {
                clearStaging.get()
                work()
            }
        },
        main = { main.post(it) },
        stage = ::stage,
        readFailed = ::attachFailed,
        notSent = context.getString(R.string.chat_not_sent),
        tell = ::toast,
    )

    private val key: String get() = conversations.current.id

    val draft: String get() = outbox.draft(key)

    val pendingAttachments: List<PendingAttachment> get() = outbox.attachments(key)

    val attaching: Boolean get() = outbox.attaching(key)

    private val _working = MutableStateFlow(false)

    /** The session service keeps the app alive while this is true. */
    val working: StateFlow<Boolean> = _working.asStateFlow()

    private val _waiting = MutableStateFlow(false)

    val waiting: StateFlow<Boolean> = _waiting.asStateFlow()

    val actions = ChatActions(
        send = ::send,
        allow = { conversations.current.allow(it) },
        allowForSession = { conversations.current.allow(it, forSession = true) },
        deny = { request, reason -> conversations.current.deny(request, reason) },
        stop = { conversations.current.interrupt() },
        sendNow = { conversations.current.interrupt() },
        newChat = { conversations.newChat() },
        editDraft = { outbox.edit(key, it) },
        openConversation = ::open,
        refreshConversations = ::refreshList,
        setOptions = ::changeOptions,
        renameConversation = ::rename,
        deleteConversation = ::delete,
        removeAttachment = ::removeAttachment,
        fileSize = { path -> FileLinks.size(rootfs(), path) },
        openFile = { path -> export(path) { uri, name, type -> view(uri, name, type) } },
        shareFile = { path -> export(path) { uri, _, type -> share(uri, type) } },
    )

    init {
        restoreLast()
        io.execute { File(context.cacheDir, SHARED_DIR).deleteRecursively() }
    }

    fun addAttachments(uris: List<Uri>) {
        outbox.attach(key, uris.map { PendingAttachment(it, displayName(it)) })
    }

    private fun removeAttachment(index: Int) = outbox.removeAttachment(key, index)

    private fun send(text: String) {
        val chat = conversations.current
        if (chat.id in deleting) return
        outbox.send(chat.id, text) deliver@{ message, files ->
            if (chat.id in deleting) return@deliver false
            val folder = chat.attachmentFolder()
            if (files.isNotEmpty() && folder == null) return@deliver false
            // Taken before the message leaves the composer, so no maintenance begins before Claude Code has started.
            val held = try {
                environment.enter()
            } catch (e: IOException) {
                return@deliver false
            }
            val outgoing = Outgoing(chat.id, message, folder, files, held)
            val full = Attachments.message(message, outgoing.paths)
            conversations.send(full, to = chat, held = held, preparation = outgoing).also { sent ->
                if (sent) {
                    publish()
                    // Android may stop a background app mid-turn; the service keeps it running.
                    SessionService.ensureRunning(context)
                } else {
                    held.close()
                }
            }
        }
    }

    /** Runs on [reading]. Read before Linux is entered: a file another app is slow to give holds no use of it. */
    private fun stage(file: PendingAttachment): Staged {
        val staged = File(context.cacheDir, "$STAGING_DIR/${UUID.randomUUID()}")
        try {
            staged.parentFile?.mkdirs()
            val opening = CancellationSignal()
            val input = StalledInput(PROVIDER_IDLE_MS, cancelOpen = opening::cancel) {
                context.contentResolver.openAssetFileDescriptor(file.uri, "r", opening)?.createInputStream()
                    ?: throw IOException("cannot be read")
            }
            input.use { source ->
                staged.outputStream().use { SpaceKept.copy(source, it, free = { context.cacheDir.usableSpace }) }
            }
            return Staged(file, staged)
        } catch (e: Exception) {
            staged.delete()
            throw e
        }
    }

    private fun attachFailed(file: PendingAttachment, e: Exception): String =
        context.getString(R.string.chat_attach_failed, file.name, e.message ?: e.javaClass.simpleName)

    /**
     * Each attempt owns its cache files. A retry reads the selected documents again.
     * Guest copies may already be in use, so they stay in the conversation folder.
     */
    private inner class Outgoing(
        private val key: String,
        private val text: String,
        folder: String?,
        private val files: List<Staged>,
        private val held: AutoCloseable,
    ) : Preparation {
        private val dir = folder?.let { Attachments.messageDir(it) }
        private val names = mutableSetOf<String>().let { taken ->
            files.map { file -> Attachments.uniqueName(file.name) { it in taken }.also { taken += it } }
        }
        val paths = names.map { "$dir/$it" }

        override fun run() {
            val dir = dir ?: return
            for ((file, name) in files.zip(names)) {
                try {
                    file.file.inputStream().use { Attachments.copy(GuestShell { environment.start(it, holds = held) }, dir, name, it) }
                } catch (e: Exception) {
                    throw IOException(context.getString(R.string.chat_attach_failed, file.name, e.message ?: e.javaClass.simpleName), e)
                }
            }
        }

        override fun notSent(reason: String) {
            main.post { outbox.returned(key, text, files.map { it.source }, reason) }
        }

        override fun close() = files.forEach { it.close() }
    }

    /** Copied out of the rootfs, so other apps get that file and nothing else of the Linux environment. */
    private fun export(path: String, use: (Uri, String, String) -> Unit) {
        io.execute {
            val name = path.substringAfterLast('/')
            val uri = try {
                val source = FileLinks.open(rootfs(), path) ?: throw IOException()
                val copy = File(context.cacheDir, "$SHARED_DIR/${java.util.UUID.randomUUID()}/$name")
                source.use {
                    copy.parentFile!!.mkdirs()
                    copy.outputStream().use(it::copyTo)
                }
                FileProvider.getUriForFile(context, "${context.packageName}.files", copy)
            } catch (e: IOException) {
                main.post { toast(context.getString(R.string.file_unreadable, name)) }
                return@execute
            }
            main.post { use(uri, name, mimeType(name)) }
        }
    }

    private fun view(uri: Uri, name: String, type: String) {
        val intent = Intent(Intent.ACTION_VIEW).setDataAndType(uri, type)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            context.startActivity(intent)
        } catch (e: ActivityNotFoundException) {
            toast(context.getString(R.string.file_no_app, name))
        }
    }

    private fun share(uri: Uri, type: String) {
        val send = Intent(Intent.ACTION_SEND).setType(type).putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        send.clipData = ClipData.newRawUri(null, uri)
        context.startActivity(Intent.createChooser(send, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    fun saveFile(path: String, target: Uri) {
        io.execute {
            val name = path.substringAfterLast('/')
            val message = try {
                // Opened before the target's provider runs, which could put another file at the path.
                val source = FileLinks.open(rootfs(), path) ?: throw IOException()
                source.use {
                    val output = context.contentResolver.openOutputStream(target) ?: throw IOException()
                    output.use { out -> it.copyTo(out) }
                }
                context.getString(R.string.file_saved, name)
            } catch (e: IOException) {
                context.getString(R.string.file_unreadable, name)
            }
            main.post { toast(message) }
        }
    }

    private fun toast(message: String) = Toast.makeText(context, message, Toast.LENGTH_LONG).show()

    private fun displayName(uri: Uri): String {
        val name = runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
        }.getOrNull()
        return Attachments.safeName(name ?: uri.lastPathSegment)
    }

    private fun open(id: String) {
        if (id in deleting || conversations.switchTo(id)) return
        io.execute {
            val history = load(id) ?: return@execute
            main.post { if (id !in deleting) conversations.open(history) }
        }
    }

    private fun refreshList() {
        io.execute {
            val items = harness.conversations(rootfs(), home())
            main.post { conversationList = ConversationList(items, conversations.statuses()) }
        }
    }

    private fun rename(id: String, title: String) {
        if (conversations.isWorking(id)) return
        val use = enterLinux() ?: return
        io.execute {
            changeFiles(use) { harness.renameConversation(rootfs(), home(), id, title) }
            refreshList()
        }
    }

    private fun delete(id: String) {
        if (id in deleting || conversations.isWorking(id)) return
        val use = enterLinux() ?: return
        deleting += id
        io.execute {
            val failure = try {
                use.use { harness.deleteConversation(rootfs(), home(), id) }
                null
            } catch (e: IOException) {
                e
            }
            main.post {
                deleting -= id
                if (failure == null) {
                    conversations.forget(id)
                    outbox.forget(id)
                    if (prefs.getString(KEY_LAST, null) == id) prefs.edit { remove(KEY_LAST) }
                } else {
                    val reason = if (failure is java.nio.file.AccessDeniedException) {
                        context.getString(R.string.chat_delete_permission_denied, File(failure.file.orEmpty()).name)
                    } else {
                        failure.message ?: failure.javaClass.simpleName
                    }
                    toast(context.getString(R.string.chat_delete_failed, reason))
                }
                refreshList()
            }
        }
    }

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

    private fun load(id: String): ChatState? = harness.loadConversation(rootfs(), home(), id)

    /** Runs on [io]; ends [use]. */
    private fun changeFiles(use: AutoCloseable, change: () -> Unit) {
        try {
            use.use { change() }
        } catch (e: IOException) {
            main.post { toast(context.getString(R.string.chat_change_failed, e.message ?: e.javaClass.simpleName)) }
        }
    }

    /** Null, with the reason shown, while Linux files are replaced. */
    private fun enterLinux(failed: Int = R.string.chat_change_failed): AutoCloseable? = try {
        environment.enter()
    } catch (e: IOException) {
        toast(context.getString(failed, e.message ?: e.javaClass.simpleName))
        null
    }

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

    fun close() = conversations.closeAll()

    private fun publish() {
        state = conversations.state
        options = conversations.currentOptions
        atLimit = conversations.atLimit
        hasSpare = conversations.hasSpare
        conversationList = conversationList.copy(statuses = conversations.statuses())
        _working.value = conversations.anyWorking
        _waiting.value = conversations.anyWaiting
        val id = state.sessionId
        if (id != null && id != prefs.getString(KEY_LAST, null)) prefs.edit { putString(KEY_LAST, id) }
    }

    companion object {
        private const val KEY_LAST = "last_conversation"
        private const val KEY_USAGE = "usage"
        private const val SHARED_DIR = "shared"
        private const val STAGING_DIR = "attaching"
        // How long the app giving an attached file may give nothing before attaching it fails.
        private const val PROVIDER_IDLE_MS = 60_000L

        private fun mimeType(name: String): String =
            MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase())
                ?: "application/octet-stream"

        private fun environmentInfo(sharedStorage: Boolean, user: GuestUser, deviceTool: Boolean) = EnvironmentPrompt.Info(
            appVersion = BuildConfig.VERSION_NAME,
            androidVersion = "${android.os.Build.VERSION.RELEASE} (API ${android.os.Build.VERSION.SDK_INT})",
            sharedStorage = sharedStorage,
            user = user.name,
            home = user.home,
            deviceTool = if (deviceTool) AppTools.qualifiedName(DeviceTool.NAME) else null,
        )

        // Holds the application context only, which lives as long as the process.
        @SuppressLint("StaticFieldLeak")
        @Volatile private var instance: ChatController? = null
        private val _created = MutableStateFlow<ChatController?>(null)

        /** The controller once there is one, for those that start before it. */
        val created: StateFlow<ChatController?> = _created.asStateFlow()

        fun get(context: Context): ChatController =
            instance ?: synchronized(this) {
                instance ?: ChatController(context.applicationContext).also {
                    instance = it
                    _created.value = it
                }
            }

        fun existing(): ChatController? = instance
    }
}
