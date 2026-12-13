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

    private fun restore(archive: ByteArray, home: File) =
        HomeBackup.restore(start(HomeBackup.RESTORE_COMMAND, home), ByteArrayInputStream(archive))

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
        val read = HomeBackup.restore(start(HomeBackup.RESTORE_COMMAND, other), ByteArrayInputStream(archive)) {
            progress += it
        }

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
        val archive = backUp(tmp.newFolder("source").also { write(File(it, "notes"), "x".repeat(200_000)) })
        val process = start(HomeBackup.RESTORE_COMMAND, home)
        val breaking = object : java.io.InputStream() {
            var given = 0
            override fun read(): Int = error("unused")
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (given > 0) throw IOException("The backup stopped arriving for 60 s.")
                given = minOf(len, archive.size / 2)
                System.arraycopy(archive, 0, b, off, given)
                return given
            }
        }
        try {
            HomeBackup.restore(process, breaking)
            fail()
        } catch (e: IOException) {
            assertEquals("The backup stopped arriving for 60 s.", e.message)
        }
        assertFalse(process.isAlive)
    }

    @Test
    fun `backups are named by date`() {
        assertEquals("pagurus-home-2026-12-09.tar.gz", HomeBackup.fileName(LocalDate.of(2026, 12, 9)))
    }
}
