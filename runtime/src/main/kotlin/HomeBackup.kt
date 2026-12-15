package io.github.xlulx.pagurus.runtime

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.time.LocalDate

/**
 * The agent's sign-in stays out of backups, which may end up in shared storage or a cloud. A restore deletes nothing,
 * and tar keeps it inside the home folder: it skips names with "..", and links in the archive cannot lead later members
 * out. It extracts into a folder beside the home first and moves the files in only once the whole backup has been
 * read, so a backup that breaks off changes nothing.
 */
object HomeBackup {
    const val MIME_TYPE = "application/gzip"

    private const val STAGE = ".pagurus-restore.*"

    val BACKUP_COMMAND = listOf(
        "/bin/sh", "-c",
        "cd \"\$HOME\" && exec tar --create --gzip --file=- --exclude=.claude/.credentials.json --exclude='$STAGE' --warning=no-file-changed .",
    )

    /** Moves each file over the one of the same name; a file is not put where a folder is, as tar would not. */
    private val MERGE = """
use strict;
sub names { my ${'$'}d = shift; opendir(my ${'$'}h, ${'$'}d) or die "${'$'}d: ${'$'}!\n"; my @n = grep { ${'$'}_ ne "." && ${'$'}_ ne ".." } readdir ${'$'}h; closedir ${'$'}h; @n }
sub dir { -d ${'$'}_[0] && !-l ${'$'}_[0] }
sub check {
    my (${'$'}from, ${'$'}to) = @_;
    die "${'$'}to: not writable\n" unless -w ${'$'}to || -o ${'$'}to;
    for my ${'$'}n (names(${'$'}from)) {
        next unless dir("${'$'}to/${'$'}n");
        die "${'$'}to/${'$'}n: a directory is in the way\n" unless dir("${'$'}from/${'$'}n");
        check("${'$'}from/${'$'}n", "${'$'}to/${'$'}n");
    }
}
# Folders are opened for writing while files move, then given the backup's mode, as tar does.
sub merge {
    my (${'$'}from, ${'$'}to) = @_;
    my @st = lstat ${'$'}from;
    chmod((${'$'}st[2] & 07777) | 0700, ${'$'}from);
    chmod(((lstat ${'$'}to)[2] & 07777) | 0700, ${'$'}to);
    for my ${'$'}n (names(${'$'}from)) {
        my (${'$'}f, ${'$'}t) = ("${'$'}from/${'$'}n", "${'$'}to/${'$'}n");
        if (dir(${'$'}f) && dir(${'$'}t)) {
            merge(${'$'}f, ${'$'}t);
            next;
        }
        unlink ${'$'}t if dir(${'$'}f) && (-l ${'$'}t || -e ${'$'}t);
        my ${'$'}mode = dir(${'$'}f) ? (lstat ${'$'}f)[2] & 07777 : undef;
        chmod(${'$'}mode | 0700, ${'$'}f) if defined ${'$'}mode;
        rename(${'$'}f, ${'$'}t) or die "${'$'}t: ${'$'}!\n";
        chmod(${'$'}mode, ${'$'}t) if defined ${'$'}mode;
    }
    chmod(${'$'}st[2] & 07777, ${'$'}to);
    utime(${'$'}st[8], ${'$'}st[9], ${'$'}to);
}
my @home = lstat ".";
check(${'$'}ARGV[0], ".");
merge(${'$'}ARGV[0], ".");
chmod(${'$'}home[2] & 07777, ".");
utime(${'$'}home[8], ${'$'}home[9], ".");
""".trimIndent()

    private val RESTORE_SCRIPT = """
cd "${'$'}HOME" || exit 1
# Left by a restore that was killed.
chmod -R u+w .pagurus-restore.* 2>/dev/null; rm -rf .pagurus-restore.*
stage=${'$'}(mktemp -d .pagurus-restore.XXXXXX) || exit 1
trap 'chmod -R u+w "${'$'}stage" 2>/dev/null; rm -rf "${'$'}stage"' EXIT
trap 'exit 1' HUP INT TERM
tar --extract --gzip --file=- --no-same-owner --directory="${'$'}stage" || exit 1
perl -e "${'$'}1" "${'$'}stage"
""".trimIndent()

    val RESTORE_COMMAND = listOf("/bin/sh", "-c", RESTORE_SCRIPT, "sh", MERGE)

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

    fun restore(process: Process, input: InputStream, progress: (Long) -> Unit = {}): Long {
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
    private const val JOIN_MILLIS = 10_000L
}
