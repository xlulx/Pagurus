package io.github.xlulx.pagurus.runtime

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.time.LocalDate

/**
 * Backs up and restores the guest user's home folder as a .tar.gz, with the guest's tar: it keeps links, modes and
 * what proot shows of hard links. The agent's sign-in stays out of backups, which may end up in shared storage or
 * a cloud. A restore writes over files of the same name and deletes nothing; tar keeps it inside the home folder
 * (it skips names with "..", and links in the archive cannot lead later members out).
 */
object HomeBackup {
    const val MIME_TYPE = "application/gzip"

    val BACKUP_COMMAND = listOf(
        "/bin/sh", "-c",
        "cd \"\$HOME\" && exec tar --create --gzip --file=- --exclude=.claude/.credentials.json --warning=no-file-changed .",
    )

    val RESTORE_COMMAND = listOf(
        "/bin/sh", "-c",
        "cd \"\$HOME\" && exec tar --extract --gzip --file=- --no-same-owner",
    )

    fun fileName(date: LocalDate): String = "pagurus-home-$date.tar.gz"

    /** Writes the archive to [output]; [progress] gets the bytes written so far. Returns them. */
    fun backUp(process: Process, output: OutputStream, progress: (Long) -> Unit = {}): Long {
        process.outputStream.close()
        val errors = Drain(process.errorStream, "backup-errors")
        val bytes = process.inputStream.use { copy(it, output, progress) }
        output.flush()
        // tar exits with 1 when a file changed while it read it: the archive is still whole.
        finish(process, errors, okExits = setOf(0, 1))
        return bytes
    }

    /** Feeds [input], an archive, to tar; [progress] gets the bytes read so far. Returns them. */
    fun restore(process: Process, input: InputStream, progress: (Long) -> Unit = {}): Long {
        val errors = Drain(process.errorStream, "restore-errors")
        val output = Drain(process.inputStream, "restore-output")
        val bytes = try {
            process.outputStream.use { copy(input, it, progress) }
        } catch (e: IOException) {
            // tar stopped reading; its exit code and messages say why.
            -1L
        }
        output.join(JOIN_MILLIS)
        finish(process, errors, okExits = setOf(0))
        return bytes
    }

    private fun copy(input: InputStream, output: OutputStream, progress: (Long) -> Unit): Long {
        val buffer = ByteArray(1 shl 16)
        var total = 0L
        while (true) {
            val n = input.read(buffer)
            if (n < 0) return total
            output.write(buffer, 0, n)
            total += n
            progress(total)
        }
    }

    private fun finish(process: Process, errors: Drain, okExits: Set<Int>) {
        val exit = process.waitFor()
        errors.join(JOIN_MILLIS)
        if (exit !in okExits) {
            val message = errors.text().trim().lines().lastOrNull { it.isNotBlank() } ?: "tar exited with $exit"
            throw IOException(message)
        }
    }

    /** Reads a stream to its end on its own thread, keeping the last [MAX_KEPT] characters. */
    private class Drain(stream: InputStream, name: String) {
        private val kept = StringBuilder()
        private val thread = Thread({
            stream.bufferedReader().use { reader ->
                val buffer = CharArray(4096)
                while (true) {
                    val n = reader.read(buffer)
                    if (n < 0) break
                    synchronized(kept) {
                        kept.append(buffer, 0, n)
                        if (kept.length > MAX_KEPT) kept.delete(0, kept.length - MAX_KEPT)
                    }
                }
            }
        }, name).apply { isDaemon = true; start() }

        fun join(millis: Long) = thread.join(millis)
        fun text(): String = synchronized(kept) { kept.toString() }
    }

    private const val MAX_KEPT = 4096
    private const val JOIN_MILLIS = 10_000L
}
