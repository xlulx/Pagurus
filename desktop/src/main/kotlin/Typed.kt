package io.github.xlulx.pagurus.desktop

/** What the on-screen keyboard types into the desktop, through pagurus-input. */
sealed interface Typed {
    /** [modifiers]: [SHIFT], [CONTROL] and [ALT], held while it is typed. */
    data class Text(val text: String, val modifiers: Int = 0) : Typed

    /** A Linux key code that pagurus-input knows (see [DesktopInput.softKeyCode]), pressed and released. */
    data class Key(val code: Int, val modifiers: Int = 0) : Typed

    /** Put into the focused text field as it is (see [TextField]). */
    data class Commit(val text: String) : Typed

    /** Shown in the focused text field as the word being composed, in place of the last one: empty clears it. */
    data class Composing(val text: String) : Typed

    companion object {
        const val SHIFT = 1
        const val CONTROL = 4
        const val ALT = 8
    }
}

/**
 * A text field focused in a desktop app that pagurus-input [reader] reaches, with its text-input-v3 content type:
 * text then goes into it as it is composed, not typed.
 */
data class TextField(val reader: Int, val hint: Int, val purpose: Int) {
    /** A password, a PIN or text the app marks as hidden or sensitive: nothing should learn or suggest it. */
    val private: Boolean
        get() = purpose == PURPOSE_PASSWORD || purpose == PURPOSE_PIN || hint and (HINT_HIDDEN or HINT_SENSITIVE) != 0

    private companion object {
        const val HINT_HIDDEN = 0x40
        const val HINT_SENSITIVE = 0x80
        const val PURPOSE_PASSWORD = 8
        const val PURPOSE_PIN = 9
    }
}

/** [text] in UTF-8, in pieces of at most [maxBytes] (at least 4) that split no code point. */
fun utf8Pieces(text: String, maxBytes: Int): List<ByteArray> {
    val pieces = mutableListOf<ByteArray>()
    var start = 0
    var bytes = 0
    var at = 0
    while (at < text.length) {
        val codePoint = text.codePointAt(at)
        val size = when {
            codePoint < 0x80 -> 1
            codePoint < 0x800 -> 2
            codePoint < 0x10000 -> 3
            else -> 4
        }
        if (bytes + size > maxBytes) {
            pieces += text.substring(start, at).toByteArray(Charsets.UTF_8)
            start = at
            bytes = 0
        }
        bytes += size
        at += Character.charCount(codePoint)
    }
    if (start < text.length) pieces += text.substring(start).toByteArray(Charsets.UTF_8)
    return pieces
}

/**
 * Turns an input method's editing into typing, for the pagurus-input that [reader] gives.
 *
 * In a focused [textField] text goes in as it is composed and committed. Elsewhere the desktop knows nothing of the
 * text being composed, so a word being composed is typed as it comes and corrected by deleting what changed. A word
 * composed for another pagurus-input, before the desktop was touched, or with an edit [type] lost (it returns false)
 * is not corrected but left as it is, as its corrections could land elsewhere.
 */
class SoftTyping(private val type: (Typed, Int) -> Boolean, private val reader: () -> Int) {
    private var composing = ""
    private var composingReader = 0

    /** The text field focused in the desktop: what was being composed is left as it is. */
    var textField: TextField? = null
        set(value) {
            field = value
            composing = ""
        }

    /** The focused text field that typing goes into now. */
    val focusedField: TextField?
        get() = textField?.takeIf { it.reader == reader() }

    fun commit(text: String) {
        val to = target()
        if (inField(to)) type(Typed.Commit(text), to) else replaceComposing(text, to)
        composing = ""
    }

    fun compose(text: String) {
        val to = target()
        val shown = if (inField(to)) type(Typed.Composing(text), to) else replaceComposing(text, to)
        composing = if (shown) text else ""
    }

    fun finishComposing() {
        val to = target()
        if (inField(to) && composing.isNotEmpty()) type(Typed.Commit(composing), to)
        composing = ""
    }

    /** Whether a word was being composed, which is now left as it is (put into a focused text field). */
    fun leaveComposing(): Boolean = composing.isNotEmpty().also { finishComposing() }

    /**
     * Code points around the cursor, which is at the end of what is composed: it loses its deleted end. In [chars]
     * (Java chars, as most input methods count) only what is composed can be counted in code points.
     */
    fun delete(before: Int, after: Int, chars: Boolean = false) {
        val to = target()
        val wanted = before.coerceIn(0, MAX_DELETE)
        val composed = composing.codePointCount(0, composing.length)
        val deleted = if (chars) composedCodePoints(wanted) + (wanted - composing.length).coerceAtLeast(0) else wanted
        val kept = composed - deleted
        val left = if (kept > 0) composing.substring(0, composing.offsetByCodePoints(0, kept)) else ""
        val deletes = List(after.coerceIn(0, MAX_DELETE)) { Typed.Key(DELETE) }
        val done = if (inField(to)) {
            // What is composed is only shown: it is shortened, the text before it deleted.
            val shortened = composed == 0 || deleted == 0 || type(Typed.Composing(left), to)
            shortened && send(List((deleted - composed).coerceAtLeast(0)) { Typed.Key(BACKSPACE) } + deletes, to)
        } else {
            send(List(deleted) { Typed.Key(BACKSPACE) } + deletes, to)
        }
        composing = if (done) left else ""
    }

    fun key(typed: Typed) {
        val to = target()
        val committed = !inField(to) || composing.isEmpty() || type(Typed.Commit(composing), to)
        composing = ""
        if (committed) type(typed, to)
    }

    private fun inField(to: Int): Boolean = textField?.reader == to

    private fun target(): Int {
        val now = reader()
        if (now != composingReader) {
            composing = ""
            composingReader = now
        }
        return now
    }

    /** The code points of the composed text's last [chars] chars, a split surrogate pair counted whole. */
    private fun composedCodePoints(chars: Int): Int {
        if (chars <= 0) return 0
        var start = (composing.length - chars).coerceAtLeast(0)
        if (start > 0 && Character.isLowSurrogate(composing[start])) start--
        return composing.codePointCount(start, composing.length)
    }

    /** Whether all of it was typed. */
    private fun replaceComposing(text: String, to: Int): Boolean {
        var common = composing.commonPrefixWith(text).length
        if (common > 0 && Character.isHighSurrogate(text[common - 1])) common--
        val backspaces = List(composing.codePointCount(common, composing.length)) { Typed.Key(BACKSPACE) }
        return send(if (common < text.length) backspaces + Typed.Text(text.substring(common)) else backspaces, to)
    }

    /** Typed in order until one is lost: what follows a lost edit would land in the wrong place. */
    private fun send(typed: List<Typed>, to: Int): Boolean = typed.all { type(it, to) }

    private companion object {
        const val BACKSPACE = 14
        const val DELETE = 111

        // An input method asking for more is not deleting what it typed.
        const val MAX_DELETE = 256
    }
}
