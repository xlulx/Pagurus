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
    fun `installing again replaces the rootfs`() {
        val (first, firstSha) = archive("first")
        installer.install(first, firstSha, "1")
        File(base, "rootfs/root/leftover").apply { parentFile!!.mkdirs(); writeText("x") }
        val (second, secondSha) = archive("second")

        installer.install(second, secondSha, "2")

        assertEquals("2", installer.installed()?.version)
        assertEquals("#!bash second", File(base, "rootfs/usr/bin/bash").readText())
        assertFalse(File(base, "rootfs/root/leftover").exists())
        assertFalse(File(base, "rootfs.old").exists())
    }

    /**
     * Installs a real rootfs from rootfs/build.sh when PAGURUS_TEST_ROOTFS points
     * at its .tar.xz (with the .sha256 next to it). Skipped otherwise.
     */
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
        installer.uninstall()
        assertNull(installer.installed())
        assertTrue(base.list()!!.isEmpty())
    }
}
