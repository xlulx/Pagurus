package io.github.xlulx.pagurus.runtime

import java.io.File

/**
 * Android has no /dev/shm, where glibc's shm_open makes its files (wlroots, Python's multiprocessing, Chromium):
 * a folder of the app's stands in, as in DroidDeck.
 */
object SharedMemory {
    const val GUEST_PATH = "/dev/shm"

    fun binds(dir: File, hostHasIt: () -> Boolean = { File(GUEST_PATH).isDirectory }): List<String> {
        if (hostHasIt()) return emptyList()
        dir.mkdirs()
        return listOf("${dir.path}:$GUEST_PATH")
    }
}
