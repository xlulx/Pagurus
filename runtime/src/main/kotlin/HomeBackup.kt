package io.github.xlulx.pagurus.runtime

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.time.LocalDate
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The agent's sign-in stays out of backups, which may end up in shared storage or a cloud. A restore deletes nothing,
 * and tar keeps it inside the home folder: it skips names with "..", and links in the archive cannot lead later members
 * out. Links already in the home could, so a backup with files behind one is not restored. A restore copies the whole
 * backup outside Linux and checks the copy before it writes anything, so one that breaks off or is damaged changes
 * nothing; it then extracts the copy, which is what was checked.
 */
object HomeBackup {
    const val MIME_TYPE = "application/gzip"

    fun backupCommand(home: String) = listOf(
        "/bin/sh", "-c",
        "cd -- \"\$1\" && exec tar --create --gzip --file=- --exclude=.claude/.credentials.json --warning=no-file-changed .",
        "sh", home,
    )

    /** Each reads the copy whole, before anything is extracted: tar can stop before gzip checks the stream's end. */
    val CHECK_COMMANDS = listOf(
        listOf("/bin/sh", "-c", "exec gzip --test"),
        // Each entry on a line of its own, for [BackupListing]. In the C locale every name is written in ASCII.
        listOf("/bin/sh", "-c", "export LC_ALL=C; exec tar --list --verbose --numeric-owner --quoting-style=c --gzip --file=-"),
    )

    /** Extracts only when [home] is the folder with [identity] in Linux too, where shared storage can be in its place. */
    fun restoreCommand(home: String, identity: String) = listOf(
        "/bin/sh", "-c",
        "cd -- \"\$1\" || exit; " +
            "[ \"\$(stat --format=%d:%i .)\" = \"\$2\" ] || { echo \"The backup was not restored: \$1 leads out of Linux's own files.\" >&2; exit 1; }; " +
            "exec tar --extract --gzip --file=- --no-same-owner",
        "sh", home, identity,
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
     * [copy] is outside Linux and removed afterwards; it stops growing while [free] space is below [SPACE_KEPT], and
     * so does the extraction. A backup that would take more than [capacity] once extracted is not extracted at all.
     * [home] tells the guest path of the folder it is extracted to, in [rootfs], after doing what [start] would still
     * change there. [start] runs a command in Linux; [ready] is called once the copy has passed its checks, before it is
     * extracted, and nothing else changes the home from then on. Returns the bytes read.
     */
    fun restore(
        input: InputStream,
        copy: File,
        rootfs: File,
        home: () -> String,
        start: (List<String>) -> Process,
        free: () -> Long = { copy.absoluteFile.parentFile!!.usableSpace },
        capacity: () -> Long = { copy.absoluteFile.parentFile!!.totalSpace },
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
        val (test, list) = CHECK_COMMANDS
        copy.inputStream().use { feed(start(test), it) }
        val listing = BackupListing()
        copy.inputStream().use { feed(start(list), it, onLine = listing::add) }
        if (listing.onDisk > capacity()) throw IOException("The backup would take more space than the device has.")
        listing.check(rootfs, home())
        ready()
        // Again, as programs in Linux ran until now. What is checked last is what is extracted to.
        val last = home()
        val checked = listing.check(rootfs, last)
        copy.inputStream().use { feed(start(restoreCommand(last, checked)), it, progress, free = free) }
        read
    } finally {
        copy.delete()
    }

    /**
     * Feeds [input] to [process]. [onLine] hears its output line by line. While [free] space is below [SPACE_KEPT],
     * the process is stopped.
     */
    internal fun feed(
        process: Process,
        input: InputStream,
        progress: (Long) -> Unit = {},
        onLine: ((String) -> Unit)? = null,
        free: (() -> Long)? = null,
    ): Long {
        val errors = Drain(process.errorStream, "restore-errors")
        val output = Drain(process.inputStream, "restore-output", onLine)
        val full = AtomicBoolean(false)
        val watch = free?.let {
            Thread({
                while (process.isAlive) {
                    if (it() < SPACE_KEPT) {
                        full.set(true)
                        process.destroy()
                        break
                    }
                    Thread.sleep(FREE_CHECK_MILLIS)
                }
            }, "restore-space").apply { isDaemon = true; start() }
        }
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
        process.waitFor()
        watch?.join()
        output.join(JOIN_MILLIS)
        if (full.get()) {
            throw IOException("Not enough free space: the home is partly restored. Free some space and restore the backup again.")
        }
        if (onLine != null && !output.whole) throw IOException("The backup's list of files could not be read.")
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

    /**
     * Keeps the end of what [stream] says, or gives the start of each of its lines to [onLine]: a damaged or hostile
     * backup can name a file with gigabytes.
     */
    private class Drain(stream: InputStream, name: String, onLine: ((String) -> Unit)? = null) {
        private val kept = StringBuilder()

        /** Whether all of it was read. */
        @Volatile var whole = false
            private set

        private val thread = Thread({
            if (onLine != null) {
                try {
                    stream.bufferedReader().use { reader ->
                        val line = StringBuilder()
                        while (true) {
                            val c = reader.read()
                            if (c < 0 || c == '\n'.code) {
                                if (line.isNotEmpty()) onLine(line.toString())
                                line.setLength(0)
                                if (c < 0) break
                            } else if (line.length < MAX_LINE_START) {
                                line.append(c.toChar())
                            }
                        }
                    }
                    whole = true
                } catch (e: IOException) {
                }
                return@Thread
            }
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
    private const val MAX_LINE_START = BackupListing.MAX_LINE
    private const val SPACE_KEPT = SpaceKept.BYTES
    private const val FREE_CHECK_MILLIS = 100L
    private const val JOIN_MILLIS = 10_000L
}
