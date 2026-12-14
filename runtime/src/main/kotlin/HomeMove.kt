package io.github.xlulx.pagurus.runtime

import java.io.File
import java.io.IOException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.SimpleFileVisitor
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.BasicFileAttributes

/**
 * Runs when a rootfs gains the user (an update from an older rootfs keeps /root). What the new home already has stays
 * in /root. Every step can run again, so a move cut short goes on the next time.
 */
object HomeMove {
    /** Written once everything has moved. */
    const val MARKER = ".local/state/pagurus/home-moved"

    /** Claude Code keeps conversations by working directory: /root, then /home/pagurus. */
    private const val OLD_PROJECT = "-root"
    private const val NEW_PROJECT = "-home-pagurus"

    /** The app's own conversation folders, `~/agents/<id>`, have a project each. */
    private const val OLD_FOLDERS = "-root-agents-"
    private const val NEW_FOLDERS = "-home-pagurus-agents-"

    fun run(rootfs: File, user: GuestUser = GuestUser.PAGURUS) {
        val to = File(rootfs, user.home.removePrefix("/"))
        val marker = File(to, MARKER)
        if (!to.isDirectory || exists(marker)) return
        val from = File(rootfs, GuestUser.ROOT.home.removePrefix("/"))
        for (entry in from.listFiles().orEmpty().sortedBy { it.name }) {
            val target = File(to, entry.name)
            if (exists(target)) continue
            if (!entry.renameTo(target)) throw IOException("cannot move /root/${entry.name}")
        }
        moveConversations(File(to, ".claude/projects"))
        fixSymlinks(from, to, user.home)
        marker.parentFile!!.mkdirs()
        marker.writeText("")
    }

    private fun moveConversations(projects: File) {
        for (folder in projects.listFiles { file -> file.isDirectory && file.name.startsWith(OLD_FOLDERS) }.orEmpty()) {
            val target = File(projects, NEW_FOLDERS + folder.name.removePrefix(OLD_FOLDERS))
            if (!exists(target) && !folder.renameTo(target)) throw IOException("cannot move conversation ${folder.name}")
        }
        val old = File(projects, OLD_PROJECT)
        if (!old.isDirectory) return
        val new = File(projects, NEW_PROJECT).apply { mkdirs() }
        for (entry in old.listFiles().orEmpty()) {
            val target = File(new, entry.name)
            if (!exists(target) && !entry.renameTo(target)) throw IOException("cannot move conversation ${entry.name}")
        }
        old.delete()
    }

    /** proot shows links by guest path; ones made with --link2symlink may hold the host path. */
    private fun fixSymlinks(from: File, to: File, home: String) {
        val prefixes = listOf(GuestUser.ROOT.home to home, from.path to to.path)
        Files.walkFileTree(to.toPath(), object : SimpleFileVisitor<Path>() {
            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                if (attrs.isSymbolicLink) fix(file)
                return FileVisitResult.CONTINUE
            }

            override fun visitFileFailed(file: Path, exc: IOException): FileVisitResult = FileVisitResult.CONTINUE

            private fun fix(link: Path) {
                val target = Files.readSymbolicLink(link).toString()
                for ((old, new) in prefixes) {
                    if (target != old && !target.startsWith("$old/")) continue
                    val rest = target.removePrefix(old)
                    val name = rest.removePrefix("/").substringBefore('/')
                    // Only entries that moved: the rest of /root is still there.
                    if (name.isEmpty() || exists(File(from, name)) || !exists(File(to, name))) return
                    // Replaced in one rename: a move cut short never finds it gone.
                    val replacement = newLink(link, Paths.get(new + rest))
                    try {
                        Files.move(replacement, link, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                    } catch (e: IOException) {
                        Files.deleteIfExists(replacement)
                        throw e
                    }
                    return
                }
            }
        })
    }

    /** A short name, so a link near the length limit still has room, and a fresh one: nothing there is replaced. */
    private fun newLink(beside: Path, target: Path): Path {
        for (i in 0 until 1000) {
            try {
                return Files.createSymbolicLink(beside.resolveSibling(".pagurus-link-$i"), target)
            } catch (e: FileAlreadyExistsException) {
                continue
            }
        }
        throw IOException("no free name beside $beside")
    }

    private fun exists(file: File) = Files.exists(file.toPath(), LinkOption.NOFOLLOW_LINKS)
}
