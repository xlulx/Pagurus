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
import io.github.xlulx.pagurus.ui.desktopAutoZoom
import java.io.File

/** The Linux desktop: the compositor, the screen it draws on and how big Plasma is on it. */
object DesktopEntry {
    /**
     * The desktop draws on it, so it starts first, at the size DesktopActivity will likely have: the screen as it is
     * for the mobile shell, which turns with the phone, and landscape for the desktop one. The activity resizes it.
     * A shell's earlier ready file goes, as the desktop is not running.
     */
    fun startCompositor(context: Context, mobileShell: Boolean): Boolean {
        readyFile(context).delete()
        val metrics = context.resources.displayMetrics
        val display = context.getSystemService(DisplayManager::class.java)?.getDisplay(Display.DEFAULT_DISPLAY)
        val refreshMhz = ((display?.refreshRate ?: DEFAULT_REFRESH_HZ) * 1000).toInt()
        val landscape = !mobileShell || metrics.widthPixels > metrics.heightPixels
        val width = if (landscape) maxOf(metrics.widthPixels, metrics.heightPixels) else metrics.widthPixels
        val height = if (landscape) minOf(metrics.widthPixels, metrics.heightPixels) else metrics.heightPixels
        return Compositor.start(context, width, height, DesktopInput.scale(metrics.density), refreshMhz)
    }

    /** Whether the desktop's shell has said it is up. */
    fun shellReady(context: Context): Boolean = readyFile(context).exists()

    private fun readyFile(context: Context) = File(DesktopBridge.runtimeDir(context.filesDir), DesktopBridge.READY)

    fun zoom(zoom: Float) = Compositor.setDesktopZoom(zoom)

    fun autoZoom(context: Context, mobileShell: Boolean): Float {
        val metrics = context.resources.displayMetrics
        return desktopAutoZoom(mobileShell, metrics.density, metrics.widthPixels, metrics.heightPixels)
    }

    fun show(context: Context) {
        DesktopActivity.host = AppHost(DesktopController.get(context))
        val intent = Intent(context, DesktopActivity::class.java)
        if (context !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
    }

    /** The folder new terminals get, while the compositor runs. */
    fun runtimeDir(context: Context): File? =
        if (Compositor.running) DesktopBridge.runtimeDir(context.filesDir) else null

    private const val DEFAULT_REFRESH_HZ = 60f

    private class AppHost(private val controller: DesktopController) : DesktopHost {
        override val scales: List<Float?> = DESKTOP_SCALES
        override val scale: Float? get() = controller.chosenScale
        override fun setScale(scale: Float?) = controller.scale(scale)
        override val mobileShell: Boolean get() = controller.state.mobileShell
        override fun switchShell(done: () -> Unit) = controller.switchShell(done)
    }
}
