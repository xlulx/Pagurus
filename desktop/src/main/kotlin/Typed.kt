package io.github.xlulx.pagurus.desktop

/** What the on-screen keyboard types into the desktop, through pagurus-input. */
sealed interface Typed {
    /** [modifiers]: [SHIFT], [CONTROL] and [ALT], held while it is typed. */
    data class Text(val text: String, val modifiers: Int = 0) : Typed

    /** A Linux key code that pagurus-input knows (see [DesktopInput.softKeyCode]), pressed and released. */
    data class Key(val code: Int, val modifiers: Int = 0) : Typed

    companion object {
        const val SHIFT = 1
        const val CONTROL = 4
        const val ALT = 8
    }
}

/**
 * Turns an input method's editing into typing. The desktop knows nothing of the text being composed, so a word
 * being composed is typed as it comes and corrected by deleting what changed.
 */
class SoftTyping(private val type: (Typed) -> Unit) {
    private var composing = ""

    fun commit(text: String) {
        replaceComposing(text)
        composing = ""
    }

    fun compose(text: String) {
        replaceComposing(text)
        composing = text
    }

    fun finishComposing() {
        composing = ""
    }

    fun delete(before: Int, after: Int) {
        composing = ""
        repeat(before.coerceIn(0, MAX_DELETE)) { type(Typed.Key(BACKSPACE)) }
        repeat(after.coerceIn(0, MAX_DELETE)) { type(Typed.Key(DELETE)) }
    }

    fun key(typed: Typed) {
        composing = ""
        type(typed)
    }

    private fun replaceComposing(text: String) {
        var common = composing.commonPrefixWith(text).length
        if (common > 0 && Character.isHighSurrogate(text[common - 1])) common--
        repeat(composing.codePointCount(common, composing.length)) { type(Typed.Key(BACKSPACE)) }
        if (common < text.length) type(Typed.Text(text.substring(common)))
    }

    private companion object {
        const val BACKSPACE = 14
        const val DELETE = 111

        // An input method asking for more is not deleting what it typed.
        const val MAX_DELETE = 256
    }
}
