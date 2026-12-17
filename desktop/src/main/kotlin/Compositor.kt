package io.github.xlulx.pagurus.desktop

import android.content.Context
import android.system.Os
import android.view.Surface
import io.github.xlulx.pagurus.runtime.DesktopBridge
import java.io.File
import java.io.InputStream

/**
 * The Wayland compositor, on its own thread in the app's process. Once started it runs as long as the process, so
 * that clients keep their windows while the desktop is not on screen.
 */
object Compositor {
    const val KEYMAP = "keymap.xkb"

    @Volatile
    var running = false
        private set

    /** Blocks until clients can connect; false if it could not start. */
    @Synchronized
    fun start(context: Context, width: Int, height: Int, scale: Int, refreshMhz: Int): Boolean {
        if (running) return true
        val dir = DesktopBridge.runtimeDir(context.filesDir)
        prepareRuntimeDir(dir) { context.assets.open(KEYMAP) }
        System.loadLibrary("pagurus-desktop")
        running = nativeStart(dir.path, DesktopBridge.DISPLAY, DesktopBridge.DESKTOP_DISPLAY, DesktopBridge.INPUT_SOCKET,
            width, height, scale, refreshMhz)
        return running
    }

    /** The sockets and the keymap; only the app (and so Linux) can reach them. */
    private fun prepareRuntimeDir(dir: File, keymap: () -> InputStream) {
        dir.mkdirs()
        Os.chmod(dir.path, PRIVATE_DIR)
        keymap().use { input -> File(dir, KEYMAP).outputStream().use { input.copyTo(it) } }
    }

    fun setSurface(surface: Surface?) {
        if (running) nativeSetSurface(surface)
    }

    fun resize(width: Int, height: Int, scale: Int) {
        if (running) nativeResize(width, height, scale)
    }

    /**
     * How many screen pixels each of the desktop's units is, while one runs. A desktop drawing at a higher whole scale
     * (KWin's own) is scaled down to it, sharp.
     */
    fun setDesktopZoom(zoom: Float) {
        if (running) nativeSetDesktopZoom(zoom)
    }

    fun pointerMotion(x: Float, y: Float) {
        if (running) nativePointerMotion(x, y)
    }

    fun pointerButton(button: Int, pressed: Boolean) {
        if (running) nativePointerButton(button, pressed)
    }

    fun pointerAxis(vertical120: Int, horizontal120: Int) {
        if (running) nativePointerAxis(vertical120, horizontal120)
    }

    /** Fingers scrolling, in screen pixels, positive down and right; [stop] once they are lifted. */
    fun pointerScroll(dx: Float, dy: Float, stop: Boolean) {
        if (running) nativePointerScroll(dx, dy, stop)
    }

    /** [action]: one of [TouchSeat]'s. */
    fun touch(action: Int, id: Int, x: Float, y: Float) {
        if (running) nativeTouch(action, id, x, y)
    }

    fun key(evdevCode: Int, pressed: Boolean) {
        if (running) nativeKey(evdevCode, pressed)
    }

    /** The pagurus-input connected now, which types into the desktop: [NO_READER] when none is. */
    val typingReader: Int
        get() = if (running) nativeTypingReader() else NO_READER

    /**
     * Typed into the desktop by pagurus-input, in the order given, if [reader] is still the one connected. False when
     * it is lost before the compositor has it: a full queue, say.
     */
    fun type(typed: Typed, reader: Int): Boolean {
        if (!running || reader == NO_READER) return false
        return when (typed) {
            is Typed.Text -> utf8Pieces(typed.text, TEXT_PIECE_BYTES).all { nativeTypeText(reader, typed.modifiers, it) }
            is Typed.Key -> if (typed.field == 0) {
                nativeTypeKey(reader, typed.modifiers, typed.code)
            } else {
                nativeTypeFieldKey(reader, typed.field, typed.modifiers, typed.code)
            }
            is Typed.Commit -> fieldText(reader, typed.field, true, typed.text)
            is Typed.Composing -> fieldText(reader, typed.field, false, typed.text)
        }
    }

    // One message, so that it is queued whole or not at all: what is composed is replaced by its first piece.
    private fun fieldText(reader: Int, field: Int, committed: Boolean, text: String): Boolean {
        val utf8 = text.toByteArray(Charsets.UTF_8)
        return utf8.size <= Typed.FIELD_TEXT_BYTES && nativeTypeFieldText(reader, field, committed, utf8)
    }

    /**
     * The text field focused now, if any, with its text; [textFieldListener] hears of each change, on the compositor's
     * thread.
     */
    @Volatile
    var textField: TextField? = null
        private set

    @Volatile
    var textFieldListener: ((TextField?) -> Unit)? = null

    @JvmStatic
    @Suppress("unused") // Called by the compositor.
    private fun onTextField(reader: Int, active: Boolean, id: Int, hint: Int, purpose: Int) {
        val field = if (active) TextField(reader, id, hint, purpose) else textField?.takeIf { it.reader != reader }
        textField = field
        textFieldListener?.invoke(field)
    }

    @JvmStatic
    @Suppress("unused") // Called by the compositor.
    private fun onSurrounding(reader: Int, id: Int, cursor: Int, anchor: Int, utf8: ByteArray) {
        val field = textField?.takeIf { it.reader == reader && it.id == id && !it.private } ?: return
        val text = FieldText.parse(utf8, cursor, anchor) ?: return
        textField = field.copy(text = text)
        textFieldListener?.invoke(textField)
    }

    const val NO_READER = 0

    private const val PRIVATE_DIR = 0b111_000_000

    // Well within what the compositor holds for pagurus-input.
    private const val TEXT_PIECE_BYTES = 16 * 1024

    private external fun nativeStart(
        runtimeDir: String,
        display: String,
        desktopDisplay: String,
        inputSocket: String,
        width: Int,
        height: Int,
        scale: Int,
        refreshMhz: Int,
    ): Boolean
    private external fun nativeSetSurface(surface: Surface?)
    private external fun nativeResize(width: Int, height: Int, scale: Int)
    private external fun nativeSetDesktopZoom(zoom: Float)
    private external fun nativePointerMotion(x: Float, y: Float)
    private external fun nativePointerButton(button: Int, pressed: Boolean)
    private external fun nativePointerAxis(vertical120: Int, horizontal120: Int)
    private external fun nativePointerScroll(dx: Float, dy: Float, stop: Boolean)
    private external fun nativeTouch(action: Int, id: Int, x: Float, y: Float)
    private external fun nativeKey(key: Int, pressed: Boolean)
    private external fun nativeTypingReader(): Int
    private external fun nativeTypeText(reader: Int, modifiers: Int, utf8: ByteArray): Boolean
    private external fun nativeTypeFieldText(reader: Int, field: Int, committed: Boolean, utf8: ByteArray): Boolean
    private external fun nativeTypeFieldKey(reader: Int, field: Int, modifiers: Int, key: Int): Boolean
    private external fun nativeTypeKey(reader: Int, modifiers: Int, key: Int): Boolean
}
