package io.github.xlulx.pagurus.runtime

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException

class SpaceKeptTest {
    private val data = ByteArray(200_000) { it.toByte() }

    @Test
    fun `with space enough everything is copied, and progress hears it`() {
        val output = ByteArrayOutputStream()
        val heard = mutableListOf<Long>()
        val copied = SpaceKept.copy(ByteArrayInputStream(data), output, free = { Long.MAX_VALUE }) { heard += it }
        assertEquals(data.size.toLong(), copied)
        assertArrayEquals(data, output.toByteArray())
        assertEquals(data.size.toLong(), heard.last())
    }

    @Test
    fun `a write that would go into the space kept free is not made`() {
        var free = SpaceKept.BYTES + 100_000
        val output = object : ByteArrayOutputStream() {
            override fun write(b: ByteArray, off: Int, len: Int) {
                super.write(b, off, len)
                free -= len
            }
        }
        assertThrows(SpaceKept.FullException::class.java) {
            SpaceKept.copy(ByteArrayInputStream(data), output, free = { free })
        }
        assertEquals(65_536, output.size())
        assertThrows(SpaceKept.FullException::class.java) {
            SpaceKept.copy(ByteArrayInputStream(data), ByteArrayOutputStream(), free = { SpaceKept.BYTES })
        }
    }

    @Test
    fun `progress can stop the copy`() {
        val e = assertThrows(IOException::class.java) {
            SpaceKept.copy(ByteArrayInputStream(data), ByteArrayOutputStream(), free = { Long.MAX_VALUE }) {
                throw IOException("stopped")
            }
        }
        assertEquals("stopped", e.message)
    }
}
