package io.github.xlulx.pagurus.desktop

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
    fun `the scale is the density rounded down, at least 1`() {
        assertEquals(1, DesktopInput.scale(0.75f))
        assertEquals(1, DesktopInput.scale(1.5f))
        assertEquals(2, DesktopInput.scale(2.75f))
        assertEquals(3, DesktopInput.scale(3f))
    }
}
