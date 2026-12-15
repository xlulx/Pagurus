package io.github.xlulx.pagurus.runtime

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.DigestInputStream
import java.security.MessageDigest
import java.time.LocalDate

/**
 * The agent's sign-in stays out of backups, which may end up in shared storage or a cloud. A restore deletes nothing,
 * and tar keeps it inside the home folder: it skips names with "..", and links in the archive cannot lead later members
 * out. A restore reads the whole backup once before it writes anything, so one that breaks off or is damaged changes
 * nothing.
 */
object HomeBackup {
    const val MIME_TYPE = "application/gzip"

    val BACKUP_COMMAND = listOf(
        "/bin/sh", "-c",
        "cd \"\$HOME\" && exec tar --create --gzip --file=- --exclude=.claude/.credentials.json --warning=no-file-changed .",
    )

    val CHECK_COMMAND = listOf("/bin/sh", "-c", "exec tar --list --gzip --file=- >/dev/null")

    val RESTORE_COMMAND = listOf(
        "/bin/sh", "-c",
        "cd \"\$HOME\" && exec tar --extract --gzip --file=- --no-same-owner",
    )

    fun fileName(date: LocalDate): String = "pagurus-home-$date.tar.gz"

    fun backUp(process: Process, output: OutputStream, progress: (Long) -> Unit = {}): Long {
        process.outputStream.close()
        val errors = Drain(process.errorStream, "backup-errors")
        val bytes = process.inputStream.use { copy(it, output, progress) }
        output.flush()
        // tar exits with 1 when a file changed while it read it: the archive is still whole.
        finish(process, errors, okExits = setOf(0, 1))
        return bytes
    }

    /**
     * [open] gives the backup from its start, once to check and once to extract it. [start] runs a command in Linux.
     * Returns the bytes read.
     */
    fun restore(
        open: () -> InputStream,
        start: (List<String>) -> Process,
        checking: (Long) -> Unit = {},
        progress: (Long) -> Unit = {},
    ): Long {
        val checked = MessageDigest.getInstance("SHA-256")
        open().use { feed(start(CHECK_COMMAND), DigestInputStream(it, checked), checking) }
        val restored = MessageDigest.getInstance("SHA-256")
        val bytes = open().use { feed(start(RESTORE_COMMAND), DigestInputStream(it, restored), progress) }
        if (!checked.digest().contentEquals(restored.digest())) {
            throw IOException("The backup changed after it was checked; restore it again.")
        }
        return bytes
    }

    internal fun feed(process: Process, input: InputStream, progress: (Long) -> Unit = {}): Long {
        val errors = Drain(process.errorStream, "restore-errors")
        val output = Drain(process.inputStream, "restore-output")
        val bytes = try {
            process.outputStream.use { copy(input, it, progress) }
        } catch (e: SourceException) {
            // Stopped where the backup broke off: nothing more is extracted, and the caller learns why.
            process.destroy()
            process.waitFor()
            output.join(JOIN_MILLIS)
            throw e.cause
        } catch (e: IOException) {
            // tar stopped reading; its exit code and messages say why.
            -1L
        }
        output.join(JOIN_MILLIS)
        finish(process, errors, okExits = setOf(0))
        if (bytes < 0) throw IOException("tar ended before it read all of the backup.")
        return bytes
    }

    private class SourceException(override val cause: IOException) : IOException(cause.message, cause)

    private fun copy(input: InputStream, output: OutputStream, progress: (Long) -> Unit): Long {
        val buffer = ByteArray(1 shl 16)
        var total = 0L
        while (true) {
            val n = try {
                input.read(buffer)
            } catch (e: IOException) {
                throw SourceException(e)
            }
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
