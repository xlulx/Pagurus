package io.github.xlulx.pagurus.runtime

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.time.LocalDate

/**
 * The agent's sign-in stays out of backups, which may end up in shared storage or a cloud. A restore deletes nothing,
 * and tar keeps it inside the home folder: it skips names with "..", and links in the archive cannot lead later members
 * out. A restore copies the whole backup outside Linux and checks the copy before it writes anything, so one that
 * breaks off or is damaged changes nothing; it then extracts the copy, which is what was checked.
 */
object HomeBackup {
    const val MIME_TYPE = "application/gzip"

    val BACKUP_COMMAND = listOf(
        "/bin/sh", "-c",
        "cd \"\$HOME\" && exec tar --create --gzip --file=- --exclude=.claude/.credentials.json --warning=no-file-changed .",
    )

    /** Each reads the copy whole, before anything is extracted: tar can stop before gzip checks the stream's end. */
    val CHECK_COMMANDS = listOf(
        listOf("/bin/sh", "-c", "exec gzip --test"),
        listOf("/bin/sh", "-c", "exec tar --list --gzip --file=- >/dev/null"),
    )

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
     * [copy] is outside Linux and removed afterwards; it stops growing while [free] space is below [SPACE_KEPT].
     * [start] runs a command in Linux; [ready] is called once the copy has passed its checks, before it is extracted.
     * Returns the bytes read.
     */
    fun restore(
        input: InputStream,
        copy: File,
        start: (List<String>) -> Process,
        free: () -> Long = { copy.absoluteFile.parentFile!!.usableSpace },
        ready: () -> Unit = {},
        checking: (Long) -> Unit = {},
        progress: (Long) -> Unit = {},
    ): Long = try {
        val read = try {
            copy.outputStream().use { output ->
                copy(input, output) {
                    if (free() < SPACE_KEPT) throw IOException("Not enough free space to copy the backup.")
                    checking(it)
                }
            }
        } catch (e: SourceException) {
            throw e.cause
        }
        for (command in CHECK_COMMANDS) copy.inputStream().use { feed(start(command), it) }
        ready()
        copy.inputStream().use { feed(start(RESTORE_COMMAND), it, progress) }
        read
    } finally {
        copy.delete()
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
    private const val SPACE_KEPT = 64L shl 20
    private const val JOIN_MILLIS = 10_000L
}
