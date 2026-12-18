package io.github.xlulx.pagurus.desktop

/** What the on-screen keyboard types into the desktop, through pagurus-input. */
sealed interface Typed {
    /** [modifiers]: [SHIFT], [CONTROL] and [ALT], held while it is typed. */
    data class Text(val text: String, val modifiers: Int = 0) : Typed

    /**
     * A Linux key code that pagurus-input knows (see [DesktopInput.softKeyCode]), pressed and released. With a
     * [field] (see [TextField.id]), only while that text field has the focus.
     */
    data class Key(val code: Int, val modifiers: Int = 0, val field: Int = 0) : Typed

    /** Put as it is into text field [field] (see [TextField.id]), if it still has the focus. */
    data class Commit(val text: String, val field: Int) : Typed

    /** Shown in text field [field] as the word being composed, in place of the last one: empty clears it. */
    data class Composing(val text: String, val field: Int) : Typed

    companion object {
        const val SHIFT = 1
        const val CONTROL = 4
        const val ALT = 8

        /** The most UTF-8 of one [Commit] or [Composing]. */
        const val FIELD_TEXT_BYTES = 256 * 1024
    }
}

/**
 * A text field focused in a desktop app that pagurus-input [reader] reaches, with its text-input-v3 content type:
 * text then goes into it as it is composed, not typed. [id] is new each time a field gets the focus. [text] is what
 * it has around the cursor, once the app tells; never for a private one.
 */
data class TextField(val reader: Int, val id: Int, val hint: Int, val purpose: Int, val text: FieldText? = null) {
    /**
     * The same field: only its [text] may differ. One that turns [private] is another: the input method starts anew
     * for it, not to suggest or learn what goes into it.
     */
    fun sameAs(other: TextField?): Boolean =
        other != null && other.reader == reader && other.id == id && other.private == private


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

/** A text field's text around the cursor, what is selected in the middle: before and after are around it. */
data class FieldText(val before: String, val selected: String, val after: String) {
    companion object {
        /**
         * From [utf8] with the cursor and the anchor (the selection's other end) as byte offsets into it; null unless
         * both are at characters' starts in valid UTF-8.
         */
        fun parse(utf8: ByteArray, cursor: Int, anchor: Int): FieldText? {
            val start = minOf(cursor, anchor)
            val end = maxOf(cursor, anchor)
            if (start < 0 || end > utf8.size) return null
            val parts = listOf(0 to start, start to end, end to utf8.size).map { (from, to) ->
                decode(utf8.copyOfRange(from, to)) ?: return null
            }
            return FieldText(parts[0], parts[1], parts[2])
        }

        private fun decode(utf8: ByteArray): String? = try {
            Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(utf8)).toString()
        } catch (_: java.nio.charset.CharacterCodingException) {
            null
        }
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
 * In a focused [textField] text goes in as it is composed and committed; what is shown as composed stays known
 * when an edit is lost. Elsewhere the desktop knows nothing of the
 * text being composed, so a word being composed is typed as it comes and corrected by deleting what changed. A word
 * composed for another pagurus-input, before the desktop was touched, or with an edit [type] lost (it returns false)
 * is not corrected but left as it is, as its corrections could land elsewhere.
 */
class SoftTyping(private val type: (Typed, Int) -> Boolean, private val reader: () -> Int) {
    private var composing = ""
    private var composingReader = 0

    /**
     * The text field focused in the desktop: what was being composed in another one is left as it is; in the same one
     * turned private or back, it goes in as it is.
     */
    var textField: TextField? = null
        set(value) {
            if (value?.sameAs(field) != true) {
                if (value != null && value.reader == field?.reader && value.id == field?.id) finishComposing()
                composing = ""
            }
            field = value
        }

    /** What the input method sees of the focused text field: its text, with what it is composing at the cursor. */
    val fieldText: FieldText?
        get() = focusedField?.takeIf { !it.private }?.text?.let {
            if (composing.isEmpty()) it else it.copy(before = it.before + composing, selected = "")
        }

    /** Where what is composed starts in [fieldText]'s, or -1. */
    val composingStart: Int
        get() = if (composing.isEmpty()) -1 else (fieldText?.before?.length ?: return -1) - composing.length

    /** The focused text field that typing goes into now. */
    val focusedField: TextField?
        get() = fieldFor(reader())

