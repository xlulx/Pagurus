package io.github.xlulx.pagurus.desktop

import android.text.InputType
import android.view.KeyEvent
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DesktopKeyboardTest {
    private val typed = mutableListOf<Typed>()
    private val keyboard = DesktopKeyboard(RuntimeEnvironment.getApplication(), { it, _ -> typed += it; true }) { 1 }
    private val field = TextField(1, 1, 0, 0)
    private val password = TextField(1, 2, 0, 8)

    private fun connect(info: EditorInfo = EditorInfo()): InputConnection = keyboard.onCreateInputConnection(info)!!

    private fun edit(connection: InputConnection) {
        connection.setComposingText("ab", 1)
        connection.commitText("abc", 1)
        connection.deleteSurroundingText(1, 0)
        connection.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER))
        connection.performEditorAction(EditorInfo.IME_ACTION_DONE)
        connection.finishComposingText()
    }

    @Test
    fun `edits made for a field that has lost the focus are dropped`() {
        keyboard.show()
        keyboard.textFieldChanged(field)
        val old = connect()
        keyboard.textFieldChanged(password)
        edit(old)
        assertEquals(emptyList<Typed>(), typed)
        connect().commitText("x", 1)
        assertEquals(listOf(Typed.Commit("x", 2)), typed)
    }

    @Test
    fun `a field gets suggestions, a private one neither suggestions nor learning`() {
        keyboard.show()
        keyboard.textFieldChanged(field)
        val open = EditorInfo().also { connect(it) }
        assertEquals(InputType.TYPE_CLASS_TEXT, open.inputType)
        assertEquals(0, open.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING)
        keyboard.textFieldChanged(password)
        val private = EditorInfo().also { connect(it) }
        assertTrue(private.inputType and InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS != 0)
        assertTrue(private.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING != 0)
    }

    @Test
    fun `a field that turns private is started anew, without suggestions or learning`() {
        keyboard.show()
        keyboard.textFieldChanged(field)
        val old = connect()
        keyboard.textFieldChanged(field.copy(purpose = 8))
        edit(old)
        assertEquals(emptyList<Typed>(), typed)
        val info = EditorInfo()
        connect(info).commitText("x", 1)
        assertTrue(info.inputType and InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS != 0)
        assertTrue(info.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING != 0)
        assertEquals(listOf(Typed.Commit("x", 1)), typed)
    }

    @Test
    fun `the input method reads the field's text around the cursor, and only that field's`() {
        keyboard.show()
        keyboard.textFieldChanged(field.copy(text = FieldText("merhaba ", "dü", "nya")))
        val connection = connect()
        assertEquals("ba ", connection.getTextBeforeCursor(3, 0))
        assertEquals("dü", connection.getSelectedText(0))
        assertEquals("ny", connection.getTextAfterCursor(2, 0))
        keyboard.textFieldChanged(field.copy(text = FieldText("merhaba dünya", "", "")))
        assertEquals("dünya", connection.getTextBeforeCursor(5, 0))
        assertEquals(null, connection.getSelectedText(0))
        keyboard.textFieldChanged(password.copy(text = FieldText("secret", "", "")))
        assertEquals("", connection.getTextBeforeCursor(5, 0))
        assertEquals("", connect().getTextBeforeCursor(5, 0))
    }

    @Test
    fun `without a field nothing is suggested and text is typed`() {
        keyboard.show()
        val info = EditorInfo()
        connect(info).commitText("x", 1)
        assertTrue(info.inputType and InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS != 0)
        assertEquals(listOf(Typed.Text("x")), typed)
    }
}
