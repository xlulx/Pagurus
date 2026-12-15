package io.github.xlulx.pagurus.runtime

import java.io.IOException
import kotlin.concurrent.thread

/**
 * Between what uses the Linux files (its processes, the file provider, the app's own writes) and what replaces or
 * removes them: install, update, reset, restore, remove. One per app process, like the files.
 */
class LinuxGate(private val waitMs: Long = WAIT_MS) {
    class BusyException : IOException("Linux is busy: an install, update, reset, restore or removal is running.")

    private val lock = Object()
    private var maintenance: Maintenance? = null
    private var users = 0

    val busy: Boolean get() = synchronized(lock) { maintenance != null }

    /** Refused with [BusyException] while maintenance runs. Closing the use again does nothing. */
    fun enter(): AutoCloseable = synchronized(lock) {
        if (maintenance != null) throw BusyException()
        users++
        Use()
    }

    fun <T> use(block: () -> T): T = enter().use { block() }

    /**
     * Another use for what [held] was let in for. Refused like [enter] once maintenance has closed the gate: it stops
     * the sessions only once, so nothing may start after that.
     */
    fun extend(held: AutoCloseable): AutoCloseable = synchronized(lock) {
        check(held is Use && held.gate === this && held.open) { "not an open use of this gate" }
        if (maintenance != null) throw BusyException()
        users++
        Use()
    }

    internal fun enterDuring(during: Maintenance): AutoCloseable = synchronized(lock) {
        check(maintenance === during) { "not the active maintenance of this gate" }
        users++
        Use()
    }

    /** The use ends with [process]. */
    fun holdUntilExit(process: Process, use: AutoCloseable) {
        thread(isDaemon = true, name = "linux-use") {
            try {
                process.waitFor()
            } finally {
                use.close()
            }
        }
    }

    /**
     * Closes the gate, runs [stop] to end the sessions, and waits until every use has ended. Throws if they do not
     * end in time, with the gate open again and nothing changed. Closing the result opens the gate.
     */
    fun maintain(timeoutMs: Long = waitMs, stop: () -> Unit = {}): Maintenance {
        val started = synchronized(lock) {
            check(maintenance == null) { "maintenance is already running" }
            Maintenance().also { maintenance = it }
        }
        try {
            stop()
            synchronized(lock) {
                val deadline = System.currentTimeMillis() + timeoutMs
                while (users > 0) {
                    val left = deadline - System.currentTimeMillis()
                    if (left <= 0) throw IOException("Linux is still in use: close what uses it, then try again.")
                    lock.wait(left)
                }
            }
        } catch (e: Throwable) {
            started.close()
            throw e
        }
        return started
    }

    private inner class Use : AutoCloseable {
        private var closed = false

        val gate: LinuxGate get() = this@LinuxGate

        val open: Boolean get() = !closed

        override fun close() = synchronized(lock) {
            if (closed) return
            closed = true
            users--
            lock.notifyAll()
        }
    }

    /** Passed to what maintenance itself starts in Linux, which the closed gate would refuse. */
    inner class Maintenance : AutoCloseable {
        override fun close() = synchronized(lock) {
            if (maintenance === this) maintenance = null
        }
    }

    companion object {
        val shared = LinuxGate()

        private const val WAIT_MS = 15_000L
    }
}
