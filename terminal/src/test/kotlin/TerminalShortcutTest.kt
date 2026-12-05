package io.github.xlulx.pagurus.terminal

import android.view.KeyEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TerminalShortcutTest {
    private fun of(key: Int, ctrl: Boolean = true, shift: Boolean = false, alt: Boolean = false) =
        TerminalShortcut.of(key, ctrl, shift, alt)

    @Test
    fun `ctrl shift shortcuts manage tabs and the clipboard`() {
        assertEquals(TerminalShortcut.NEW_TAB, of(KeyEvent.KEYCODE_T, shift = true))
        assertEquals(TerminalShortcut.CLOSE_TAB, of(KeyEvent.KEYCODE_W, shift = true))
        assertEquals(TerminalShortcut.COPY, of(KeyEvent.KEYCODE_C, shift = true))
        assertEquals(TerminalShortcut.PASTE, of(KeyEvent.KEYCODE_V, shift = true))
        assertEquals(TerminalShortcut.NEXT_TAB, of(KeyEvent.KEYCODE_TAB))
        assertEquals(TerminalShortcut.PREVIOUS_TAB, of(KeyEvent.KEYCODE_TAB, shift = true))
    }

    @Test
    fun `plain ctrl keys stay with the shell`() {
        assertNull(of(KeyEvent.KEYCODE_C))
        assertNull(of(KeyEvent.KEYCODE_D))
        assertNull(of(KeyEvent.KEYCODE_T))
        assertNull(of(KeyEvent.KEYCODE_T, ctrl = false, shift = true))
        assertNull(of(KeyEvent.KEYCODE_T, shift = true, alt = true))
    }

    @Test
    fun `font size shortcuts and bounds`() {
        assertEquals(TerminalShortcut.FONT_BIGGER, of(KeyEvent.KEYCODE_EQUALS))
        assertEquals(TerminalShortcut.FONT_SMALLER, of(KeyEvent.KEYCODE_MINUS))
        assertEquals(TerminalShortcut.FONT_RESET, of(KeyEvent.KEYCODE_0))
        assertEquals(FontSize.MAX, FontSize.clamp(100))
        assertEquals(FontSize.MIN, FontSize.clamp(1))
    }
}
