package io.github.xlulx.pagurus.desktop

import android.os.FileObserver
import io.github.xlulx.pagurus.runtime.DesktopBridge
import java.io.File

/**
 * `pagurus-desktop leave`, the desktop's way back to the app: a file it makes in the runtime folder. While watching,
 * each one calls [leave] once.
 */
internal class LeaveRequests(dir: File, private val leave: () -> Unit) {
    private val request = File(dir, DesktopBridge.LEAVE)

    // The File constructor is from Android 10 on.
    @Suppress("DEPRECATION")
    private val observer = object : FileObserver(dir.path, CREATE or MOVED_TO) {
        override fun onEvent(event: Int, path: String?) {
            if (path == DesktopBridge.LEAVE) take()
        }
    }

    /** A request made before is not for this screen. */
    fun start() {
        request.delete()
        observer.startWatching()
    }

    fun stop() = observer.stopWatching()

    /** Calls [leave] if there is a request, which is then gone. */
    fun take() {
        if (request.delete()) leave()
    }
}
