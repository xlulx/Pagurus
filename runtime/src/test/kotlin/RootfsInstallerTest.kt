package io.github.xlulx.pagurus.runtime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.nio.file.Files

class RootfsInstallerTest {
    @get:Rule val tmp = TemporaryFolder()

    private val base by lazy { File(tmp.root, "linux") }
    private val installer by lazy { RootfsInstaller(base) }

    private fun archive(marker: String = "1"): Pair<File, String> {
        val file = TestArchive.minimalRootfs(marker).writeTo(File(tmp.root, "rootfs-$marker.tar.xz"))
        return file to FileTrees.sha256(file)
    }

    @Test
    fun `install unpacks, records the version and leaves no staging behind`() {
        val (file, sha) = archive()
        val installed = installer.install(file, sha.uppercase(), "1")

        assertEquals(RootfsInstaller.Installed("1", sha), installed)
        assertEquals(installed, installer.installed())
        assertTrue(File(base, "rootfs/usr/bin/bash").canExecute())
        assertEquals(listOf("rootfs", "rootfs.properties"), base.list()!!.sorted())
    }

    @Test
    fun `a wrong checksum installs nothing`() {
        val (file, _) = archive()
        assertThrows(RootfsInstaller.ChecksumMismatchException::class.java) {
            installer.install(file, "0".repeat(64), "1")
        }
        assertNull(installer.installed())
        assertFalse(File(base, "rootfs").exists())
    }

    @Test
    fun `an archive that is not a rootfs keeps the installed one`() {
        val (good, goodSha) = archive("good")
        installer.install(good, goodSha, "1")
        val bad = TestArchive().file("./hello", "hi").writeTo(File(tmp.root, "bad.tar.xz"))

        assertThrows(RootfsInstaller.InvalidRootfsException::class.java) {
            installer.install(bad, FileTrees.sha256(bad), "2")
        }
        assertEquals("1", installer.installed()?.version)
        assertEquals("#!bash good", File(base, "rootfs/usr/bin/bash").readText())
        assertFalse(File(base, "rootfs.staging").exists())
    }

    @Test
    fun `installing again keeps the files behind the homes' hard links and drops the rest`() {
        val (first, firstSha) = archive("first")
        installer.install(first, firstSha, "1")
        val rootfs = File(base, "rootfs")
        val links = HardLinks.folder(rootfs).apply { mkdirs() }
        for (name in listOf("mine", "system")) {
            File(links, ".l2s.$name.10001.0002").writeText(name)
            Files.createSymbolicLink(File(links, ".l2s.$name.10001").toPath(), File(links, "./.l2s.$name.10001.0002").toPath())
        }
        File(rootfs, "root").mkdirs()
        Files.createSymbolicLink(File(rootfs, "root/mine").toPath(), File(links, ".l2s.mine.10001").toPath())
        Files.createSymbolicLink(File(rootfs, "etc/system").toPath(), File(links, ".l2s.system.10001").toPath())
        val (second, secondSha) = archive("second")

        installer.install(second, secondSha, "2")

        assertEquals("mine", File(rootfs, "root/mine").readText())
        assertEquals(listOf(".l2s.mine.10001", ".l2s.mine.10001.0002"), HardLinks.folder(rootfs).list()!!.sorted())
    }

    @Test
    fun `installing again replaces the rootfs but keeps the home folder`() {
        val (first, firstSha) = archive("first")
        installer.install(first, firstSha, "1")
        File(base, "rootfs/root/project/notes").apply { parentFile!!.mkdirs(); writeText("mine") }
        File(base, "rootfs/etc/changed").writeText("x")
        val second = TestArchive.minimalRootfs("second").dir("./root").file("./root/.profile", "new image")
            .writeTo(File(tmp.root, "second.tar.xz"))

        installer.install(second, FileTrees.sha256(second), "2")

        assertEquals("2", installer.installed()?.version)
        assertEquals("#!bash second", File(base, "rootfs/usr/bin/bash").readText())
        assertEquals("mine", File(base, "rootfs/root/project/notes").readText())
        assertFalse(File(base, "rootfs/root/.profile").exists())
        assertFalse(File(base, "rootfs/etc/changed").exists())
        assertEquals(listOf("rootfs", "rootfs.properties"), base.list()!!.sorted())
    }

