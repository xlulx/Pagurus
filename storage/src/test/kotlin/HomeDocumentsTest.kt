package io.github.xlulx.pagurus.storage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.FileNotFoundException
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.Paths

class HomeDocumentsTest {
    @get:Rule val tmp = TemporaryFolder()

    private val rootfs by lazy { tmp.newFolder("rootfs") }
    private val home by lazy { File(rootfs, "home/pagurus").apply { mkdirs() } }
    private val identities = FakeIdentities()
    private val documents by lazy { HomeDocuments(HomeTree(rootfs, "/home/pagurus"), identities) }
    private val root by lazy { home.mkdirs().let { documents.rootId!! } }

    private fun write(file: File, text: String) = file.apply { parentFile!!.mkdirs(); writeText(text) }

    private fun inode(file: File) = Files.getAttribute(file.toPath(), "unix:ino") as Long

    private fun child(parentId: String, name: String) = documents.children(parentId).single { it.name == name }.id

    @Test
    fun `an id is the file's identity and its guest path`() {
        val file = write(File(home, "notes.txt"), "hello")

        assertEquals("${inode(home)}.0:/home/pagurus", root)
        assertTrue(documents.isRoot(root))
        val id = child(root, "notes.txt")
        assertEquals("${inode(file)}.0:/home/pagurus/notes.txt", id)
        assertEquals("hello", documents.file(id).readText())
        assertEquals(id, documents.entry(id)!!.id)
        assertFalse(documents.isRoot(id))
    }

    @Test
    fun `an id stops working once another file takes its path, even with the inode its file had`() {
        val file = write(File(home, "notes.txt"), "hello")
        val id = child(root, "notes.txt")

        identities.reuse(file)

        assertNull(documents.entry(id))
        assertThrows(FileNotFoundException::class.java) { documents.file(id) }
        assertThrows(FileNotFoundException::class.java) { documents.delete(id) }
        assertTrue(file.exists())
        assertNotEquals(id, child(root, "notes.txt"))
    }

    @Test
    fun `a moved or renamed document gets a new id and the old one stops working`() {
        write(File(home, "src/notes.txt"), "hello")
        File(home, "dir").mkdirs()
        val folder = child(root, "src")
        val below = child(folder, "notes.txt")

        val renamed = documents.rename(folder, "lib")
        assertNull(documents.entry(folder))
        assertNull(documents.entry(below))
        assertEquals("lib", documents.entry(renamed)!!.name)

        val moved = documents.move(renamed, child(root, "dir"))
        assertNull(documents.entry(renamed))
        assertEquals(renamed.substringBefore(':'), moved.substringBefore(':'))
        assertEquals("hello", documents.file(child(moved, "notes.txt")).readText())
    }

    @Test
    fun `a link's document is the file it shows, while it shows it`() {
        write(File(home, "a"), "a")
        write(File(home, "b"), "b")
        Files.createSymbolicLink(File(home, "link").toPath(), Paths.get("a"))
        val id = child(root, "link")
        assertEquals(child(root, "a").substringBefore(':'), id.substringBefore(':'))

        Files.delete(File(home, "link").toPath())
        Files.createSymbolicLink(File(home, "link").toPath(), Paths.get("b"))

        assertNull(documents.entry(id))
    }

    @Test
    fun `ids of the old form or spelled otherwise are refused`() {
        val file = write(File(home, "notes.txt"), "hello")
        val inode = inode(file)

        val path = "/home/pagurus/notes.txt"
        for (id in listOf(path, "0$inode.0:$path", "$inode.00:$path", "$inode.0:${path.drop(1)}", "$inode:$path", "-1.0:$path")) {
            assertNull(id, documents.entry(id))
            assertThrows(id, FileNotFoundException::class.java) { documents.file(id) }
        }
        assertNull(documents.entry("$inode.0:/home/pagurus/../pagurus/notes.txt"))
    }

    @Test
    fun `only files and folders are documents`() {
        write(File(home, "notes.txt"), "hello")
        val pipe = File(home, "pipe")
        assertEquals(0, ProcessBuilder("mkfifo", pipe.path).start().waitFor())

        assertEquals(listOf("notes.txt"), documents.children(root).map { it.name })
        assertNull(documents.entry("${inode(pipe)}.0:/home/pagurus/pipe"))
    }

    @Test
    fun `a document is in a folder only while both ids work`() {
        write(File(home, "src/notes.txt"), "hello")
        val folder = child(root, "src")
        val notes = child(folder, "notes.txt")
        assertTrue(documents.isChild(root, notes))
        assertTrue(documents.isChild(folder, notes))
        assertFalse(documents.isChild(notes, folder))

        identities.reuse(File(home, "src"))

        assertFalse(documents.isChild(folder, notes))
        assertTrue(documents.isChild(root, notes))
    }

    @Test
    fun `tells whether an open file is the document's`() {
        val file = write(File(home, "notes.txt"), "hello")
        write(File(home, "other.txt"), "other")
        val id = child(root, "notes.txt")

        RandomAccessFile(file, "r").use { assertTrue(documents.opens(id, fd(file))) }
        val other = File(home, "other.txt")
        RandomAccessFile(other, "r").use { assertFalse(documents.opens(id, fd(other))) }
    }

    @Test
    fun `a new document's id and its folder's`() {
        val folder = documents.create(root, "src", directory = true)
        val file = documents.create(folder, "main.kt", directory = false)

        assertEquals(folder, documents.parentOf(file))
        assertEquals(root, documents.parentOf(folder))
        assertNull(documents.parentOf(root))
        assertEquals(file, child(folder, "main.kt"))
    }

    /** The number this process opened [file] as; only that one is open on it. */
    private fun fd(file: File): Int = File("/proc/self/fd").listFiles()!!.single {
        runCatching { Files.readSymbolicLink(it.toPath()) }.getOrNull() == file.canonicalFile.toPath()
    }.name.toInt()
}
