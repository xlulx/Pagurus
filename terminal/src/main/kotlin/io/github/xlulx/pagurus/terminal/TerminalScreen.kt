package io.github.xlulx.pagurus.terminal

import android.content.Context
import android.view.KeyEvent
import android.view.MotionEvent
import android.util.TypedValue
import android.view.inputmethod.InputMethodManager
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.termux.terminal.KeyHandler
import com.termux.terminal.TerminalSession
import com.termux.view.TerminalView
import com.termux.view.TerminalViewClient

/** A key in the row above the soft keyboard. */
sealed interface ExtraKey {
    val label: String

    data class Code(override val label: String, val keyCode: Int) : ExtraKey
    data class Text(override val label: String, val text: String) : ExtraKey
    data class Modifier(override val label: String, val ctrl: Boolean) : ExtraKey

    companion object {
        val DEFAULT = listOf(
            Code("ESC", KeyEvent.KEYCODE_ESCAPE),
            Code("TAB", KeyEvent.KEYCODE_TAB),
            Modifier("CTRL", ctrl = true),
            Modifier("ALT", ctrl = false),
            Code("←", KeyEvent.KEYCODE_DPAD_LEFT),
            Code("↓", KeyEvent.KEYCODE_DPAD_DOWN),
            Code("↑", KeyEvent.KEYCODE_DPAD_UP),
            Code("→", KeyEvent.KEYCODE_DPAD_RIGHT),
            Code("HOME", KeyEvent.KEYCODE_MOVE_HOME),
            Code("END", KeyEvent.KEYCODE_MOVE_END),
            Text("-", "-"),
            Text("/", "/"),
            Text("|", "|"),
            Text("~", "~"),
        )
    }
}

/**
 * The terminal: tabs on top, the current tab's screen, and extra keys.
 *
 * [onNewTab] opens a tab (the caller starts the shell and the foreground
 * service); [fontSize] and [onFontSize] keep the size across tabs and starts.
 */
