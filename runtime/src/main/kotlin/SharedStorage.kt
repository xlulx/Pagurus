package io.github.xlulx.pagurus.runtime

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Environment
import java.io.File

object SharedStorage {
    const val GUEST_PATH = "/sdcard"

    /** Whether the app may read and write all of shared storage: "All files access" on Android 11 and later. */
    fun granted(context: Context): Boolean =
        if (Build.VERSION.SDK_INT >= 30) {
            // It throws when there is no primary storage volume (e.g. not mounted): no access then.
            runCatching { Environment.isExternalStorageManager() }.getOrDefault(false)
        } else {
            context.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
        }

    fun directory(): File = Environment.getExternalStorageDirectory()

    fun bind(enabled: Boolean, granted: Boolean, dir: File): String? =
        if (enabled && granted) "${dir.path}:$GUEST_PATH" else null
}
