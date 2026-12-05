package io.github.xlulx.pagurus.runtime

import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.archivers.tar.TarConstants
import org.apache.commons.compress.compressors.xz.XZCompressorOutputStream
import java.io.ByteArrayOutputStream
import java.io.File

/** Builds small .tar.xz archives for tests, entry by entry. */
class TestArchive {
    private val bytes = ByteArrayOutputStream()
    private val tar = TarArchiveOutputStream(XZCompressorOutputStream(bytes)).apply {
        setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX)
    }

    fun dir(name: String) = apply {
        tar.putArchiveEntry(TarArchiveEntry(name.trimEnd('/') + "/"))
        tar.closeArchiveEntry()
    }

    fun file(name: String, text: String, mode: Int = 0b110_100_100) = apply {
        val data = text.toByteArray()
        val entry = TarArchiveEntry(name).apply {
            size = data.size.toLong()
            this.mode = mode
        }
        tar.putArchiveEntry(entry)
        tar.write(data)
        tar.closeArchiveEntry()
    }

    fun symlink(name: String, target: String) = apply {
        val entry = TarArchiveEntry(name, TarConstants.LF_SYMLINK).apply { linkName = target }
        tar.putArchiveEntry(entry)
        tar.closeArchiveEntry()
    }

    fun hardlink(name: String, target: String) = apply {
        val entry = TarArchiveEntry(name, TarConstants.LF_LINK).apply { linkName = target }
        tar.putArchiveEntry(entry)
        tar.closeArchiveEntry()
    }

    fun bytes(): ByteArray {
        tar.finish()
        tar.close()
        return bytes.toByteArray()
    }

    fun writeTo(file: File): File = file.apply { writeBytes(bytes()) }

    companion object {
        /** The smallest archive [RootfsInstaller] accepts as a rootfs. */
        fun minimalRootfs(marker: String = "1") = TestArchive()
            .dir("./")
            .dir("./usr/bin")
            .file("./usr/bin/bash", "#!bash $marker", 0b111_101_101)
            .symlink("./usr/bin/sh", "bash")
            .symlink("./bin", "usr/bin")
            .file("./etc/os-release", "ID=debian\n")
    }
}
