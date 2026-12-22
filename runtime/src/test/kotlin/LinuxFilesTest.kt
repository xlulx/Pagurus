package io.github.xlulx.pagurus.runtime

import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Assume.assumeNotNull
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Paths
import java.nio.file.attribute.PosixFilePermissions

/** Runs linux_files.c, built for the host. */
class LinuxFilesTest {
    @get:Rule val tmp = TemporaryFolder()

    private val rootfs by lazy { tmp.newFolder("rootfs") }
    private val opened = lazy { LinuxFiles(rootfs) }
    private val linux by opened

    @After
    fun close() {
        if (opened.isInitialized()) linux.close()
    }

    private fun write(path: String, text: String) = File(rootfs, path).apply { parentFile!!.mkdirs(); writeText(text) }

    private fun link(path: String, target: String) {
        val link = File(rootfs, path).apply { parentFile!!.mkdirs() }
        Files.createSymbolicLink(link.toPath(), Paths.get(target))
    }

    private fun text(path: String) = linux.find(path)?.read()?.use { it.readBytes().decodeToString() }

    private fun there(file: File) = Files.exists(file.toPath(), LinkOption.NOFOLLOW_LINKS)

    private fun mode(file: File) = PosixFilePermissions.toString(Files.getPosixFilePermissions(file.toPath()))

    @Test
    fun `links lead where they lead in Linux`() {
        write("etc/hostname", "guest")
        write("usr/share/doc/readme", "docs")
        link("home/user/absolute", "/etc/hostname")
        link("home/user/relative", "../../usr/share/doc")
        link("home/user/above", "../../../../../etc/hostname")
        link("home/user/chain", "relative/readme")
        link("home/user/stored", "${rootfs.path}/etc/hostname")

        assertEquals("guest", text("/home/user/absolute"))
        assertEquals("docs", text("/home/user/relative/readme"))
        assertEquals("guest", text("/home/user/relative/../../../etc/hostname"))
        assertEquals("guest", text("/home/user/above"))
        assertEquals("docs", text("/home/user/chain"))
        assertEquals("guest", text("/home/user/stored"))
        assertEquals("guest", text("//etc/./hostname"))
    }

    @Test
    fun `nothing is found out of the rootfs, in a loop or behind a file`() {
        val outside = File(tmp.newFolder("outside"), "secret").apply { writeText("secret") }
        write("home/user/file", "")
        link("home/user/outside", outside.path)
        link("home/user/sibling", "../../../outside/secret")
        link("home/user/loop", "loop")

        for (name in listOf("outside", "sibling", "loop", "missing", "file/below")) {
            assertNull(name, linux.find("/home/user/$name"))
        }
        val loop = linux.find("/home/user/loop", followLast = false)!!
        assertTrue(loop.isLink)
        assertNull(loop.identity())
    }

    @Test
    fun `the way leads through folders only`() {
        write("home/user/plain", "")
        write("home/user/dir/file", "")
        write("home/user/report", "report")
        link("home/user/through-file", "/home/user/plain/../report")
        link("home/user/through-dir", "/home/user/dir/../report")

        for (name in listOf("plain/../report", "plain/.", "plain/", "through-file")) {
            assertNull(name, linux.find("/home/user/$name"))
        }
        assertEquals("report", text("/home/user/dir/../report"))
        assertEquals("report", text("/home/user/through-dir"))
        assertTrue(linux.find("/home/user/dir/")!!.isFolder)
    }

    @Test
    fun `what was found stays what it is when its path leads elsewhere`() {
        val file = write("home/user/file", "found")
        val outside = tmp.newFolder("outside").also { File(it, "file").writeText("secret") }
        val folder = linux.find("/home/user")!!
        val found = linux.find("/home/user/file")!!

        file.parentFile!!.renameTo(File(rootfs, "home/old"))
        Files.createSymbolicLink(File(rootfs, "home/user").toPath(), outside.toPath())

        assertEquals("found", found.read().use { it.readBytes().decodeToString() })
        linux.createFile(folder, "new", 0b110_100_100)
        assertTrue(File(rootfs, "home/old/new").isFile)
        linux.delete(found)
        assertFalse(File(rootfs, "home/old/file").exists())
        assertEquals(listOf("file"), outside.list()!!.toList())
    }

