package io.github.xlulx.pagurus.desktop

import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.MotionEvent
import io.github.xlulx.pagurus.desktop.DesktopInput.KeyAction
import org.junit.Assert.assertEquals
import org.junit.Test

class DesktopInputTest {
    @Test
    fun `hardware keys go to the compositor by scan code`() {
        // KEY_A
        assertEquals(KeyAction.FORWARD, DesktopInput.keyAction(scanCode = 30, repeatCount = 0, system = false))
    }

    @Test
    fun `repeats are swallowed`() {
        assertEquals(KeyAction.SWALLOW, DesktopInput.keyAction(scanCode = 30, repeatCount = 3, system = false))
    }

    @Test
    fun `Android's own keys and keys without a scan code stay Android's`() {
        // KEY_VOLUMEDOWN on a phone's side button.
        assertEquals(KeyAction.PASS, DesktopInput.keyAction(scanCode = 114, repeatCount = 0, system = true))
        assertEquals(KeyAction.PASS, DesktopInput.keyAction(scanCode = 0, repeatCount = 0, system = false))
    }

    @Test
    fun `mouse buttons map to Linux button codes`() {
        assertEquals(0x110, DesktopInput.mouseButton(MotionEvent.BUTTON_PRIMARY))
        assertEquals(0x111, DesktopInput.mouseButton(MotionEvent.BUTTON_SECONDARY))
        assertEquals(0x112, DesktopInput.mouseButton(MotionEvent.BUTTON_TERTIARY))
        assertEquals(0x113, DesktopInput.mouseButton(MotionEvent.BUTTON_BACK))
        assertEquals(0x114, DesktopInput.mouseButton(MotionEvent.BUTTON_FORWARD))
        assertEquals(0, DesktopInput.mouseButton(0))
    }

    @Test
    fun `scrolling up is negative in Wayland`() {
        assertEquals(Pair(-120, 0), DesktopInput.scroll120(vertical = 1f, horizontal = 0f))
        assertEquals(Pair(60, -120), DesktopInput.scroll120(vertical = -0.5f, horizontal = -1f))
    }

    @Test
    fun `on-screen keys pagurus-input knows go by Linux key code, with their modifiers`() {
        assertEquals(Typed.Key(28), DesktopInput.softKey(KeyEvent.KEYCODE_ENTER, 0, '\n'.code))
        assertEquals(Typed.Key(14), DesktopInput.softKey(KeyEvent.KEYCODE_DEL, 0, 0))
        assertEquals(Typed.Key(105, Typed.SHIFT), DesktopInput.softKey(KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.META_SHIFT_ON, 0))
        assertEquals(68, DesktopInput.softKeyCode(KeyEvent.KEYCODE_F10))
        assertEquals(88, DesktopInput.softKeyCode(KeyEvent.KEYCODE_F12))
    }

    @Test
    fun `other on-screen keys type their character, with Shift only alongside Control or Alt`() {
        assertEquals(Typed.Text("A"), DesktopInput.softKey(KeyEvent.KEYCODE_A, KeyEvent.META_SHIFT_ON, 'A'.code))
        assertEquals(Typed.Text("c", Typed.CONTROL), DesktopInput.softKey(KeyEvent.KEYCODE_C, KeyEvent.META_CTRL_ON, 'c'.code))
        assertEquals(
            Typed.Text("C", Typed.CONTROL or Typed.SHIFT),
            DesktopInput.softKey(KeyEvent.KEYCODE_C, KeyEvent.META_CTRL_ON or KeyEvent.META_SHIFT_ON, 'C'.code),
        )
        assertEquals(Typed.Text("😀"), DesktopInput.softKey(KeyEvent.KEYCODE_UNKNOWN, 0, 0x1F600))
    }

    @Test
    fun `keys that type nothing, or only an accent to come, are not sent`() {
        assertEquals(null, DesktopInput.softKey(KeyEvent.KEYCODE_SHIFT_LEFT, KeyEvent.META_SHIFT_ON, 0))
        assertEquals(null, DesktopInput.softKey(KeyEvent.KEYCODE_GRAVE, 0, 0x60 or KeyCharacterMap.COMBINING_ACCENT))
    }

    @Test
    fun `the keyboard slides the desktop up to keep the last touch in sight, no further than it covers`() {
        assertEquals(0f, DesktopInput.keyboardPan(anchorY = 900f, height = 1000, covered = 0))
        // 600 stays visible: the touch goes to 40% of it.
        assertEquals(240f, DesktopInput.keyboardPan(anchorY = 480f, height = 1000, covered = 400))
        assertEquals(0f, DesktopInput.keyboardPan(anchorY = 100f, height = 1000, covered = 400))
        assertEquals(400f, DesktopInput.keyboardPan(anchorY = 990f, height = 1000, covered = 400))
    }

    @Test
    fun `two fingers slide the desktop under the keyboard, within what it covers`() {
        assertEquals(150f, DesktopInput.dragPan(current = 200f, dy = 50f, covered = 400))
        assertEquals(250f, DesktopInput.dragPan(current = 200f, dy = -50f, covered = 400))
        assertEquals(0f, DesktopInput.dragPan(current = 20f, dy = 50f, covered = 400))
        assertEquals(400f, DesktopInput.dragPan(current = 380f, dy = -50f, covered = 400))
    }

    @Test
    fun `the scale is the density rounded down, at least 1`() {
        assertEquals(1, DesktopInput.scale(0.75f))
        assertEquals(1, DesktopInput.scale(1.5f))
        assertEquals(2, DesktopInput.scale(2.75f))
        assertEquals(3, DesktopInput.scale(3f))
    }
}
