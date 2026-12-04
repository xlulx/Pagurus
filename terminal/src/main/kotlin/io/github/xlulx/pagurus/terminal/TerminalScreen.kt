package io.github.xlulx.pagurus.terminal

import android.content.Context
import android.view.KeyEvent
import android.view.MotionEvent
import android.util.TypedValue
import android.view.inputmethod.InputMethodManager
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.termux.terminal.KeyHandler
import com.termux.terminal.TerminalSession
import com.termux.view.TerminalView
import com.termux.view.TerminalViewClient

/** A key in the rows above the soft keyboard; [icon] replaces the label where set. */
sealed interface ExtraKey {
    val label: String
    val icon: Int? get() = null

    data class Code(override val label: String, val keyCode: Int, override val icon: Int? = null) : ExtraKey
    data class Text(override val label: String, val text: String) : ExtraKey
    data class Modifier(override val label: String, val ctrl: Boolean) : ExtraKey

    companion object {
        /** Two rows of seven, the arrows grouped as on a keyboard. */
        val ROWS = listOf(
            listOf(
                Code("ESC", KeyEvent.KEYCODE_ESCAPE),
                Text("/", "/"),
                Text("-", "-"),
                Code("HOME", KeyEvent.KEYCODE_MOVE_HOME),
                Code("Up", KeyEvent.KEYCODE_DPAD_UP, R.drawable.ic_keyboard_arrow_up),
                Code("END", KeyEvent.KEYCODE_MOVE_END),
                Text("|", "|"),
            ),
            listOf(
                Code("TAB", KeyEvent.KEYCODE_TAB),
                Modifier("CTRL", ctrl = true),
                Modifier("ALT", ctrl = false),
                Code("Left", KeyEvent.KEYCODE_DPAD_LEFT, R.drawable.ic_keyboard_arrow_left),
                Code("Down", KeyEvent.KEYCODE_DPAD_DOWN, R.drawable.ic_keyboard_arrow_down),
                Code("Right", KeyEvent.KEYCODE_DPAD_RIGHT, R.drawable.ic_keyboard_arrow_right),
                Text("~", "~"),
            ),
        )
    }
}

/** The terminal: tabs on top, the current tab's screen, and extra keys. */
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

    // Termux's colours follow the app's theme; sessions opened later take them too.
    val palette = TerminalPalette.of(MaterialTheme.colorScheme)
    TerminalTheme.apply(palette, tabs)
    LaunchedEffect(palette) { view?.onScreenUpdated() }

    Column(modifier.fillMaxSize().background(palette.background).imePadding()) {
        TabRow(tabs, selected, palette, onNewTab)

        Box(Modifier.weight(1f).fillMaxWidth()) {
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
                    modifier = Modifier.fillMaxSize().padding(horizontal = 8.dp, vertical = 4.dp),
                )
            } else {
                EmptyTerminal(palette, onNewTab, Modifier.align(Alignment.Center))
            }
        }

        if (current != null) {
            ExtraKeys(ctrl, alt, palette) { key ->
                val terminal = view ?: return@ExtraKeys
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
            }
        }
    }
}

/** The tabs as pills, each with its close button, and the new tab button at the end. */
@Composable
private fun TabRow(tabs: List<TerminalTab>, selected: Int, palette: TerminalPalette, onNewTab: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().height(48.dp).padding(start = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            Modifier.weight(1f).horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            tabs.forEachIndexed { index, tab -> TabPill(tab, index == selected, palette, onSelect = { TerminalTabs.select(index) }) }
        }
        IconButton(onClick = onNewTab) {
            Icon(
                painterResource(R.drawable.ic_add),
                contentDescription = stringResource(R.string.terminal_new_tab),
                tint = palette.foreground,
            )
        }
    }
}

@Composable
private fun TabPill(tab: TerminalTab, selected: Boolean, palette: TerminalPalette, onSelect: () -> Unit) {
    val text = if (selected) palette.onSelected else palette.dimForeground
    Row(
        Modifier
            .height(32.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(if (selected) palette.selected else Color.Transparent)
            .clickable(onClick = onSelect)
            .padding(start = 12.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(tab.title, color = text, style = MaterialTheme.typography.labelLarge, maxLines = 1)
        Box(
            Modifier.size(28.dp).clip(CircleShape).clickable { TerminalTabs.close(tab) },
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                painterResource(R.drawable.ic_close),
                contentDescription = stringResource(R.string.terminal_close_tab, tab.title),
                tint = text,
                modifier = Modifier.size(16.dp),
            )
        }
    }
}

/** What the terminal shows without tabs. */
@Composable
private fun EmptyTerminal(palette: TerminalPalette, onNewTab: () -> Unit, modifier: Modifier = Modifier) {
    Column(modifier.padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(
            painterResource(R.drawable.ic_terminal),
            contentDescription = null,
            tint = palette.dimForeground,
            modifier = Modifier.size(48.dp),
        )
        Text(
            stringResource(R.string.terminal_no_tabs),
            color = palette.dimForeground,
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.padding(top = 12.dp, bottom = 16.dp),
        )
        Button(
            onClick = onNewTab,
            colors = ButtonDefaults.buttonColors(containerColor = palette.selected, contentColor = palette.onSelected),
        ) {
            Text(stringResource(R.string.terminal_new_tab))
        }
    }
}

/** The extra keys: two rows of equal keys; CTRL and ALT stay lit while on. */
@Composable
private fun ExtraKeys(ctrl: Boolean, alt: Boolean, palette: TerminalPalette, onKey: (ExtraKey) -> Unit) {
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        for (row in ExtraKey.ROWS) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                for (key in row) {
                    val active = key is ExtraKey.Modifier && (if (key.ctrl) ctrl else alt)
                    val color = if (active) palette.onSelected else palette.foreground
                    Box(
                        Modifier
                            .weight(1f)
                            .height(36.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(if (active) palette.selected else palette.key)
                            .clickable { onKey(key) },
                        contentAlignment = Alignment.Center,
                    ) {
                        val icon = key.icon
                        if (icon != null) {
                            Icon(painterResource(icon), contentDescription = key.label, tint = color, modifier = Modifier.size(20.dp))
                        } else {
                            Text(key.label, color = color, style = MaterialTheme.typography.labelMedium, maxLines = 1)
                        }
                    }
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

/** The Termux view, set up for the app. Text size first: setTypeface() before it crashed (no renderer yet). */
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
