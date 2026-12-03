package io.github.xlulx.pagurus.runtime

import java.io.File
import java.io.IOException
import java.util.Properties

/**
 * Installs, replaces and removes the rootfs under [baseDir] (`rootfs/`, `rootfs.staging/`, `rootfs.properties`).
 * An install unpacks into staging and swaps in, so a failure never leaves a half-written rootfs. Replacing a rootfs
 * keeps its home folder (/root): it waits in `home.keep/` while the rootfs is swapped, so an install cut short
 * there finds it again.
 */
class RootfsInstaller(private val baseDir: File) {
    /** [format]: the layout version the app last brought this rootfs to (see [migrate]). */
    data class Installed(val version: String, val sha256: String, val format: Int = FORMAT)

    class ChecksumMismatchException(val expected: String, val actual: String) :
        IOException("rootfs checksum mismatch: expected $expected, got $actual")

    class InvalidRootfsException(message: String) : IOException(message)

    val rootfsDir: File get() = File(baseDir, "rootfs")
    private val stagingDir get() = File(baseDir, "rootfs.staging")
    private val oldDir get() = File(baseDir, "rootfs.old")
    private val marker get() = File(baseDir, "rootfs.properties")
    private val keptHome get() = File(baseDir, "home.keep")

    /** The installed rootfs, or null when there is none (or a previous install was cut short). */
    fun installed(): Installed? {
        if (!marker.isFile || !rootfsDir.isDirectory) return null
        val props = Properties().apply { marker.inputStream().use { load(it) } }
        val version = props.getProperty("version") ?: return null
        val sha256 = props.getProperty("sha256") ?: return null
        // Rootfs installed before formats were recorded are format 1.
        val format = props.getProperty("format")?.toIntOrNull() ?: 1
        return Installed(version, sha256, format)
    }

    /**
     * Verifies, unpacks and installs [archive], replacing the previous rootfs but keeping its home folder.
     * [beforeReplace] runs once the new rootfs is unpacked, before anything of the old one changes: the place to
     * stop processes that use it.
     */
    fun install(
        archive: File,
        expectedSha256: String,
        version: String,
        progress: RootfsArchive.Progress? = null,
        beforeReplace: () -> Unit = {},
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
            beforeReplace()
            // The marker goes first: with it gone, a crash between the renames
            // below reads as "nothing installed" instead of a mixed state.
            marker.delete()
            keepHome()
            FileTrees.deleteRecursively(oldDir)
            if (rootfsDir.exists() && !rootfsDir.renameTo(oldDir)) {
                throw IOException("cannot move the old rootfs aside")
            }
            if (!stagingDir.renameTo(rootfsDir)) throw IOException("cannot move the new rootfs into place")
            writeMarker(version, actual)
            FileTrees.deleteRecursively(keptHome)
        } finally {
            FileTrees.deleteRecursively(stagingDir)
            FileTrees.deleteRecursively(oldDir)
        }
        return Installed(version, actual)
    }

    /**
     * Moves the home folder into the unpacked rootfs: the old rootfs's /root, or one an earlier install left in
     * `home.keep/` when it was cut short (the rootfs's /root is then the new image's, not the user's).
     */
    private fun keepHome() {
        val home = File(rootfsDir, "root")
        if (!keptHome.exists() && home.isDirectory && !home.renameTo(keptHome)) {
            throw IOException("cannot move the home folder aside")
        }
        if (!keptHome.isDirectory) return
        val target = File(stagingDir, "root")
        FileTrees.deleteRecursively(target)
        if (!keptHome.renameTo(target)) throw IOException("cannot move the home folder into the new rootfs")
    }

    /**
     * Brings an installed rootfs of an older format up to [FORMAT]: each step in [steps] (by the format it
     * leads to) runs once, in order, and the format is recorded after each.
     */
    fun migrate(steps: Map<Int, (File) -> Unit> = MIGRATIONS) {
        val installed = installed() ?: return
        for (format in installed.format + 1..steps.keys.plus(FORMAT).max()) {
            steps[format]?.invoke(rootfsDir)
            writeMarker(installed.version, installed.sha256, format)
        }
    }

    /** Removes the installed rootfs, its home folder included, and anything a cut-short install left behind. */
    fun uninstall() {
        marker.delete()
        FileTrees.deleteRecursively(keptHome)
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

    private fun writeMarker(version: String, sha256: String, format: Int = FORMAT) {
        val props = Properties().apply {
            setProperty("version", version)
            setProperty("sha256", sha256)
            setProperty("format", format.toString())
        }
        val tmp = File(baseDir, "rootfs.properties.tmp")
        tmp.outputStream().use { props.store(it, "Installed Pagurus rootfs") }
        if (!tmp.renameTo(marker)) throw IOException("cannot write ${marker.name}")
    }

    companion object {
        /** The rootfs layout this app expects; raise it with a step in [MIGRATIONS]. */
        const val FORMAT = 1

        /** Steps that bring a rootfs to a format, by that format (none yet). */
        val MIGRATIONS: Map<Int, (File) -> Unit> = emptyMap()
    }
}
