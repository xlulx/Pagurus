package io.github.xlulx.pagurus.runtime

import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.archivers.tar.TarConstants
import org.apache.commons.compress.compressors.gzip.GzipCompressorOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.Paths
import java.nio.file.attribute.PosixFilePermissions
import java.time.LocalDate

/** The host's GNU tar stands in for the guest's. */
class HomeBackupTest {
    @get:Rule val tmp = TemporaryFolder()

    /** What a program finds in HOME, which need not be the home the app uses. */
    private val configuredHome by lazy { tmp.newFolder("configured") }

    /** The guest path the command goes to is a path in [rootfs]. */
    private fun start(command: List<String>, rootfs: File): Process {
        val onHost = if (command in HomeBackup.CHECK_COMMANDS) command else {
            command.take(HOME) + File(rootfs, command[HOME]).path + command.drop(HOME + 1)
        }
        return ProcessBuilder(ProotCommand.UMASK_WRAPPER + onHost).also { it.environment()["HOME"] = configuredHome.path }.start()
    }

    /** The commands other than the checks, by the home they are for. */
    private val extracted get() = started.filter { it !in HomeBackup.CHECK_COMMANDS }.map { it[HOME] }

    private fun write(file: File, text: String) = file.apply { parentFile!!.mkdirs(); writeText(text) }

    private fun backUp(home: File): ByteArray {
        val output = ByteArrayOutputStream()
        val bytes = HomeBackup.backUp(start(HomeBackup.backupCommand("/"), home), output)
        assertEquals(output.size().toLong(), bytes)
        return output.toByteArray()
    }

    private val started = mutableListOf<List<String>>()

    private val copy by lazy { File(tmp.root, "copy") }

    private fun restore(archive: ByteArray, home: File, input: InputStream = ByteArrayInputStream(archive)) =
        HomeBackup.restore(input, copy, home, { "/" }, { started += it; start(it, home) })

