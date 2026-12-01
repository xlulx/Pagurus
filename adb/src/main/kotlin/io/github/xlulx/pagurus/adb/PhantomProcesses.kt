package io.github.xlulx.pagurus.adb

import android.content.Context
import android.os.Build
import android.provider.Settings

/**
 * Android 12 and later kill an app's child processes ("phantom processes")
 * beyond 32 across all apps, and those using too much CPU in the background.
 * Under proot every Linux process is one, so apt, npm or a build can be
 * killed halfway. The limit can be turned off: in Developer options on
 * Android 14+, or over adb on Android 12 and 13.
 *
 * Doing it for the user over wireless debugging (Kadb) comes later; for now
 * the app explains the steps.
 */
object PhantomProcesses {
    enum class Status {
        /** Android 11 or earlier: there is no such limit. */
        NOT_APPLICABLE,
        /** The limit is off. */
        DISABLED,
        /** The limit is on (or Android does not say). */
        ACTIVE,
    }

    /** The setting the Developer option and the adb command change. */
    const val MONITOR_SETTING = "settings_enable_monitor_phantom_procs"

    /** For Android 12 and 13, from a computer with adb. */
    val ADB_COMMANDS = listOf(
        "adb shell \"/system/bin/device_config set_sync_disabled_for_tests persistent\"",
        "adb shell \"/system/bin/device_config put activity_manager max_phantom_processes 2147483647\"",
        "adb shell settings put global $MONITOR_SETTING false",
    )

    fun status(sdk: Int, monitorSetting: String?): Status = when {
        sdk < Build.VERSION_CODES.S -> Status.NOT_APPLICABLE
        monitorSetting?.trim().equals("false", ignoreCase = true) -> Status.DISABLED
        else -> Status.ACTIVE
    }

    fun status(context: Context): Status =
        status(Build.VERSION.SDK_INT, Settings.Global.getString(context.contentResolver, MONITOR_SETTING))

    /** Android 14 and later have a switch for it in Developer options. */
    fun hasDeveloperOption(sdk: Int = Build.VERSION.SDK_INT) = sdk >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE
}