    fun commit(text: String) {
        val to = target() ?: return
        val field = fieldFor(to)
        if (field == null) {
            replaceComposing(text, to)
            composing = ""
        } else {
            commitInField(text, field, to)
        }
    }

    /** A new line is Enter, as typed: a form may take it to send what was entered. */
    private fun commitInField(text: String, field: TextField, to: Int) {
        val lines = text.split('\n')
        val edits = buildList {
            // An input method commits nothing to drop what it composed.
            if (lines.first().isEmpty() && composing.isNotEmpty()) add(Typed.Composing("", field.id))
            lines.forEachIndexed { index, line ->
                if (index > 0) add(Typed.Key(ENTER, field = field.id))
                for (piece in utf8Pieces(line, Typed.FIELD_TEXT_BYTES)) {
                    add(Typed.Commit(piece.toString(Charsets.UTF_8), field.id))
                }
            }
        }
        if (edits.isNotEmpty() && type(edits.first(), to)) {
            composing = ""
            send(edits.drop(1), to)
        }
    }

    fun compose(text: String) {
        val to = target() ?: return
        val field = fieldFor(to)
        if (field == null) {
            composing = if (replaceComposing(text, to)) text else ""
        } else if (type(Typed.Composing(text, field.id), to)) {
            composing = text
        }
    }

    fun finishComposing() {
        val to = target() ?: return
        val field = fieldFor(to)
        if (field == null || composing.isEmpty() || type(Typed.Commit(composing, field.id), to)) composing = ""
    }

    /** Whether a word was being composed, which is now left as it is (put into a focused text field). */
    fun leaveComposing(): Boolean = composing.isNotEmpty().also { finishComposing() }

    /**
     * Code points around the cursor, which is at the end of what is composed: it loses its deleted end. In [chars]
     * (Java chars, as most input methods count) only what is composed can be counted in code points.
     */
    fun delete(before: Int, after: Int, chars: Boolean = false) {
        val to = target() ?: return
        val wanted = before.coerceIn(0, MAX_DELETE)
        val composed = composing.codePointCount(0, composing.length)
        val deleted = if (chars) composedCodePoints(wanted) + (wanted - composing.length).coerceAtLeast(0) else wanted
        val kept = composed - deleted
        val left = if (kept > 0) composing.substring(0, composing.offsetByCodePoints(0, kept)) else ""
        val deletes = List(after.coerceIn(0, MAX_DELETE)) { Typed.Key(DELETE) }
        val field = fieldFor(to)
        if (field == null) {
            composing = if (send(List(deleted) { Typed.Key(BACKSPACE) } + deletes, to)) left else ""
            return
        }
        // What is composed is only shown: it is shortened, the text before it deleted.
        if (composed > 0 && deleted > 0 && !type(Typed.Composing(left, field.id), to)) return
        composing = left
        val keys = List((deleted - composed).coerceAtLeast(0)) { Typed.Key(BACKSPACE) } + deletes
        send(keys.map { it.copy(field = field.id) }, to)
    }

    fun key(typed: Typed) {
        val to = target() ?: return
        val field = fieldFor(to)
        if (field != null && composing.isNotEmpty() && !type(Typed.Commit(composing, field.id), to)) return
        composing = ""
        type(if (field != null) forField(typed, field) else typed, to)
    }

    /** Lost, not acted on another field, once [field] loses the focus. A shortcut acts wherever the focus is. */
    private fun forField(typed: Typed, field: TextField): Typed = when (typed) {
        is Typed.Key -> if (typed.modifiers and SHORTCUT == 0) typed.copy(field = field.id) else typed
        is Typed.Text -> if (typed.modifiers == 0) Typed.Commit(typed.text, field.id) else typed
        else -> typed
    }

    private fun fieldFor(to: Int): TextField? = textField?.takeIf { it.reader == to }

    /**
     * The pagurus-input to type to; null while [textField] is one that is gone, until the app hears so: what was
     * meant for that field is dropped rather than typed wherever the focus is now.
     */
    private fun target(): Int? {
        val now = reader()
        if (now != composingReader) {
            composing = ""
            composingReader = now
        }
        return now.takeIf { textField.let { it == null || it.reader == now } }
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
        const val ENTER = 28
        const val SHORTCUT = Typed.CONTROL or Typed.ALT

        // An input method asking for more is not deleting what it typed.
        const val MAX_DELETE = 256
    }
}
