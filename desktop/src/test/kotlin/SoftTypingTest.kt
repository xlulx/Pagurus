package io.github.xlulx.pagurus.desktop

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SoftTypingTest {
    private val typed = mutableListOf<Typed>()
    private val readers = mutableListOf<Int>()
    private var reader = 1
    private var losing = false
    private val typing = SoftTyping({ it, to -> if (!losing) typed += it; readers += to; !losing }) { reader }

    private fun backspaces(count: Int) = List(count) { Typed.Key(14) }

    @Test
    fun `committed text is typed`() {
        typing.commit("hi ğ")
        assertEquals(listOf(Typed.Text("hi ğ")), typed)
    }

    @Test
    fun `a word being composed is typed as it changes, deleting only what changed`() {
        typing.compose("he")
        typing.compose("hel")
        typing.compose("help")
        typing.compose("hello")
        typing.commit("hello ")
        assertEquals(
            listOf(Typed.Text("he"), Typed.Text("l"), Typed.Text("p")) + backspaces(1) +
                listOf(Typed.Text("lo"), Typed.Text(" ")),
            typed,
        )
    }

    @Test
    fun `a composed word replaced by a correction is deleted by code point`() {
        typing.compose("a😀")
        typing.commit("b")
        assertEquals(listOf(Typed.Text("a😀")) + backspaces(2) + Typed.Text("b"), typed)
    }

    @Test
    fun `a surrogate pair is never split`() {
        typing.compose("😀")
        typing.compose("😃")
        assertEquals(listOf(Typed.Text("😀")) + backspaces(1) + Typed.Text("😃"), typed)
    }

    @Test
    fun `a finished word stays as typed`() {
        typing.compose("ok")
        typing.finishComposing()
        typing.commit("!")
        assertEquals(listOf(Typed.Text("ok"), Typed.Text("!")), typed)
    }

    @Test
    fun `deleting around the cursor is Backspace before and Delete after, within limits`() {
        typing.delete(2, 1)
        assertEquals(backspaces(2) + Typed.Key(111), typed)
        typed.clear()
        typing.delete(10_000, -1)
        assertEquals(256, typed.size)
    }

    @Test
    fun `deleting the end of a composed word keeps the rest composed`() {
        typing.compose("ab")
        typing.delete(1, 0)
        typing.compose("a")
        typing.compose("ac")
        assertEquals(listOf(Typed.Text("ab")) + backspaces(1) + Typed.Text("c"), typed)
    }

    @Test
    fun `chars deleted from a composed word are counted in code points`() {
        typing.compose("a😀")
        typing.delete(2, 0, chars = true)
        typing.compose("ab")
        assertEquals(listOf(Typed.Text("a😀")) + backspaces(1) + Typed.Text("b"), typed)
        typed.clear()
        typing.delete(3, 0, chars = true)
        assertEquals(backspaces(3), typed)
    }

    @Test
    fun `a key ends the word being composed`() {
        typing.compose("ab")
        typing.key(Typed.Key(28))
        typing.compose("c")
        assertEquals(listOf(Typed.Text("ab"), Typed.Key(28), Typed.Text("c")), typed)
    }

    @Test
    fun `long text goes in pieces that split no code point`() {
        val text = "aé😀".repeat(1000)
        val pieces = utf8Pieces(text, 10)
        assertTrue(pieces.all { it.size <= 10 })
        assertEquals(text, pieces.joinToString("") { it.toString(Charsets.UTF_8) })
        assertEquals(listOf("a"), utf8Pieces("a", 4).map { it.toString(Charsets.UTF_8) })
        assertEquals(emptyList<ByteArray>(), utf8Pieces("", 4))
    }

    @Test
    fun `typing goes to the reader connected when it is typed`() {
        typing.commit("a")
        reader = 2
        typing.key(Typed.Key(28))
        assertEquals(listOf(1, 2), readers)
    }

    @Test
    fun `a word composed for another reader is left, not corrected`() {
        typing.compose("ab")
        reader = 2
        typing.compose("ac")
        typing.compose("ad")
        assertEquals(listOf(Typed.Text("ab"), Typed.Text("ac")) + backspaces(1) + Typed.Text("d"), typed)
        assertEquals(listOf(1, 2, 2, 2), readers)
    }

    @Test
    fun `a correction after an edit lost with its reader deletes nothing typed before`() {
        typing.compose("ab")
        // The compositor cannot queue this edit, so it drops the reader; a new one connects.
        typing.compose("abc")
        reader = 2
        typing.compose("ad")
        assertEquals(listOf(Typed.Text("ab"), Typed.Text("c"), Typed.Text("ad")), typed)
        assertEquals(listOf(1, 1, 2), readers)
    }

    @Test
    fun `a word with an edit lost before the compositor is not corrected`() {
        typing.compose("ab")
        losing = true
        typing.compose("ac")
        losing = false
        typing.compose("ad")
        assertEquals(listOf(Typed.Text("ab"), Typed.Text("ad")), typed)
    }

    @Test
    fun `nothing is typed after a lost edit`() {
        typing.compose("abc")
        losing = true
        typing.delete(2, 1)
        assertEquals(listOf(1, 1), readers)
        losing = false
        typing.compose("x")
        assertEquals(listOf(Typed.Text("abc"), Typed.Text("x")), typed)
    }

    @Test
    fun `a word left after a touch is not corrected`() {
        typing.compose("ab")
        assertTrue(typing.leaveComposing())
        assertFalse(typing.leaveComposing())
        typing.compose("abc")
        assertEquals(listOf(Typed.Text("ab"), Typed.Text("abc")), typed)
    }

    @Test
    fun `deleting only after a composed word keeps it composed`() {
        typing.compose("ab")
        typing.delete(0, 1, chars = true)
        typing.delete(0, 0, chars = true)
        typing.compose("abc")
        assertEquals(listOf(Typed.Text("ab"), Typed.Key(111), Typed.Text("c")), typed)
    }

    private val field = TextField(1, 7, 0, 0)

    private fun composing(text: String) = Typed.Composing(text, 7)

    private fun commit(text: String) = Typed.Commit(text, 7)

    private fun fieldKey(code: Int) = Typed.Key(code, field = 7)

    @Test
    fun `in a focused text field a new line is Enter`() {
        typing.textField = field
        typing.compose("ab")
        typing.commit("\n")
        typing.commit("x\ny\n")
        assertEquals(
            listOf(composing("ab"), composing(""), fieldKey(28), commit("x"), fieldKey(28), commit("y"), fieldKey(28)),
            typed,
        )
    }

    @Test
    fun `in a focused text field a typed character goes into it, a shortcut wherever the focus is`() {
        typing.textField = field
        typing.key(Typed.Text("a"))
        typing.key(Typed.Text("c", Typed.CONTROL))
        assertEquals(listOf(commit("a"), Typed.Text("c", Typed.CONTROL)), typed)
    }

    @Test
    fun `in a focused text field a word is shown as composed and committed as it is`() {
        typing.textField = field
        typing.compose("he")
        typing.compose("hé")
        typing.commit("hé ")
        assertEquals(listOf(composing("he"), composing("hé"), commit("hé ")), typed)
    }

    @Test
    fun `in a focused text field a finished or left word is committed`() {
        typing.textField = field
        typing.compose("ok")
        typing.finishComposing()
        typing.finishComposing()
        typing.compose("go")
        assertTrue(typing.leaveComposing())
        assertEquals(listOf(composing("ok"), commit("ok"), composing("go"), commit("go")), typed)
    }

    @Test
    fun `in a focused text field committing nothing drops the composed word`() {
        typing.textField = field
        typing.commit("")
        typing.compose("he")
        typing.commit("")
        typing.finishComposing()
        assertEquals(listOf(composing("he"), composing("")), typed)
    }

    @Test
    fun `in a focused text field a key commits the word first`() {
        typing.textField = field
        typing.compose("ab")
        typing.key(Typed.Key(28))
        typing.key(Typed.Key(28))
        assertEquals(listOf(composing("ab"), commit("ab"), fieldKey(28), fieldKey(28)), typed)
    }

    @Test
    fun `in a focused text field deleting shortens the composed word before deleting text`() {
        typing.textField = field
        typing.compose("ab")
        typing.delete(1, 0)
        typing.delete(2, 1)
        typing.delete(1, 0)
        assertEquals(
            listOf(composing("ab"), composing("a"), composing(""), fieldKey(14), fieldKey(111), fieldKey(14)),
            typed,
        )
    }

    @Test
    fun `in a focused text field a lost edit leaves what is shown to be finished`() {
        typing.textField = field
        typing.compose("he")
        losing = true
        typing.compose("hel")
        typing.delete(1, 0)
        typing.key(Typed.Key(28))
        typing.commit("help")
        losing = false
        typing.finishComposing()
        assertEquals(listOf(composing("he"), commit("he")), typed)
    }

    @Test
    fun `what is meant for a field whose pagurus-input is gone is dropped, not typed`() {
        typing.textField = TextField(2, 7, 0, 0)
        assertEquals(null, typing.focusedField)
        typing.compose("ab")
        typing.commit("ab")
        typing.key(Typed.Key(28))
        typing.delete(1, 0)
        assertEquals(emptyList<Typed>(), typed)
        typing.textField = null
        typing.commit("c")
        reader = 2
        typing.textField = TextField(2, 7, 0, 0)
        assertEquals(TextField(2, 7, 0, 0), typing.focusedField)
        typing.commit("d")
        assertEquals(listOf(Typed.Text("c"), commit("d")), typed)
    }

    @Test
    fun `in a focused text field a shortcut key acts wherever the focus is`() {
        typing.textField = field
        typing.key(Typed.Key(105, Typed.CONTROL))
        typing.key(Typed.Key(105, Typed.SHIFT))
        assertEquals(listOf(Typed.Key(105, Typed.CONTROL), Typed.Key(105, Typed.SHIFT, 7)), typed)
    }

    @Test
    fun `in a focused text field text too long for one message goes in pieces`() {
        typing.textField = field
        typing.commit("a".repeat(Typed.FIELD_TEXT_BYTES + 1))
        assertEquals(listOf(commit("a".repeat(Typed.FIELD_TEXT_BYTES)), commit("a")), typed)
    }

    @Test
    fun `a text field focused while composing leaves the typed word as it is`() {
        typing.compose("ab")
        typing.textField = field
        typing.compose("abc")
        assertEquals(listOf(Typed.Text("ab"), composing("abc")), typed)
    }

    @Test
    fun `the field's text, with what is composed at the cursor, but never a private field's`() {
        val text = FieldText("merhaba ", "", " dünya")
        typing.textField = field.copy(text = text)
        assertEquals(text, typing.fieldText)
        assertEquals(-1, typing.composingStart)
        typing.compose("gü")
        // New text for the same field keeps what is composed.
        typing.textField = field.copy(text = FieldText("merhaba ", "x", " dünya"))
        assertEquals(FieldText("merhaba gü", "", " dünya"), typing.fieldText)
        assertEquals(8, typing.composingStart)
        typing.textField = TextField(1, 2, 0, 8, text)
        assertEquals(null, typing.fieldText)
    }

    @Test
    fun `a field's text is read from UTF-8 with the selection between the cursor and the anchor`() {
        val utf8 = "ağaç dalı".toByteArray()
        assertEquals(FieldText("ağaç", " ", "dalı"), FieldText.parse(utf8, 7, 6))
        assertEquals(FieldText("ağaç dalı", "", ""), FieldText.parse(utf8, utf8.size, utf8.size))
        assertEquals(null, FieldText.parse(utf8, 2, 2))
        assertEquals(null, FieldText.parse(utf8, 0, utf8.size + 1))
        assertEquals(null, FieldText.parse(byteArrayOf(0xff.toByte()), 0, 0))
    }

    @Test
    fun `a word composed in a field that turns private goes into it as it is`() {
        typing.textField = field
        typing.compose("ab")
        typing.textField = field.copy(purpose = 8)
        typing.compose("c")
        assertEquals(listOf(composing("ab"), commit("ab"), composing("c")), typed)
    }

    @Test
    fun `a field that turns private or back is another field, new text is not`() {
        assertTrue(field.sameAs(field.copy(text = FieldText("a", "", ""))))
        assertFalse(field.sameAs(field.copy(purpose = 8)))
        assertFalse(field.copy(hint = 0x80).sameAs(field))
    }

    @Test
    fun `passwords, PINs and hidden or sensitive text are private`() {
        assertFalse(TextField(1, 1, 0, 0).private)
        assertTrue(TextField(1, 1, 0, 8).private)
        assertTrue(TextField(1, 1, 0, 9).private)
        assertTrue(TextField(1, 1, 0x40, 0).private)
        assertTrue(TextField(1, 1, 0x80, 0).private)
    }
}
