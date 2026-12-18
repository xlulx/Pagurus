package io.github.xlulx.pagurus.runtime

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/** Copies into the app's storage stop while some of it is still free: Linux lives there too. */
object SpaceKept {
    const val BYTES = 64L shl 20

    class FullException : IOException("Not enough free space.")

    /**
     * Copies [input] to its end into [output], failing once [free] is below [BYTES]. [progress] hears the bytes
     * copied so far, and may throw to stop. Returns the bytes copied.
     */
    fun copy(input: InputStream, output: OutputStream, free: () -> Long, progress: (Long) -> Unit = {}): Long {
        val buffer = ByteArray(1 shl 16)
        var total = 0L
        var checked = -CHECK_EVERY
        while (true) {
            if (total - checked >= CHECK_EVERY) {
                if (free() < BYTES) throw FullException()
                checked = total
            }
            val n = input.read(buffer)
            if (n < 0) return total
            output.write(buffer, 0, n)
            total += n
            progress(total)
        }
    }

    private const val CHECK_EVERY = 1L shl 20
}