    @Test
    fun `the first install has the image's home folder`() {
        val image = TestArchive.minimalRootfs().dir("./root").file("./root/.profile", "image").writeTo(File(tmp.root, "a.tar.xz"))
        installer.install(image, FileTrees.sha256(image), "1")
        assertEquals("image", File(base, "rootfs/root/.profile").readText())
    }

    @Test
    fun `each user's folder in home replaces the image's, and new ones from the image are added`() {
        val (first, firstSha) = archive("first")
        installer.install(first, firstSha, "1")
        File(base, "rootfs/home/pagurus/project/notes").apply { parentFile!!.mkdirs(); writeText("mine") }
        File(base, "rootfs/home/other/a").apply { parentFile!!.mkdirs(); writeText("other") }
        val second = TestArchive.minimalRootfs("second").dir("./home").dir("./home/pagurus")
            .file("./home/pagurus/.profile", "image").dir("./home/newuser").file("./home/newuser/.profile", "new")
            .writeTo(File(tmp.root, "second.tar.xz"))

        installer.install(second, FileTrees.sha256(second), "2")

        assertEquals("mine", File(base, "rootfs/home/pagurus/project/notes").readText())
        assertFalse(File(base, "rootfs/home/pagurus/.profile").exists())
        assertEquals("other", File(base, "rootfs/home/other/a").readText())
        assertEquals("new", File(base, "rootfs/home/newuser/.profile").readText())
        assertEquals(listOf("rootfs", "rootfs.properties"), base.list()!!.sorted())
    }

    @Test
    fun `an update from a rootfs without home has the image's`() {
        val (first, firstSha) = archive("first")
        installer.install(first, firstSha, "1")
        val second = TestArchive.minimalRootfs("second").dir("./home").dir("./home/pagurus")
            .file("./home/pagurus/.profile", "image").writeTo(File(tmp.root, "second.tar.xz"))

        installer.install(second, FileTrees.sha256(second), "2")

        assertEquals("image", File(base, "rootfs/home/pagurus/.profile").readText())
    }

    @Test
    fun `home folders left by an install cut short are the ones kept`() {
        val (first, firstSha) = archive("first")
        installer.install(first, firstSha, "1")
        File(base, "rootfs.properties").delete()
        File(base, "rootfs.keep/root/notes").apply { parentFile!!.mkdirs(); writeText("mine") }
        File(base, "rootfs.keep/home/pagurus/notes").apply { parentFile!!.mkdirs(); writeText("mine too") }
        File(base, "rootfs/root/other").apply { parentFile!!.mkdirs(); writeText("not the user's") }
        File(base, "rootfs/home/pagurus/other").apply { parentFile!!.mkdirs(); writeText("not the user's") }
        assertNull(installer.installed())

        val (second, secondSha) = archive("second")
        installer.install(second, secondSha, "2")

        assertEquals("mine", File(base, "rootfs/root/notes").readText())
        assertEquals("mine too", File(base, "rootfs/home/pagurus/notes").readText())
        assertFalse(File(base, "rootfs/root/other").exists())
        assertFalse(File(base, "rootfs/home/pagurus/other").exists())
        assertEquals(listOf("rootfs", "rootfs.properties"), base.list()!!.sorted())
    }

    @Test
    fun `a home folder an older app left in home_keep is kept`() {
        val (first, firstSha) = archive("first")
        installer.install(first, firstSha, "1")
        File(base, "rootfs.properties").delete()
        File(base, "home.keep/notes").apply { parentFile!!.mkdirs(); writeText("mine") }
        File(base, "rootfs/root/other").apply { parentFile!!.mkdirs(); writeText("not the user's") }

        val (second, secondSha) = archive("second")
        installer.install(second, secondSha, "2")

        assertEquals("mine", File(base, "rootfs/root/notes").readText())
        assertFalse(File(base, "rootfs/root/other").exists())
        assertEquals(listOf("rootfs", "rootfs.properties"), base.list()!!.sorted())
    }

