package io.github.xlulx.pagurus.runtime

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.LocalDate
import java.util.UUID

/**
 * The agent's sign-in stays out of backups, which may end up in shared storage or a cloud. A restore deletes nothing,
 * and tar keeps it inside the home folder: it skips names with "..", and links in the archive cannot lead later members
 * out. It extracts into a [Stage] outside the home, and moves the files in only once the whole backup has been read
 * and tar has ended well, so a backup that breaks off or cannot be read changes nothing. Moving in needs no space for
 * the files themselves; one that still fails leaves what moved before it.
 */
object HomeBackup {
    const val MIME_TYPE = "application/gzip"

    val BACKUP_COMMAND = listOf(
        "/bin/sh", "-c",
        "cd \"\$HOME\" && exec tar --create --gzip --file=- --exclude=.claude/.credentials.json --warning=no-file-changed .",
    )

    /**
     * [file] as the app sees it, at [path] in Linux. A folder found there is removed only if it holds the id that
     * [mark], kept outside Linux, names: one a restore made. It is first renamed beside, to a name with that id, so it
     * stays the restore's while it is cleared. The backup goes into a folder inside it.
     */
    class Stage(val file: File, val mark: File, val path: String = file.path) {
        internal val id = File(file, "id")
        internal val files = "$path/files"
    }

    private fun beside(stage: Stage, id: String) =
        Stage(File(stage.file.parentFile, "${stage.file.name}-$id"), stage.mark, "${stage.path}-$id")

    /** At the top of the rootfs, on the home's file system, so the files move in without being copied. */
    fun stage(rootfs: File, mark: File): Stage = Stage(File(rootfs, STAGE), mark, "/$STAGE")

    private const val STAGE = ".pagurus-restore"
    private val ID = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")

    /** Moves each file over the one of the same name; a file is not put where a folder is, as tar would not. */
    private val MERGE = """
use strict;
sub names { my ${'$'}d = shift; opendir(my ${'$'}h, ${'$'}d) or die "${'$'}d: ${'$'}!\n"; my @n = grep { ${'$'}_ ne "." && ${'$'}_ ne ".." } readdir ${'$'}h; closedir ${'$'}h; @n }
sub dir { -d ${'$'}_[0] && !-l ${'$'}_[0] }
# Everything is looked at before anything moves: a path that cannot be looked at stops the restore here.
sub check {
    my (${'$'}from, ${'$'}to) = @_;
    die "${'$'}to: not writable\n" unless -w ${'$'}to || -o ${'$'}to;
    for my ${'$'}n (names(${'$'}from)) {
        my ${'$'}t = "${'$'}to/${'$'}n";
        unless (lstat ${'$'}t) {
            next if ${'$'}!{ENOENT};
            die "${'$'}t: ${'$'}!\n";
        }
        next unless -d _;
        die "${'$'}t: a directory is in the way\n" unless dir("${'$'}from/${'$'}n");
        check("${'$'}from/${'$'}n", ${'$'}t);
    }
}
# Folders are opened for writing while files move, then given the backup's mode, as tar does. A move that fails
# gives every folder opened so far its mode back.
my @opened;
my ${'$'}old = "${'$'}ARGV[0].old";
sub merge {
    my (${'$'}from, ${'$'}to) = @_;
    my @st = lstat ${'$'}from;
    chmod((${'$'}st[2] & 07777) | 0700, ${'$'}from);
    my ${'$'}mode = (lstat ${'$'}to)[2] & 07777;
    push @opened, [${'$'}to, ${'$'}mode];
    chmod(${'$'}mode | 0700, ${'$'}to);
    for my ${'$'}n (names(${'$'}from)) {
        my (${'$'}f, ${'$'}t) = ("${'$'}from/${'$'}n", "${'$'}to/${'$'}n");
        if (dir(${'$'}f) && dir(${'$'}t)) {
            merge(${'$'}f, ${'$'}t);
            next;
        }
        my ${'$'}mode = dir(${'$'}f) ? (lstat ${'$'}f)[2] & 07777 : undef;
        chmod(${'$'}mode | 0700, ${'$'}f) if defined ${'$'}mode;
        # A folder cannot be renamed over a file: the file is kept aside until the folder is in.
        my ${'$'}aside = defined ${'$'}mode && lstat ${'$'}t;
        rename(${'$'}t, ${'$'}old) or die "${'$'}t: ${'$'}!\n" if ${'$'}aside;
        unless (rename(${'$'}f, ${'$'}t)) {
            my ${'$'}error = "${'$'}t: ${'$'}!\n";
            rename(${'$'}old, ${'$'}t) if ${'$'}aside;
            die ${'$'}error;
        }
        unlink ${'$'}old if ${'$'}aside;
        chmod(${'$'}mode, ${'$'}t) if defined ${'$'}mode;
    }
    chmod(${'$'}st[2] & 07777, ${'$'}to);
    utime(${'$'}st[8], ${'$'}st[9], ${'$'}to);
}
my @home = lstat ".";
check(${'$'}ARGV[0], ".");
unless (eval { merge(${'$'}ARGV[0], "."); 1 }) {
    my ${'$'}error = ${'$'}@;
    chmod(${'$'}_->[1], ${'$'}_->[0]) for reverse @opened;
    die ${'$'}error;
}
chmod(${'$'}home[2] & 07777, ".");
utime(${'$'}home[8], ${'$'}home[9], ".");
""".trimIndent()

