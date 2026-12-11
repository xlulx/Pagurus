package io.github.xlulx.pagurus

import android.content.Context
import android.content.Intent
import io.github.xlulx.pagurus.desktop.Compositor
import io.github.xlulx.pagurus.desktop.DesktopActivity
import io.github.xlulx.pagurus.runtime.DesktopBridge
import java.io.File

/** The experimental desktop, in this build. */
object DesktopEntry {
    fun opener(context: Context): (() -> Unit)? = { context.startActivity(Intent(context, DesktopActivity::class.java)) }

    /** The folder new terminals get, while the compositor runs. */
    fun runtimeDir(context: Context): File? =
        if (Compositor.running) DesktopBridge.runtimeDir(context.filesDir) else null
}
