package io.github.xlulx.pagurus.runtime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption

class RootfsArchiveTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun extract(archive: TestArchive): Pair<File, RootfsArchive.Result> {
        val dest = File(tmp.root, "rootfs")
        val result = archive.bytes().inputStream().use { RootfsArchive.extract(it, dest) }
        return dest to result
    }

    @Test
    fun `files, directories and executable bits are unpacked`() {
        val (dest, result) = extract(
            TestArchive()
                .dir("./etc")
                .file("./etc/hostname", "pagurus\n")
                .file("./usr/bin/tool", "#!/bin/sh\n", mode = 0b111_101_101),
        )
        assertEquals("pagurus\n", File(dest, "etc/hostname").readText())
        assertTrue(File(dest, "usr/bin/tool").canExecute())
        assertFalse(File(dest, "etc/hostname").canExecute())
        assertTrue(result.skipped.isEmpty())
    }

    @Test
    fun `progress says how much of the archive has been read, all of it at the end`() {
        val archive = TestArchive().dir("./etc").file("./etc/hostname", "pagurus\n").bytes()
        val reports = mutableListOf<Pair<Int, Long>>()
        RootfsArchive.extract(archive.inputStream(), File(tmp.root, "rootfs"), { count, read -> reports += count to read })
        assertEquals(2 to archive.size.toLong(), reports.last())
    }

    @Test
    fun `set-user-ID and set-group-ID bits are kept through chmod`() {
        val calls = mutableListOf<Pair<String, Int>>()
        val dest = File(tmp.root, "rootfs")
        val archive = TestArchive()
            .file("./usr/bin/sudo", "sudo", mode = 0b100_111_101_101)
            .file("./usr/bin/tool", "tool", mode = 0b111_101_101)
        val result = archive.bytes().inputStream().use {
            RootfsArchive.extract(it, dest, chmod = { path, mode -> calls += path to mode })
        }
        assertEquals(listOf(File(dest, "usr/bin/sudo").toPath().toAbsolutePath().normalize().toString() to 0b100_111_101_101), calls)
        assertTrue(result.skipped.isEmpty())
    }

    @Test
    fun `symlinks keep their targets, absolute ones too`() {
        val (dest, _) = extract(
            TestArchive()
                .file("./usr/bin/bash", "bash")
                .symlink("./bin", "usr/bin")
                .symlink("./etc/mtab", "/proc/self/mounts"),
        )
        assertEquals("usr/bin", Files.readSymbolicLink(File(dest, "bin").toPath()).toString())
        assertEquals("/proc/self/mounts", Files.readSymbolicLink(File(dest, "etc/mtab").toPath()).toString())
        assertEquals("bash", File(dest, "bin/bash").readText())
    }

    @Test
    fun `entries outside the rootfs are skipped`() {
        val outside = File(tmp.root, "evil")
        val (dest, result) = extract(
            TestArchive()
                .file("../evil", "x")
                .file("./ok", "fine"),
        )
        assertFalse(outside.exists())
        assertTrue(File(dest, "ok").isFile)
        assertEquals(1, result.skipped.size)
    }

    @Test
    fun `nothing is written through a symlink from the archive`() {
        // A symlink to a host directory, then a file "inside" it: the file must
        // land in the rootfs, not in the host directory.
        val host = tmp.newFolder("host")
        val (dest, _) = extract(
            TestArchive()
                .symlink("./escape", host.absolutePath)
                .file("./escape/planted", "x"),
        )
        assertFalse(File(host, "planted").exists())
        assertTrue(Files.isSymbolicLink(File(dest, "escape").toPath()) || File(dest, "escape/planted").isFile)
    }

    @Test
    fun `hard links become links or copies with the same content`() {
        val (dest, _) = extract(
            TestArchive()
                .file("./usr/bin/perl5.40", "perl")
                .hardlink("./usr/bin/perl", "./usr/bin/perl5.40"),
        )
        assertEquals("perl", File(dest, "usr/bin/perl").readText())
    }

    @Test
    fun `hard links to missing files are skipped`() {
        val (_, result) = extract(TestArchive().hardlink("./a", "./missing"))
        assertEquals(1, result.skipped.size)
    }

    @Test
    fun `inside rejects escapes and accepts normal names`() {
        val root = tmp.root.toPath()
        assertNull(RootfsArchive.inside(root, "../x"))
        assertNull(RootfsArchive.inside(root, "./a/../../x"))
        assertNull(RootfsArchive.inside(root, "./"))
        assertEquals(root.resolve("etc/passwd"), RootfsArchive.inside(root, "./etc/passwd"))
        assertEquals(root.resolve("etc/passwd"), RootfsArchive.inside(root, "/etc/passwd"))
    }

    @Test
    fun `deleteRecursively removes symlinks without following them`() {
        val outside = tmp.newFolder("outside")
        File(outside, "keep").writeText("keep")
        val tree = tmp.newFolder("tree")
        File(tree, "sub").mkdirs()
        Files.createSymbolicLink(File(tree, "sub/link").toPath(), outside.toPath())
        Files.createSymbolicLink(File(tree, "abs").toPath(), File("/proc/self").toPath())

        FileTrees.deleteRecursively(tree)

        assertFalse(Files.exists(tree.toPath(), LinkOption.NOFOLLOW_LINKS))
        assertEquals("keep", File(outside, "keep").readText())
    }
}