    @Test
    fun `new files and folders get their mode, never over something or through a link`() {
        val folder = linux.root
        write("taken", "taken")
        link("dangling", "elsewhere")

        assertTrue(linux.createFile(folder, "file", 0b110_110_110).isFile)
        assertTrue(linux.createFolder(folder, "folder", 0b111_111_111).isFolder)

        assertEquals("rw-rw-rw-", mode(File(rootfs, "file")))
        assertEquals("rwxrwxrwx", mode(File(rootfs, "folder")))
        for (name in listOf("taken", "dangling", "folder")) {
            assertThrows(name, FileAlreadyExistsException::class.java) { linux.createFile(folder, name, 0b110_100_100) }
            assertThrows(name, FileAlreadyExistsException::class.java) { linux.createFolder(folder, name, 0b111_101_101) }
        }
        assertEquals("taken", File(rootfs, "taken").readText())
        assertFalse(File(rootfs, "elsewhere").exists())
    }

    @Test
    fun `a move replaces only when asked to`() {
        write("a", "a")
        write("dir/b", "b")
        val dir = linux.find("/dir")!!

        assertThrows(FileAlreadyExistsException::class.java) { linux.move(linux.find("/a")!!, dir, "b") }
        assertEquals("b", File(rootfs, "dir/b").readText())
        linux.move(linux.find("/a")!!, dir, "b", replace = true)
        assertEquals("a", File(rootfs, "dir/b").readText())
        assertThrows(IOException::class.java) { linux.move(dir, dir, "inside") }
        linux.move(dir, linux.root, "moved")
        assertEquals("a", File(rootfs, "moved/b").readText())
    }

    @Test
    fun `deletes a folder with all in it, names that are not UTF-8 too, but nothing links lead to`() {
        write("keep/file", "keep")
        write("dir/sub/deep/file", "")
        link("dir/sub/link", "/keep")
        link("dir/up", "../keep")
        val command = "touch \"\$(printf 'latin\\351')\""
        assertEquals(0, ProcessBuilder("sh", "-c", command).directory(File(rootfs, "dir/sub")).start().waitFor())

        assertEquals(listOf("deep", "link"), linux.find("/dir/sub")!!.names().sorted())
        linux.delete(linux.find("/dir")!!)

        assertFalse(there(File(rootfs, "dir")))
        assertEquals("keep", File(rootfs, "keep/file").readText())
    }

    @Test
    fun `an entry that is no longer at its name is not deleted, nor what took its place`() {
        val dir = write("dir/file", "old").parentFile!!
        val found = linux.find("/dir")!!
        dir.renameTo(File(rootfs, "moved"))
        write("dir/file", "new")

        assertThrows(IOException::class.java) { linux.delete(found) }

        assertEquals("new", File(rootfs, "dir/file").readText())
        assertEquals("old", File(rootfs, "moved/file").readText())
    }

    @Test
    fun `an entry that is no longer at its name is not moved, nor what took its place`() {
        val file = write("file", "old")
        val found = linux.find("/file")!!
        file.renameTo(File(rootfs, "moved"))

        assertThrows(IOException::class.java) { linux.move(found, linux.root, "new") }
        write("file", "other")
        assertThrows(IOException::class.java) { linux.move(found, linux.root, "new") }
        assertThrows(IOException::class.java) { linux.move(found, linux.root, "new", replace = true) }

        assertEquals("other", file.readText())
        assertEquals("old", File(rootfs, "moved").readText())
        assertFalse(there(File(rootfs, "new")))
    }

