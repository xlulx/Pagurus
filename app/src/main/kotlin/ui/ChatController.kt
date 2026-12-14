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
import android.provider.OpenableColumns
import android.widget.Toast
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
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
import io.github.xlulx.pagurus.agent.SessionSummary
import io.github.xlulx.pagurus.agent.UsageWindow
import io.github.xlulx.pagurus.runtime.FileTrees
import io.github.xlulx.pagurus.runtime.GuestUser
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
    private val reading = Executors.newSingleThreadExecutor { Thread(it, "chat-attachments").apply { isDaemon = true } }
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

    var conversationList by mutableStateOf(ConversationList())
        private set

    var options by mutableStateOf(conversations.currentOptions)
        private set

    var bypassWarned by mutableStateOf(AppSettings.bypassWarned(context))
        private set

    var usage by mutableStateOf(AccountUsage.fromJson(prefs.getString(KEY_USAGE, null)))
        private set

    private val drafts = mutableStateMapOf<String, String>()

    /** Every conversation has its own from the start, so new ones never share a draft. */
    private val key: String get() = conversations.current.id

    val draft: String get() = drafts[key].orEmpty()

    private val attachments = mutableStateMapOf<String, List<PendingAttachment>>()

    val pendingAttachments: List<PendingAttachment> get() = attachments[key].orEmpty()

    var attaching by mutableStateOf(false)
        private set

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
        editDraft = { drafts[key] = it },
        openConversation = ::open,
        refreshConversations = ::refreshList,
        setOptions = ::changeOptions,
        renameConversation = ::rename,
        deleteConversation = ::delete,
        removeAttachment = ::removeAttachment,
        fileSize = { path -> FileLinks.hostFile(rootfs(), path)?.length() },
        openFile = { path -> export(path) { uri, name, type -> view(uri, name, type) } },
        shareFile = { path -> export(path) { uri, _, type -> share(uri, type) } },
    )

    init {
        restoreLast()
        io.execute { File(context.cacheDir, SHARED_DIR).deleteRecursively() }
        reading.execute { File(context.cacheDir, STAGING_DIR).deleteRecursively() }
    }

    fun addAttachments(uris: List<Uri>) {
        if (uris.isEmpty()) return
        val key = this.key
        attachments[key] = attachments[key].orEmpty() + uris.map { PendingAttachment(it, displayName(it)) }
    }

    private fun removeAttachment(index: Int) {
        val key = this.key
        attachments[key] = attachments[key].orEmpty().filterIndexed { i, _ -> i != index }
    }

    private fun send(text: String) {
        if (attaching) return
        val files = pendingAttachments
        // Refused here, before anything changes, while Linux is busy: the message stays where it was written.
        if (files.isEmpty()) return sendText(text, enterLinux(R.string.chat_send_failed) ?: return)
        enterLinux(R.string.chat_send_failed)?.close() ?: return
        val key = this.key
        val folder = conversations.currentFolder() ?: return
        attaching = true
        val staging = File(context.cacheDir, "$STAGING_DIR/${UUID.randomUUID()}")
        // Read before Linux is entered, on a thread of its own: a file another app is slow to give holds no use of
        // Linux, and no other chat work waits behind it.
        reading.execute {
            val staged = runCatching {
                files.mapIndexed { i, file -> file to attachStep(file) { stage(file.uri, File(staging, "$i")) } }
            }.getOrElse {
                staging.deleteRecursively()
                return@execute attached(key, text, Result.failure(it), null)
            }
            io.execute {
                var held: AutoCloseable? = null
                var outcome: Result<List<String>> = Result.failure(IllegalStateException("not copied"))
                try {
                    outcome = runCatching {
                        val use = try {
                            environment.enter()
                        } catch (e: IOException) {
                            throw AttachFailed(context.getString(R.string.chat_send_failed, e.message ?: e.javaClass.simpleName))
                        }
                        held = use
                        staged.map { (file, copy) -> attachStep(file) { copyAttachment(Attachments.dir(folder), file.name, copy, use) } }
                    }
                } finally {
                    staging.deleteRecursively()
                    attached(key, text, outcome, held)
                }
            }
        }
    }

    /** Any thread. [held] ends here unless the message is sent with it. */
    private fun attached(key: String, text: String, result: Result<List<String>>, held: AutoCloseable?) {
        main.post {
            attaching = false
            val paths = result.getOrNull()
            if (paths != null && key != this.key) {
                // Sent here, it would go to another conversation: the message and its files wait where they were.
                held?.close()
                toast(context.getString(R.string.chat_attach_left))
            } else if (paths == null || held == null) {
                // Nothing is sent; files already copied stay in the folder, the draft as it is now.
                held?.close()
                toast(result.exceptionOrNull()?.message ?: result.toString())
            } else {
                attachments.remove(key)
                sendText(Attachments.message(text, paths), held, key, draft = text)
            }
        }
    }

    private class AttachFailed(message: String) : Exception(message)

    /** Any failure, a revoked grant included, becomes one that names [file]. */
    private fun <T> attachStep(file: PendingAttachment, step: () -> T): T = try {
        step()
    } catch (e: Exception) {
        throw AttachFailed(context.getString(R.string.chat_attach_failed, file.name, e.message ?: e.javaClass.simpleName))
    }

    /** Runs on [reading]. */
    private fun stage(uri: Uri, to: File): File {
        to.parentFile?.mkdirs()
        val input = context.contentResolver.openInputStream(uri) ?: throw IOException("cannot be read")
        input.use { source -> to.outputStream().use { source.copyTo(it) } }
        return to
    }

    /** Runs on [io]. */
    private fun copyAttachment(dir: String, fileName: String, copy: File, held: AutoCloseable): String {
        val rootfs = rootfs()
        val name = Attachments.uniqueName(fileName) { File(rootfs, "$dir/$it".removePrefix("/")).exists() }
        copy.inputStream().use { Attachments.copy(GuestShell { environment.start(it, holds = held) }, dir, name, it) }
        return "$dir/$name"
    }

    /** Copied out of the rootfs, so other apps get that file and nothing else of the Linux environment. */
    private fun export(path: String, use: (Uri, String, String) -> Unit) {
        io.execute {
            val name = path.substringAfterLast('/')
            val uri = try {
                val source = FileLinks.hostFile(rootfs(), path) ?: throw IOException()
                val copy = File(context.cacheDir, "$SHARED_DIR/${java.util.UUID.randomUUID()}/$name")
                copy.parentFile!!.mkdirs()
                source.copyTo(copy)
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
                val source = FileLinks.hostFile(rootfs(), path) ?: throw IOException()
                val output = context.contentResolver.openOutputStream(target) ?: throw IOException()
                output.use { out -> source.inputStream().use { it.copyTo(out) } }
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

    /** The draft goes only if it is still [draft]: what was typed while files were copied stays. */
    private fun sendText(text: String, held: AutoCloseable, key: String = this.key, draft: String = text) {
        if (!conversations.send(text, held)) return held.close()
        if (drafts[key] == draft) drafts.remove(key)
        publish()
        // Android may stop a background app mid-turn; the service keeps it running.
        SessionService.ensureRunning(context)
    }

    private fun open(id: String) {
        if (conversations.switchTo(id)) return
        io.execute {
            val history = load(id) ?: return@execute
            main.post { conversations.open(history) }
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
        if (conversations.isWorking(id)) return
        // Nothing is forgotten unless its files can go too.
        val use = enterLinux() ?: return
        if (!conversations.forget(id)) return use.close()
        drafts.remove(id)
        if (prefs.getString(KEY_LAST, null) == id) prefs.edit { remove(KEY_LAST) }
        io.execute {
            changeFiles(use) { deleteFiles(id) }
            refreshList()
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

    /** Links inside are removed, not followed. */
    private fun deleteFiles(id: String) {
        if (!harness.isConversationId(id)) return
        val rootfs = rootfs()
        val home = home()
        harness.deleteConversation(rootfs, home, id)
        FileTrees.deleteRecursively(File(rootfs, harness.conversationFolder(home, id).removePrefix("/")))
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

        fun get(context: Context): ChatController =
            instance ?: synchronized(this) { instance ?: ChatController(context.applicationContext).also { instance = it } }

        fun existing(): ChatController? = instance
    }
}