    // Not the home's own programs: the restore may have just put them there.
    private const val SYSTEM_PATH = "PATH=/usr/sbin:/usr/bin:/sbin:/bin; export PATH; "

    internal fun extractCommand(stage: Stage) = listOf(
        "/bin/sh", "-c", SYSTEM_PATH + "exec tar --extract --gzip --file=- --no-same-owner --directory=\"\$1\"",
        "sh", stage.files,
    )

    /** Removed in Linux, so PRoot also frees what hard links in it hold. The folder is opened, never a link. */
    internal fun cleanCommand(stage: Stage) = listOf(
        "/bin/sh", "-c", SYSTEM_PATH + "if [ -d \"\$1\" ] && [ ! -L \"\$1\" ]; then " +
            "find \"\$1\" -type d ! -perm -u+rwx -exec chmod u+rwx {} \\;; fi; rm -rf \"\$1\"",
        "sh", stage.path,
    )

    internal fun mergeCommand(stage: Stage) =
        listOf("/bin/sh", "-c", SYSTEM_PATH + "cd \"\$HOME\" && exec perl -e \"\$1\" \"\$2\"", "sh", MERGE, stage.files)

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

    /** [start] runs a command in Linux. Returns the bytes read. */
    fun restore(stage: Stage, start: (List<String>) -> Process, input: InputStream, progress: (Long) -> Unit = {}): Long {
        if (FileTrees.entryAttributes(stage.file) != null && !owned(stage)) {
            throw IOException("${stage.path} is in the way: it was not made by a restore")
        }
        // Left by a restore that was stopped.
        markedId(stage)?.let { discard(stage, it, start) }
        // A mark without its folder names no other folder: one made there later lacks the id.
        val id = UUID.randomUUID().toString()
        stage.mark.writeText(id)
        prepare(stage, id)
        try {
            val bytes = extract(start(extractCommand(stage)), input, progress)
            if (bytes < 0) throw IOException("The restore stopped before it read all of the backup.")
            val merge = start(mergeCommand(stage))
            merge.outputStream.close()
            val output = Drain(merge.inputStream, "restore-output")
            finish(merge, Drain(merge.errorStream, "restore-errors"), okExits = setOf(0))
            output.join(JOIN_MILLIS)
            return bytes
        } finally {
            // One left behind is removed by the next restore.
            runCatching { discard(stage, id, start) }
        }
    }

    /** Fills the folder beside the stage and renames it there, so a stop never leaves a stage without its id. */
    private fun prepare(stage: Stage, id: String) {
        val building = beside(stage, id).file
        try {
            if (!building.mkdir()) throw IOException("cannot create $building")
            File(building, stage.id.name).writeText(id)
            if (!File(building, "files").mkdir()) throw IOException("cannot create $building/files")
            Files.move(building.toPath(), stage.file.toPath(), StandardCopyOption.ATOMIC_MOVE)
        } catch (e: Throwable) {
            runCatching { FileTrees.deleteRecursively(building) }
            stage.mark.delete()
            throw e
        }
    }

    private fun markedId(stage: Stage): String? = stage.mark.takeIf { it.isFile }?.readText()?.takeIf { ID.matches(it) }

    private fun owned(stage: Stage): Boolean {
        val id = markedId(stage) ?: return false
        return FileTrees.entryAttributes(stage.id)?.isRegularFile == true && stage.id.readText() == id
    }

    /** Renames the stage, if it is the restore's, to the name beside it that [id] gives, then clears that name. */
    private fun discard(stage: Stage, id: String, start: (List<String>) -> Process) {
        val doomed = beside(stage, id)
        if (owned(stage)) {
            if (FileTrees.entryAttributes(doomed.file) != null) clean(doomed, start)
            Files.move(stage.file.toPath(), doomed.file.toPath(), StandardCopyOption.ATOMIC_MOVE)
        }
        clean(doomed, start)
        stage.mark.delete()
    }

    private fun clean(stage: Stage, start: (List<String>) -> Process) {
        if (FileTrees.entryAttributes(stage.file) == null) return
        runCatching {
            val process = start(cleanCommand(stage))
            process.outputStream.close()
            val output = Drain(process.inputStream, "clean-output")
            val errors = Drain(process.errorStream, "clean-errors")
            process.waitFor()
            output.join(JOIN_MILLIS)
            errors.join(JOIN_MILLIS)
        }
        // Whatever Linux could not remove.
        FileTrees.deleteRecursively(stage.file)
    }

    internal fun extract(process: Process, input: InputStream, progress: (Long) -> Unit = {}): Long {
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
