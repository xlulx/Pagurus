package io.github.xlulx.pagurus.desktop

import android.content.pm.ActivityInfo
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DesktopMenuTest {
    private val done = mutableListOf<String>()
    private val menu = DesktopMenu(
        RuntimeEnvironment.getApplication(),
        DesktopMenuActions(keyboard = { done += "keyboard" }, touch = { done += "touch $it" }, scale = { done += "scale $it" }, leave = { done += "leave" },
            shellSwitched = { done += "switched" }),
    )

    private val host = object : DesktopHost {
        override val scales = listOf(null, 1f, 2f)
        override val scale: Float? = 1f
        override fun setScale(scale: Float?) = Unit
        override val mobileShell = true
        override fun switchShell(done: () -> Unit) {
            this@DesktopMenuTest.done += "shell"
            done()
        }
    }

    private fun texts(view: View = menu): List<TextView> = when (view) {
        is TextView -> listOf(view)
        is ViewGroup -> (0 until view.childCount).flatMap { texts(view.getChildAt(it)) }
        else -> emptyList()
    }

    private fun text(label: String) = texts().single { it.text == label }

    private fun clickItem(label: String) = (text(label).parent as View).performClick()

    @Test
    fun `opens and closes, also by a tap outside its panel`() {
        assertFalse(menu.opened)
        menu.open(host, keyboard = true, touch = TouchMode.TOUCHPAD)
        assertTrue(menu.opened)
        menu.performClick()
        assertFalse(menu.opened)
        assertEquals(emptyList<String>(), done)
    }

    @Test
    fun `keyboard and leave close it and do what they say`() {
        menu.open(null, keyboard = true, touch = TouchMode.TOUCHPAD)
        clickItem("Keyboard")
        assertFalse(menu.opened)
        menu.open(null, keyboard = true, touch = TouchMode.TOUCHPAD)
        clickItem("Leave desktop")
        assertEquals(listOf("keyboard", "leave"), done)
    }

    @Test
    fun `scale and the shell are offered only with a host, which marks the kept scale`() {
        menu.open(null, keyboard = true, touch = TouchMode.TOUCHPAD)
        assertEquals(listOf("Keyboard", "Touch", "Direct", "Touchpad", "Leave desktop"), texts().map { it.text.toString() })
        menu.open(host, keyboard = true, touch = TouchMode.TOUCHPAD)
        assertEquals(listOf("Keyboard", "Touch", "Direct", "Touchpad", "Scale", "Auto", "1×", "2×", "Mobile / Desktop", "Leave desktop"),
            texts().map { it.text.toString() })
        assertTrue(text("1×").isSelected)
        assertFalse(text("2×").isSelected)
    }

    @Test
    fun `switching the shell closes the menu and says when it has switched`() {
        menu.open(host, keyboard = false, touch = TouchMode.TOUCHPAD)
        clickItem("Mobile / Desktop")
        assertFalse(menu.opened)
        assertEquals(listOf("shell", "switched"), done)
    }

    @Test
    fun `the mobile shell turns with the phone and the desktop one stays landscape`() {
        assertEquals(ActivityInfo.SCREEN_ORIENTATION_FULL_USER, desktopOrientation(mobileShell = true))
        assertEquals(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE, desktopOrientation(mobileShell = false))
    }

    @Test
    fun `keyboard is offered only when it can type`() {
        menu.open(null, keyboard = false, touch = TouchMode.TOUCHPAD)
        assertEquals(listOf("Touch", "Direct", "Touchpad", "Leave desktop"), texts().map { it.text.toString() })
    }

    @Test
    fun `a scale chip closes the menu and changes only another scale`() {
        menu.open(host, keyboard = true, touch = TouchMode.TOUCHPAD)
        text("1×").performClick()
        assertFalse(menu.opened)
        menu.open(host, keyboard = true, touch = TouchMode.TOUCHPAD)
        text("Auto").performClick()
        menu.open(host, keyboard = true, touch = TouchMode.TOUCHPAD)
        text("2×").performClick()
        assertEquals(listOf("scale null", "scale 2.0"), done)
    }

    @Test
    fun `touch chips mark the mode and change it`() {
        menu.open(null, keyboard = false, touch = TouchMode.TOUCHPAD)
        assertTrue(text("Touchpad").isSelected)
        text("Touchpad").performClick()
        menu.open(null, keyboard = false, touch = TouchMode.TOUCHPAD)
        text("Direct").performClick()
        assertFalse(menu.opened)
        assertEquals(listOf("touch DIRECT"), done)
    }

    @Test
    fun `a scale chip compares with the scale when tapped, not when shown`() {
        var current: Float? = 2f
        val changing = object : DesktopHost {
            override val scales = listOf(null, 1f, 2f)
            override val scale get() = current
            override fun setScale(scale: Float?) = Unit
            override val mobileShell = true
            override fun switchShell(done: () -> Unit) = Unit
        }
        menu.open(changing, keyboard = true, touch = TouchMode.TOUCHPAD)
        current = 1f
        text("2×").performClick()
        assertEquals(listOf("scale 2.0"), done)
    }
}
