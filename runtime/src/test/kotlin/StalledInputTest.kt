package io.github.xlulx.pagurus.runtime

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class StalledInputTest {
    @Test
    fun `reads what the source gives`() {
        val data = ByteArray(300_000) { it.toByte() }
        val read = StalledInput(1_000) { ByteArrayInputStream(data) }.use { it.readBytes() }
        assertArrayEquals(data, read)
    }

    @Test
    fun `a source that stops giving fails the read in time`() {
        val never = CountDownLatch(1)
        val stalled = object : InputStream() {
            var given = false
            override fun read(): Int = error("unused")
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (given) never.await()
                given = true
                b[off] = 7
                return 1
            }
        }
        StalledInput(100) { stalled }.use { input ->
            assertEquals(7, input.read())
            assertThrows(StalledInput.StalledException::class.java) { input.read() }
        }
        never.countDown()
    }

    @Test
    fun `a read waiting for the source can be stopped well before it would fail`() {
        val never = CountDownLatch(1)
        val stalled = object : InputStream() {
            override fun read(): Int = error("unused")
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                never.await()
                return -1
            }
        }
        var waits = 0
        val started = System.nanoTime()
        StalledInput(60_000, waiting = { if (++waits == 3) throw IOException("stopped") }) { stalled }.use { input ->
            val e = assertThrows(IOException::class.java) { input.read() }
            assertEquals("stopped", e.message)
        }
        assertTrue(System.nanoTime() - started < 5_000_000_000)
        never.countDown()
    }

    @Test
    fun `closing it closes a source that stopped giving, and cancels one still opening`() {
        val never = CountDownLatch(1)
        val closed = CountDownLatch(1)
        val stalled = object : InputStream() {
            override fun read(): Int = error("unused")
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                never.await()
                return -1
            }
            override fun close() = closed.countDown()
        }
        val started = CountDownLatch(1)
        StalledInput(100) { stalled.also { started.countDown() } }.use { input ->
            started.await()
            assertThrows(StalledInput.StalledException::class.java) { input.read() }
        }
        assertTrue(closed.await(5, TimeUnit.SECONDS))
        never.countDown()

        val opening = CountDownLatch(1)
        var cancelled = false
        StalledInput(100, cancelOpen = { cancelled = true; opening.countDown() }) {
            opening.await()
            throw IOException("cancelled")
        }.close()
        assertTrue(cancelled)
    }

    @Test
    fun `a source that cannot be opened fails the read with its reason`() {
        val error = assertThrows(IOException::class.java) {
            StalledInput(1_000) { throw IOException("cannot open it") }.use { it.read() }
        }
        assertEquals("cannot open it", error.message)
    }

    @Test
    fun `waiting for the start fails at once for a source that cannot be opened, and keeps what came first`() {
        StalledInput(1_000) { throw IOException("cannot open it") }.use { input ->
            assertEquals("cannot open it", assertThrows(IOException::class.java) { input.awaitStart() }.message)
        }
        StalledInput(1_000) { ByteArrayInputStream(byteArrayOf(1, 2)) }.use { input ->
            input.awaitStart()
            assertArrayEquals(byteArrayOf(1, 2), input.readBytes())
        }
    }
}
