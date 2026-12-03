package io.github.xlulx.pagurus.runtime

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Environment
import java.io.File

/** The device's shared storage, at /sdcard in the guest when the user turned it on and allowed access. */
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

    /** e.g. /storage/emulated/0. */
    fun directory(): File = Environment.getExternalStorageDirectory()

    /** The proot bind (`HOST:GUEST`) for [dir], or null unless it is [enabled] and [granted]. */
    fun bind(enabled: Boolean, granted: Boolean, dir: File): String? =
        if (enabled && granted) "${dir.path}:$GUEST_PATH" else null
}
