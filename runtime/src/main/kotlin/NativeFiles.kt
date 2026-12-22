package io.github.xlulx.pagurus.runtime

import java.io.File
import java.io.IOException
import java.nio.file.AccessDeniedException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.NoSuchFileException

/** linux_files.c. Names are bytes, as JNI strings are not UTF-8 beyond the basic plane. Failures are -errno. */
internal object NativeFiles {
    private const val EPERM = 1
    private const val ENOENT = 2
    private const val EACCES = 13
    private const val EEXIST = 17
    private const val ENOTDIR = 20
    private const val ENAMETOOLONG = 36

    private val loaded = runCatching { load() }

    @Throws(IOException::class)
    fun require() {
        loaded.onFailure { throw IOException("native library not loaded", it) }
    }

    /** Tests run on the host, where a library loads into one class loader only and Robolectric has its own. */
    private fun load() {
        val host = System.getProperty("pagurus.hostLibrary") ?: return System.loadLibrary("pagurus")
        val copy = File.createTempFile("libpagurus", ".so")
        try {
            File(host).copyTo(copy, overwrite = true)
            System.load(copy.path)
        } finally {
            copy.delete()
        }
    }

    /** Throws for a failed call; [name] says what it was about. */
    fun checked(result: Int, name: String): Int {
        if (result >= 0) return result
        throw when (-result) {
            ENOENT, ENOTDIR -> NoSuchFileException(name)
            EACCES, EPERM -> AccessDeniedException(name)
            EEXIST -> FileAlreadyExistsException(name)
            else -> IOException("$name: error ${-result}")
        }
    }

    fun isMissing(result: Int) = -result == ENOENT || -result == ENOTDIR || -result == ENAMETOOLONG

    external fun pin(folder: Int, name: ByteArray): Int
    external fun close(fd: Int)
    external fun status(fd: Int, into: LongArray): Int
    external fun generation(fd: Int): Long
    external fun names(fd: Int): ByteArray?
    external fun readLink(fd: Int): ByteArray?
    external fun createFile(folder: Int, name: ByteArray, mode: Int): Int
    external fun createFolder(folder: Int, name: ByteArray, mode: Int): Int
    external fun createLink(folder: Int, name: ByteArray, target: ByteArray): Int
    external fun remove(folder: Int, name: ByteArray, isFolder: Boolean): Int
    external fun rename(fromFolder: Int, from: ByteArray, toFolder: Int, to: ByteArray, replace: Boolean): Int
}
