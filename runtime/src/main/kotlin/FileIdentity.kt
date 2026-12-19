package io.github.xlulx.pagurus.runtime

import java.io.File

/** An inode is reused by later files; with its generation it names one file. Unreadable files have generation 0. */
data class FileIdentity(val inode: Long, val generation: Long)

interface FileIdentities {
    /** Of the entry at [file], not through a link there; null for a link or what cannot be looked at. */
    fun of(file: File): FileIdentity?

    /** Of the file open as [fd]. */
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
