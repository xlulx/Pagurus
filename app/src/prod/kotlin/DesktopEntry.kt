package io.github.xlulx.pagurus

import android.content.Context
import java.io.File

/** Releases have no desktop yet: it is experimental. */
object DesktopEntry {
    fun opener(context: Context): (() -> Unit)? = null

    fun runtimeDir(context: Context): File? = null
}