    @Test
    fun `beforeReplace runs once the new rootfs is unpacked, while the old one is untouched`() {
        val (first, firstSha) = archive("first")
        installer.install(first, firstSha, "1")
        File(base, "rootfs/root/notes").apply { parentFile!!.mkdirs(); writeText("mine") }
        val (second, secondSha) = archive("second")
        var ran = 0
        installer.install(second, secondSha, "2") {
            ran++
            assertEquals("1", installer.installed()?.version)
            assertEquals("#!bash first", File(base, "rootfs/usr/bin/bash").readText())
            assertEquals("mine", File(base, "rootfs/root/notes").readText())
            assertTrue(File(base, "rootfs.staging/usr/bin/bash").isFile)
        }
        assertEquals(1, ran)
    }

    @Test
    fun `if the new rootfs cannot move into place, the previous one comes back with its home and version`() {
        val (first, firstSha) = archive("first")
        installer.install(first, firstSha, "1")
        File(base, "rootfs/root/notes").apply { parentFile!!.mkdirs(); writeText("mine") }
        File(base, "rootfs/etc/installed-package").writeText("x")
        val (second, secondSha) = archive("second")

        assertThrows(IOException::class.java) {
            installer.install(second, secondSha, "2") { FileTrees.deleteRecursively(File(base, "rootfs.staging")) }
        }
        assertEquals("1", installer.installed()?.version)
        assertEquals("#!bash first", File(base, "rootfs/usr/bin/bash").readText())
        assertEquals("mine", File(base, "rootfs/root/notes").readText())
        assertTrue(File(base, "rootfs/etc/installed-package").exists())
        assertEquals(listOf("rootfs", "rootfs.properties"), base.list()!!.sorted())
    }

    @Test
    fun `a relative home link into another kept directory survives an update`() {
        val (first, sha) = archive()
        installer.install(first, sha, "1")
        val root = installer.rootfsDir
        File(root, "root/users").mkdirs()
        File(root, "root/users/notes").writeText("mine")
        val home = File(root, "home").toPath()
        Files.createSymbolicLink(home, home.fileSystem.getPath("root/users"))
        installer.install(first, sha, "2")
        assertEquals("root/users", Files.readSymbolicLink(home).toString())
        assertEquals("mine", File(root, "home/notes").readText())
        assertEquals("2", installer.installed()?.version)
    }

    @Test
    fun `an update refuses a home link into the hard link store and restores the old rootfs`() {
        val (first, sha) = archive()
        installer.install(first, sha, "1")
        val root = installer.rootfsDir
        val stored = File(root, ".l2s/users/notes").apply { parentFile!!.mkdirs(); writeText("mine") }
        val home = File(root, "home").toPath()
        Files.createSymbolicLink(home, home.fileSystem.getPath(".l2s/users"))
        assertThrows(IOException::class.java) { installer.install(first, sha, "2") }
        assertEquals(".l2s/users", Files.readSymbolicLink(home).toString())
        assertEquals("mine", stored.readText())
        assertEquals("1", installer.installed()?.version)
    }

    @Test
    fun `a failed move restores a relative home link before the marker`() {
        val (first, sha) = archive()
        installer.install(first, sha, "1")
        val root = installer.rootfsDir
        File(root, "users/pagurus").mkdirs()
        val home = File(root, "home").toPath()
        Files.createSymbolicLink(home, home.fileSystem.getPath("users"))
        File(root, ".l2s").mkdirs()
        val broken = failingMove("rootfs/.l2s", "rootfs.keep/.l2s")
        assertThrows(IOException::class.java) { broken.install(first, sha, "2") }
        assertEquals("users", Files.readSymbolicLink(home).toString())
        assertTrue(File(root, "home/pagurus").isDirectory)
        assertEquals("1", installer.installed()?.version)
    }

    /** Fails that move once: the rollback's own move of it goes through. */
    private fun failingMove(from: String, to: String): RootfsInstaller {
        var failed = false
        return RootfsInstaller(base) { a, b ->
            if (!failed && a == File(base, from) && b == File(base, to)) {
                failed = true
                false
            } else {
                a.renameTo(b)
            }
        }
    }

