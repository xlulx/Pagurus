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

    fun pointerMotion(x: Float, y: Float) {
        if (running) nativePointerMotion(x, y)
    }

    fun pointerButton(button: Int, pressed: Boolean) {
        if (running) nativePointerButton(button, pressed)
    }

    fun pointerAxis(vertical120: Int, horizontal120: Int) {
        if (running) nativePointerAxis(vertical120, horizontal120)
    }

    fun key(evdevCode: Int, pressed: Boolean) {
        if (running) nativeKey(evdevCode, pressed)
    }

    /** Typed into the desktop by pagurus-input, in the order given. */
    fun type(typed: Typed) {
        if (!running) return
        when (typed) {
            is Typed.Text -> nativeTypeText(typed.modifiers, typed.text.toByteArray(Charsets.UTF_8))
            is Typed.Key -> nativeTypeKey(typed.modifiers, typed.code)
        }
    }

    private const val PRIVATE_DIR = 0b111_000_000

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
    private external fun nativePointerMotion(x: Float, y: Float)
    private external fun nativePointerButton(button: Int, pressed: Boolean)
    private external fun nativePointerAxis(vertical120: Int, horizontal120: Int)
    private external fun nativeKey(key: Int, pressed: Boolean)
    private external fun nativeTypeText(modifiers: Int, utf8: ByteArray)
    private external fun nativeTypeKey(modifiers: Int, key: Int)
}