@Composable
fun TerminalScreen(
    onNewTab: () -> Unit,
    fontSize: Int,
    onFontSize: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val tabs by TerminalTabs.tabs.collectAsState()
    val selected by TerminalTabs.selected.collectAsState()
    TerminalTabs.revision.collectAsState().value // redraw on title and exit changes
    val context = LocalContext.current
    var ctrl by remember { mutableStateOf(false) }
    var alt by remember { mutableStateOf(false) }
    var view by remember { mutableStateOf<TerminalView?>(null) }
    val current = tabs.getOrNull(selected)

    val client = remember {
        PagurusViewClient(
            context = context,
            readCtrl = { ctrl },
            readAlt = { alt },
            clearModifiers = { ctrl = false; alt = false },
            onShortcut = { shortcut ->
                when (shortcut) {
                    TerminalShortcut.NEW_TAB -> onNewTab()
                    TerminalShortcut.CLOSE_TAB -> TerminalTabs.tabs.value.getOrNull(TerminalTabs.selected.value)?.let { TerminalTabs.close(it) }
                    TerminalShortcut.NEXT_TAB -> TerminalTabs.selectNext(1)
                    TerminalShortcut.PREVIOUS_TAB -> TerminalTabs.selectNext(-1)
                    TerminalShortcut.COPY -> view?.let { copySelection(it) }
                    TerminalShortcut.PASTE -> view?.currentSession?.let { TerminalTabsClipboard.paste(context, it) }
                    TerminalShortcut.FONT_BIGGER -> onFontSize(FontSize.clamp(fontSize + 1))
                    TerminalShortcut.FONT_SMALLER -> onFontSize(FontSize.clamp(fontSize - 1))
                    TerminalShortcut.FONT_RESET -> onFontSize(FontSize.DEFAULT)
                }
            },
            onZoom = { bigger -> onFontSize(FontSize.clamp(fontSize + if (bigger) 1 else -1)) },
        )
    }

    DisposableEffect(Unit) {
        TerminalTabs.onScreenChanged = { session -> view?.takeIf { it.currentSession === session }?.onScreenUpdated() }
        onDispose { TerminalTabs.onScreenChanged = null }
    }

    Column(modifier.fillMaxSize().imePadding()) {
        Row(Modifier.fillMaxWidth()) {
            if (tabs.isNotEmpty()) {
                PrimaryScrollableTabRow(selectedTabIndex = selected.coerceIn(0, tabs.lastIndex), modifier = Modifier.weight(1f)) {
                    tabs.forEachIndexed { index, tab ->
                        Tab(
                            selected = index == selected,
                            onClick = { TerminalTabs.select(index) },
                            text = { Text("${index + 1}: ${tab.title}", maxLines = 1) },
                        )
                    }
                }
            } else {
                Text(
                    stringResource(R.string.terminal_no_tabs),
                    modifier = Modifier.weight(1f).padding(16.dp),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            IconButton(onClick = onNewTab) { Text("+", style = MaterialTheme.typography.titleLarge) }
            if (current != null) {
                IconButton(onClick = { TerminalTabs.close(current) }) { Text("×", style = MaterialTheme.typography.titleLarge) }
            }
        }

        Surface(color = Color.Black, modifier = Modifier.weight(1f).fillMaxWidth()) {
            if (current != null) {
                AndroidView(
                    factory = { ctx ->
                        createTerminalView(ctx, client, spToPx(ctx, fontSize)).also { view = it }
                    },
                    update = { terminal ->
                        terminal.setTextSize(spToPx(context, fontSize))
                        if (terminal.currentSession !== current.session) {
                            terminal.attachSession(current.session)
                            terminal.requestFocus()
                        }
                        terminal.onScreenUpdated()
                    },
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }

        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
            for (key in ExtraKey.DEFAULT) {
                val active = key is ExtraKey.Modifier && (if (key.ctrl) ctrl else alt)
                TextButton(onClick = {
                    val terminal = view ?: return@TextButton
                    when (key) {
                        is ExtraKey.Modifier -> if (key.ctrl) ctrl = !ctrl else alt = !alt
                        is ExtraKey.Code -> {
                            var mod = 0
                            if (ctrl) mod = mod or KeyHandler.KEYMOD_CTRL
                            if (alt) mod = mod or KeyHandler.KEYMOD_ALT
                            terminal.handleKeyCode(key.keyCode, mod)
                            ctrl = false; alt = false
                        }
                        is ExtraKey.Text -> {
                            key.text.codePoints().forEach {
                                terminal.inputCodePoint(TerminalView.KEY_EVENT_SOURCE_VIRTUAL_KEYBOARD, it, ctrl, alt)
                            }
                            ctrl = false; alt = false
                        }
                    }
                }) {
                    Text(
                        key.label,
                        color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
        }
    }
}

private fun copySelection(view: TerminalView) {
    // Long-press selection has its own Copy action; this copies the whole
    // visible screen when nothing is selected, like many terminals' Ctrl+Shift+C.
    val emulator = view.currentSession?.emulator ?: return
    val text = emulator.getSelectedText(0, 0, emulator.mColumns, emulator.mRows - 1)
    TerminalTabsClipboard.copy(view.context, text.trimEnd())
}

private fun spToPx(context: Context, sp: Int): Int = Math.round(
    TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, sp.toFloat(), context.resources.displayMetrics),
)

/** Clipboard access for the terminal. */
internal object TerminalTabsClipboard {
    fun copy(context: Context, text: String) {
        val clipboard = context.getSystemService(android.content.ClipboardManager::class.java) ?: return
        clipboard.setPrimaryClip(android.content.ClipData.newPlainText("terminal", text))
    }

    fun paste(context: Context, session: TerminalSession) {
        val clipboard = context.getSystemService(android.content.ClipboardManager::class.java) ?: return
        val text = clipboard.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString() ?: return
        session.emulator?.paste(text)
    }
}

/**
 * A Termux terminal view, set up for the app.
 *
 * The text size must be set first: Termux's TerminalView has no renderer until
 * then, and calling setTypeface() before it crashed the app on the first tab.
 * The renderer's default typeface is already monospace.
 */
internal fun createTerminalView(context: Context, client: TerminalViewClient, textSizePx: Int): TerminalView =
    TerminalView(context, null).apply {
        setTextSize(textSizePx)
        setTerminalViewClient(client)
        isFocusable = true
        isFocusableInTouchMode = true
        keepScreenOn = true
    }

/** Connects Termux's view to the app: keyboard, modifiers, shortcuts, zoom. */
internal class PagurusViewClient(
    private val context: Context,
    private val readCtrl: () -> Boolean,
    private val readAlt: () -> Boolean,
    private val clearModifiers: () -> Unit,
    private val onShortcut: (TerminalShortcut) -> Unit,
    private val onZoom: (bigger: Boolean) -> Unit,
) : TerminalViewClient {
    override fun onScale(scale: Float): Float {
        // Termux passes the scale since the last step; change the font one
        // step at a time, as Termux does.
        if (scale < 0.9f || scale > 1.1f) {
            onZoom(scale > 1f)
            return 1f
        }
        return scale
    }

    override fun onSingleTapUp(e: MotionEvent?) {
        val imm = context.getSystemService(InputMethodManager::class.java)
        val focused = (context as? android.app.Activity)?.currentFocus ?: return
        imm?.showSoftInput(focused, InputMethodManager.SHOW_IMPLICIT)
    }

    override fun shouldBackButtonBeMappedToEscape() = false
    override fun shouldEnforceCharBasedInput() = true
    override fun shouldUseCtrlSpaceWorkaround() = false
    override fun isTerminalViewSelected() = true
    override fun copyModeChanged(copyMode: Boolean) = Unit

    override fun onKeyDown(keyCode: Int, e: KeyEvent, session: TerminalSession?): Boolean {
        val shortcut = TerminalShortcut.of(keyCode, e.isCtrlPressed, e.isShiftPressed, e.isAltPressed)
            ?: return false
        onShortcut(shortcut)
        return true
    }

    override fun onKeyUp(keyCode: Int, e: KeyEvent?) = false
    override fun onLongPress(event: MotionEvent?) = false
    override fun readControlKey() = readCtrl()
    override fun readAltKey() = readAlt()
    override fun readShiftKey() = false
    override fun readFnKey() = false

    override fun onCodePoint(codePoint: Int, ctrlDown: Boolean, session: TerminalSession?): Boolean {
        clearModifiers()
        return false
    }

    override fun onEmulatorSet() = Unit
    override fun logError(tag: String?, message: String?) = Unit
    override fun logWarn(tag: String?, message: String?) = Unit
    override fun logInfo(tag: String?, message: String?) = Unit
    override fun logDebug(tag: String?, message: String?) = Unit
    override fun logVerbose(tag: String?, message: String?) = Unit
    override fun logStackTraceWithMessage(tag: String?, message: String?, e: Exception?) = Unit
    override fun logStackTrace(tag: String?, e: Exception?) = Unit
}
