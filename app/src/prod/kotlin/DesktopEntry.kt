package io.github.xlulx.pagurus

import android.content.Context
import java.io.File

/** Releases have no desktop yet: it is experimental. */
object DesktopEntry {
    val available = false

    fun startCompositor(context: Context, mobileShell: Boolean): Boolean = false

    fun shellReady(context: Context): Boolean = false

    fun zoom(zoom: Float) = Unit

    fun autoZoom(context: Context, mobileShell: Boolean): Float = 1f

    fun show(context: Context) = Unit

    fun runtimeDir(context: Context): File? = null
}
