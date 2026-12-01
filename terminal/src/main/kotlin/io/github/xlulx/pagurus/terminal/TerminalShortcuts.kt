package io.github.xlulx.pagurus.terminal

import android.view.KeyEvent

/** App shortcuts on a physical keyboard. Everything else goes to the shell. */
enum class TerminalShortcut {
    NEW_TAB, CLOSE_TAB, NEXT_TAB, PREVIOUS_TAB, COPY, PASTE, FONT_BIGGER, FONT_SMALLER, FONT_RESET;

    companion object {
        /**
         * The shortcut for a key press, or null to let the shell have it.
         * Ctrl+Shift keeps Ctrl+C, Ctrl+V and friends for the shell, as in
         * desktop terminals.
         */
        fun of(keyCode: Int, ctrl: Boolean, shift: Boolean, alt: Boolean): TerminalShortcut? {
            if (!ctrl || alt) return null
            return when {
                keyCode == KeyEvent.KEYCODE_TAB -> if (shift) PREVIOUS_TAB else NEXT_TAB
                keyCode == KeyEvent.KEYCODE_PAGE_DOWN -> NEXT_TAB
                keyCode == KeyEvent.KEYCODE_PAGE_UP -> PREVIOUS_TAB
                shift && keyCode == KeyEvent.KEYCODE_T -> NEW_TAB
                shift && keyCode == KeyEvent.KEYCODE_W -> CLOSE_TAB
                shift && keyCode == KeyEvent.KEYCODE_C -> COPY
                shift && keyCode == KeyEvent.KEYCODE_V -> PASTE
                keyCode == KeyEvent.KEYCODE_EQUALS || keyCode == KeyEvent.KEYCODE_PLUS ||
                    keyCode == KeyEvent.KEYCODE_NUMPAD_ADD -> FONT_BIGGER
                keyCode == KeyEvent.KEYCODE_MINUS || keyCode == KeyEvent.KEYCODE_NUMPAD_SUBTRACT -> FONT_SMALLER
                keyCode == KeyEvent.KEYCODE_0 && !shift -> FONT_RESET
                else -> null
            }
        }
    }
}

/** Terminal font size in sp, kept within readable bounds. */
object FontSize {
    const val DEFAULT = 14
    const val MIN = 6
    const val MAX = 40

    fun clamp(size: Int) = size.coerceIn(MIN, MAX)
}
