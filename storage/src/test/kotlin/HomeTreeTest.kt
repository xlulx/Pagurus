package io.github.xlulx.pagurus.storage

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Paths
import java.nio.file.attribute.PosixFilePermissions

class HomeTreeTest {
    @get:Rule val tmp = TemporaryFolder()

    private val rootfs by lazy { tmp.newFolder("rootfs") }
    private val home by lazy { File(rootfs, "home/pagurus").apply { mkdirs() } }
    private val tree by lazy { HomeTree(home.parentFile!!.parentFile!!, "/home/pagurus") }

    @After
    fun close() = tree.close()

    private fun at(path: String): HomeTree.Item = tree.find(path) ?: throw FileNotFoundException(path)

    private fun text(path: String) = at(path).shown.read().use { it.readBytes().decodeToString() }

    private fun create(folder: String, name: String, directory: Boolean) = tree.create(at(folder), name, directory).path

    private fun rename(path: String, name: String) = tree.rename(at(path), name)

    private fun move(path: String, target: String) = tree.move(at(path), at(target))

    private fun delete(path: String) = tree.delete(at(path))

    private fun write(file: File, text: String) = file.apply { parentFile!!.mkdirs(); writeText(text) }

    private fun link(file: File, target: String) {
        file.parentFile!!.mkdirs()
        Files.createSymbolicLink(file.toPath(), Paths.get(target))
    }

    private fun names(path: String) = tree.children(at(path)) { it.name }

    private fun mode(file: File) = PosixFilePermissions.toString(Files.getPosixFilePermissions(file.toPath()))

    @Test
    fun `lists the home folder by guest path`() {
        write(File(home, "project/main.py"), "print()")
        write(File(home, ".bashrc"), "")

        val entries = tree.children(at("/home/pagurus")) { Triple(it.name, it.path, it.shown.isFolder) }

        assertEquals(listOf(".bashrc", "project"), entries.map { it.first })
        assertEquals(listOf("/home/pagurus/.bashrc", "/home/pagurus/project"), entries.map { it.second })
        assertTrue(entries[1].third)
        assertEquals("print()", text("/home/pagurus/project/main.py"))
    }

    @Test
    fun `hides proot's own files`() {
        write(File(home, "a"), "")
        write(File(home, ".l2s.a0001"), "")
        write(File(home, ".proot.l2s.b0001"), "")
        write(File(home, ".proot-meta-file.a"), "")

        assertEquals(listOf("a"), names("/home/pagurus"))
        assertNull(tree.find("/home/pagurus/.l2s.a0001"))
    }

    @Test
    fun `refuses ids outside the home folder or with dot names`() {
        write(File(rootfs, "etc/passwd"), "root")
        write(File(home, "a"), "")

        for (id in listOf("/etc/passwd", "/home/pagurusx", "/home/pagurus/../../etc/passwd", "/home/pagurus/./a", "/home/pagurus//a", "home/pagurus/a")) {
            assertNull(id, tree.find(id))
        }
        assertTrue(tree.isChild("/home/pagurus", "/home/pagurus/a"))
        assertFalse(tree.isChild("/home/pagurus", "/home/pagurus/../a"))
        assertFalse(tree.isChild("/home/pagurus/a", "/home/pagurus/ab"))
    }

    @Test
    fun `links resolve inside the rootfs, as the guest sees them`() {
        write(File(rootfs, "usr/share/doc/readme"), "docs")
        write(File(home, ".local/share/claude/versions/2/claude"), "binary")
        link(File(home, "docs"), "/usr/share/doc")
        link(File(home, ".local/bin/claude"), "/home/pagurus/.local/share/claude/versions/2/claude")
        link(File(home, "up"), "../../usr/share/doc/readme")

        assertEquals("docs", text("/home/pagurus/docs/readme"))
        assertEquals("binary", text("/home/pagurus/.local/bin/claude"))
        assertEquals("docs", text("/home/pagurus/up"))
        assertTrue(tree.find("/home/pagurus/docs")!!.shown.isFolder)
    }

    @Test
    fun `link2symlink's host paths resolve too`() {
        write(File(home, ".l2s.a0001"), "shared")
        link(File(home, "a"), File(home, ".l2s.a0001").absolutePath)

        assertEquals("shared", text("/home/pagurus/a"))
        assertEquals(listOf("a"), names("/home/pagurus"))
    }

    @Test
    fun `links never lead outside the rootfs`() {
        val secret = write(File(tmp.root, "app/files/adb/key"), "private")
        link(File(home, "host"), secret.absolutePath)
        link(File(home, "dir"), secret.parentFile!!.absolutePath)
        link(File(home, "escape"), "../../../app/files/adb/key")
        link(File(home, "loop"), "/home/pagurus/loop")
        write(File(home, "kept"), "")

        assertEquals(listOf("kept"), names("/home/pagurus"))
        for (name in listOf("host", "dir/key", "escape", "loop")) {
            val id = "/home/pagurus/$name"
            assertNull(id, tree.find(id))
        }
    }

