package io.github.xlulx.pagurus.runtime

import java.io.File

/**
 * How terminals reach the desktop's compositor: its folder (socket and keymap) is bound at [GUEST_RUNTIME_DIR],
 * and the variables Wayland clients read point there.
 */
object DesktopBridge {
    const val GUEST_RUNTIME_DIR = "/run/user/1000"
    const val DISPLAY = "wayland-0"

    /** For a nested desktop (pagurus-desktop): while one is connected, the output scale is 1. */
    const val DESKTOP_DISPLAY = "wayland-desktop"

    /** For pagurus-input, which types what the app's on-screen keyboard sends into the desktop. */
    const val INPUT_SOCKET = "pagurus-input"

    /** Named by pagurus-desktop in the runtime folder once its shell is up, until it ends. */
    const val READY = "pagurus-desktop.display"

    /** Made by pagurus-desktop in the runtime folder for the app to leave the desktop's screen; the desktop runs on. */
    const val LEAVE = "pagurus-desktop.leave"

    fun runtimeDir(filesDir: File): File = File(filesDir, "desktop/run")

    fun binds(runtimeDir: File?): List<String> = listOfNotNull(runtimeDir?.let { "${it.path}:$GUEST_RUNTIME_DIR" })

    fun guestEnv(runtimeDir: File?): Map<String, String> =
        if (runtimeDir == null) emptyMap() else mapOf("XDG_RUNTIME_DIR" to GUEST_RUNTIME_DIR, "WAYLAND_DISPLAY" to DISPLAY)
}
