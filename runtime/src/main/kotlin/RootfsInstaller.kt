package io.github.xlulx.pagurus.runtime

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.util.Properties

/**
 * An install unpacks into staging and swaps in, so a failure never leaves a half-written rootfs. Replacing a rootfs
 * keeps its home folders and the files behind their hard links ([HardLinks]): they wait in `rootfs.keep/` while the
 * rootfs is swapped, so an install cut short there finds them again.
 */
class RootfsInstaller internal constructor(
    private val baseDir: File,
    private val move: (File, File) -> Boolean,
) {
    constructor(baseDir: File) : this(baseDir, { from, to -> from.renameTo(to) })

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

    /** Null also when a previous install was cut short. */
    fun installed(): Installed? {
        if (!marker.isFile || !rootfsDir.isDirectory) return null
        val props = Properties().apply { marker.inputStream().use { load(it) } }
        val version = props.getProperty("version") ?: return null
        val sha256 = props.getProperty("sha256") ?: return null
        // Rootfs installed before formats were recorded are format 1.
        val format = props.getProperty("format")?.toIntOrNull() ?: 1
        return Installed(version, sha256, format)
    }

    /** [beforeReplace] runs before anything of the old rootfs changes: the place to stop processes that use it. */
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
        // Until then, a failure puts the previous rootfs back.
        var replaced = false
        try {
            archive.inputStream().use { RootfsArchive.extract(it, stagingDir, progress) }
            validate(stagingDir)
            beforeReplace()
            val previousMarker = marker.takeIf { it.isFile }?.readBytes()
            // The marker goes first: with it gone, a crash between the renames
            // below reads as "nothing installed" instead of a mixed state.
            marker.delete()
            val swap = Swap()
            try {
                moveHomesAside()
                swap.kept += KEPT.filter { Files.exists(File(keepDir, it.path).toPath(), NOFOLLOW_LINKS) }
                validateKeptLinks(swap.kept)
                FileTrees.deleteRecursively(oldDir)
                if (rootfsDir.exists()) {
                    if (!move(rootfsDir, oldDir)) throw IOException("cannot move the old rootfs aside")
                    swap.movedAside = true
                }
                if (!move(stagingDir, rootfsDir)) throw IOException("cannot move the new rootfs into place")
                swap.movedIn = true
                moveHomesBack(swap)
            } catch (e: Exception) {
                runCatching { rollBack(previousMarker, swap) }.onFailure(e::addSuppressed)
                throw e
            }
            // The old rootfs's own hard-linked files go now: it cannot come back after this.
            replaced = true
            HardLinks.removeUnreferenced(rootfsDir, KEPT.filter { it.path != HardLinks.FOLDER }.map { File(rootfsDir, it.path) })
            writeMarker(version, actual)
            FileTrees.deleteRecursively(keepDir)
        } finally {
            FileTrees.deleteRecursively(stagingDir)
            // Kept if it could not be put back, for [leftovers] to clean up.
            if (replaced) FileTrees.deleteRecursively(oldDir)
        }
        return Installed(version, actual)
    }

    /** What one install has changed so far: a leftover `rootfs.old` from an earlier one is not its to put back. */
    private class Swap {
        var movedAside = false
        var movedIn = false
        val added = mutableListOf<File>()

        /** The folders that hold the user's files, not the image's. */
        val kept = mutableListOf<Kept>()
    }

    /** The previous rootfs, its homes and its marker, as they were before the install began to swap. */
    private fun rollBack(previousMarker: ByteArray?, swap: Swap) {
        if (swap.movedIn) {
            // A folder the old rootfs did not have stays out of it.
            moveHomesAside(swap.kept)
            // Entries the new image gave /home: the old rootfs never had them.
            for (entry in swap.added) FileTrees.deleteRecursively(File(File(keepDir, "home"), entry.name))
            FileTrees.deleteRecursively(rootfsDir)
        }
        if (swap.movedAside && !move(oldDir, rootfsDir)) throw IOException("cannot move the old rootfs back")
        // With no rootfs to go back to, the homes wait in rootfs.keep/ for the next install.
        if (!rootfsDir.exists()) return
        moveHomesBack()
        // A leftover must stay recoverable and prevent publishing the marker.
        Files.deleteIfExists(keepDir.toPath())
        if (previousMarker != null) {
            val tmp = File(baseDir, "rootfs.properties.tmp")
            tmp.writeBytes(previousMarker)
            if (!tmp.renameTo(marker)) throw IOException("cannot write ${marker.name}")
        }
    }

    /** Unless an install cut short already left them there: the rootfs on disk then has the image's, not the user's. */
    private fun moveHomesAside(folders: List<Kept> = KEPT) {
        keepDir.mkdirs()
        val keptRoot = File(keepDir, "root")
        if (legacyKeptHome.exists() && !keptRoot.exists() && !move(legacyKeptHome, keptRoot)) {
            throw IOException("cannot move ${legacyKeptHome.name}")
        }
        for (folder in folders) {
            val kept = File(keepDir, folder.path)
            val current = File(rootfsDir, folder.path)
            if (Files.exists(kept.toPath(), NOFOLLOW_LINKS)) continue
            if ((Files.isSymbolicLink(current.toPath()) || current.isDirectory) && !move(current, kept)) {
                throw IOException("cannot move /${folder.path} aside")
            }
        }
    }

    private fun validateKeptLinks(folders: List<Kept>) {
        val root = keepDir.toPath()
        for (folder in folders) {
            val link = root.resolve(folder.path)
            if (!Files.isSymbolicLink(link)) continue
            val target = Files.readSymbolicLink(link)
            // Only relative paths wholly inside another preserved directory survive the swap.
            var current = root
            val keptHome = folders.any { it.path != HardLinks.FOLDER && target.normalize().startsWith(it.path) }
            if (folder.path == HardLinks.FOLDER || target.isAbsolute || !keptHome) {
                throw IOException("cannot preserve /${folder.path} and its target")
            }
            for (name in target) {
                current = current.resolve(name).normalize()
                if (!current.startsWith(root) || !Files.isDirectory(current, NOFOLLOW_LINKS)) {
                    throw IOException("cannot preserve /${folder.path} and its target")
                }
            }
        }
    }

    /** Each step leaves the user's files in `rootfs.keep/` until a single rename moves them in. */
    private fun moveHomesBack(install: Swap? = null) {
        // Merge image entries while the target of a relative home link is still in keepDir.
        for (folder in KEPT.sortedByDescending { it.addImageEntries }) {
            val kept = File(keepDir, folder.path)
            if (!Files.exists(kept.toPath(), NOFOLLOW_LINKS)) continue
            val image = File(rootfsDir, folder.path)
            if (install != null && folder.addImageEntries) {
                image.listFiles()?.filter { !Files.exists(File(kept, it.name).toPath(), NOFOLLOW_LINKS) }?.forEach {
                    if (!move(it, File(kept, it.name))) throw IOException("cannot keep /${folder.path}/${it.name}")
                    install.added += it
                }
            }
            FileTrees.deleteRecursively(image)
            if (!move(kept, image)) throw IOException("cannot move /${folder.path} into the new rootfs")
        }
    }

    /** Each step runs once, in order, and the format is recorded after each. */
    fun migrate(steps: Map<Int, (File) -> Unit> = MIGRATIONS) {
        val installed = installed() ?: return
        for (format in installed.format + 1..steps.keys.plus(FORMAT).max()) {
            steps[format]?.invoke(rootfsDir)
            writeMarker(installed.version, installed.sha256, format)
        }
    }

    /** Deleting these while an install runs would break that install. */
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

    private class Kept(val path: String, val addImageEntries: Boolean)

    companion object {
        private val KEPT = listOf(
            Kept("root", addImageEntries = false),
            Kept("home", addImageEntries = true),
            Kept(HardLinks.FOLDER, addImageEntries = false),
        )

        /** Raise it with a step in [MIGRATIONS]. */
        const val FORMAT = 1

        val MIGRATIONS: Map<Int, (File) -> Unit> = emptyMap()
    }
}