    @Test
    fun `a folder that takes the name of the one being deleted stays`() {
        val dir = write("dir/file", "").parentFile!!
        val moved = File(rootfs, "moved")

        assertThrows(IOException::class.java) {
            linux.delete(linux.find("/dir")!!) {
                dir.renameTo(moved)
                dir.mkdir()
            }
        }

        assertTrue(dir.isDirectory)
        assertTrue(moved.isDirectory)
    }

    @Test
    fun `a pipe is no file and is not waited for`() {
        assertEquals(0, ProcessBuilder("mkfifo", File(rootfs, "pipe").path).start().waitFor())
        val pipe = linux.find("/pipe")!!

        assertFalse(pipe.isFile)
        assertNull(pipe.identity())
        assertThrows(IOException::class.java) { pipe.read() }
    }

    @Test
    fun `an identity is one file's, whatever its name`() {
        write("a", "a")
        write("b", "b")
        val a = linux.find("/a")!!.identity()
        // Not every host file system has generations.
        assumeNotNull(a)
        assertNotEquals(a, linux.find("/b")!!.identity())
        File(rootfs, "a").renameTo(File(rootfs, "c"))
        assertEquals(a, linux.find("/c")!!.identity())
        assertNotNull(linux.root.identity())
    }

    @Test
    fun `size and time are the file's`() {
        val file = write("a", "12345").apply { setLastModified(1_700_000_000_000) }
        val found = linux.find("/a")!!
        assertEquals(5L, found.size)
        assertEquals(file.lastModified(), found.lastModified)
    }

    @Test
    fun `what a scope found is closed after it`() {
        write("dir/a", "")
        fun open() = File("/proc/self/fd").list()!!.size
        linux.root
        val before = open()
        repeat(50) { linux.scoped { linux.find("/dir/a") } }
        assertEquals(before, open())
    }

    @Test
    fun `names beyond the basic plane are kept`() {
        val name = "\uD83E\uDD80 ğ"
        linux.createFile(linux.root, name, 0b110_100_100)
        assertEquals(listOf(name), linux.root.names())
        assertArrayEquals(name.toByteArray(), linux.find("/$name")!!.rawName)
    }

    @Test
    fun `missing folders are made where links lead in Linux`() {
        write("usr/share/there", "")
        link("home/way", "/usr/share")
        link("home/out", "${tmp.root.path}/outside")
        link("home/file", "/usr/share/there")

        assertEquals("folder", linux.makeFolders("/home/way/new/folder", 0b111_101_101).name)
        assertEquals("rwxr-xr-x", mode(File(rootfs, "usr/share/new/folder")))
        assertTrue(linux.makeFolders("new/folder", 0, from = linux.find("/usr/share")!!).isSame(linux.find("/usr/share/new/folder")!!))
        assertThrows(IOException::class.java) { linux.makeFolders("/home/out/new", 0b111_101_101) }
        assertThrows(IOException::class.java) { linux.makeFolders("/home/file/new", 0b111_101_101) }
        assertFalse(there(File(tmp.root, "outside")))
    }

    @Test
    fun `a write replaces what is at the name, a link too, and leaves nothing else`() {
        val outside = tmp.newFile("outside")
        link("etc/link", outside.path)
        write("etc/file", "old")
        val etc = linux.find("/etc")!!
        val before = linux.find("/etc/file")!!

        for (name in listOf("link", "file", "new")) linux.write(etc, name, "text".toByteArray(), 0b110_100_100)

        assertEquals("", outside.readText())
        assertEquals(listOf("file", "link", "new"), File(rootfs, "etc").list()!!.sorted())
        for (name in listOf("link", "file", "new")) {
            assertEquals("text", File(rootfs, "etc/$name").readText())
            assertEquals("rw-r--r--", mode(File(rootfs, "etc/$name")))
        }
        assertEquals("whoever had it open keeps the old", "old", before.read().use { it.readBytes().decodeToString() })

        write("etc/folder/kept", "kept")
        assertThrows(IOException::class.java) { linux.write(etc, "folder", ByteArray(0), 0b110_100_100) }
        assertEquals(listOf("file", "folder", "link", "new"), File(rootfs, "etc").list()!!.sorted())
    }

