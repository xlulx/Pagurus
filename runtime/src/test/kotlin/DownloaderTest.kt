package io.github.xlulx.pagurus.runtime

import com.sun.net.httpserver.HttpServer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.net.InetSocketAddress
import kotlin.random.Random

class DownloaderTest {
    @get:Rule val tmp = TemporaryFolder()

    private val data = Random(1).nextBytes(3 * 1024 * 1024 + 17)
    private lateinit var server: HttpServer
    private var supportRanges = true
    private var truncateTo: Int? = null
    private val ranges = mutableListOf<String?>()

    private val url get() = "http://127.0.0.1:${server.address.port}/file"
    private val dest get() = File(tmp.root, "file.tar.xz")
    private val partial get() = File(tmp.root, "file.tar.xz.partial")

    @Before
    fun start() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/file") { exchange ->
            val range = exchange.requestHeaders.getFirst("Range")
            ranges += range
            val from = if (supportRanges && range != null) range.removePrefix("bytes=").removeSuffix("-").toInt() else 0
            val end = truncateTo ?: data.size
            if (from >= end) {
                exchange.sendResponseHeaders(416, -1)
                exchange.close()
                return@createContext
            }
            val body = data.copyOfRange(from, end)
            exchange.sendResponseHeaders(if (from > 0) 206 else 200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.start()
    }

    @After
    fun stop() = server.stop(0)

    @Test
    fun `downloads the whole file and reports progress`() {
        var last = 0L
        Downloader.download(url, dest, data.size.toLong()) { done, _ -> last = done }
        assertArrayEquals(data, dest.readBytes())
        assertEquals(data.size.toLong(), last)
        assertFalse(partial.exists())
    }

    @Test
    fun `resumes from a partial file`() {
        partial.writeBytes(data.copyOfRange(0, 1_000_000))
        Downloader.download(url, dest, data.size.toLong())
        assertEquals("bytes=1000000-", ranges.single())
        assertArrayEquals(data, dest.readBytes())
    }

    @Test
    fun `starts over when the server ignores the range`() {
        supportRanges = false
        partial.writeBytes(ByteArray(1000) { 7 })
        Downloader.download(url, dest, data.size.toLong())
        assertArrayEquals(data, dest.readBytes())
    }

    @Test
    fun `a partial file that is already complete is moved into place, or kept if it cannot be`() {
        partial.writeBytes(data)
        File(dest, "in the way").apply { parentFile!!.mkdirs(); writeText("x") }
        assertThrows(IOException::class.java) { Downloader.download(url, dest, data.size.toLong()) }
        assertEquals(data.size.toLong(), partial.length())

        dest.deleteRecursively()
        Downloader.download(url, dest, data.size.toLong())
        assertArrayEquals(data, dest.readBytes())
        assertFalse(partial.exists())
    }

    @Test
    fun `a short download keeps the partial file for the next try`() {
        truncateTo = 500_000
        assertThrows(IOException::class.java) { Downloader.download(url, dest, data.size.toLong()) }
        assertFalse(dest.exists())
        assertEquals(500_000L, partial.length())

        truncateTo = null
        Downloader.download(url, dest, data.size.toLong())
        assertArrayEquals(data, dest.readBytes())
    }
}
