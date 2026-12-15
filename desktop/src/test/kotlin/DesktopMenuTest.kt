package io.github.xlulx.pagurus.desktop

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
        DesktopMenuActions(keyboard = { done += "keyboard" }, scale = { done += "scale $it" }, leave = { done += "leave" }),
    )

    private val host = object : DesktopHost {
        override val scales = listOf(null, 1f, 2f)
        override val scale: Float? = 1f
        override fun setScale(scale: Float?) = Unit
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
        menu.open(host, keyboard = true)
        assertTrue(menu.opened)
        menu.performClick()
        assertFalse(menu.opened)
        assertEquals(emptyList<String>(), done)
    }

    @Test
    fun `keyboard and leave close it and do what they say`() {
        menu.open(null, keyboard = true)
        clickItem("Keyboard")
        assertFalse(menu.opened)
        menu.open(null, keyboard = true)
        clickItem("Leave desktop")
        assertEquals(listOf("keyboard", "leave"), done)
    }

    @Test
    fun `scale is offered only with a host and marks the kept one`() {
        menu.open(null, keyboard = true)
        assertEquals(listOf("Keyboard", "Leave desktop"), texts().map { it.text.toString() })
        menu.open(host, keyboard = true)
        assertEquals(listOf("Keyboard", "Scale", "Auto", "1×", "2×", "Leave desktop"), texts().map { it.text.toString() })
        assertTrue(text("1×").isSelected)
        assertFalse(text("2×").isSelected)
    }

    @Test
    fun `keyboard is offered only when it can type`() {
        menu.open(null, keyboard = false)
        assertEquals(listOf("Leave desktop"), texts().map { it.text.toString() })
    }

    @Test
    fun `a scale chip closes the menu and changes only another scale`() {
        menu.open(host, keyboard = true)
        text("1×").performClick()
        assertFalse(menu.opened)
        menu.open(host, keyboard = true)
        text("Auto").performClick()
        menu.open(host, keyboard = true)
        text("2×").performClick()
        assertEquals(listOf("scale null", "scale 2.0"), done)
    }

    @Test
    fun `a scale chip compares with the scale when tapped, not when shown`() {
        var current: Float? = 2f
        val changing = object : DesktopHost {
            override val scales = listOf(null, 1f, 2f)
            override val scale get() = current
            override fun setScale(scale: Float?) = Unit
        }
        menu.open(changing, keyboard = true)
        current = 1f
        text("2×").performClick()
        assertEquals(listOf("scale 2.0"), done)
    }
}
