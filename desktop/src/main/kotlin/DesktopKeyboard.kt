package io.github.xlulx.pagurus.desktop

import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import android.text.InputType
import android.view.KeyEvent
import android.view.View
import android.view.WindowInsets
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager

/** The on-screen keyboard's way into the desktop: an editor that is shown only while the keyboard is asked for. */
@SuppressLint("ViewConstructor")
class DesktopKeyboard(context: Context, type: (Typed, Int) -> Boolean, reader: () -> Int) : View(context) {
    private val inputMethods = context.getSystemService(InputMethodManager::class.java)
    private val typing = SoftTyping(type, reader)

    /** Asked for: Android may still have hidden it (with Back, say). */
    var shown = false
        private set

    init {
        isFocusable = false
        isFocusableInTouchMode = false
    }

    /** Whether the keyboard is on screen; when Android cannot tell (before 11), whether it was asked for. */
    val visible: Boolean
        get() = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            shown && rootWindowInsets?.isVisible(WindowInsets.Type.ime()) == true
        } else {
            shown
        }

    fun toggle() = if (visible) hide() else show()

    fun show() {
        shown = true
        isFocusable = true
        isFocusableInTouchMode = true
        requestFocus()
        inputMethods.restartInput(this)
        inputMethods.showSoftInput(this, 0)
    }

    fun hide() {
        inputMethods.hideSoftInputFromWindow(windowToken, 0)
        shown = false
        clearFocus()
        isFocusable = false
        isFocusableInTouchMode = false
    }

    /**
     * The input method starts anew for [field] (null: none is focused), with suggestions unless it is private; for the
     * same field with new text, it hears where the cursor is now.
     */
    fun textFieldChanged(field: TextField?) {
        val same = field?.sameAs(typing.textField) == true
        typing.textField = field
        if (!shown) return
        if (!same) {
            inputMethods.restartInput(this)
            return
        }
        val text = typing.fieldText ?: return
        val start = text.before.length
        val composing = typing.composingStart
        inputMethods.updateSelection(this, start, start + text.selected.length, composing,
            if (composing < 0) -1 else start)
    }

    /** A touch may move the desktop's focus: the word being composed is left as it is, the input method starts anew. */
    fun desktopTouched() {
        if (typing.leaveComposing() && shown) inputMethods.restartInput(this)
    }

    override fun onCheckIsTextEditor(): Boolean = shown

    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection? {
        if (!shown) return null
        val field = typing.focusedField
        // Outside a text field a word an input method composes is typed and corrected as it changes: no suggestions.
        outAttrs.inputType = if (field != null && !field.private) {
            InputType.TYPE_CLASS_TEXT
        } else {
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD or
                InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        }
        outAttrs.imeOptions = EditorInfo.IME_ACTION_NONE or EditorInfo.IME_FLAG_NO_ENTER_ACTION or
            EditorInfo.IME_FLAG_NO_FULLSCREEN or EditorInfo.IME_FLAG_NO_EXTRACT_UI
        if (field?.private == true) outAttrs.imeOptions = outAttrs.imeOptions or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        return Connection(typing.textField)
    }

    /**
     * The input method's edits, made for [target]. Once another field has the focus they are dropped: the input
     * method, started anew, may have to keep a private field's text from its suggestions.
     */
    private inner class Connection(private val target: TextField?) : BaseInputConnection(this, false) {
        private val current: Boolean
            get() = if (target == null) typing.textField == null else target.sameAs(typing.textField)

        private fun edit(edit: () -> Unit): Boolean {
            if (current) edit()
            return true
        }

        override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean =
            edit { typing.commit(text?.toString().orEmpty()) }

        override fun setComposingText(text: CharSequence?, newCursorPosition: Int): Boolean =
            edit { typing.compose(text?.toString().orEmpty()) }

        override fun finishComposingText(): Boolean = edit { typing.finishComposing() }

        override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean =
            edit { typing.delete(beforeLength, afterLength, chars = true) }

        override fun deleteSurroundingTextInCodePoints(beforeLength: Int, afterLength: Int): Boolean =
            edit { typing.delete(beforeLength, afterLength) }

        override fun sendKeyEvent(event: KeyEvent): Boolean = edit {
            if (event.action == KeyEvent.ACTION_DOWN) {
                val metaState = event.metaState and (KeyEvent.META_CTRL_MASK or KeyEvent.META_ALT_MASK).inv()
                DesktopInput.softKey(event.keyCode, event.metaState, event.getUnicodeChar(metaState))?.let(typing::key)
            }
        }

        override fun performEditorAction(editorAction: Int): Boolean =
            edit { typing.key(Typed.Key(DesktopInput.softKeyCode(KeyEvent.KEYCODE_ENTER))) }

        /** Only the field's own: another's could be private. */
        private val text: FieldText?
            get() = typing.fieldText.takeIf { target != null && current }

        override fun getTextBeforeCursor(length: Int, flags: Int): CharSequence =
            text?.before?.takeLast(length.coerceAtLeast(0)).orEmpty()

        override fun getTextAfterCursor(length: Int, flags: Int): CharSequence =
            text?.after?.take(length.coerceAtLeast(0)).orEmpty()

        override fun getSelectedText(flags: Int): CharSequence? = text?.selected?.ifEmpty { null }
    }
}