    private fun breaking(archive: ByteArray, upTo: Int) = object : InputStream() {
        var given = 0
        override fun read(): Int = error("unused")
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (given == upTo) throw IOException("The backup stopped arriving for 60 s.")
            val n = minOf(len, upTo - given)
            System.arraycopy(archive, given, b, off, n)
            given += n
            return n
        }
    }

    @Test
    fun `a backup restores the home folder, without the agent's sign-in`() {
        val home = tmp.newFolder("home")
        write(File(home, "project/main.py"), "print()")
        write(File(home, ".claude/.credentials.json"), "secret")
        write(File(home, ".claude/settings.json"), "{}")
        val script = write(File(home, "run.sh"), "#!/bin/sh")
        Files.setPosixFilePermissions(script.toPath(), PosixFilePermissions.fromString("rwxr-xr-x"))
        Files.createSymbolicLink(File(home, "link").toPath(), Paths.get("project/main.py"))

        val archive = backUp(home)
        val other = tmp.newFolder("other")
        val checking = mutableListOf<Long>()
        val progress = mutableListOf<Long>()
        val read = HomeBackup.restore(ByteArrayInputStream(archive), copy, other, { "/" }, { start(it, other) }, checking = { checking += it }) {
            progress += it
        }

        assertEquals(archive.size.toLong(), read)
        assertEquals(archive.size.toLong(), checking.last())
        assertEquals(archive.size.toLong(), progress.last())
        assertEquals("print()", File(other, "project/main.py").readText())
        assertEquals("{}", File(other, ".claude/settings.json").readText())
        assertFalse(File(other, ".claude/.credentials.json").exists())
        assertTrue(File(other, "run.sh").canExecute())
        assertEquals("project/main.py", Files.readSymbolicLink(File(other, "link").toPath()).toString())
    }

    @Test
    fun `a restore writes over files of the same name and deletes nothing`() {
        val home = tmp.newFolder("home")
        write(File(home, "notes"), "from the backup")
        val archive = backUp(home)
        write(File(home, "notes"), "changed since")
        write(File(home, "newer"), "made since")

        restore(archive, home)

        assertEquals("from the backup", File(home, "notes").readText())
        assertEquals("made since", File(home, "newer").readText())
    }

    @Test
    fun `nothing in an archive lands outside the home folder`() {
        val home = File(tmp.newFolder("base"), "home").apply { mkdirs() }
        val bytes = ByteArrayOutputStream()
        TarArchiveOutputStream(GzipCompressorOutputStream(bytes)).use { tar ->
            for (name in listOf("../escaped", "ok")) {
                val data = name.toByteArray()
                tar.putArchiveEntry(TarArchiveEntry(name).apply { size = data.size.toLong() })
                tar.write(data)
                tar.closeArchiveEntry()
            }
        }

        try {
            restore(bytes.toByteArray(), home)
            fail("tar should report the member it skipped")
        } catch (e: IOException) {
            // Expected.
        }
        assertFalse(File(home.parentFile, "escaped").exists())
    }

    @Test
    fun `folders are merged, and a link at a file's name is replaced rather than followed`() {
        val home = tmp.newFolder("home")
        write(File(home, "project/a"), "a from the backup")
        write(File(home, "data"), "x")
        val archive = backUp(home)
        write(File(home, "project/a"), "a changed")
        write(File(home, "project/b"), "b made since")
        File(home, "data").delete()
        val outside = tmp.newFile("outside")
        link(File(home, "data"), outside.path)

        restore(archive, home)

        assertEquals("a from the backup", File(home, "project/a").readText())
        assertEquals("b made since", File(home, "project/b").readText())
        assertFalse(Files.isSymbolicLink(File(home, "data").toPath()))
        assertEquals("x", File(home, "data").readText())
        assertEquals("", outside.readText())
    }

    private fun link(at: File, target: String) {
        Files.createSymbolicLink(at.toPath(), Paths.get(target))
    }

    /** Without entries for the folders, as [backUp] would write. */
    private fun archive(vararg entries: TarArchiveEntry): ByteArray {
        val bytes = ByteArrayOutputStream()
        TarArchiveOutputStream(GzipCompressorOutputStream(bytes), "UTF-8").use { tar ->
            tar.setLongFileMode(TarArchiveOutputStream.LONGFILE_GNU)
            for (entry in entries) {
                val hasContent = !entry.isDirectory && !entry.isLink && !entry.isSymbolicLink
                if (hasContent) entry.size = 1
                tar.putArchiveEntry(entry)
                if (hasContent) tar.write('x'.code)
                tar.closeArchiveEntry()
            }
        }
        return bytes.toByteArray()
    }

    private fun tarLink(name: String, target: String, type: Byte = TarConstants.LF_SYMLINK) =
        TarArchiveEntry(name, type).apply { linkName = target }

    private fun refused(archive: ByteArray, home: File, vararg says: String) {
        started.clear()
        val before = home.walk().toList()
        try {
            restore(archive, home)
            fail("restored")
        } catch (e: IOException) {
            for (part in says) assertTrue(e.message!!, e.message!!.contains(part))
        }
        assertEquals(emptyList<String>(), extracted)
        assertEquals(before, home.walk().toList())
        assertFalse(copy.exists())
    }

    @Test
    fun `a backup with files behind a link in the home is not restored, and the link is named`() {
        val home = tmp.newFolder("home")
        val outside = tmp.newFolder("outside")
        val names = listOf("data", "a b/\"quoted\" \\ ğ\n", "deep/er")
        for (name in names) {
            val at = File(home, name).apply { parentFile!!.mkdirs() }
            link(at, outside.path)
            for (prefix in listOf("", "./", "/", "../")) {
                refused(archive(TarArchiveEntry("ok"), TarArchiveEntry("$prefix$name/sub/file", true)), home, "~/$name is", "in your home")
            }
            refused(archive(TarArchiveEntry("ok"), tarLink("hard", "$name/file", TarConstants.LF_LINK)), home, "~/$name is")
            refused(archive(TarArchiveEntry("ok"), TarArchiveEntry("$name/")), home, "~/$name is")
            assertTrue(at.delete())
        }
        assertEquals(0, outside.list()!!.size)
        restore(archive(*names.map { TarArchiveEntry("$it/file") }.toTypedArray()), home)
        for (name in names) assertEquals("x", File(home, "$name/file").readText())
    }

    @Test
    fun `a folder that is a link now is not written over`() {
        val home = tmp.newFolder("home")
        write(File(home, "data/x"), "x")
        val archive = backUp(home)
        File(home, "data").deleteRecursively()
        link(File(home, "data"), tmp.newFolder("elsewhere").path)
        refused(archive, home, "~/data is")
    }

    @Test
    fun `a backup with files behind its own link is not restored`() {
        val home = tmp.newFolder("home")
        val outside = tmp.newFolder("outside")
        link(File(home, "existing"), outside.path)
        refused(archive(tarLink("way", "existing"), TarArchiveEntry("way/file")), home, "~/way is", "a link in it")
        refused(archive(tarLink("way", "existing", TarConstants.LF_LINK), TarArchiveEntry("way/file")), home, "~/way is", "a link in it")
        assertEquals(0, outside.list()!!.size)
    }

    @Test
    fun `a link made while the backup is checked stops the restore too`() {
        val home = tmp.newFolder("home")
        val outside = tmp.newFolder("outside")
        try {
            HomeBackup.restore(ByteArrayInputStream(archive(TarArchiveEntry("data/file"))), copy, home, { "/" }, { started += it; start(it, home) },
                ready = { link(File(home, "data"), outside.path) })
            fail()
        } catch (e: IOException) {
            assertTrue(e.message!!, e.message!!.contains("~/data is"))
        }
        assertEquals(emptyList<String>(), extracted)
        assertEquals(0, outside.list()!!.size)
    }

    @Test
    fun `the home that is checked last is the one it is extracted to`() {
        val rootfs = tmp.newFolder("rootfs")
        val outside = tmp.newFolder("outside")
        val new = File(rootfs, "new").apply { mkdirs() }
        File(rootfs, "old").mkdirs()
        link(File(new, "data"), outside.path)
        var home = "old"
        val error = assertThrows(IOException::class.java) {
            HomeBackup.restore(ByteArrayInputStream(archive(TarArchiveEntry("data/file"))), copy, rootfs, { "/$home" },
                { started += it; start(it, rootfs) }, ready = { home = "new" })
        }
        assertTrue(error.message!!, error.message!!.contains("~/data is"))
        assertEquals(HomeBackup.CHECK_COMMANDS, started)
        assertEquals(0, outside.list()!!.size)

        File(new, "data").delete()
        started.clear()
        home = "old"
        HomeBackup.restore(ByteArrayInputStream(archive(TarArchiveEntry("data/file"))), copy, rootfs, { "/$home" },
            { started += it; start(it, rootfs) }, ready = { home = "new" })
        assertEquals(HomeBackup.CHECK_COMMANDS, started.dropLast(1))
        assertEquals(listOf("/new"), extracted)
        assertEquals("x", File(new, "data/file").readText())
        assertEquals(0, File(rootfs, "old").list()!!.size)
        assertEquals(0, configuredHome.list()!!.size)
    }

    @Test
    fun `nothing is extracted when the home is another folder in Linux`() {
        val home = tmp.newFolder("home")
        val shared = tmp.newFolder("shared")
        val error = assertThrows(IOException::class.java) {
            HomeBackup.restore(ByteArrayInputStream(archive(TarArchiveEntry("data/file"))), copy, home, { "/" }, { start(it, if (it in HomeBackup.CHECK_COMMANDS) home else shared) })
        }
        assertTrue(error.message!!, error.message!!.contains("leads out of Linux"))
        assertEquals(0, home.list()!!.size + shared.list()!!.size)
    }

    @Test
    fun `names are read back from the listing byte by byte`() {
        val home = tmp.newFolder("home")
        val start = "drwxr-xr-x 0/0 0 2026-12-18 10:00 "
        link(File(home, "ü"), "/")
        for (line in listOf("\"./\\303\\274/a\"", "\"x\" link to \"\\303\\274/a\"")) {
            val listing = BackupListing().apply { add((if ("link" in line) "h" else "-") + start.drop(1) + line) }
            val error = assertThrows(IOException::class.java) { listing.check(home, "/") }
            assertTrue(error.message!!, error.message!!.contains("~/ü is"))
        }
        BackupListing().apply { add("l" + start.drop(1) + "\"kept\" -> \"\\303\\274/a\"") }.check(home, "/")
        for (line in listOf("", "\"open", "\"open\\", "\"open\\\"")) {
            assertThrows(IOException::class.java) { BackupListing().add(start + line) }
        }
    }

    @Test
    fun `read-only folders in the backup are restored`() {
        val home = tmp.newFolder("home")
        val locked = File(home, "locked").apply { mkdirs() }
        write(File(locked, "file"), "kept")
        Files.setPosixFilePermissions(locked.toPath(), PosixFilePermissions.fromString("r-xr-xr-x"))
        val archive = backUp(home)
        val other = tmp.newFolder("other")

        restore(archive, other)

        assertEquals("kept", File(other, "locked/file").readText())
        val mode = Files.getPosixFilePermissions(File(other, "locked").toPath())
        assertEquals("r-xr-xr-x", PosixFilePermissions.toString(mode))
        Files.setPosixFilePermissions(locked.toPath(), PosixFilePermissions.fromString("rwxr-xr-x"))
        Files.setPosixFilePermissions(File(other, "locked").toPath(), PosixFilePermissions.fromString("rwxr-xr-x"))
    }

    @Test
    fun `not a backup is an error with gzip's words, and nothing is extracted`() {
        val home = tmp.newFolder("home")
        try {
            restore("not a backup".toByteArray(), home)
            fail()
        } catch (e: IOException) {
            assertTrue(e.message!!, e.message!!.contains("not in gzip format"))
        }
        assertEquals(emptyList<String>(), extracted)
        assertEquals(0, home.list()!!.size)
    }

    @Test
    fun `a backup that breaks off stops the restore with its own reason, before anything is extracted`() {
        val home = tmp.newFolder("home")
        val archive = backUp(tmp.newFolder("source").also {
            write(File(it, "notes"), "x")
            write(File(it, "random"), java.util.Random(1).let { r -> (1..400_000).map { 'a' + r.nextInt(26) }.joinToString("") })
        })
        try {
            restore(archive, home, breaking(archive, archive.size / 2))
            fail()
        } catch (e: IOException) {
            assertEquals("The backup stopped arriving for 60 s.", e.message)
        }
        assertEquals(emptyList<String>(), extracted)
        assertEquals(0, home.list()!!.size)
    }

    @Test
    fun `a backup that breaks off in its last byte changes nothing`() {
        val home = tmp.newFolder("home")
        write(File(home, "notes"), "from the backup")
        val archive = backUp(home)
        write(File(home, "notes"), "changed since")

        try {
            restore(archive, home, breaking(archive, archive.size - 1))
            fail()
        } catch (e: IOException) {
            assertEquals("The backup stopped arriving for 60 s.", e.message)
        }
        assertEquals("changed since", File(home, "notes").readText())
        assertEquals(emptyList<String>(), extracted)
        assertFalse(copy.exists())
    }

    @Test
    fun `a backup that breaks off right after its end changes nothing`() {
        val home = tmp.newFolder("home")
        write(File(home, "notes"), "from the backup")
        val archive = backUp(home)
        write(File(home, "notes"), "changed since")

        try {
            restore(archive, home, breaking(archive, archive.size))
            fail()
        } catch (e: IOException) {
            assertEquals("The backup stopped arriving for 60 s.", e.message)
        }
        assertEquals("changed since", File(home, "notes").readText())
        assertEquals(emptyList<String>(), extracted)
        assertFalse(copy.exists())
    }

    @Test
    fun `a damaged backup changes nothing`() {
        val home = tmp.newFolder("home")
        write(File(home, "notes"), "from the backup")
        val archive = backUp(home)
        write(File(home, "notes"), "changed since")
        val damaged = archive.copyOf().also { it[it.size - 6] = (it[it.size - 6] + 1).toByte() }

        try {
            restore(damaged, home)
            fail()
        } catch (e: IOException) {
            assertTrue(e.message!!, e.message!!.isNotBlank())
        }
        assertEquals("changed since", File(home, "notes").readText())
        assertEquals(emptyList<String>(), extracted)
    }

    @Test
    fun `the backup is read once, and the copy that was checked is what is extracted and then removed`() {
        val home = tmp.newFolder("home")
        write(File(home, "notes"), "from the backup")
        val archive = backUp(home)
        val other = tmp.newFolder("other")
        val once = object : InputStream() {
            val bytes = ByteArrayInputStream(archive)
            var ended = false
            override fun read(): Int = error("unused")
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                check(!ended) { "read again after its end" }
                return bytes.read(b, off, len).also { ended = it < 0 }
            }
        }

        restore(archive, other, once)

        assertEquals("from the backup", File(other, "notes").readText())
        assertEquals(HomeBackup.CHECK_COMMANDS, started.dropLast(1))
        assertEquals(listOf("/"), extracted)
        assertFalse(copy.exists())
    }

    @Test
    fun `an archive tar stops reading before its end is checked to its end`() {
        val source = tmp.newFolder("source")
        write(File(source, "notes"), "from the backup")
        val home = tmp.newFolder("home")
        write(File(home, "notes"), "changed since")
        // A large blocking factor pads the archive past where tar stops reading it.
        val tar = ProcessBuilder("tar", "--create", "--gzip", "--blocking-factor=2048", "--file=-", "-C", source.path, ".")
            .start()
        val archive = tar.inputStream.readBytes()
        assertEquals(0, tar.waitFor())
        val damaged = archive.copyOf().also { it[it.size - 6] = (it[it.size - 6] + 1).toByte() }

        try {
            restore(damaged, home)
            fail()
        } catch (e: IOException) {
            assertTrue(e.message!!, e.message!!.isNotBlank())
        }
        assertEquals("changed since", File(home, "notes").readText())
        assertEquals(emptyList<String>(), extracted)

        assertEquals(archive.size.toLong(), restore(archive, home))
        assertEquals("from the backup", File(home, "notes").readText())
    }

    @Test
    fun `a backup is not copied past the space the device needs to keep free`() {
        val home = tmp.newFolder("home")
        val archive = backUp(home.also { write(File(it, "notes"), "x") })
        try {
            HomeBackup.restore(ByteArrayInputStream(archive), copy, home, { "/" }, { started += it; start(it, home) }, free = { 0 })
            fail()
        } catch (e: IOException) {
            assertEquals("Not enough free space to copy the backup.", e.message)
        }
        assertTrue(started.isEmpty())
        assertFalse(copy.exists())
    }

    @Test
    fun `a backup that would take more than the device has once extracted is not extracted`() {
        val home = tmp.newFolder("home")
        File(home, "zeros").writeBytes(ByteArray(8 shl 20))
        val archive = backUp(home)
        assertTrue(archive.size < 1 shl 20)
        var ready = false
        try {
            HomeBackup.restore(ByteArrayInputStream(archive), copy, home, { "/" }, { started += it; start(it, home) },
                capacity = { 4L shl 20 }, ready = { ready = true })
            fail()
        } catch (e: IOException) {
            assertEquals("The backup would take more space than the device has.", e.message)
        }
        assertFalse(ready)
        assertEquals(emptyList<String>(), extracted)
    }

    @Test
    fun `an extraction is stopped once the space the device needs to keep free runs out`() {
        val endless = ProcessBuilder("/bin/sh", "-c", "cat >/dev/null; exec sleep 60").start()
        val started = System.nanoTime()
        try {
            HomeBackup.feed(endless, ByteArrayInputStream(ByteArray(10)), free = { 0 })
            fail()
        } catch (e: IOException) {
            assertEquals("Not enough free space: the home is partly restored. Free some space and restore the backup again.", e.message)
        }
        assertFalse(endless.isAlive)
        assertTrue(System.nanoTime() - started < 10_000_000_000)
    }

    @Test
    fun `a listing is read line by line, however long a line is, and all of it`() {
        val lister = ProcessBuilder(
            "/bin/sh", "-c",
            "cat >/dev/null; printf '%s' '-rw-r--r-- 0/0 5000 2026-12-18 10:00 '; head -c 1048576 /dev/zero | tr '\\0' x; printf '\\nb\\n'",
        ).start()
        val lines = mutableListOf<String>()
        HomeBackup.feed(lister, ByteArrayInputStream(ByteArray(0)), onLine = { lines += it })
        assertEquals(2, lines.size)
        assertEquals(BackupListing.MAX_LINE, lines[0].length)
        assertEquals(8192, BackupListing.onDisk(lines[0]))
        assertEquals("b", lines[1])
    }

    @Test
    fun `an entry takes its size in whole blocks, and at least one`() {
        assertEquals(4096, BackupListing.onDisk("-rw-r--r-- 0/0               0 2026-12-18 10:00 empty"))
        assertEquals(8192, BackupListing.onDisk("-rw-r--r-- 1000/1000      4097 2026-12-18 10:00 a b.txt"))
        assertEquals(4096, BackupListing.onDisk("drwxr-xr-x 0/0               0 2026-12-18 10:00 dir/"))
        assertEquals(4096, BackupListing.onDisk("crw-r--r-- 0/0             1,3 2026-12-18 10:00 null"))
    }

    @Test
    fun `only a copy that passed its checks is made ready for, and nothing is ready for one that did not`() {
        val home = tmp.newFolder("home")
        val archive = backUp(home.also { write(File(it, "notes"), "x") })
        val events = mutableListOf<Any>()
        val run = { command: List<String> -> events.add(command); start(command, home) }

        HomeBackup.restore(ByteArrayInputStream(archive), copy, home, { "/" }, run, ready = { events += "ready" })
        assertEquals(HomeBackup.CHECK_COMMANDS + "ready", events.dropLast(1))
        assertEquals("/", (events.last() as List<*>)[HOME])

        events.clear()
        try {
            HomeBackup.restore(ByteArrayInputStream(archive.copyOf(archive.size / 2)), copy, home, { "/" }, run, ready = { events += "ready" })
            fail()
        } catch (e: IOException) {
            assertFalse("ready" in events)
        }
    }

    @Test
    fun `backups are named by date`() {
        assertEquals("pagurus-home-2026-12-09.tar.gz", HomeBackup.fileName(LocalDate.of(2026, 12, 9)))
    }

    private companion object {
        /** Where the home is in a command. */
        const val HOME = 4
    }
}
