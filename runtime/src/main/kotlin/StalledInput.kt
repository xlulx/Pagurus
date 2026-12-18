package io.github.xlulx.pagurus.runtime

import java.io.IOException
import java.io.InputStream
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * Opens and reads [open]'s stream on a thread of its own, and fails a read that waits more than [idleMs] for it.
 * Closing it closes the source, which on Android ends a read blocked on it, and calls [cancelOpen] for an open still
 * waiting; a provider that ignores that keeps the thread until it answers. [what] names the source in the failure;
 * [waiting] is called at least every [WAIT_SLICE_MS] while a read waits, and may throw to stop it.
 */
class StalledInput(
    private val idleMs: Long,
    private val what: String = "The file",
    private val cancelOpen: () -> Unit = {},
    private val waiting: () -> Unit = {},
    open: () -> InputStream,
) : InputStream() {
    class StalledException(what: String, seconds: Long) : IOException("$what stopped arriving for $seconds s.")

    private sealed interface Chunk {
        class Data(val bytes: ByteArray, val size: Int) : Chunk

        class Failed(val error: Throwable) : Chunk

        data object End : Chunk
    }

    private val chunks = ArrayBlockingQueue<Chunk>(4)

    @Volatile private var closed = false
    @Volatile private var source: InputStream? = null
    private var current: Chunk.Data? = null
    private var offset = 0
    private var ended = false

    init {
        Thread({
            try {
                open().use { source ->
                    this.source = source
                    while (!closed) {
                        val buffer = ByteArray(1 shl 16)
                        val n = source.read(buffer)
                        if (n < 0) break
                        if (n > 0) put(Chunk.Data(buffer, n))
                    }
                }
                put(Chunk.End)
            } catch (e: Throwable) {
                put(Chunk.Failed(e))
            }
        }, "stalled-input-source").apply { isDaemon = true; start() }
    }

    /** Gives up once nobody reads any more. */
    private fun put(chunk: Chunk) {
        while (!closed && !chunks.offer(chunk, 100, TimeUnit.MILLISECONDS)) Unit
    }

    /** Waits for the source to open and send something, so that one that cannot be read fails before anything starts. */
    fun awaitStart() {
        if (current == null) next()
    }

    override fun read(): Int {
        val one = ByteArray(1)
        return if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 0xff
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (len == 0) return 0
        val data = current ?: next() ?: return -1
        val n = minOf(len, data.size - offset)
        System.arraycopy(data.bytes, offset, b, off, n)
        offset += n
        if (offset == data.size) current = null
        return n
    }

    private fun next(): Chunk.Data? {
        if (ended) return null
        val deadline = System.nanoTime() + idleMs * 1_000_000
        var chunk: Chunk? = null
        while (chunk == null) {
            waiting()
            val left = (deadline - System.nanoTime()) / 1_000_000
            if (left <= 0) throw StalledException(what, idleMs / 1000)
            chunk = chunks.poll(minOf(left, WAIT_SLICE_MS), TimeUnit.MILLISECONDS)
        }
        return when (chunk) {
            is Chunk.Data -> chunk.also { current = it; offset = 0 }
            is Chunk.Failed -> throw chunk.error as? IOException ?: IOException(chunk.error)
            Chunk.End -> null.also { ended = true }
        }
    }

    override fun close() {
        closed = true
        cancelOpen()
        try {
            source?.close()
        } catch (e: IOException) {
        }
    }

    companion object {
        const val WAIT_SLICE_MS = 100L
    }
}
