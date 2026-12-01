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

/** One terminal tab: a shell in the Linux environment, in its own PTY. */
class TerminalTab internal constructor(val id: Int, val session: TerminalSession) {
    val title: String get() = session.title?.takeIf { it.isNotBlank() } ?: "bash"
}

/**
 * The open terminal tabs, for the whole app process. They outlive the
 * activity; the app's foreground service keeps the process alive while any
 * tab is open (see [tabs]).
 *
 * Must be used on the main thread: Termux sessions post their output there.
 */
object TerminalTabs {
    private val _tabs = MutableStateFlow<List<TerminalTab>>(emptyList())
    val tabs: StateFlow<List<TerminalTab>> = _tabs.asStateFlow()

    private val _selected = MutableStateFlow(0)
    /** Index into [tabs] of the tab on screen. */
    val selected: StateFlow<Int> = _selected.asStateFlow()

    /** Bumped on every output, title or exit change, so the screen redraws. */
    private val _revision = MutableStateFlow(0L)
    val revision: StateFlow<Long> = _revision.asStateFlow()

    /** Called with a session whose screen changed; the terminal view redraws it. */
    internal var onScreenChanged: ((TerminalSession) -> Unit)? = null

    private var nextId = 1
    private var clipboard: ClipboardManager? = null

    /** Opens a tab running [launch] (from [LinuxEnvironment.terminalLaunch]) and selects it. */
    fun open(context: Context, launch: LinuxEnvironment.Launch): TerminalTab {
        clipboard = context.applicationContext.getSystemService(ClipboardManager::class.java)
        val env = launch.env.map { (k, v) -> "$k=$v" }.toTypedArray()
        val session = TerminalSession(
            launch.argv.first(), launch.cwd, launch.argv.toTypedArray(), env, TRANSCRIPT_ROWS, Client,
        )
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

    /** Ends the tab's shell (and everything it started) and removes it. */
    fun close(tab: TerminalTab) {
        tab.session.finishIfRunning()
        remove(tab.session)
    }

    fun closeAll() = _tabs.value.forEach { close(it) }

    private fun remove(session: TerminalSession) {
        val before = _tabs.value
        val index = before.indexOfFirst { it.session === session }
        if (index < 0) return
        _tabs.value = before.filterIndexed { i, _ -> i != index }
        if (_selected.value >= _tabs.value.size) _selected.value = (_tabs.value.size - 1).coerceAtLeast(0)
        _revision.update { it + 1 }
    }

    private const val TRANSCRIPT_ROWS = 5000
    private const val TAG = "PagurusTerminal"

    private object Client : TerminalSessionClient {
        override fun onTextChanged(changedSession: TerminalSession) {
            onScreenChanged?.invoke(changedSession)
        }

        override fun onTitleChanged(changedSession: TerminalSession) {
            _revision.update { it + 1 }
        }

        override fun onSessionFinished(finishedSession: TerminalSession) {
            // The shell exited (e.g. "exit"): close its tab, as most terminals do.
            remove(finishedSession)
        }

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
