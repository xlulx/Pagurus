package io.github.xlulx.pagurus.terminal

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.util.Log
import com.termux.terminal.TerminalSession
import com.termux.terminal.TerminalSessionClient
import io.github.xlulx.pagurus.runtime.LinuxEnvironment
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

class TerminalTab internal constructor(val id: Int, val session: TerminalSession) {
    val title: String get() = session.title?.takeIf { it.isNotBlank() } ?: "bash"
}

/** Main thread only. Outlives the activity: the service keeps the sessions. */
object TerminalTabs {
    private val _tabs = MutableStateFlow<List<TerminalTab>>(emptyList())
    val tabs: StateFlow<List<TerminalTab>> = _tabs.asStateFlow()

    private val _selected = MutableStateFlow(0)
    val selected: StateFlow<Int> = _selected.asStateFlow()

    private val _revision = MutableStateFlow(0L)
    val revision: StateFlow<Long> = _revision.asStateFlow()

    internal var onScreenChanged: ((TerminalSession) -> Unit)? = null

    /** Starts the session's process; tests stand in for it, which needs Termux' native library. */
    internal var startProcess: (TerminalSession) -> Unit = { it.updateSize(START_COLUMNS, START_ROWS, 0, 0) }

    private var nextId = 1
    private var clipboard: ClipboardManager? = null

    fun open(context: Context, launch: LinuxEnvironment.Launch): TerminalTab {
        clipboard = context.applicationContext.getSystemService(ClipboardManager::class.java)
        val env = launch.env.map { (k, v) -> "$k=$v" }.toTypedArray()
        val session = TerminalSession(
            launch.argv.first(), launch.cwd, launch.argv.toTypedArray(), env, TRANSCRIPT_ROWS, Client,
        )
        try {
            // Started now, not when first shown: Linux use is counted from here until it ends, and a session that
            // never started has no process to end (Termux would signal process 0, the app's own group).
            startProcess(session)
        } catch (e: Throwable) {
            launch.use.close()
            throw e
        }
        uses[session] = launch.use
        val tab = TerminalTab(nextId++, session)
        _tabs.update { it + tab }
        _selected.value = _tabs.value.lastIndex
        return tab
    }

    fun select(index: Int) {
        val count = _tabs.value.size
        if (count == 0) return
        _selected.value = ((index % count) + count) % count
    }

    fun selectNext(step: Int) = select(_selected.value + step)

    /** Linux use ends when the process has. */
    fun close(tab: TerminalTab) {
        if (tab.session.pid > 0) tab.session.finishIfRunning()
        remove(tab.session)
    }

    fun closeAll() = _tabs.value.forEach { close(it) }

    internal fun finished(session: TerminalSession) {
        uses.remove(session)?.close()
        remove(session)
    }

    private fun remove(session: TerminalSession) {
        val before = _tabs.value
        val index = before.indexOfFirst { it.session === session }
        if (index < 0) return
        _tabs.value = before.filterIndexed { i, _ -> i != index }
        if (_selected.value >= _tabs.value.size) _selected.value = (_tabs.value.size - 1).coerceAtLeast(0)
        _revision.update { it + 1 }
    }

    private val uses = java.util.concurrent.ConcurrentHashMap<TerminalSession, AutoCloseable>()

    private const val TRANSCRIPT_ROWS = 5000
    private const val START_COLUMNS = 80
    private const val START_ROWS = 24
    private const val TAG = "PagurusTerminal"

    private object Client : TerminalSessionClient {
        override fun onTextChanged(changedSession: TerminalSession) {
            onScreenChanged?.invoke(changedSession)
        }

        override fun onTitleChanged(changedSession: TerminalSession) {
            _revision.update { it + 1 }
        }

        override fun onSessionFinished(finishedSession: TerminalSession) = finished(finishedSession)

        override fun onCopyTextToClipboard(session: TerminalSession, text: String?) {
            if (text.isNullOrEmpty()) return
            clipboard?.setPrimaryClip(ClipData.newPlainText("terminal", text))
        }

        override fun onPasteTextFromClipboard(session: TerminalSession?) {
            val text = clipboard?.primaryClip?.getItemAt(0)?.text?.toString() ?: return
            session?.emulator?.paste(text)
        }

        override fun onBell(session: TerminalSession) = Unit
        override fun onColorsChanged(session: TerminalSession) = Unit
        override fun onTerminalCursorStateChange(state: Boolean) = Unit
        override fun setTerminalShellPid(session: TerminalSession, pid: Int) = Unit
        override fun getTerminalCursorStyle(): Int? = null
        override fun logError(tag: String?, message: String?) { Log.e(TAG, "$tag: $message") }
        override fun logWarn(tag: String?, message: String?) { Log.w(TAG, "$tag: $message") }
        override fun logInfo(tag: String?, message: String?) = Unit
        override fun logDebug(tag: String?, message: String?) = Unit
        override fun logVerbose(tag: String?, message: String?) = Unit
        override fun logStackTraceWithMessage(tag: String?, message: String?, e: Exception?) {
            Log.e(TAG, "$tag: $message", e)
        }
        override fun logStackTrace(tag: String?, e: Exception?) { Log.e(TAG, tag, e) }
    }
}
