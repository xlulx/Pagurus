package io.github.xlulx.pagurus

import android.content.Context
import android.content.Intent
import android.hardware.display.DisplayManager
import android.view.Display
import io.github.xlulx.pagurus.desktop.Compositor
import io.github.xlulx.pagurus.desktop.DesktopActivity
import io.github.xlulx.pagurus.desktop.DesktopInput
import io.github.xlulx.pagurus.runtime.DesktopBridge
import java.io.File

/** The experimental desktop, in this build. */
object DesktopEntry {
    val available = true

    /** The desktop draws on it, so it starts first; DesktopActivity resizes it to its window. */
    fun startCompositor(context: Context): Boolean {
        val metrics = context.resources.displayMetrics
        val display = context.getSystemService(DisplayManager::class.java)?.getDisplay(Display.DEFAULT_DISPLAY)
        val refreshMhz = ((display?.refreshRate ?: DEFAULT_REFRESH_HZ) * 1000).toInt()
        // DesktopActivity is landscape.
        val width = maxOf(metrics.widthPixels, metrics.heightPixels)
        val height = minOf(metrics.widthPixels, metrics.heightPixels)
        return Compositor.start(context, width, height, DesktopInput.scale(metrics.density), refreshMhz)
    }

    fun show(context: Context) {
        context.startActivity(Intent(context, DesktopActivity::class.java))
    }

    /** The folder new terminals get, while the compositor runs. */
    fun runtimeDir(context: Context): File? =
        if (Compositor.running) DesktopBridge.runtimeDir(context.filesDir) else null

    private const val DEFAULT_REFRESH_HZ = 60f
}
