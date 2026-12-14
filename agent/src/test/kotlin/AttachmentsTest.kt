package io.github.xlulx.pagurus.agent

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.file.Files

class AttachmentsTest {
    private val dir: File = Files.createTempDirectory("attachments").toFile()
    private val shell = GuestShell { ProcessBuilder(it).redirectErrorStream(true).start() }

    @After
    fun cleanUp() {
        dir.deleteRecursively()
    }

    @Test
    fun `copies of an unsent message are removed, but not a file put at their path since`() {
        val kept = File(dir, "kept.txt").apply { writeText("kept") }
        val copies = listOf(File(dir, "a b.txt"), File(dir, "-n")).onEach { it.writeText("copy") }
        val made = copies.associateWith { Attachments.identity(it)!! }
        val replaced = File(dir, "replaced.txt").apply { writeText("copy") }
        val replacedWas = Attachments.identity(replaced)!!
        // Moved aside, the old file keeps its inode, so the one put at its path cannot reuse it.
        assertTrue(replaced.renameTo(File(dir, "old.txt")))
        replaced.writeText("restored")
        Attachments.remove(made + (replaced to replacedWas) + (File(dir, "missing") to replacedWas))
        assertTrue(copies.none { it.exists() })
        assertTrue(kept.exists())
        assertEquals("restored", replaced.readText())
    }

    @Test
    fun `names keep no path, are not hidden and never empty`() {
        assertEquals("passwd", Attachments.safeName("../../etc/passwd"))
        assertEquals("bashrc", Attachments.safeName(".bashrc"))
        assertEquals("ab.txt", Attachments.safeName("a\nb.txt"))
        assertEquals("file", Attachments.safeName(null))
        assertEquals("file", Attachments.safeName("..."))
    }

    @Test
    fun `a taken name gets a number before its extension`() {
        val taken = setOf("photo.png", "photo (2).png", "README")
        assertEquals("notes.txt", Attachments.uniqueName("notes.txt") { it in taken })
        assertEquals("photo (3).png", Attachments.uniqueName("photo.png") { it in taken })
        assertEquals("README (2)", Attachments.uniqueName("README") { it in taken })
    }

    @Test
    fun `the message lists the files after the text`() {
        val paths = listOf("/home/pagurus/agents/x/attachments/a.png", "/home/pagurus/agents/x/attachments/b.txt")
        assertEquals("look at this", Attachments.message("look at this", emptyList()))
        assertEquals(
            "look at these\n\nAttached files:\n${paths[0]}\n${paths[1]}",
            Attachments.message("look at these  ", paths),
        )
        assertEquals("Attached files:\n${paths[0]}", Attachments.message(" ", paths.take(1)))
    }

    @Test
    fun `a message splits back into its text and files`() {
        val paths = listOf("/home/pagurus/agents/x/attachments/a.png", "/home/pagurus/agents/x/attachments/b c.txt")
        assertEquals("look" to paths, Attachments.split(Attachments.message("look", paths)))
        assertEquals("" to paths, Attachments.split(Attachments.message("", paths)))
        assertEquals("just text" to emptyList<String>(), Attachments.split("just text"))
        val written = "My notes\n\nAttached files:\nnot a path"
        assertEquals(written to emptyList<String>(), Attachments.split(written))
    }

    @Test
    fun `a file is copied into a folder the shell makes`() {
        val target = Attachments.dir(File(dir, "agents/x").path)
        Attachments.copy(shell, target, "it's a \"file\" (1).txt", "hello\n".byteInputStream())
        assertEquals("hello\n", File(target, "it's a \"file\" (1).txt").readText())
    }

    @Test
    fun `a copy that fails says why`() {
        File(dir, "blocked").writeText("a file, not a folder")
        val error = assertThrows(IOException::class.java) {
            Attachments.copy(shell, File(dir, "blocked/attachments").path, "a.txt", "x".byteInputStream())
        }
        assertNotEquals("exit 1", error.message)
        assertTrue(error.message!!.isNotBlank())
    }
}