    @Test
    fun `only an empty folder is deleted as one`() {
        write("folder/file", "kept")
        val folder = linux.find("/folder")!!
        assertThrows(IOException::class.java) { linux.deleteEmptyFolder(folder) }
        assertEquals("kept", text("/folder/file"))
        File(rootfs, "folder/file").delete()
        linux.deleteEmptyFolder(folder)
        assertFalse(there(File(rootfs, "folder")))
    }

    @Test
    fun `a delete names the folder it may not look into and leaves its mode alone`() {
        write("tree/restricted/note", "keep")
        val restricted = File(rootfs, "tree/restricted")
        val closed = PosixFilePermissions.fromString("---------")
        Files.setPosixFilePermissions(restricted.toPath(), closed)
        try {
            assumeFalse(restricted.canRead())
            val error = assertThrows(java.nio.file.AccessDeniedException::class.java) { linux.delete(linux.find("/tree")!!) }
            assertEquals("restricted", error.file)
            assertEquals(closed, Files.getPosixFilePermissions(restricted.toPath()))
        } finally {
            Files.setPosixFilePermissions(restricted.toPath(), PosixFilePermissions.fromString("rwx------"))
        }
        assertEquals("keep", text("/tree/restricted/note"))
    }

    @Test
    fun `nothing is left behind when no more files can be opened`() {
        write("folder/kept", "old")
        val folder = linux.find("/folder")!!
        val name = LinuxFiles.freshName()
        val calls = listOf<() -> Unit>(
            { linux.write(folder, "kept", "new".toByteArray(), 0b110_100_100) },
            { linux.createLink(folder, name, "/target".toByteArray()) },
            { linux.createFolder(folder, name, 0b111_101_101) },
        )
        // Loads the classes the calls need, which opens files too.
        write("other/$name/file", "")
        val other = linux.find("/other")!!
        assertThrows(IOException::class.java) { linux.write(other, name, ByteArray(0), 0b110_100_100) }
        assertThrows(IOException::class.java) { linux.createLink(other, name, "/target".toByteArray()) }

        val fillers = ArrayList<java.io.FileInputStream>()
        val failures = ArrayList<Throwable?>()
        assumeTrue(limitOpenFiles("${File("/proc/self/fd").list()!!.maxOf { it.toInt() } + 100}"))
        try {
            for (call in calls) {
                try {
                    while (true) fillers += java.io.FileInputStream("/dev/null")
                } catch (e: IOException) {
                    // None are left.
                }
                // The first can open its new file, but not write to it.
                if (call === calls.first()) fillers.removeAt(fillers.lastIndex).close()
                failures += runCatching(call).exceptionOrNull()
            }
        } finally {
            fillers.forEach { it.close() }
            assertTrue("the limit is raised again", limitOpenFiles(hardLimit()))
        }

        for (failure in failures) assertTrue("$failure", failure!!.message!!.let { "error 24" in it || "Too many open files" in it })
        assertEquals(listOf("kept"), File(rootfs, "folder").list()!!.toList())
        assertEquals("old", text("/folder/kept"))
    }

    /** Only the soft limit, which can be raised again. */
    private fun limitOpenFiles(limit: String): Boolean = try {
        ProcessBuilder("prlimit", "--pid=${ProcessHandle.current().pid()}", "--nofile=$limit:").redirectErrorStream(true).start().waitFor() == 0
    } catch (e: IOException) {
        false
    }

    private fun hardLimit() = File("/proc/self/limits").readLines().first { it.startsWith("Max open files") }.split(Regex("\\s+"))[4]
}