    @Test
    fun `a leftover rootfs_old is never put in place of the installed rootfs`() {
        val (first, firstSha) = archive("first")
        installer.install(first, firstSha, "1")
        File(base, "rootfs/root/notes").apply { parentFile!!.mkdirs(); writeText("mine") }
        File(base, "rootfs.old/usr/bin/bash").apply { parentFile!!.mkdirs(); writeText("#!bash stale") }
        val (second, secondSha) = archive("second")

        assertThrows(IOException::class.java) {
            failingMove("rootfs/root", "rootfs.keep/root").install(second, secondSha, "2")
        }
        assertEquals("1", installer.installed()?.version)
        assertEquals("#!bash first", File(base, "rootfs/usr/bin/bash").readText())
        assertEquals("mine", File(base, "rootfs/root/notes").readText())
        assertFalse(File(base, "rootfs.keep").exists())
    }

    @Test
    fun `a rolled back update leaves home without the new image's folders`() {
        val (first, firstSha) = archive("first")
        installer.install(first, firstSha, "1")
        File(base, "rootfs/home/pagurus/notes").apply { parentFile!!.mkdirs(); writeText("mine") }
        File(base, "rootfs/.l2s").mkdirs()
        val second = TestArchive.minimalRootfs("second").dir("./home").dir("./home/newuser")
            .file("./home/newuser/.profile", "new").writeTo(File(tmp.root, "second.tar.xz"))

        assertThrows(IOException::class.java) {
            failingMove("rootfs.keep/.l2s", "rootfs/.l2s").install(second, FileTrees.sha256(second), "2")
        }
        assertEquals("1", installer.installed()?.version)
        assertEquals("#!bash first", File(base, "rootfs/usr/bin/bash").readText())
        assertEquals(listOf("pagurus"), File(base, "rootfs/home").list()!!.toList())
        assertEquals("mine", File(base, "rootfs/home/pagurus/notes").readText())
        assertTrue(File(base, "rootfs/.l2s").isDirectory)
        assertEquals(listOf("rootfs", "rootfs.properties"), base.list()!!.sorted())
    }

    @Test
    fun `a rolled back update from a rootfs without home has none again`() {
        val (first, firstSha) = archive("first")
        installer.install(first, firstSha, "1")
        File(base, "rootfs/.l2s").mkdirs()
        val second = TestArchive.minimalRootfs("second").dir("./home").dir("./home/newuser")
            .file("./home/newuser/.profile", "new").writeTo(File(tmp.root, "second.tar.xz"))

        assertThrows(IOException::class.java) {
            failingMove("rootfs.keep/.l2s", "rootfs/.l2s").install(second, FileTrees.sha256(second), "2")
        }
        assertEquals("1", installer.installed()?.version)
        assertFalse(File(base, "rootfs/home").exists())
        assertTrue(File(base, "rootfs/.l2s").isDirectory)
        assertEquals(listOf("rootfs", "rootfs.properties"), base.list()!!.sorted())
    }

    @Test
    fun `a first install that fails leaves the kept homes for the next one`() {
        File(base, "rootfs.keep/root/notes").apply { parentFile!!.mkdirs(); writeText("mine") }
        File(base, "rootfs.keep/.l2s").mkdirs()
        val (file, sha) = archive()

        assertThrows(IOException::class.java) { failingMove("rootfs.keep/.l2s", "rootfs/.l2s").install(file, sha, "1") }
        assertNull(installer.installed())
        assertFalse(File(base, "rootfs").exists())
        assertEquals("mine", File(base, "rootfs.keep/root/notes").readText())

        installer.install(file, sha, "1")
        assertEquals("mine", File(base, "rootfs/root/notes").readText())
    }

    @Test
    fun `if beforeReplace fails, the installed rootfs and its home stay`() {
        val (first, firstSha) = archive("first")
        installer.install(first, firstSha, "1")
        File(base, "rootfs/root/notes").apply { parentFile!!.mkdirs(); writeText("mine") }
        val (second, secondSha) = archive("second")

        assertThrows(IllegalStateException::class.java) {
            installer.install(second, secondSha, "2") { throw IllegalStateException("busy") }
        }
        assertEquals("1", installer.installed()?.version)
        assertEquals("mine", File(base, "rootfs/root/notes").readText())
        assertEquals(listOf("rootfs", "rootfs.properties"), base.list()!!.sorted())
    }

