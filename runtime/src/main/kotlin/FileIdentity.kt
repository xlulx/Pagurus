package io.github.xlulx.pagurus.runtime

import java.io.File

/** An inode is reused by later files; with its generation it names one file. */
data class FileIdentity(val inode: Long, val generation: Long)

interface FileIdentities {
    /**
     * Of the file or folder at [file], not through a link there. Null for anything else, and for what cannot be
     * opened for reading, as its generation cannot be read then.
     */
    fun of(file: File): FileIdentity?

    /** Of the file or folder open as [fd]. */
    fun of(fd: Int): FileIdentity?
}

object NativeFileIdentities : FileIdentities {
    private val loaded = runCatching { System.loadLibrary("pagurus") }.isSuccess

    private external fun nativeOfPath(path: ByteArray): LongArray?

    private external fun nativeOfDescriptor(fd: Int): LongArray?

    override fun of(file: File): FileIdentity? = if (loaded) identity(nativeOfPath(file.path.toByteArray())) else null

    override fun of(fd: Int): FileIdentity? = if (loaded) identity(nativeOfDescriptor(fd)) else null

    private fun identity(values: LongArray?) = values?.let { FileIdentity(it[0], it[1]) }
}
