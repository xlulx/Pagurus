package io.github.xlulx.pagurus.desktop

import android.content.Context
import android.view.InputDevice
import android.view.MotionEvent
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TouchInputTest {
    private val done = mutableListOf<String>()
    private val waiting = mutableListOf<() -> Unit>()

    private val seat = object : TouchSeat {
        override fun motion(x: Float, y: Float) {
            done += "motion ${x.toInt()} ${y.toInt()}"
        }

        override fun button(button: Int, pressed: Boolean) {
            val name = if (button == DesktopInput.BTN_LEFT) "left" else "right"
            done += "$name ${if (pressed) "down" else "up"}"
        }

        override fun scroll(dx: Float, dy: Float, stop: Boolean) {
            done += if (stop) "scroll stop" else "scroll ${dx.toInt()} ${dy.toInt()}"
        }

        override fun touch(action: Int, id: Int, x: Float, y: Float) {
            done += "touch $action $id ${x.toInt()} ${y.toInt()}"
        }
    }

    private val input = TouchInput(seat, { _, block ->
        waiting += block
        return@TouchInput { waiting.remove(block) }
    }, slop = 10f).apply { size(1000, 500) }

    private var time = 0L

    /** [fingers]: each finger's id, x and y. */
    private fun send(action: Int, vararg fingers: Triple<Int, Int, Int>, index: Int = 0, after: Long = 10) {
        time += after
        val properties = fingers.map { MotionEvent.PointerProperties().apply { id = it.first } }.toTypedArray()
        val coords = fingers.map {
            MotionEvent.PointerCoords().apply {
                x = it.second.toFloat()
                y = it.third.toFloat()
            }
        }.toTypedArray()
        val masked = if (action == MotionEvent.ACTION_POINTER_DOWN || action == MotionEvent.ACTION_POINTER_UP) {
            action or (index shl MotionEvent.ACTION_POINTER_INDEX_SHIFT)
        } else {
            action
        }
        val event = MotionEvent.obtain(0, time, masked, fingers.size, properties, coords, 0, 0, 1f, 1f, 0, 0,
            InputDevice.SOURCE_TOUCHSCREEN, 0)
        input.onTouch(event)
        event.recycle()
    }

    private fun f(id: Int, x: Int, y: Int) = Triple(id, x, y)

    private fun longPress() = waiting.toList().forEach { it() }

    @Test
    fun `a mouse is clicked by a tap where it is`() {
        send(MotionEvent.ACTION_DOWN, f(0, 100, 50))
        send(MotionEvent.ACTION_UP, f(0, 102, 51))
        assertEquals(listOf("motion 100 50", "left down", "left up"), done)
        assertEquals(emptyList<() -> Unit>(), waiting)
    }

    @Test
    fun `a mouse drags once the finger moves`() {
        send(MotionEvent.ACTION_DOWN, f(0, 100, 50))
        send(MotionEvent.ACTION_MOVE, f(0, 105, 50))
        send(MotionEvent.ACTION_MOVE, f(0, 200, 50))
        send(MotionEvent.ACTION_UP, f(0, 210, 60))
        assertEquals(listOf("motion 100 50", "left down", "motion 200 50", "motion 210 60", "left up"), done)
    }

    @Test
    fun `a long press right-clicks a mouse, and the rest of the touch is ignored`() {
        send(MotionEvent.ACTION_DOWN, f(0, 100, 50))
        longPress()
        send(MotionEvent.ACTION_MOVE, f(0, 300, 50))
        send(MotionEvent.ACTION_UP, f(0, 300, 50))
        assertEquals(listOf("motion 100 50", "right down", "right up"), done)
    }

    @Test
    fun `two fingers scroll the content along with them, a held button let go first`() {
        send(MotionEvent.ACTION_DOWN, f(0, 100, 300))
        send(MotionEvent.ACTION_MOVE, f(0, 100, 250))
        send(MotionEvent.ACTION_POINTER_DOWN, f(0, 100, 250), f(1, 200, 250), index = 1)
        send(MotionEvent.ACTION_MOVE, f(0, 100, 250), f(1, 200, 250))
        send(MotionEvent.ACTION_MOVE, f(0, 100, 230), f(1, 200, 230))
        send(MotionEvent.ACTION_MOVE, f(0, 100, 200), f(1, 200, 200))
        send(MotionEvent.ACTION_POINTER_UP, f(0, 100, 200), f(1, 200, 200), index = 1)
        send(MotionEvent.ACTION_UP, f(0, 100, 200))
        assertEquals(
            listOf("motion 100 300", "left down", "motion 100 250", "left up", "scroll 0 20", "scroll 0 30", "scroll stop"),
            done,
        )
    }

    @Test
    fun `direct touch sends each finger`() {
        input.mode = TouchMode.DIRECT
        send(MotionEvent.ACTION_DOWN, f(4, 100, 50))
        send(MotionEvent.ACTION_POINTER_DOWN, f(4, 100, 50), f(7, 300, 60), index = 1)
        send(MotionEvent.ACTION_MOVE, f(4, 110, 50), f(7, 290, 60))
        send(MotionEvent.ACTION_POINTER_UP, f(4, 110, 50), f(7, 290, 60), index = 0)
        send(MotionEvent.ACTION_UP, f(7, 280, 60))
        assertEquals(
            listOf("touch 0 4 100 50", "touch 0 7 300 60", "touch 1 4 110 50", "touch 1 7 290 60", "touch 2 4 110 50",
                "touch 2 7 280 60"),
            done,
        )
    }

    @Test
    fun `cancelling lets go of what is held and ignores the rest of the touch`() {
        input.mode = TouchMode.DIRECT
        send(MotionEvent.ACTION_DOWN, f(0, 100, 50))
        input.cancel()
        send(MotionEvent.ACTION_MOVE, f(0, 120, 50))
        send(MotionEvent.ACTION_UP, f(0, 120, 50))
        input.mode = TouchMode.MOUSE
        send(MotionEvent.ACTION_DOWN, f(0, 100, 50))
        send(MotionEvent.ACTION_MOVE, f(0, 200, 50))
        input.cancel()
        send(MotionEvent.ACTION_UP, f(0, 200, 50))
        assertEquals(listOf("touch 0 0 100 50", "touch 3 0 0 0", "motion 100 50", "left down", "motion 200 50", "left up"), done)
    }

    @Test
    fun `a touchpad moves its pointer from the middle, further than the finger`() {
        input.mode = TouchMode.TOUCHPAD
        send(MotionEvent.ACTION_DOWN, f(0, 0, 0))
        send(MotionEvent.ACTION_MOVE, f(0, 20, 0))
        send(MotionEvent.ACTION_MOVE, f(0, 40, 10))
        send(MotionEvent.ACTION_MOVE, f(0, 4000, 10))
        send(MotionEvent.ACTION_UP, f(0, 4000, 10))
        assertEquals(listOf("motion 530 250", "motion 560 265", "motion 999 265"), done)
    }

    @Test
    fun `a touchpad clicks by a tap, holds the button for a touch soon after, and right-clicks by two`() {
        input.mode = TouchMode.TOUCHPAD
        send(MotionEvent.ACTION_DOWN, f(0, 10, 10))
        send(MotionEvent.ACTION_UP, f(0, 10, 10))
        send(MotionEvent.ACTION_DOWN, f(0, 10, 10), after = 100)
        send(MotionEvent.ACTION_MOVE, f(0, 30, 10))
        send(MotionEvent.ACTION_UP, f(0, 30, 10))
        send(MotionEvent.ACTION_DOWN, f(0, 10, 10), after = 1000)
        send(MotionEvent.ACTION_POINTER_DOWN, f(0, 10, 10), f(1, 50, 10), index = 1)
        send(MotionEvent.ACTION_POINTER_UP, f(0, 10, 10), f(1, 50, 10), index = 1)
        send(MotionEvent.ACTION_UP, f(0, 10, 10))
        send(MotionEvent.ACTION_DOWN, f(0, 10, 10), after = 1000)
        send(MotionEvent.ACTION_UP, f(0, 10, 10), after = 600)
        assertEquals(listOf("left down", "left up", "left down", "motion 530 250", "left up", "right down", "right up"), done)
    }

    @Test
    fun `each shell keeps its touch mode, direct on the mobile one and a mouse on the desktop one at first`() {
        val prefs = RuntimeEnvironment.getApplication().getSharedPreferences("touch-test", Context.MODE_PRIVATE)
        val modes = TouchModes(prefs)
        assertEquals(TouchMode.DIRECT, modes.get(mobileShell = true))
        assertEquals(TouchMode.MOUSE, modes.get(mobileShell = false))
        modes.set(mobileShell = false, TouchMode.TOUCHPAD)
        assertEquals(TouchMode.TOUCHPAD, TouchModes(prefs).get(mobileShell = false))
        assertEquals(TouchMode.DIRECT, TouchModes(prefs).get(mobileShell = true))
    }
}
