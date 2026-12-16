package io.github.xlulx.pagurus.desktop

import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.MotionEvent
import kotlin.math.floor
import kotlin.math.roundToInt

/** How Android's input becomes the compositor's: Linux evdev codes, and output pixels. */
object DesktopInput {
    enum class KeyAction { FORWARD, SWALLOW, PASS }

    /**
     * A hardware keyboard's scan code is its Linux key code. Android's own keys (back, volume, power) stay Android's;
     * repeats are swallowed, as clients repeat keys themselves. Keys without a scan code (the on-screen keyboard)
     * are not sent.
     */
    fun keyAction(scanCode: Int, repeatCount: Int, system: Boolean): KeyAction = when {
        system || scanCode <= 0 -> KeyAction.PASS
        repeatCount > 0 -> KeyAction.SWALLOW
        else -> KeyAction.FORWARD
    }

    const val BTN_LEFT = 0x110
    const val BTN_RIGHT = 0x111
    const val BTN_MIDDLE = 0x112
    const val BTN_SIDE = 0x113
    const val BTN_EXTRA = 0x114

    /** 0 for buttons Linux has no code for here. */
    fun mouseButton(androidButton: Int): Int = when (androidButton) {
        MotionEvent.BUTTON_PRIMARY, MotionEvent.BUTTON_STYLUS_PRIMARY -> BTN_LEFT
        MotionEvent.BUTTON_SECONDARY, MotionEvent.BUTTON_STYLUS_SECONDARY -> BTN_RIGHT
        MotionEvent.BUTTON_TERTIARY -> BTN_MIDDLE
        MotionEvent.BUTTON_BACK -> BTN_SIDE
        MotionEvent.BUTTON_FORWARD -> BTN_EXTRA
        else -> 0
    }

    /** Android counts scroll steps with up positive; Wayland counts 1/120 steps with down positive. Right is positive in both. */
    fun scroll120(vertical: Float, horizontal: Float): Pair<Int, Int> =
        Pair((-vertical * 120).roundToInt(), (horizontal * 120).roundToInt())

    /** The on-screen keyboard's keys pagurus-input types by Linux key code; 0 for others. */
    fun softKeyCode(keyCode: Int): Int = when (keyCode) {
        KeyEvent.KEYCODE_ESCAPE -> 1
        KeyEvent.KEYCODE_DEL -> 14
        KeyEvent.KEYCODE_TAB -> 15
        KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> 28
        KeyEvent.KEYCODE_SPACE -> 57
        in KeyEvent.KEYCODE_F1..KeyEvent.KEYCODE_F10 -> 59 + keyCode - KeyEvent.KEYCODE_F1
        KeyEvent.KEYCODE_F11 -> 87
        KeyEvent.KEYCODE_F12 -> 88
        KeyEvent.KEYCODE_MOVE_HOME -> 102
        KeyEvent.KEYCODE_DPAD_UP -> 103
        KeyEvent.KEYCODE_PAGE_UP -> 104
        KeyEvent.KEYCODE_DPAD_LEFT -> 105
        KeyEvent.KEYCODE_DPAD_RIGHT -> 106
        KeyEvent.KEYCODE_MOVE_END -> 107
        KeyEvent.KEYCODE_DPAD_DOWN -> 108
        KeyEvent.KEYCODE_PAGE_DOWN -> 109
        KeyEvent.KEYCODE_INSERT -> 110
        KeyEvent.KEYCODE_FORWARD_DEL -> 111
        else -> 0
    }

    fun modifiers(metaState: Int): Int =
        (if (metaState and KeyEvent.META_SHIFT_ON != 0) Typed.SHIFT else 0) or
            (if (metaState and KeyEvent.META_CTRL_ON != 0) Typed.CONTROL else 0) or
            (if (metaState and KeyEvent.META_ALT_ON != 0) Typed.ALT else 0)

    /**
     * A key the on-screen keyboard sends: by key code if pagurus-input knows it, else the [character] it types
     * (0: none), with Shift only alongside Control or Alt as the character already has it.
     */
    fun softKey(keyCode: Int, metaState: Int, character: Int): Typed? {
        val modifiers = modifiers(metaState)
        val code = softKeyCode(keyCode)
        if (code != 0) return Typed.Key(code, modifiers)
        if (character == 0 || character and KeyCharacterMap.COMBINING_ACCENT != 0) return null
        val held = if (modifiers and (Typed.CONTROL or Typed.ALT) != 0) modifiers else 0
        return Typed.Text(String(Character.toChars(character)), held)
    }

    /**
     * How far the desktop slides up while the keyboard covers [covered] pixels of its [height]: so that [anchorY],
     * where it was last touched, sits at 40% of what stays visible, without sliding further than the keyboard.
     */
    fun keyboardPan(anchorY: Float, height: Int, covered: Int): Float =
        if (covered <= 0) 0f else (anchorY - (height - covered) * 0.4f).coerceIn(0f, covered.toFloat())

    /** Where the desktop, slid up by [current], is after fingers move [dy] down: within what the keyboard [covered]. */
    fun dragPan(current: Float, dy: Float, covered: Int): Float = (current - dy).coerceIn(0f, covered.toFloat())

    /** Clients draw at a whole scale: the density, rounded down, so that nothing is drawn larger than Android would. */
    fun scale(density: Float): Int = floor(density).toInt().coerceAtLeast(1)
}
