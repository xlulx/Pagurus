package io.github.xlulx.pagurus.runtime

import java.io.File
import java.io.IOException
import java.nio.file.AccessDeniedException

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

    private const val PRIVATE_FOLDER = 0b111_000_000
    private const val PRIVATE_FILE = 0b110_000_000

    fun run(rootfs: File, user: GuestUser = GuestUser.PAGURUS) {
        if (rootfs.isDirectory) LinuxFiles(rootfs).use { Move(it, user.home).run() }
    }

    private class Move(private val linux: LinuxFiles, private val home: String) {
        fun run() {
            val to = linux.find(home)?.takeIf { it.isFolder } ?: return
            if (linux.find(MARKER, from = to, followLast = false) != null) return
            val from = linux.find(GuestUser.ROOT.home)?.takeIf { it.isFolder }
            if (from != null) moveAll(from, to)
            linux.find(".claude/projects", from = to)?.takeIf { it.isFolder }?.let(::moveConversations)
            fixLinks(from, to, to)
            val state = linux.makeFolders(MARKER.substringBeforeLast('/'), PRIVATE_FOLDER, from = to)
            linux.createFile(state, MARKER.substringAfterLast('/'), PRIVATE_FILE)
        }

        /** But not over what [to] has. */
        private fun moveAll(from: LinuxFiles.Entry, to: LinuxFiles.Entry) {
            for (name in from.rawNames()) linux.scoped {
                val entry = linux.child(from, name)
                if (entry != null && linux.child(to, name) == null) linux.move(entry, to, name)
            }
        }

        private fun moveConversations(projects: LinuxFiles.Entry) {
            for (name in projects.names().filter { it.startsWith(OLD_FOLDERS) }) linux.scoped {
                val folder = linux.child(projects, name)
                val new = NEW_FOLDERS + name.removePrefix(OLD_FOLDERS)
                if (folder != null && linux.find(name, from = projects)?.isFolder == true && linux.child(projects, new) == null) {
                    linux.move(folder, projects, new)
                }
            }
            val old = linux.find(OLD_PROJECT, from = projects)?.takeIf { it.isFolder } ?: return
            moveAll(old, linux.makeFolders(NEW_PROJECT, PRIVATE_FOLDER, from = projects))
            val entry = linux.child(projects, OLD_PROJECT)
            if (old.isEmpty() && entry != null) {
                if (entry.isLink) linux.delete(entry) else linux.deleteEmptyFolder(entry)
            }
        }

        /** proot shows links by guest path; ones made with --link2symlink may hold the host path. */
        private val prefixes = (listOf("") + linux.rootfsPaths).map { characters(it + GuestUser.ROOT.home) to characters(it + home) }

        private fun fixLinks(from: LinuxFiles.Entry?, to: LinuxFiles.Entry, folder: LinuxFiles.Entry) {
            val names = try {
                folder.rawNames()
            } catch (e: AccessDeniedException) {
                return
            }
            for (name in names) linux.scoped {
                val entry = try {
                    linux.child(folder, name)
                } catch (e: AccessDeniedException) {
                    null
                }
                when {
                    entry == null -> Unit
                    entry.isFolder -> fixLinks(from, to, entry)
                    entry.isLink -> fix(from, to, folder, entry)
                }
            }
        }

        private fun fix(from: LinuxFiles.Entry?, to: LinuxFiles.Entry, folder: LinuxFiles.Entry, link: LinuxFiles.Entry) {
            val target = String(NativeFiles.readLink(link.fd) ?: return, Charsets.ISO_8859_1)
            val (old, new) = prefixes.firstOrNull { (old) -> target == old || target.startsWith("$old/") } ?: return
            val rest = target.removePrefix(old)
            val name = rest.removePrefix("/").substringBefore('/')
            if (name.isEmpty() || name == "." || name == "..") return
            // Only entries that moved: the rest of /root is still there.
            val entry = name.toByteArray(Charsets.ISO_8859_1)
            if (from != null && linux.child(from, entry) != null || linux.child(to, entry) == null) return
            // Replaced in one rename: a move cut short never finds it gone.
            val replacement = linux.createLink(folder, LinuxFiles.freshName(), (new + rest).toByteArray(Charsets.ISO_8859_1))
            try {
                linux.checkInPlace(link, folder)
                linux.move(replacement, folder, link.rawName, replace = true)
            } catch (e: IOException) {
                runCatching { linux.delete(replacement) }
                throw e
            }
        }

        /** Of a path's bytes, one each: Linux names need not be UTF-8. */
        private fun characters(path: String) = String(path.toByteArray(), Charsets.ISO_8859_1)
    }
}
