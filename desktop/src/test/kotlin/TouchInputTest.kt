package io.github.xlulx.pagurus.desktop

import android.content.Context
import android.view.InputDevice
import android.view.MotionEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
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

        override fun wheel(vertical120: Int) {
            done += "wheel $vertical120"
        }

        override fun key(evdevCode: Int, pressed: Boolean) {
            done += "key $evdevCode ${if (pressed) "down" else "up"}"
        }

        override fun touch(action: Int, id: Int, x: Float, y: Float) {
            done += "touch $action $id ${x.toInt()} ${y.toInt()}"
        }
    }

    private val pointer = TouchPointer()

    private val input = TouchInput(seat, { _, block ->
        waiting += block
        return@TouchInput { waiting.remove(block) }
    }, slop = 10f, pointer = pointer, held = { done += "held" }).apply { size(1000, 500) }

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

    /** The timer's blocks due now; each may add the next. */
    private fun runTimers() {
        val due = waiting.toList()
        waiting.clear()
        due.forEach { it() }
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
        input.mode = TouchMode.TOUCHPAD
        send(MotionEvent.ACTION_DOWN, f(0, 100, 50))
        runTimers()
        input.cancel()
        send(MotionEvent.ACTION_UP, f(0, 200, 50))
        assertEquals(listOf("touch 0 0 100 50", "touch 3 0 0 0", "motion 500 250", "left down", "held", "left up"), done)
    }

    @Test
    fun `a touchpad moves its pointer from the middle, further than the finger, and keeps it`() {
        send(MotionEvent.ACTION_DOWN, f(0, 0, 0))
        send(MotionEvent.ACTION_MOVE, f(0, 20, 0))
        send(MotionEvent.ACTION_MOVE, f(0, 40, 10))
        send(MotionEvent.ACTION_MOVE, f(0, 4000, 10))
        send(MotionEvent.ACTION_UP, f(0, 4000, 10))
        TouchInput(seat, { _, _ -> {} }, slop = 10f, pointer = pointer).apply { size(1000, 500) }
            .onTouch(MotionEvent.obtain(0, 0, MotionEvent.ACTION_DOWN, 5f, 5f, 0))
        assertEquals(listOf("motion 500 250", "motion 530 250", "motion 560 265", "motion 999 265", "motion 999 265"), done)
    }

    @Test
    fun `a touchpad clicks by a tap and right-clicks by a tap of two fingers`() {
        send(MotionEvent.ACTION_DOWN, f(0, 10, 10))
        send(MotionEvent.ACTION_UP, f(0, 10, 10))
        send(MotionEvent.ACTION_DOWN, f(0, 10, 10), after = 1000)
        send(MotionEvent.ACTION_POINTER_DOWN, f(0, 10, 10), f(1, 50, 10), index = 1)
        send(MotionEvent.ACTION_POINTER_UP, f(0, 10, 10), f(1, 50, 10), index = 1)
        send(MotionEvent.ACTION_UP, f(0, 10, 10))
        send(MotionEvent.ACTION_DOWN, f(0, 10, 10), after = 1000)
        send(MotionEvent.ACTION_UP, f(0, 10, 10), after = 600)
        assertEquals(
            listOf("motion 500 250", "left down", "left up", "motion 500 250", "right down", "right up", "motion 500 250"),
            done,
        )
    }

    @Test
    fun `a long press holds the button to drag`() {
        send(MotionEvent.ACTION_DOWN, f(0, 10, 10))
        runTimers()
        send(MotionEvent.ACTION_MOVE, f(0, 30, 10))
        send(MotionEvent.ACTION_UP, f(0, 30, 10))
        assertEquals(listOf("motion 500 250", "left down", "held", "motion 530 250", "left up"), done)
    }

    @Test
    fun `two fingers scroll the content along with them`() {
        send(MotionEvent.ACTION_DOWN, f(0, 100, 300))
        send(MotionEvent.ACTION_POINTER_DOWN, f(0, 100, 300), f(1, 200, 300), index = 1)
        send(MotionEvent.ACTION_MOVE, f(0, 100, 300), f(1, 200, 300))
        send(MotionEvent.ACTION_MOVE, f(0, 100, 280), f(1, 200, 280))
        send(MotionEvent.ACTION_MOVE, f(0, 100, 250), f(1, 200, 250))
        send(MotionEvent.ACTION_POINTER_UP, f(0, 100, 250), f(1, 200, 250), index = 1, after = 200)
        send(MotionEvent.ACTION_MOVE, f(0, 100, 100))
        send(MotionEvent.ACTION_UP, f(0, 100, 100))
        assertEquals(listOf("motion 500 250", "scroll 0 20", "scroll 0 30", "scroll stop"), done)
    }

    @Test
    fun `two fingers scroll from where they came down, even on their first move`() {
        send(MotionEvent.ACTION_DOWN, f(0, 100, 300))
        send(MotionEvent.ACTION_POINTER_DOWN, f(0, 100, 300), f(1, 200, 300), index = 1)
        send(MotionEvent.ACTION_MOVE, f(0, 100, 270), f(1, 200, 270))
        send(MotionEvent.ACTION_MOVE, f(0, 100, 250), f(1, 200, 250))
        send(MotionEvent.ACTION_POINTER_UP, f(0, 100, 250), f(1, 200, 250), index = 1, after = 200)
        send(MotionEvent.ACTION_UP, f(0, 100, 250))
        assertEquals(listOf("motion 500 250", "scroll 0 30", "scroll 0 20", "scroll stop"), done)
    }

    @Test
    fun `a two-finger touch is no tap once the finger left behind slides`() {
        send(MotionEvent.ACTION_DOWN, f(0, 10, 10))
        send(MotionEvent.ACTION_POINTER_DOWN, f(0, 10, 10), f(1, 50, 10), index = 1)
        send(MotionEvent.ACTION_POINTER_UP, f(0, 10, 10), f(1, 50, 10), index = 1)
        send(MotionEvent.ACTION_MOVE, f(0, 110, 10))
        send(MotionEvent.ACTION_UP, f(0, 110, 10))
        assertEquals(listOf("motion 500 250"), done)
    }

    @Test
    fun `a quick swipe after a pause still flings`() {
        send(MotionEvent.ACTION_DOWN, f(0, 100, 600))
        send(MotionEvent.ACTION_POINTER_DOWN, f(0, 100, 600), f(1, 200, 600), index = 1, after = 100_000)
        send(MotionEvent.ACTION_MOVE, f(0, 100, 500), f(1, 200, 500), after = 16)
        send(MotionEvent.ACTION_POINTER_UP, f(0, 100, 500), f(1, 200, 500), index = 1)
        assertEquals("scroll 0 100", done[1])
        assertTrue(done.last(), done.last().startsWith("scroll 0 ") && done.last() != "scroll 0 0")
    }

    @Test
    fun `a shared key is down while anything holds it`() {
        val sent = mutableListOf<String>()
        val key = SharedKey(29) { code, pressed -> sent += "$code $pressed" }
        key.press(0, true)
        key.press(1, true)
        key.press(1, false)
        key.press(0, false)
        key.press(1, true)
        key.press(1, false)
        assertEquals(listOf("29 true", "29 false", "29 true", "29 false"), sent)
    }

    @Test
    fun `a fast scroll goes on and slows down after the fingers leave, until a touch`() {
        send(MotionEvent.ACTION_DOWN, f(0, 100, 600))
        send(MotionEvent.ACTION_POINTER_DOWN, f(0, 100, 600), f(1, 200, 600), index = 1)
        send(MotionEvent.ACTION_MOVE, f(0, 100, 600), f(1, 200, 600))
        send(MotionEvent.ACTION_MOVE, f(0, 100, 500), f(1, 200, 500))
        send(MotionEvent.ACTION_MOVE, f(0, 100, 400), f(1, 200, 400))
        send(MotionEvent.ACTION_POINTER_UP, f(0, 100, 400), f(1, 200, 400), index = 1)
        send(MotionEvent.ACTION_UP, f(0, 100, 400))
        done.clear()
        repeat(3) { runTimers() }
        val flung = done.toList()
        assertEquals(3, flung.size)
        assertTrue(flung.all { it.startsWith("scroll 0 ") })
        val steps = flung.map { it.removePrefix("scroll 0 ").toInt() }
        assertTrue("$steps", steps.zipWithNext().all { (a, b) -> b <= a } && steps.last() > 0)
        done.clear()
        send(MotionEvent.ACTION_DOWN, f(0, 100, 400))
        runTimers()
        assertEquals(listOf("scroll stop", "motion 500 250"), done.take(2))
    }

    @Test
    fun `fingers moving apart zoom in with Control held, and together zoom out`() {
        send(MotionEvent.ACTION_DOWN, f(0, 400, 250))
        send(MotionEvent.ACTION_POINTER_DOWN, f(0, 400, 250), f(1, 600, 250), index = 1)
        send(MotionEvent.ACTION_MOVE, f(0, 400, 250), f(1, 600, 250))
        send(MotionEvent.ACTION_MOVE, f(0, 370, 250), f(1, 630, 250))
        send(MotionEvent.ACTION_MOVE, f(0, 340, 250), f(1, 660, 250))
        send(MotionEvent.ACTION_MOVE, f(0, 410, 250), f(1, 590, 250))
        send(MotionEvent.ACTION_POINTER_UP, f(0, 410, 250), f(1, 590, 250), index = 1)
        send(MotionEvent.ACTION_UP, f(0, 410, 250))
        assertEquals(listOf("motion 500 250", "key 29 down", "wheel -120", "wheel -120", "wheel 120", "wheel 120",
            "key 29 up"), done)
    }

    @Test
    fun `each shell keeps its touch mode, direct on the mobile one and a touchpad on the desktop one at first`() {
        val prefs = RuntimeEnvironment.getApplication().getSharedPreferences("touch-test", Context.MODE_PRIVATE)
        val modes = TouchModes(prefs)
        assertEquals(TouchMode.DIRECT, modes.get(mobileShell = true))
        assertEquals(TouchMode.TOUCHPAD, modes.get(mobileShell = false))
        modes.set(mobileShell = false, TouchMode.DIRECT)
        assertEquals(TouchMode.DIRECT, TouchModes(prefs).get(mobileShell = false))
        // A mode this app no longer has.
        prefs.edit().putString("touch_desktop", "MOUSE").apply()
        assertEquals(TouchMode.TOUCHPAD, TouchModes(prefs).get(mobileShell = false))
    }
}
