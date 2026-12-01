package io.github.xlulx.pagurus.runtime

import java.io.File
import java.io.IOException
import java.util.Properties

/**
 * Installs, replaces and removes the rootfs under [baseDir] (`rootfs/`, `rootfs.staging/`, `rootfs.properties`).
 * An install unpacks into staging and swaps in, so a failure never leaves a half-written rootfs.
 */
class RootfsInstaller(private val baseDir: File) {
    data class Installed(val version: String, val sha256: String)

    class ChecksumMismatchException(val expected: String, val actual: String) :
        IOException("rootfs checksum mismatch: expected $expected, got $actual")

    class InvalidRootfsException(message: String) : IOException(message)

    val rootfsDir: File get() = File(baseDir, "rootfs")
    private val stagingDir get() = File(baseDir, "rootfs.staging")
    private val oldDir get() = File(baseDir, "rootfs.old")
    private val marker get() = File(baseDir, "rootfs.properties")

    /** The installed rootfs, or null when there is none (or a previous install was cut short). */
    fun installed(): Installed? {
        if (!marker.isFile || !rootfsDir.isDirectory) return null
        val props = Properties().apply { marker.inputStream().use { load(it) } }
        val version = props.getProperty("version") ?: return null
        val sha256 = props.getProperty("sha256") ?: return null
        return Installed(version, sha256)
    }

    /**
     * Verifies, unpacks and installs [archive], replacing the previous rootfs, home included (keeping it is
     * still to do).
     */
    fun install(
        archive: File,
        expectedSha256: String,
        version: String,
        progress: RootfsArchive.Progress? = null,
    ): Installed {
        val actual = FileTrees.sha256(archive)
        if (!actual.equals(expectedSha256.trim(), ignoreCase = true)) {
            throw ChecksumMismatchException(expectedSha256.trim().lowercase(), actual)
        }
        baseDir.mkdirs()
        FileTrees.deleteRecursively(stagingDir)
        try {
            archive.inputStream().use { RootfsArchive.extract(it, stagingDir, progress) }
            validate(stagingDir)
            // The marker goes first: with it gone, a crash between the renames
            // below reads as "nothing installed" instead of a mixed state.
            marker.delete()
            FileTrees.deleteRecursively(oldDir)
            if (rootfsDir.exists() && !rootfsDir.renameTo(oldDir)) {
                throw IOException("cannot move the old rootfs aside")
            }
            if (!stagingDir.renameTo(rootfsDir)) throw IOException("cannot move the new rootfs into place")
            writeMarker(version, actual)
        } finally {
            FileTrees.deleteRecursively(stagingDir)
            FileTrees.deleteRecursively(oldDir)
        }
        return Installed(version, actual)
    }

    /** Removes the installed rootfs and anything a cut-short install left behind. */
    fun uninstall() {
        marker.delete()
        FileTrees.deleteRecursively(rootfsDir)
        FileTrees.deleteRecursively(stagingDir)
        FileTrees.deleteRecursively(oldDir)
    }

    private fun validate(dir: File) {
        // Debian has merged /usr: /bin is a symlink to usr/bin, so check the real path.
        for (path in listOf("usr/bin/sh", "usr/bin/bash", "etc/os-release")) {
            if (!File(dir, path).exists()) throw InvalidRootfsException("not a rootfs: $path is missing")
        }
    }

    private fun writeMarker(version: String, sha256: String) {
        val props = Properties().apply {
            setProperty("version", version)
            setProperty("sha256", sha256)
        }
        val tmp = File(baseDir, "rootfs.properties.tmp")
        tmp.outputStream().use { props.store(it, "Installed Pagurus rootfs") }
        if (!tmp.renameTo(marker)) throw IOException("cannot write ${marker.name}")
    }
}
