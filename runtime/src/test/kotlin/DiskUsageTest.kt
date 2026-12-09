package io.github.xlulx.pagurus.runtime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files
import java.nio.file.Paths

class DiskUsageTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun write(file: File, bytes: Int) = file.apply { parentFile!!.mkdirs(); writeBytes(ByteArray(bytes)) }

    @Test
    fun `the home folders count apart from the system`() {
        val rootfs = tmp.newFolder("rootfs")
        write(File(rootfs, "usr/bin/bash"), 1000)
        write(File(rootfs, "home/pagurus/project/a"), 300)
        write(File(rootfs, "root/.bashrc"), 20)
        val download = write(File(tmp.root, "cache/downloads/rootfs.tar.xz"), 50)

        val usage = DiskUsage.measure(rootfs, listOf(download.parentFile!!, File(tmp.root, "missing")), tmp.root)

        assertEquals(1000L, usage.system)
        assertEquals(320L, usage.home)
        assertEquals(50L, usage.leftovers)
        assertTrue(usage.free > 0)
        assertTrue(usage.total >= usage.free)
    }

    @Test
    fun `other is what the rest of the device takes, never below zero`() {
        assertEquals(400L, DiskUsage(system = 100, home = 50, leftovers = 50, free = 400, total = 1000).other)
        assertEquals(0L, DiskUsage(system = 100, home = 50, leftovers = 50, free = 400, total = 0).other)
    }

    @Test
    fun `links count as themselves`() {
        val rootfs = tmp.newFolder("rootfs")
        val big = write(File(tmp.root, "outside/big"), 10_000)
        Files.createSymbolicLink(File(rootfs, "big").toPath(), big.toPath())
        Files.createSymbolicLink(File(rootfs, "outside").toPath(), Paths.get(big.parent))

        assertTrue(DiskUsage.size(rootfs) < 1000)
    }

    @Test
    fun `nothing there is nothing`() {
        assertEquals(0L, DiskUsage.size(File(tmp.root, "missing")))
    }
}
