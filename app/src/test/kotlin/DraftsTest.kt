package io.github.xlulx.pagurus.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class DraftsTest {
    @Test
    fun `messages given back keep their order, before what was typed since`() {
        val drafts = Drafts()
        drafts["a"] = "typed"
        drafts.giveBack("a", "first")
        drafts.giveBack("a", "second")
        assertEquals("first\n\nsecond\n\ntyped", drafts["a"])
    }

    @Test
    fun `each conversation has its own draft`() {
        val drafts = Drafts()
        drafts["a"] = "for a"
        drafts.giveBack("b", "for b")
        assertEquals("for a", drafts["a"])
        assertEquals("for b", drafts["b"])
        drafts.remove("b")
        drafts.giveBack("b", "again")
        assertEquals("again", drafts["b"])
    }
}
