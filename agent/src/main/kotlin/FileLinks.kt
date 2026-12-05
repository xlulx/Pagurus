package io.github.xlulx.pagurus.agent

import java.io.File
import java.net.URLDecoder

/** Files the agent hands to the user: Markdown links to absolute paths in the guest. */
object FileLinks {
    /** The guest paths [markdown] links to, in order, once each; links inside code are not files. */
    fun paths(markdown: String): List<String> {
        val prose = markdown.replace(FENCE, "").replace(INLINE_CODE, "")
        return LINK.findAll(prose).mapNotNull { guestPath(it.groupValues[1]) }.distinct().toList()
    }

    /** "/x", "file:///x" or "<…>" as a normalized absolute guest path; null for anything else. */
    fun guestPath(target: String): String? {
        var path = target.trim().removeSurrounding("<", ">")
        if (path.startsWith("file://")) path = path.removePrefix("file://")
        if (!path.startsWith("/") || path.startsWith("//")) return null
        path = runCatching { URLDecoder.decode(path.replace("+", "%2B"), "UTF-8") }.getOrNull() ?: return null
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
     * The regular file at [guestPath] in [rootfs], or null. Symbolic links are followed only while they stay in
     * [rootfs]: guest links hold guest paths, which on the host lead elsewhere.
     */
    fun hostFile(rootfs: File, guestPath: String): File? {
        val path = guestPath(guestPath) ?: return null
        val root = rootfs.canonicalFile
        val file = File(root, path.removePrefix("/")).canonicalFile
        return file.takeIf { it.path.startsWith(root.path + File.separator) && it.isFile }
    }

    private val FENCE = Regex("(?s)```.*?(```|$)|~~~.*?(~~~|$)")
    private val INLINE_CODE = Regex("`[^`\n]*`")
    private val LINK = Regex("""\[[^\]\n]*]\(\s*(<[^>\n]+>|[^)\s]+)(?:\s+"[^"\n]*")?\s*\)""")
}
