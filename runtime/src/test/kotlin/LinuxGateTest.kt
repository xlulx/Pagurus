package io.github.xlulx.pagurus.runtime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

class LinuxGateTest {
    private val gate = LinuxGate()

    @Test
    fun `nothing starts in Linux while maintenance runs, and all can again after`() {
        val maintenance = gate.maintain()
        assertTrue(gate.busy)
        assertThrows(LinuxGate.BusyException::class.java) { gate.enter() }
        maintenance.close()
        assertFalse(gate.busy)
        gate.enter().close()
    }

    @Test
    fun `maintenance stops the sessions, then waits for every use to end`() {
        val use = gate.enter()
        val stopped = CountDownLatch(1)
        val done = CountDownLatch(1)
        thread {
            gate.maintain(timeoutMs = 5_000) { stopped.countDown() }.close()
            done.countDown()
        }
        assertTrue(stopped.await(5, TimeUnit.SECONDS))
        assertEquals(1L, done.count)
        use.close()
        assertTrue(done.await(5, TimeUnit.SECONDS))
    }

    @Test
    fun `a use that does not end fails the maintenance, which changes nothing and opens the gate`() {
        val use = gate.enter()
        assertThrows(IOException::class.java) { gate.maintain(timeoutMs = 50) }
        assertFalse(gate.busy)
        gate.enter().close()
        use.close()
    }

    @Test
    fun `stopping that fails opens the gate too`() {
        assertThrows(IllegalStateException::class.java) { gate.maintain { error("cannot stop") } }
        assertFalse(gate.busy)
    }

    @Test
    fun `a use closed twice counts once`() {
        val first = gate.enter()
        val second = gate.enter()
        first.close()
        first.close()
        assertThrows(IOException::class.java) { gate.maintain(timeoutMs = 50) }
        second.close()
        gate.maintain(timeoutMs = 50).close()
    }

    @Test
    fun `a process holds its use until it ends`() {
        val process = ProcessBuilder("sh", "-c", "read line").start()
        gate.holdUntilExit(process, gate.enter())
        assertThrows(IOException::class.java) { gate.maintain(timeoutMs = 100) }
        process.outputStream.close()
        gate.maintain(timeoutMs = 5_000).close()
    }

    @Test
    fun `an old maintenance closed again does not open the gate of a new one`() {
        val old = gate.maintain()
        old.close()
        val current = gate.maintain()
        old.close()
        assertTrue(gate.busy)
        current.close()
    }

    @Test
    fun `a use taken before the gate closed can be extended while maintenance waits for it`() {
        val gate = LinuxGate(waitMs = 50)
        val held = gate.enter()
        val waiting = thread { runCatching { gate.maintain(timeoutMs = 2_000) }.getOrNull()?.close() }
        while (!gate.busy) Thread.sleep(5)
        assertThrows(LinuxGate.BusyException::class.java) { gate.enter() }
        val extended = gate.extend(held)
        held.close()
        assertTrue(waiting.isAlive)
        extended.close()
        waiting.join(2_000)
        assertFalse(waiting.isAlive)
        assertThrows(IllegalStateException::class.java) { gate.extend(held) }
    }
}
