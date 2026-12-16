package io.github.xlulx.pagurus.desktop

import io.github.xlulx.pagurus.desktop.KeyboardForField.Action
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KeyboardForFieldTest {
    private val keyboard = KeyboardForField()
    private val field = TextField(1, 1, 0, 0)
    private val next = TextField(1, 2, 0, 0)

    @Test
    fun `the keyboard comes up for a field and goes a little after it`() {
        assertEquals(Action.SHOW, keyboard.fieldChanged(field, visible = false))
        assertEquals(Action.HIDE_LATER, keyboard.fieldChanged(null, visible = true))
        assertTrue(keyboard.hide(null))
        assertEquals(Action.NONE, keyboard.fieldChanged(null, visible = false))
    }

    @Test
    fun `moving to the next field keeps it up`() {
        keyboard.fieldChanged(field, visible = false)
        keyboard.fieldChanged(null, visible = true)
        assertEquals(Action.NONE, keyboard.fieldChanged(next, visible = true))
        assertFalse(keyboard.hide(next))
        assertEquals(Action.HIDE_LATER, keyboard.fieldChanged(null, visible = true))
    }

    @Test
    fun `a keyboard that was up, or shown or hidden by hand, stays`() {
        assertEquals(Action.NONE, keyboard.fieldChanged(field, visible = true))
        assertEquals(Action.NONE, keyboard.fieldChanged(null, visible = true))
        keyboard.fieldChanged(next, visible = false)
        keyboard.toggled()
        assertEquals(Action.NONE, keyboard.fieldChanged(null, visible = true))
    }

    @Test
    fun `a field still focused when the desktop opens again brings the keyboard up`() {
        assertEquals(Action.SHOW, KeyboardForField().fieldChanged(field, visible = false))
    }
}
