package io.github.xlulx.pagurus.agent

import java.io.IOException
import java.io.InputStream

/** Files sent with a message: copied into the conversation's folder, where the agent reads them. */
object Attachments {
    const val DIR = "attachments"

    fun dir(folder: String): String = "$folder/$DIR"

    /** A file name from what the picker reports: no path, not hidden, not empty. */
    fun safeName(name: String?): String {
        val base = name.orEmpty().substringAfterLast('/').replace(CONTROL, "").trim().trimStart('.')
        return base.take(MAX_NAME).ifEmpty { "file" }
    }

    /** [name], or "name (2).ext" and so on: the first that [taken] says is free. */
    fun uniqueName(name: String, taken: (String) -> Boolean): String {
        if (!taken(name)) return name
        val dot = name.lastIndexOf('.').takeIf { it > 0 } ?: name.length
        val stem = name.substring(0, dot)
        val ext = name.substring(dot)
        return (2..Int.MAX_VALUE).asSequence().map { "$stem ($it)$ext" }.first { !taken(it) }
    }

    /**
     * Writes [input] to [dir]/[name] through a guest shell, so the file belongs to the user the agent runs as.
     * Throws IOException when the shell fails.
     */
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

    /** [text] followed by the attached files' paths, one per line. */
    fun message(text: String, paths: List<String>): String {
        if (paths.isEmpty()) return text
        val list = paths.joinToString("\n", prefix = HEADER)
        return if (text.isBlank()) list else "${text.trimEnd()}\n\n$list"
    }

    /** What the user wrote, and the files [message] lists after it (see [message]). */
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
