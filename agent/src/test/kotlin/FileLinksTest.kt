package io.github.xlulx.pagurus.agent

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class FileLinksTest {
    private val dir: File = Files.createTempDirectory("file-links").toFile()

    @After
    fun cleanUp() {
        dir.deleteRecursively()
    }

    @Test
    fun `links to absolute paths are files, once each and in order`() {
        val reply = """
            Done: [the report](/home/pagurus/agents/x/report.pdf) and [a chart](file:///tmp/chart.png "Chart").
            With spaces: [notes](</home/pagurus/my notes.txt>) and [log](/home/pagurus/build%20log.txt).
            Not files: [docs](https://example.com/a), [relative](src/main.kt), [network](//host/share).
            Again: [report](/home/pagurus/agents/x/./report.pdf).
            `[inline](/in/code)`
            ```
            [fenced](/in/a/block)
            ```
        """.trimIndent()
        assertEquals(
            listOf(
                "/home/pagurus/agents/x/report.pdf",
                "/tmp/chart.png",
                "/home/pagurus/my notes.txt",
                "/home/pagurus/build log.txt",
            ),
            FileLinks.paths(reply),
        )
    }

    @Test
    fun `paths are normalized and cannot climb above the root`() {
        assertEquals("/etc/passwd", FileLinks.guestPath("/home/../../../etc/passwd"))
        assertEquals("/a/c", FileLinks.guestPath("/a/b/../c/"))
        assertEquals("/a+b", FileLinks.guestPath("/a+b"))
        assertNull(FileLinks.guestPath("/"))
        assertNull(FileLinks.guestPath("mailto:me"))
        assertNull(FileLinks.guestPath("/a%00b"))
    }

    private fun read(rootfs: File, path: String) = FileLinks.open(rootfs, path)?.use { it.readBytes().decodeToString() }

    @Test
    fun `only regular files of the rootfs are handed out, through links as Linux sees them`() {
        val rootfs = File(dir, "rootfs")
        val report = File(rootfs, "home/pagurus/report.txt").apply { parentFile!!.mkdirs(); writeText("hi") }
        val outside = File(dir, "secret.txt").apply { writeText("not the guest's") }
        File(rootfs, "etc/hostname").apply { parentFile!!.mkdirs(); writeText("guest") }
        val home = File(rootfs, "home/pagurus")
        Files.createSymbolicLink(File(home, "inside").toPath(), report.toPath())
        Files.createSymbolicLink(File(home, "outside").toPath(), outside.toPath())
        Files.createSymbolicLink(File(home, "guest-link").toPath(), File("/etc/hostname").toPath())

        assertEquals("hi", read(rootfs, "/home/pagurus/report.txt"))
        assertEquals(2L, FileLinks.size(rootfs, "/home/pagurus/report.txt"))
        assertEquals("hi", read(rootfs, "/home/pagurus/inside"))
        assertEquals("guest", read(rootfs, "/home/pagurus/guest-link"))
        for (path in listOf("/home/pagurus/outside", "/home/pagurus", "/home/pagurus/missing.txt", "/../secret.txt", "/home/pagurus/report.txt\u0000")) {
            assertNull(path, read(rootfs, path))
            assertNull(path, FileLinks.size(rootfs, path))
        }
        assertNull(read(File(dir, "no-rootfs"), "/home/pagurus/report.txt"))
    }

    @Test
    fun `a link into the Linux environment is one even when it names no file`() {
        for (target in listOf("/a%00b", "/", "file:///", "<file:///a%00b>")) assertTrue(target, FileLinks.isGuestTarget(target))
        for (target in listOf("https://example.com/a", "src/main.kt", "//host/share", "mailto:me")) {
            assertFalse(target, FileLinks.isGuestTarget(target))
        }
    }

    @Test
    fun `a file is found by the path a link gave, not decoded again`() {
        val rootfs = File(dir, "rootfs")
        File(rootfs, "home/pagurus/100%25 done.txt").apply { parentFile!!.mkdirs(); writeText("hi") }
        val path = FileLinks.paths("[it](</home/pagurus/100%2525 done.txt>)").single()
        assertEquals("/home/pagurus/100%25 done.txt", path)
        assertEquals("hi", read(rootfs, path))
    }
}
