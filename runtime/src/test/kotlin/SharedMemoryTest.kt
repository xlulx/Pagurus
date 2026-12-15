package io.github.xlulx.pagurus.runtime

import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SharedMemoryTest {
    @Test
    fun `without a host dev shm a folder of the app stands in`() {
        val dir = Files.createTempDirectory("shm").toFile().resolve("shm")
        assertEquals(listOf("${dir.path}:/dev/shm"), SharedMemory.binds(dir) { false })
        assertTrue(dir.isDirectory)
    }

    @Test
    fun `a host dev shm is used as it is`() {
        val dir = Files.createTempDirectory("shm").toFile().resolve("shm")
        assertTrue(SharedMemory.binds(dir) { true }.isEmpty())
    }
}
