package io.github.xlulx.pagurus

import android.content.Context
import java.io.File

/** Releases have no desktop yet: it is experimental. */
object DesktopEntry {
    val available = false

    fun startCompositor(context: Context): Boolean = false

    fun show(context: Context) = Unit

    fun runtimeDir(context: Context): File? = null
}
