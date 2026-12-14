package io.github.xlulx.pagurus.agent

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.attribute.BasicFileAttributes

object Attachments {
    const val DIR = "attachments"

    fun dir(folder: String): String = "$folder/$DIR"

    /** No path, not hidden, not empty. */
    fun safeName(name: String?): String {
        val base = name.orEmpty().substringAfterLast('/').replace(CONTROL, "").trim().trimStart('.')
        return base.take(MAX_NAME).ifEmpty { "file" }
    }

    fun uniqueName(name: String, taken: (String) -> Boolean): String {
        if (!taken(name)) return name
        val dot = name.lastIndexOf('.').takeIf { it > 0 } ?: name.length
        val stem = name.substring(0, dot)
        val ext = name.substring(dot)
        return (2..Int.MAX_VALUE).asSequence().map { "$stem ($it)$ext" }.first { !taken(it) }
    }

    /** What [file] is now, so that [remove] can tell it from a file put at its path since. */
    fun identity(file: File): Any? = try {
        Files.readAttributes(file.toPath(), BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS).fileKey()
    } catch (e: IOException) {
        null
    }

    /** Copies of a message that was not sent, each with its [identity] when made: removed only if still that file. */
    fun remove(copies: Map<File, Any>) {
        for ((file, made) in copies) {
            if (identity(file) == made) file.delete()
        }
    }

    /** Through a guest shell, so the file belongs to the user the agent runs as. */
    fun copy(shell: GuestShell, dir: String, name: String, input: InputStream) {
        val process = shell.start(listOf("/bin/sh", "-c", "mkdir -p -- \"\$1\" && cat > \"\$1/\$2\"", "sh", dir, name))
        val output = StringBuilder()
        val reader = Thread({ output.append(process.inputStream.bufferedReader().readText()) }, "attachment-copy")
        reader.isDaemon = true
        reader.start()
        try {
            process.outputStream.use { input.copyTo(it) }
        } catch (e: IOException) {
            // The shell stopped reading; its exit code and output say why.
        }
        val exit = process.waitFor()
        reader.join(10_000)
        if (exit != 0) throw IOException(output.trim().ifEmpty { "exit $exit" }.toString())
    }

    fun message(text: String, paths: List<String>): String {
        if (paths.isEmpty()) return text
        val list = paths.joinToString("\n", prefix = HEADER)
        return if (text.isBlank()) list else "${text.trimEnd()}\n\n$list"
    }

    fun split(message: String): Pair<String, List<String>> {
        val at = if (message.startsWith(HEADER)) 0 else message.lastIndexOf("\n\n$HEADER").takeIf { it >= 0 }?.plus(2)
        if (at == null) return message to emptyList()
        val paths = message.substring(at + HEADER.length).lines()
        if (paths.any { !it.startsWith("/") }) return message to emptyList()
        return message.substring(0, at).trimEnd() to paths
    }

    private const val HEADER = "Attached files:\n"
    private const val MAX_NAME = 120
    private val CONTROL = Regex("[\\p{Cntrl}]")
}
