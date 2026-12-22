package io.github.xlulx.pagurus.agent

import io.github.xlulx.pagurus.runtime.LinuxFiles
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.URLDecoder

object FileLinks {
    fun paths(markdown: String): List<String> {
        val prose = markdown.replace(FENCE, "").replace(INLINE_CODE, "")
        return LINK.findAll(prose).mapNotNull { guestPath(it.groupValues[1]) }.distinct().toList()
    }

    /** Whether [target] means a file in the Linux environment, a valid one or not: no other app should get it. */
    fun isGuestTarget(target: String): Boolean {
        val path = target.trim().removeSurrounding("<", ">")
        return path.startsWith("file://") || path.startsWith("/") && !path.startsWith("//")
    }

    fun guestPath(target: String): String? {
        val path = target.trim().removeSurrounding("<", ">").removePrefix("file://")
        if (!path.startsWith("/") || path.startsWith("//")) return null
        val decoded = runCatching { URLDecoder.decode(path.replace("+", "%2B"), "UTF-8") }.getOrNull() ?: return null
        return normalized(decoded)
    }

    /** [path] without `.`, `..` and empty parts; null for the root, or for a path no file can have. */
    private fun normalized(path: String): String? {
        if ('\u0000' in path) return null
        val parts = ArrayDeque<String>()
        for (part in path.split('/')) {
            when (part) {
                "", "." -> {}
                ".." -> parts.removeLastOrNull()
                else -> parts.addLast(part)
            }
        }
        return if (parts.isEmpty()) null else parts.joinToString("/", prefix = "/")
    }

    /**
     * The file at [guestPath] in [rootfs], where its links lead in Linux: never out of [rootfs]. [guestPath] is one
     * [paths] or [guestPath] gave: it is not decoded again. Null when there is none to read.
     */
    fun open(rootfs: File, guestPath: String): InputStream? = file(rootfs, guestPath) { it.read() }

    fun size(rootfs: File, guestPath: String): Long? = file(rootfs, guestPath) { it.size }

    private fun <T : Any> file(rootfs: File, guestPath: String, use: (LinuxFiles.Entry) -> T): T? {
        val path = guestPath.takeIf { it.startsWith("/") }?.let(::normalized) ?: return null
        return try {
            LinuxFiles(rootfs).use { linux -> linux.find(path)?.takeIf { it.isFile }?.let(use) }
        } catch (e: IOException) {
            null
        }
    }

    private val FENCE = Regex("(?s)```.*?(```|$)|~~~.*?(~~~|$)")
    private val INLINE_CODE = Regex("`[^`\n]*`")
    private val LINK = Regex("""\[[^\]\n]*]\(\s*(<[^>\n]+>|[^)\s]+)(?:\s+"[^"\n]*")?\s*\)""")
}
