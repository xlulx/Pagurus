package io.github.xlulx.pagurus.runtime

import java.io.File
import java.io.IOException
import java.nio.file.AccessDeniedException

/**
 * What `tar --list --verbose --numeric-owner --quoting-style=c` says is in a backup. Names are kept a character per
 * byte, as they need not be UTF-8.
 */
internal class BackupListing {
    /** Once extracted. */
    var onDisk = 0L
        private set

    /** Those in it, those entries are in, and those hard links lead into. */
    private val folders = HashSet<String>()
    private val links = HashSet<String>()
    private var kept = 0L

    fun add(line: String) {
        onDisk += onDisk(line)
        val (name, end) = quoted(line, 0)
        keep(folders, if (line[0] == 'd') parts(name) else parts(name).dropLast(1))
        if (line[0] == 'l' || line[0] == 'h') keep(links, parts(name))
        if (line[0] == 'h') keep(folders, parts(quoted(line, end).first).dropLast(1))
    }

    private fun keep(paths: HashSet<String>, parts: List<String>) {
        val path = parts.joinToString("/")
        if (path.isEmpty() || !paths.add(path)) return
        kept += path.length + PATH_COST
        if (kept > MAX_KEPT) throw IOException("too many folders and links")
    }

    /**
     * Throws when tar would extract something through a link, or put a folder in its place: one in [home], or one the
     * backup itself brings, which can lead to one in the home. Returns the home's identity, for [HomeBackup.restoreCommand].
     */
    fun check(rootfs: File, home: String): String = LinuxFiles(rootfs).use { linux ->
        val top = linux.find(home) ?: throw IOException("$home is missing")
        for (folder in folders) linux.scoped {
            var at: LinuxFiles.Entry? = top
            val path = StringBuilder()
            for (name in folder.split('/')) {
                if (path.isNotEmpty()) path.append('/')
                path.append(name)
                if (path.toString() in links) refuse("${shown(path)} is both a folder and a link in it.")
                at = try {
                    at?.takeIf { it.isFolder }?.let { linux.child(it, bytes(name)) }
                } catch (e: AccessDeniedException) {
                    refuse("${shown(path)} in your home cannot be opened.")
                }
                if (at?.isLink == true) {
                    refuse("${shown(path)} is a folder in it, but a link in your home. Rename or remove the link, then restore again.")
                }
            }
        }
        top.deviceAndInode
    }

    private fun refuse(reason: String): Nothing = throw IOException("The backup was not restored: $reason")

    companion object {
        /** Two of the longest paths Linux takes, each byte written as `\ooo`, and what else a line has. */
        const val MAX_LINE = 2 * 4 * 4096 + 256

        private const val BLOCK = 4096L
        private const val MAX_KEPT = 64L shl 20
        private const val PATH_COST = 100
        private val SIZE = Regex("""^\S+\s+\S+\s+(\d+)\s""")
        private val ESCAPES = mapOf('a' to 7, 'b' to 8, 't' to 9, 'n' to 10, 'v' to 11, 'f' to 12, 'r' to 13)

        /** At least a block per entry, and its size in whole blocks. */
        fun onDisk(line: String): Long {
            val size = SIZE.find(line)?.groupValues?.get(1)?.toLongOrNull() ?: 0
            return maxOf(1, (size + BLOCK - 1) / BLOCK) * BLOCK
        }

        /** The first name in quotes from [from] on, and where the line goes on after it. */
        private fun quoted(line: String, from: Int): Pair<String, Int> {
            val name = StringBuilder()
            var at = line.indexOf('"', from) + 1
            if (at == 0) throw IOException("no name")
            while (at < line.length) {
                val c = line[at++]
                if (c == '"') return name.toString() to at
                if (c != '\\') {
                    name.append(c)
                    continue
                }
                val octal = line.substring(at, minOf(at + 3, line.length)).takeIf { it.length == 3 && it.all { digit -> digit in '0'..'7' } }
                if (octal != null) {
                    name.append((octal.toInt(8) and 0xFF).toChar())
                    at += 3
                } else {
                    val escaped = line.getOrNull(at++) ?: break
                    name.append(ESCAPES[escaped]?.toChar() ?: escaped)
                }
            }
            throw IOException("a name without an end")
        }

        /** Of the path tar extracts to: it leaves out a leading "/", and what is before a "..". */
        private fun parts(name: String): List<String> {
            val parts = name.split('/')
            return parts.drop(parts.lastIndexOf("..") + 1).filter { it.isNotEmpty() && it != "." }
        }

        private fun bytes(name: String) = name.toByteArray(Charsets.ISO_8859_1)

        private fun shown(path: CharSequence) = "~/" + bytes(path.toString()).decodeToString()
    }
}
