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

    @Test
    fun `in a focused text field a word is shown as composed and committed as it is`() {
        typing.textField = TextField(1, 0, 0)
        typing.compose("he")
        typing.compose("hé")
        typing.commit("hé ")
        assertEquals(listOf(Typed.Composing("he"), Typed.Composing("hé"), Typed.Commit("hé ")), typed)
    }

    @Test
    fun `in a focused text field a finished or left word is committed`() {
        typing.textField = TextField(1, 0, 0)
        typing.compose("ok")
        typing.finishComposing()
        typing.finishComposing()
        typing.compose("go")
        assertTrue(typing.leaveComposing())
        assertEquals(listOf(Typed.Composing("ok"), Typed.Commit("ok"), Typed.Composing("go"), Typed.Commit("go")), typed)
    }

    @Test
    fun `in a focused text field a key commits the word first`() {
        typing.textField = TextField(1, 0, 0)
        typing.compose("ab")
        typing.key(Typed.Key(28))
        typing.key(Typed.Key(28))
        assertEquals(listOf(Typed.Composing("ab"), Typed.Commit("ab"), Typed.Key(28), Typed.Key(28)), typed)
    }

    @Test
    fun `in a focused text field deleting shortens the composed word before deleting text`() {
        typing.textField = TextField(1, 0, 0)
        typing.compose("ab")
        typing.delete(1, 0)
        typing.delete(2, 1)
        typing.delete(1, 0)
        assertEquals(
            listOf(Typed.Composing("ab"), Typed.Composing("a"), Typed.Composing(""), Typed.Key(14), Typed.Key(111)) +
                backspaces(1),
            typed,
        )
    }

    @Test
    fun `a text field another pagurus-input reaches is typed into as before`() {
        typing.textField = TextField(2, 0, 0)
        assertEquals(null, typing.focusedField)
        typing.compose("ab")
        typing.commit("ab")
        assertEquals(listOf(Typed.Text("ab")), typed)
        reader = 2
        assertEquals(TextField(2, 0, 0), typing.focusedField)
        typing.commit("c")
        assertEquals(listOf(Typed.Text("ab"), Typed.Commit("c")), typed)
    }

    @Test
    fun `a text field focused while composing leaves the typed word as it is`() {
        typing.compose("ab")
        typing.textField = TextField(1, 0, 0)
        typing.compose("abc")
        assertEquals(listOf(Typed.Text("ab"), Typed.Composing("abc")), typed)
    }

    @Test
    fun `passwords, PINs and hidden or sensitive text are private`() {
        assertFalse(TextField(1, 0, 0).private)
        assertTrue(TextField(1, 0, 8).private)
        assertTrue(TextField(1, 0, 9).private)
        assertTrue(TextField(1, 0x40, 0).private)
        assertTrue(TextField(1, 0x80, 0).private)
    }
}
