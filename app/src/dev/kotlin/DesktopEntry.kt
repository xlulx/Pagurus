package io.github.xlulx.pagurus

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.hardware.display.DisplayManager
import android.view.Display
import io.github.xlulx.pagurus.desktop.Compositor
import io.github.xlulx.pagurus.desktop.DesktopActivity
import io.github.xlulx.pagurus.desktop.DesktopHost
import io.github.xlulx.pagurus.desktop.DesktopInput
import io.github.xlulx.pagurus.runtime.DesktopBridge
import io.github.xlulx.pagurus.ui.DESKTOP_SCALES
import io.github.xlulx.pagurus.ui.DesktopController
import io.github.xlulx.pagurus.ui.DesktopSession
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

    fun zoom(zoom: Float?) = Compositor.setDesktopZoom(zoom)

    fun show(context: Context) {
        val ready = File(DesktopBridge.runtimeDir(context.filesDir), DesktopBridge.READY)
        DesktopActivity.host = AppHost(DesktopController.get(context), ready)
        val intent = Intent(context, DesktopActivity::class.java)
        if (context !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
    }

    /** The folder new terminals get, while the compositor runs. */
    fun runtimeDir(context: Context): File? =
        if (Compositor.running) DesktopBridge.runtimeDir(context.filesDir) else null

    private const val DEFAULT_REFRESH_HZ = 60f

    private class AppHost(private val controller: DesktopController, private val ready: File) : DesktopHost {
        override val scales: List<Float?> = DESKTOP_SCALES
        override val scale: Float? get() = controller.chosenScale
        override fun setScale(scale: Float?) = controller.scale(scale)
        override val mobileShell: Boolean get() = controller.state.mobileShell
        override fun switchShell(done: () -> Unit) = controller.switchShell(done)
        override val starting: Boolean get() = DesktopSession.shared.shellStarting(ready)
    }
}
