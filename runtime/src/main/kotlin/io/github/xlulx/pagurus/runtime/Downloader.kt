package io.github.xlulx.pagurus.runtime

import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * Downloads a file over HTTP(S), resuming a previous partial download when the
 * server supports ranges. The result is not checked here: the installer
 * checks its SHA-256.
 */
object Downloader {
    fun interface Progress {
        fun onBytes(done: Long, total: Long)
    }

    /**
     * Downloads [url] to [dest] ([size] bytes expected). Data goes to
     * `dest.partial` first, which a later call resumes from.
     * Blocking: call it off the main thread.
     */
    fun download(url: String, dest: File, size: Long, progress: Progress? = null): File {
        val partial = File(dest.path + ".partial")
        dest.parentFile?.mkdirs()
        if (dest.isFile && dest.length() == size) return dest
        if (partial.length() > size) partial.delete()

        val have = partial.length()
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 20_000
            connection.readTimeout = 30_000
            connection.instanceFollowRedirects = true
            if (have > 0) connection.setRequestProperty("Range", "bytes=$have-")
            val append = when (connection.responseCode) {
                HttpURLConnection.HTTP_PARTIAL -> true
                HttpURLConnection.HTTP_OK -> false // no range support: start over
                416 -> {
                    // Range not satisfiable: what we have may be complete or stale.
                    if (have == size) { partial.renameTo(dest); return dest }
                    partial.delete()
                    throw IOException("download: server refused to resume; try again")
                }
                else -> throw IOException("download: HTTP ${connection.responseCode}")
            }
            var done = if (append) have else 0L
            connection.inputStream.use { input ->
                java.io.FileOutputStream(partial, append).use { output ->
                    val buffer = ByteArray(1 shl 16)
                    var lastReport = 0L
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                        done += read
                        if (done - lastReport >= 1 shl 20) {
                            progress?.onBytes(done, size)
                            lastReport = done
                        }
                    }
                }
            }
            progress?.onBytes(done, size)
            if (done != size) throw IOException("download: got $done of $size bytes; try again to resume")
            dest.delete()
            if (!partial.renameTo(dest)) throw IOException("download: cannot move ${partial.name} into place")
            return dest
        } finally {
            connection.disconnect()
        }
    }
}