    @Test
    fun `creates files and folders with the guest's modes and free names`() {
        write(File(home, "notes.txt"), "old")

        val folder = create("/home/pagurus", "src", directory = true)
        val file = create(folder, "main.kt", directory = false)
        val copy = create("/home/pagurus", "notes.txt", directory = false)

        assertEquals("/home/pagurus/src/main.kt", file)
        assertEquals("/home/pagurus/notes (1).txt", copy)
        assertEquals("rwxr-xr-x", mode(File(home, "src")))
        assertEquals("rw-r--r--", mode(File(home, "src/main.kt")))
        assertEquals("old", File(home, "notes.txt").readText())
    }

    @Test
    fun `creates through a link to a folder`() {
        File(rootfs, "srv/www").mkdirs()
        link(File(home, "www"), "/srv/www")

        create("/home/pagurus/www", "index.html", directory = false)

        assertTrue(File(rootfs, "srv/www/index.html").isFile)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `refuses names proot uses`() {
        create("/home/pagurus", ".proot-meta-file.a", directory = false)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `refuses names with a slash`() {
        create("/home/pagurus", "../a", directory = false)
    }

    @Test
    fun `renames and moves the entry itself, with its fake-root record`() {
        write(File(home, "a"), "text")
        write(File(home, ".proot-meta-file.a"), "meta")
        File(home, "dir").mkdirs()
        link(File(home, "link"), "/home/pagurus/dir")

        assertEquals("/home/pagurus/b", rename("/home/pagurus/a", "b"))
        assertEquals("meta", File(home, ".proot-meta-file.b").readText())
        assertEquals("/home/pagurus/dir/b", move("/home/pagurus/b", "/home/pagurus/dir"))
        assertEquals("text", File(home, "dir/b").readText())
        assertEquals("meta", File(home, "dir/.proot-meta-file.b").readText())

        assertEquals("/home/pagurus/l", rename("/home/pagurus/link", "l"))
        assertTrue(Files.isSymbolicLink(File(home, "l").toPath()))
    }

    @Test
    fun `a moved entry's fake-root record replaces one left at its new name`() {
        write(File(home, "b"), "b")
        write(File(home, ".proot-meta-file.b"), "meta")
        write(File(home, "dir/.proot-meta-file.b"), "stale")

        move("/home/pagurus/b", "/home/pagurus/dir")

        assertEquals("meta", File(home, "dir/.proot-meta-file.b").readText())
    }

    @Test
    fun `a fake-root record left at a name goes once an entry without one takes the name`() {
        write(File(home, "a"), "a")
        write(File(home, ".proot-meta-file.b"), "stale")

        rename("/home/pagurus/a", "b")

        assertFalse(File(home, ".proot-meta-file.b").exists())
        assertEquals("a", File(home, "b").readText())
    }

    @Test
    fun `a move is refused, with nothing changed, when a folder is at its fake-root record's name`() {
        write(File(home, "a"), "a")
        write(File(home, "b"), "b")
        write(File(home, ".proot-meta-file.b"), "meta")
        write(File(home, "dir/.proot-meta-file.a/stuck"), "")
        write(File(home, "dir/.proot-meta-file.b/stuck"), "")

        assertThrows(IOException::class.java) { move("/home/pagurus/a", "/home/pagurus/dir") }
        assertThrows(IOException::class.java) { move("/home/pagurus/b", "/home/pagurus/dir") }
        assertEquals("a", File(home, "a").readText())
        assertEquals("b", File(home, "b").readText())
        assertEquals("meta", File(home, ".proot-meta-file.b").readText())
        assertFalse(File(home, "dir/a").exists())
    }

    @Test
    fun `a link moves only where it shows the same file`() {
        write(File(home, "src/notes"), "src")
        write(File(home, "dst/notes"), "dst")
        File(home, "other").mkdirs()
        link(File(home, "src/near"), "notes")
        link(File(home, "src/far"), "../src/notes")
        link(File(home, "src/abs"), "/home/pagurus/src/notes")

        assertThrows(IOException::class.java) { move("/home/pagurus/src/near", "/home/pagurus/dst") }
        assertTrue(Files.isSymbolicLink(File(home, "src/near").toPath()))
        assertEquals("src", text(move("/home/pagurus/src/far", "/home/pagurus/dst")))
        assertEquals("src", text(move("/home/pagurus/src/abs", "/home/pagurus/other")))
        assertEquals("src", text(rename("/home/pagurus/src/near", "close")))
    }

    @Test
    fun `a link is not moved where what it shows goes through itself`() {
        write(File(home, "src/src/link"), "file")
        link(File(home, "src/link"), "src/link")

        assertThrows(IOException::class.java) { move("/home/pagurus/src/link", "/home/pagurus") }
        assertTrue(Files.isSymbolicLink(File(home, "src/link").toPath()))
    }

    @Test
    fun `a fake-root record that comes to the new name before the move goes too`() {
        write(File(home, "a"), "a")
        val record = File(home, ".proot-meta-file.b")
        tree.beforeMove = { record.writeText("another's") }

        rename("/home/pagurus/a", "b")

        assertEquals("a", File(home, "b").readText())
        assertFalse(record.exists())
    }

    @Test
    fun `a file that takes a checked one's name is not moved for it`() {
        val file = write(File(home, "a"), "a")
        write(File(home, ".proot-meta-file.a"), "meta")
        tree.beforeMove = {
            file.renameTo(File(home, "old"))
            write(file, "other")
        }

        assertThrows(IOException::class.java) { rename("/home/pagurus/a", "b") }

        assertEquals("other", file.readText())
        assertEquals("meta", File(home, ".proot-meta-file.a").readText())
        assertFalse(File(home, "b").exists())
    }

    @Test
    fun `an empty folder at a fake-root record's name goes, one with something in it stops a delete first`() {
        write(File(home, "a"), "a")
        File(home, ".proot-meta-file.a").mkdirs()
        write(File(home, "b"), "b")
        val stuck = write(File(home, ".proot-meta-file.b/stuck"), "")

        delete("/home/pagurus/a")
        assertThrows(IOException::class.java) { delete("/home/pagurus/b") }

        assertFalse(File(home, "a").exists())
        assertFalse(File(home, ".proot-meta-file.a").exists())
        assertEquals("b", File(home, "b").readText())
        assertTrue(stuck.exists())
    }

    @Test
    fun `an empty folder that comes to the new record's name goes once the move is done`() {
        write(File(home, "a"), "a")
        val record = File(home, ".proot-meta-file.b")
        tree.beforeMove = { record.mkdir() }

        assertEquals("/home/pagurus/b", rename("/home/pagurus/a", "b"))

        assertFalse(record.exists())
    }

    @Test
    fun `a move that finds its name taken leaves the record of what took it`() {
        write(File(home, "a"), "a")
        write(File(home, "dir/a"), "other")
        write(File(home, "dir/.proot-meta-file.a"), "other's")

        assertThrows(FileAlreadyExistsException::class.java) { move("/home/pagurus/a", "/home/pagurus/dir") }
        assertEquals("other's", File(home, "dir/.proot-meta-file.a").readText())
    }

    @Test
    fun `takes a name too long for a fake-root record only when it has none to keep`() {
        val long = "x".repeat(250)
        write(File(home, "a"), "a")
        write(File(home, "b"), "b")
        write(File(home, ".proot-meta-file.b"), "meta")

        assertEquals("/home/pagurus/$long", rename("/home/pagurus/a", long))
        assertThrows(IOException::class.java) { rename("/home/pagurus/b", "y".repeat(250)) }
        assertEquals("b", File(home, "b").readText())
        assertEquals("meta", File(home, ".proot-meta-file.b").readText())
    }

    @Test(expected = FileAlreadyExistsException::class)
    fun `rename never replaces`() {
        write(File(home, "a"), "a")
        write(File(home, "b"), "b")
        rename("/home/pagurus/a", "b")
    }

    @Test
    fun `deletes a link, not what it points at`() {
        write(File(rootfs, "usr/share/doc/readme"), "docs")
        link(File(home, "docs"), "/usr/share/doc")
        write(File(home, "dir/sub/file"), "")
        write(File(home, ".proot-meta-file.dir"), "")

        delete("/home/pagurus/docs")
        delete("/home/pagurus/dir")

        assertFalse(Files.exists(File(home, "docs").toPath(), LinkOption.NOFOLLOW_LINKS))
        assertTrue(File(rootfs, "usr/share/doc/readme").isFile)
        assertFalse(File(home, "dir").exists())
        assertFalse(File(home, ".proot-meta-file.dir").exists())
    }

    @Test
    fun `deletion resolves the configured home link as a guest path`() {
        val note = write(File(rootfs, "root/users/pagurus/note"), "delete")
        link(File(rootfs, "home"), "/root/users")
        delete("/home/pagurus/note")
        assertFalse(note.exists())
    }

    @Test
    fun `deletion rejects configured home links outside the rootfs and into the hard link store`() {
        val outside = tmp.newFolder("outside")
        val outsideNote = write(File(outside, "pagurus/note"), "keep")
        val storeNote = write(File(rootfs, ".l2s/pagurus/note"), "keep")
        val homeLink = File(rootfs, "home")
        link(homeLink, "../outside")
        assertThrows(IOException::class.java) { delete("/home/pagurus/note") }
        Files.delete(homeLink.toPath())
        link(homeLink, "/.l2s")
        assertThrows(IOException::class.java) { delete("/home/pagurus/note") }
        assertEquals("keep", outsideNote.readText())
        assertEquals("keep", storeNote.readText())
    }

    @Test
    fun `deleting a document stays under the granted tree path`() {
        val saved = write(File(home, "private/project/note"), "keep")
        link(File(home, "shared/alias"), "../private")
        assertThrows(IOException::class.java) { delete("/home/pagurus/shared/alias/project") }
        assertEquals("keep", saved.readText())
    }

    @Test(expected = FileNotFoundException::class)
    fun `the home folder itself cannot be deleted`() {
        delete("/home/pagurus")
    }

    @Test(expected = FileNotFoundException::class)
    fun `the home folder itself cannot be renamed`() {
        home.mkdirs()
        rename("/home/pagurus", "other")
    }
}
