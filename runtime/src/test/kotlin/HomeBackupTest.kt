package io.github.xlulx.pagurus.runtime

import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

    private fun start(command: List<String>, home: File): Process =
        ProcessBuilder(command).also { it.environment()["HOME"] = home.path }.start()

    private fun write(file: File, text: String) = file.apply { parentFile!!.mkdirs(); writeText(text) }

    private fun backUp(home: File): ByteArray {
        val output = ByteArrayOutputStream()
        val bytes = HomeBackup.backUp(start(HomeBackup.BACKUP_COMMAND, home), output)
        assertEquals(output.size().toLong(), bytes)
        return output.toByteArray()
    }

    private companion object {
        const val LEFT = "0123abcd-0000-4000-8000-0123456789ab"
    }

    private val stage by lazy { HomeBackup.Stage(File(tmp.root, "stage"), File(tmp.root, "stage-mark")) }
    private val started = mutableListOf<Process>()

    private fun restore(archive: ByteArray, home: File, input: InputStream = ByteArrayInputStream(archive)) =
        HomeBackup.restore(stage, { start(it, home).also { p -> started += p } }, input)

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
        val progress = mutableListOf<Long>()
        val read = HomeBackup.restore(stage, { start(it, other) }, ByteArrayInputStream(archive)) { progress += it }

        assertEquals(archive.size.toLong(), read)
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
    fun `folders are merged, and a link is replaced rather than followed`() {
        val home = tmp.newFolder("home")
        write(File(home, "project/a"), "a from the backup")
        write(File(home, "data/x"), "x")
        val archive = backUp(home)
        write(File(home, "project/a"), "a changed")
        write(File(home, "project/b"), "b made since")
        File(home, "data").deleteRecursively()
        val elsewhere = tmp.newFolder("elsewhere")
        Files.createSymbolicLink(File(home, "data").toPath(), elsewhere.toPath())

        restore(archive, home)

        assertEquals("a from the backup", File(home, "project/a").readText())
        assertEquals("b made since", File(home, "project/b").readText())
        assertFalse(Files.isSymbolicLink(File(home, "data").toPath()))
        assertEquals("x", File(home, "data/x").readText())
        assertEquals(0, elsewhere.list()!!.size)
        assertEquals(listOf("data", "project"), home.list()!!.sorted())
    }

    @Test
    fun `a file is not put where a folder is, and then nothing changes`() {
        val home = tmp.newFolder("home")
        write(File(home, "notes"), "from the backup")
        write(File(home, "thing"), "a file")
        val archive = backUp(home)
        write(File(home, "notes"), "changed since")
        File(home, "thing").delete()
        write(File(home, "thing/inside"), "a folder now")

        try {
            restore(archive, home)
            fail()
        } catch (e: IOException) {
            assertTrue(e.message!!, e.message!!.contains("a directory is in the way"))
        }
        assertEquals("changed since", File(home, "notes").readText())
        assertEquals(listOf("notes", "thing"), home.list()!!.sorted())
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
        assertEquals("r-xr-xr-x", PosixFilePermissions.toString(Files.getPosixFilePermissions(File(other, "locked").toPath())))
        assertEquals(listOf("locked"), other.list()!!.sorted())
        Files.setPosixFilePermissions(locked.toPath(), PosixFilePermissions.fromString("rwxr-xr-x"))
        Files.setPosixFilePermissions(File(other, "locked").toPath(), PosixFilePermissions.fromString("rwxr-xr-x"))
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
    fun `not an archive is an error with tar's words`() {
        val home = tmp.newFolder("home")
        try {
            restore("not a backup".toByteArray(), home)
            fail()
        } catch (e: IOException) {
            assertTrue(e.message!!, e.message!!.isNotBlank())
        }
    }

    @Test
    fun `a backup that breaks off stops the restore with its own reason, once tar has ended`() {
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
        assertEquals("tar, then the cleanup", 2, started.size)
        assertFalse(started.first().isAlive)
        assertEquals("nothing is extracted from a backup that breaks off", 0, home.list()!!.size)
        assertFalse(stage.file.exists())
    }

    @Test
    fun `a backup that fails after all of it was read changes nothing`() {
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
        assertFalse(stage.file.exists())
    }

    @Test
    fun `files named like the stage are kept, and a stage left behind is cleared without following links`() {
        val home = tmp.newFolder("home")
        write(File(home, ".pagurus-restore.old"), "mine")
        write(File(home, "project/.pagurus-restore"), "nested")
        val archive = backUp(home)
        val outside = tmp.newFolder("outside")
        write(File(outside, "file"), "outside")
        File(stage.file, "locked").mkdirs()
        stage.mark.writeText(LEFT)
        File(stage.file, "id").writeText(LEFT)
        Files.setPosixFilePermissions(File(stage.file, "locked").toPath(), PosixFilePermissions.fromString("r-x------"))
        Files.createSymbolicLink(File(stage.file, "link").toPath(), outside.toPath())
        val other = tmp.newFolder("other")

        restore(archive, other)

        assertEquals("mine", File(other, ".pagurus-restore.old").readText())
        assertEquals("nested", File(other, "project/.pagurus-restore").readText())
        assertEquals("outside", File(outside, "file").readText())
        assertFalse(stage.file.exists())
        assertFalse(stage.mark.exists())
    }

    @Test
    fun `a folder where the stage goes that no restore made is left alone`() {
        val home = tmp.newFolder("home")
        write(File(home, "notes"), "from the backup")
        val archive = backUp(home)
        write(File(home, "notes"), "changed since")
        write(File(stage.file, "kept"), "someone's")

        try {
            restore(archive, home)
            fail()
        } catch (e: IOException) {
            assertTrue(e.message!!, e.message!!.contains("is in the way"))
        }
        assertEquals("someone's", File(stage.file, "kept").readText())
        assertEquals("changed since", File(home, "notes").readText())
        assertTrue(started.isEmpty())
    }

    @Test
    fun `a mark left without its folder does not make a later folder there the restore's`() {
        val home = tmp.newFolder("home")
        write(File(home, "notes"), "from the backup")
        val archive = backUp(home)
        stage.mark.writeText(LEFT)
        write(File(stage.file, "kept"), "someone's")

        try {
            restore(archive, home)
            fail()
        } catch (e: IOException) {
            assertTrue(e.message!!, e.message!!.contains("is in the way"))
        }
        assertEquals("someone's", File(stage.file, "kept").readText())
    }

    @Test
    fun `a folder beside the stage that a stopped restore was making or clearing is cleared by the next one`() {
        val home = tmp.newFolder("home")
        write(File(home, "notes"), "from the backup")
        val archive = backUp(home)
        val beside = File(tmp.root, "stage-$LEFT")
        write(File(beside, "files/half"), "")
        Files.setPosixFilePermissions(File(beside, "files").toPath(), PosixFilePermissions.fromString("r-x------"))
        stage.mark.writeText(LEFT)
        val other = tmp.newFolder("other")

        restore(archive, other)

        assertEquals("from the backup", File(other, "notes").readText())
        assertFalse(beside.exists())
        assertFalse(stage.file.exists())
    }

    @Test
    fun `a restore that stops before tar read all of the backup changes nothing`() {
        val home = tmp.newFolder("home")
        write(File(home, "notes"), "from the backup")
        val archive = backUp(home)
        write(File(home, "notes"), "changed since")
        val endless = ByteArray(1 shl 20)

        try {
            HomeBackup.restore(stage, { command ->
                val tar = command == HomeBackup.extractCommand(stage)
                start(if (tar) listOf("/bin/sh", "-c", "exec 0<&-; exit 0") else command, home)
            }, ByteArrayInputStream(archive + endless))
            fail()
        } catch (e: IOException) {
            assertEquals("The restore stopped before it read all of the backup.", e.message)
        }
        assertEquals("changed since", File(home, "notes").readText())
        assertFalse(stage.file.exists())
    }

    @Test
    fun `the restore runs no program from the home it restored`() {
        val home = tmp.newFolder("home")
        for (name in listOf("rm", "find", "chmod", "perl", "tar", "gzip")) {
            val program = write(File(home, ".local/bin/$name"), "#!/bin/sh\ntouch \"\$HOME/ran-$name\"\n")
            Files.setPosixFilePermissions(program.toPath(), PosixFilePermissions.fromString("rwxr-xr-x"))
        }
        val archive = backUp(home)
        val other = tmp.newFolder("other")
        val path = "$other/.local/bin:" + System.getenv("PATH")

        HomeBackup.restore(stage, { command ->
            ProcessBuilder(command).also { it.environment() += mapOf("HOME" to other.path, "PATH" to path) }.start()
        }, ByteArrayInputStream(archive))

        assertTrue(File(other, ".local/bin/rm").exists())
        assertEquals(listOf(".local"), other.list()!!.toList())
    }

    @Test
    fun `clearing a stage left behind keeps the modes of files it shares with the home`() {
        val home = tmp.newFolder("home")
        write(File(home, "notes"), "from the backup")
        val archive = backUp(home)
        val other = tmp.newFolder("other")
        val kept = write(File(other, "kept"), "read-only")
        Files.setPosixFilePermissions(kept.toPath(), PosixFilePermissions.fromString("r--r--r--"))
        File(stage.file, "files").mkdirs()
        Files.createLink(File(stage.file, "files/kept").toPath(), kept.toPath())
        stage.mark.writeText(LEFT)
        File(stage.file, "id").writeText(LEFT)

        restore(archive, other)

        assertEquals("r--r--r--", PosixFilePermissions.toString(Files.getPosixFilePermissions(kept.toPath())))
        assertFalse(stage.file.exists())
    }

    @Test
    fun `a folder that cannot be looked into stops the restore before anything changes`() {
        val home = tmp.newFolder("home")
        write(File(home, "notes"), "from the backup")
        write(File(home, "box/item"), "a file")
        val archive = backUp(home)
        write(File(home, "notes"), "changed since")
        File(home, "box/item").delete()
        File(home, "box/item").mkdir()
        val box = File(home, "box").toPath()
        Files.setPosixFilePermissions(box, PosixFilePermissions.fromString("rw-------"))

        try {
            restore(archive, home)
            fail()
        } catch (e: IOException) {
            assertTrue(e.message!!, e.message!!.startsWith("./box/item: "))
        } finally {
            val mode = PosixFilePermissions.toString(Files.getPosixFilePermissions(box))
            Files.setPosixFilePermissions(box, PosixFilePermissions.fromString("rwx------"))
            assertEquals("rw-------", mode)
        }
        assertEquals("changed since", File(home, "notes").readText())
    }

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
    fun `backups are named by date`() {
        assertEquals("pagurus-home-2026-12-09.tar.gz", HomeBackup.fileName(LocalDate.of(2026, 12, 9)))
    }
}