    @Test
    fun `the format is recorded, and a rootfs from before formats is format 1`() {
        val (file, sha) = archive()
        installer.install(file, sha, "1")
        assertEquals(RootfsInstaller.FORMAT, installer.installed()?.format)
        File(base, "rootfs.properties").writeText("version=1\nsha256=$sha\n")
        assertEquals(1, installer.installed()?.format)
    }

    @Test
    fun `migrate runs each newer step once, in order`() {
        val (file, sha) = archive()
        installer.install(file, sha, "1")
        val ran = mutableListOf<Int>()
        val steps = mapOf<Int, (File) -> Unit>(
            1 to { ran += 1 },
            2 to { ran += 2 },
            3 to { root -> ran += 3; assertEquals(File(base, "rootfs"), root) },
        )

        installer.migrate(steps)
        assertEquals(listOf(2, 3), ran)
        assertEquals(3, installer.installed()?.format)
        assertEquals("1", installer.installed()?.version)

        installer.migrate(steps)
        assertEquals(listOf(2, 3), ran)
    }

    @Test
    fun `a failed migration step is retried next time`() {
        val (file, sha) = archive()
        installer.install(file, sha, "1")
        var fail = true
        val steps = mapOf<Int, (File) -> Unit>(2 to { if (fail) throw java.io.IOException("no") })
        assertThrows(java.io.IOException::class.java) { installer.migrate(steps) }
        assertEquals(1, installer.installed()?.format)
        fail = false
        installer.migrate(steps)
        assertEquals(2, installer.installed()?.format)
    }

    @Test
    fun `an update is offered only for a newer numbered rootfs`() {
        fun latest(version: String, sha: String = "b") = Component("rootfs", version, "https://x/r.tar.xz", sha, 1)
        val installed = RootfsInstaller.Installed("3", "a")
        assertTrue(LinuxEnvironment.updateAvailable(installed, latest("4")))
        assertFalse(LinuxEnvironment.updateAvailable(installed, latest("3")))
        assertFalse(LinuxEnvironment.updateAvailable(installed, latest("2")))
        assertFalse(LinuxEnvironment.updateAvailable(installed, latest("4", sha = "a")))
        assertFalse(LinuxEnvironment.updateAvailable(installed, latest("next")))
        assertFalse(LinuxEnvironment.updateAvailable(RootfsInstaller.Installed("test", "a"), latest("4")))
    }

    /** Needs PAGURUS_TEST_ROOTFS: a .tar.xz from guest/rootfs/build.sh, with its .sha256 next to it. */
    @Test
    fun `a real rootfs installs`() {
        val path = System.getenv("PAGURUS_TEST_ROOTFS")
        assumeTrue("PAGURUS_TEST_ROOTFS not set", !path.isNullOrEmpty())
        val file = File(path!!)
        val sha = File("$path.sha256").readText().substringBefore(' ')

        installer.install(file, sha, "test")

        val root = File(base, "rootfs")
        assertTrue(File(root, "usr/bin/bash").canExecute())
        assertTrue(File(root, "usr/bin/apt-get").canExecute())
        assertTrue(File(root, "etc/pagurus-release").isFile)
        assertEquals("usr/bin", java.nio.file.Files.readSymbolicLink(File(root, "bin").toPath()).toString())
    }

    @Test
    fun `uninstall removes everything`() {
        val (file, sha) = archive()
        installer.install(file, sha, "1")
        File(base, "home.keep/notes").apply { parentFile!!.mkdirs(); writeText("x") }
        File(base, "rootfs.keep/home/notes").apply { parentFile!!.mkdirs(); writeText("x") }
        installer.uninstall()
        assertNull(installer.installed())
        assertTrue(base.list()!!.isEmpty())
    }

    @Test
    fun `leftovers are an interrupted install's, never the kept home folders`() {
        val names = installer.leftovers().map { it.name }

        assertEquals(listOf("rootfs.staging", "rootfs.old"), names)
        assertTrue(installer.leftovers().none { it.name.contains("keep") || it == installer.rootfsDir })
    }
}
