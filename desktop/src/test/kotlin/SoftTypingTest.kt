package io.github.xlulx.pagurus.desktop

import org.junit.Assert.assertEquals
import org.junit.Test

class SoftTypingTest {
    private val typed = mutableListOf<Typed>()
    private val typing = SoftTyping { typed += it }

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
    fun `a key ends the word being composed`() {
        typing.compose("ab")
        typing.key(Typed.Key(28))
        typing.compose("c")
        assertEquals(listOf(Typed.Text("ab"), Typed.Key(28), Typed.Text("c")), typed)
    }
}
