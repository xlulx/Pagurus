package io.github.xlulx.pagurus.runtime

import java.io.File
import java.io.IOException
import java.util.Properties

/**
 * Installs, replaces and removes the rootfs under [baseDir] (`rootfs/`, `rootfs.staging/`, `rootfs.properties`).
 * An install unpacks into staging and swaps in, so a failure never leaves a half-written rootfs. Replacing a rootfs
 * keeps its home folders (/root and /home) and the files behind their hard links ([HardLinks]): they wait in
 * `rootfs.keep/` while the rootfs is swapped, so an install cut short there finds them again.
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
    private val keepDir get() = File(baseDir, "rootfs.keep")

    /** Where an older app kept /root. */
    private val legacyKeptHome get() = File(baseDir, "home.keep")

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
     * Verifies, unpacks and installs [archive], replacing the previous rootfs but keeping its home folders.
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
            moveHomesAside()
            FileTrees.deleteRecursively(oldDir)
            if (rootfsDir.exists() && !rootfsDir.renameTo(oldDir)) {
                throw IOException("cannot move the old rootfs aside")
            }
            if (!stagingDir.renameTo(rootfsDir)) throw IOException("cannot move the new rootfs into place")
            moveHomesBack()
            HardLinks.removeUnreferenced(rootfsDir, KEPT.filter { it.path != HardLinks.FOLDER }.map { File(rootfsDir, it.path) })
            writeMarker(version, actual)
            FileTrees.deleteRecursively(keepDir)
        } finally {
            FileTrees.deleteRecursively(stagingDir)
            FileTrees.deleteRecursively(oldDir)
        }
        return Installed(version, actual)
    }

    /**
     * Moves the rootfs's home folders to `rootfs.keep/`, unless an install cut short already left them there (the
     * rootfs on disk then has the image's, not the user's).
     */
    private fun moveHomesAside() {
        keepDir.mkdirs()
        val keptRoot = File(keepDir, "root")
        if (legacyKeptHome.exists() && !keptRoot.exists() && !legacyKeptHome.renameTo(keptRoot)) {
            throw IOException("cannot move ${legacyKeptHome.name}")
        }
        for (folder in KEPT) {
            val kept = File(keepDir, folder.path)
            val current = File(rootfsDir, folder.path)
            if (!kept.exists() && current.isDirectory && !current.renameTo(kept)) {
                throw IOException("cannot move /${folder.path} aside")
            }
        }
    }

    /**
     * Puts the kept home folders into the new rootfs in place of the image's. Each step leaves the user's files
     * in `rootfs.keep/` until a single rename moves them in.
     */
    private fun moveHomesBack() {
        for (folder in KEPT) {
            val kept = File(keepDir, folder.path)
            if (!kept.isDirectory) continue
            val image = File(rootfsDir, folder.path)
            if (folder.addImageEntries) {
                image.listFiles()?.filter { !File(kept, it.name).exists() }?.forEach {
                    if (!it.renameTo(File(kept, it.name))) throw IOException("cannot keep /${folder.path}/${it.name}")
                }
            }
            FileTrees.deleteRecursively(image)
            if (!kept.renameTo(image)) throw IOException("cannot move /${folder.path} into the new rootfs")
        }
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

    /** What an install cut short leaves; deleting it while an install runs would break that install. */
    fun leftovers(): List<File> = listOf(stagingDir, oldDir)

    fun uninstall() {
        marker.delete()
        FileTrees.deleteRecursively(keepDir)
        FileTrees.deleteRecursively(legacyKeptHome)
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

    /** A folder an update keeps. With [addImageEntries], the image's entries it lacks are added (a new user's home). */
    private class Kept(val path: String, val addImageEntries: Boolean)

    companion object {
        /** /root replaces the image's; each folder of /home replaces the image's folder of that name. */
        private val KEPT = listOf(
            Kept("root", addImageEntries = false),
            Kept("home", addImageEntries = true),
            Kept(HardLinks.FOLDER, addImageEntries = false),
        )

        /** The rootfs layout this app expects; raise it with a step in [MIGRATIONS]. */
        const val FORMAT = 1

        val MIGRATIONS: Map<Int, (File) -> Unit> = emptyMap()
    }
}
