package io.github.xlulx.pagurus.runtime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import kotlin.concurrent.thread

class GuestDnsTest {
    @Test
    fun `servers that answer are kept, in Android's order and at most three`() {
        val choice = GuestDns.choose(listOf("10.0.0.1", "10.0.0.2", "fe80::1%23", "10.0.0.3", "10.0.0.4"),
            answered("10.0.0.4", "fe80::1%23", "10.0.0.2", "10.0.0.3"))
        assertEquals(listOf("10.0.0.2", "fe80::1%23", "10.0.0.3"), choice.servers)
        assertEquals("4 of 5 of Android's servers answered", choice.note)
    }

    @Test
    fun `public servers when none of Android's answer or there are none`() {
        assertEquals(listOf("1.1.1.1", "8.8.8.8"), GuestDns.choose(listOf("213.74.0.4", "213.74.1.4"), mapOf("213.74.0.4" to GuestDns.Reply.SILENT)).servers)
        assertEquals("Android's servers did not answer: 213.74.0.4, 213.74.1.4",
            GuestDns.choose(listOf("213.74.0.4", "213.74.1.4"), mapOf("213.74.0.4" to GuestDns.Reply.SILENT)).note)
        assertEquals(listOf("1.1.1.1", "8.8.8.8"), GuestDns.choose(emptyList(), null).servers)
    }

    private fun answered(vararg servers: String) = servers.associateWith { GuestDns.Reply.ANSWERED }

    @Test
    fun `servers that refuse the check are followed by a public one when none answers`() {
        val replies = mapOf("10.8.0.1" to GuestDns.Reply.REFUSED, "10.0.0.1" to GuestDns.Reply.SILENT)
        val choice = GuestDns.choose(listOf("10.8.0.1", "10.0.0.1"), replies)
        assertEquals(listOf("10.8.0.1", "1.1.1.1"), choice.servers)
        assertEquals("none of 2 of Android's servers answered, 1 refused", choice.note)
        assertEquals(listOf("1.1.1.1", "8.8.8.8"),
            GuestDns.choose(listOf("1.1.1.1"), mapOf("1.1.1.1" to GuestDns.Reply.REFUSED)).servers)
        val both = mapOf("1.1.1.1" to GuestDns.Reply.REFUSED, "8.8.8.8" to GuestDns.Reply.REFUSED)
        assertEquals(listOf("1.1.1.1", "8.8.8.8"), GuestDns.choose(listOf("1.1.1.1", "8.8.8.8"), both).servers)
    }

    @Test
    fun `a server that refuses the check fills only a free place, in Android's order, with no public one`() {
        val refused = mapOf("10.8.0.1" to GuestDns.Reply.REFUSED)
        val mixed = GuestDns.choose(listOf("10.8.0.1", "10.0.0.2", "10.0.0.3"), refused + answered("10.0.0.2", "10.0.0.3"))
        assertEquals(listOf("10.8.0.1", "10.0.0.2", "10.0.0.3"), mixed.servers)
        assertEquals("2 of 3 of Android's servers answered, 1 refused", mixed.note)
        val full = answered("10.0.0.2", "10.0.0.3", "10.0.0.4")
        assertEquals(listOf("10.0.0.2", "10.0.0.3", "10.0.0.4"),
            GuestDns.choose(listOf("10.8.0.1", "10.0.0.2", "10.0.0.3", "10.0.0.4"), refused + full).servers)
    }

    @Test
    fun `a link-local server keeps its zone as a number`() {
        val address = java.net.Inet6Address.getByAddress(null, InetAddress.getByName("fe80::1").address, 7)
        assertEquals("fe80:0:0:0:0:0:0:1%7", GuestDns.text(address))
        assertEquals("10.0.0.1", GuestDns.text(InetAddress.getByName("10.0.0.1")))
    }

    @Test
    fun `unchecked servers are followed by a public one`() {
        assertEquals(listOf("10.0.0.1", "10.0.0.2", "1.1.1.1"), GuestDns.choose(listOf("10.0.0.1", "10.0.0.2", "10.0.0.3"), null).servers)
        assertEquals(listOf("1.1.1.1"), GuestDns.choose(listOf("1.1.1.1"), null).servers)
    }

    @Test
    fun `the query asks for the root's name servers`() {
        val query = GuestDns.query(0x1234)
        assertEquals(17, query.size)
        assertEquals(listOf(0x12, 0x34, 1, 0, 0, 1), query.take(6).map { it.toInt() and 0xff })
        assertEquals(listOf(0, 0, 2, 0, 1), query.takeLast(5).map { it.toInt() })
    }

    @Test
    fun `a reply needs the id and the reply bit, and an answer no error`() {
        val reply = GuestDns.query(7).copyOf().also { it[2] = 0x81.toByte(); it[3] = 0x80.toByte() }
        assertEquals(GuestDns.Reply.ANSWERED, GuestDns.reply(7, reply))
        assertNull(GuestDns.reply(8, reply))
        assertNull(GuestDns.reply(7, GuestDns.query(7)))
        assertEquals(GuestDns.Reply.REFUSED, GuestDns.reply(7, reply.copyOf().also { it[3] = 0x85.toByte() }))
        assertNull(GuestDns.reply(7, reply, 11))
    }

    @Test
    fun `answers asks a server and waits for its reply`() {
        DatagramSocket(0, InetAddress.getLoopbackAddress()).use { server ->
            thread {
                val buffer = ByteArray(512)
                val packet = DatagramPacket(buffer, buffer.size)
                server.receive(packet)
                buffer[2] = 0x81.toByte(); buffer[3] = 0x80.toByte()
                server.send(DatagramPacket(buffer, packet.length, packet.socketAddress))
            }
            assertEquals(GuestDns.Reply.ANSWERED, GuestDns.probe(InetAddress.getLoopbackAddress(), null, 2000, server.localPort))
        }
    }

    @Test
    fun `a server that stays silent does not answer`() {
        DatagramSocket(0, InetAddress.getLoopbackAddress()).use { server ->
            val start = System.nanoTime()
            assertEquals(GuestDns.Reply.SILENT, GuestDns.probe(InetAddress.getLoopbackAddress(), null, 200, server.localPort))
            assertTrue(System.nanoTime() - start < 2_000_000_000)
        }
    }

    private class Probes {
        val pending = mutableListOf<Runnable>()
        val probed = mutableListOf<Pair<String, List<String>>>()
        val published = mutableListOf<GuestDns.Choice>()
        var writes = true

        fun tracker() = DnsTracker<String>(
            probe = { network, servers -> probed += network to servers; GuestDns.Choice(servers, network) },
            run = { pending += it },
            changed = { if (writes) published += it; writes },
        )
    }

    @Test
    fun `another network with the same servers is probed again, and keeps its own choice`() {
        val probes = Probes()
        val tracker = probes.tracker()
        tracker.reported("a", listOf("10.0.0.1"))
        probes.pending.removeFirst().run()
        tracker.reported("b", listOf("10.0.0.1"))
        probes.pending.removeFirst().run()
        assertEquals(listOf("a", "b"), probes.probed.map { it.first })
        assertEquals("b", tracker.cached("b", listOf("10.0.0.1"))?.note)
        assertNull(tracker.cached("a", listOf("10.0.0.1")))
        tracker.reported("b", listOf("10.0.0.1"))
        assertTrue(probes.pending.isEmpty())
    }

    @Test
    fun `a probe for a network that is lost is not published`() {
        val probes = Probes()
        val tracker = probes.tracker()
        tracker.reported("a", listOf("10.0.0.1"))
        tracker.lost("a")
        probes.pending.removeFirst().run()
        assertEquals(listOf(listOf("127.0.0.1")), probes.published.map { it.servers })
        assertNull(tracker.cached("a", listOf("10.0.0.1")))
    }

    @Test
    fun `losing an older network keeps the newer one's probe`() {
        val probes = Probes()
        val tracker = probes.tracker()
        tracker.reported("b", listOf("10.0.0.2"))
        tracker.lost("a")
        probes.pending.removeFirst().run()
        assertEquals(listOf("b"), probes.published.map { it.note })
    }

    @Test
    fun `losing a network does not replace what a launch on the next one wrote`() {
        val probes = Probes()
        val tracker = probes.tracker()
        tracker.reported("a", listOf("10.0.0.1"))
        probes.pending.removeFirst().run()
        tracker.inTurn { tracker.launched("b", listOf("10.0.0.2")); tracker.wrote("b") }
        tracker.lost("a")
        assertEquals(listOf("a"), probes.published.map { it.note })
    }

    @Test
    fun `a launch on another network outdates a probe still running`() {
        val probes = Probes()
        val tracker = probes.tracker()
        tracker.reported("a", listOf("10.0.0.1"))
        tracker.launched("b", listOf("10.0.0.2"))
        probes.pending.removeFirst().run()
        assertEquals(emptyList<String>(), probes.published.map { it.note })
    }

    @Test
    fun `a launch with no network outdates a probe still running`() {
        val probes = Probes()
        val tracker = probes.tracker()
        tracker.reported("a", listOf("10.0.0.1"))
        tracker.launched(null, emptyList())
        probes.pending.removeFirst().run()
        tracker.lost("a")
        assertEquals(emptyList<String>(), probes.published.map { it.note })
    }

    @Test
    fun `losing a network whose servers are still written replaces them while the next one is checked`() {
        val probes = Probes()
        val tracker = probes.tracker()
        tracker.reported("a", listOf("fe80::1%7"))
        probes.pending.removeFirst().run()
        tracker.reported("b", listOf("10.0.0.2"))
        tracker.lost("a")
        assertEquals(listOf("a", "the network was lost"), probes.published.map { it.note })
        probes.pending.removeFirst().run()
        assertEquals("b", probes.published.last().note)
    }

    @Test
    fun `a report of a lost network after a launch on the next one does not clear the next one's servers`() {
        val probes = Probes()
        val tracker = probes.tracker()
        tracker.launched("b", listOf("10.0.0.2"))
        tracker.wrote("b")
        tracker.reported("a", listOf("10.0.0.1"))
        tracker.lost("a")
        probes.pending.removeFirst().run()
        assertEquals(emptyList<String>(), probes.published.map { it.note })
    }

    @Test
    fun `a launch with new servers on the same network outdates a probe of the old ones`() {
        val probes = Probes()
        val tracker = probes.tracker()
        tracker.reported("a", listOf("10.0.0.1"))
        tracker.launched("a", listOf("10.0.0.9"))
        probes.pending.removeFirst().run()
        assertEquals(emptyList<String>(), probes.published.map { it.note })
    }

    @Test
    fun `servers that could not be written still count as there when their network is lost`() {
        val probes = Probes()
        val tracker = probes.tracker()
        tracker.reported("a", listOf("10.0.0.1"))
        probes.pending.removeFirst().run()
        probes.writes = false
        tracker.reported("b", listOf("10.0.0.2"))
        probes.pending.removeFirst().run()
        probes.writes = true
        tracker.lost("a")
        assertEquals(listOf("a", "the network was lost"), probes.published.map { it.note })
    }

    @Test
    fun `a probe that ends after a newer network's is not published`() {
        val probes = Probes()
        val tracker = probes.tracker()
        tracker.reported("a", listOf("10.0.0.1"))
        tracker.reported("b", listOf("10.0.0.2"))
        val (a, b) = probes.pending
        b.run()
        a.run()
        assertEquals(listOf("b"), probes.published.map { it.note })
        assertEquals("b", tracker.cached("b", listOf("10.0.0.2"))?.note)
    }

    @Test
    fun `going back to the published network outdates a probe still running for another`() {
        val probes = Probes()
        val tracker = probes.tracker()
        tracker.reported("a", listOf("10.0.0.1"))
        probes.pending.removeFirst().run()
        tracker.reported("b", listOf("10.0.0.2"))
        tracker.reported("a", listOf("10.0.0.1"))
        probes.pending.removeFirst().run()
        assertEquals(listOf("a", "a"), probes.published.map { it.note })
    }

    @Test
    fun `going back to a checked network publishes its choice again, with no probe`() {
        val probes = Probes()
        val tracker = probes.tracker()
        tracker.reported("a", listOf("10.0.0.1"))
        probes.pending.removeFirst().run()
        tracker.reported("a", listOf("10.0.0.1"))
        assertTrue(probes.pending.isEmpty())
        assertEquals(listOf("a", "a"), probes.published.map { it.note })
    }

    @Test
    fun `a choice is not published while a launch writes its own`() {
        val probes = Probes()
        val tracker = probes.tracker()
        tracker.reported("a", listOf("10.0.0.1"))
        val probe = Thread(probes.pending.removeFirst())
        tracker.inTurn {
            probe.start()
            probe.join(200)
            assertTrue(probes.published.isEmpty())
        }
        probe.join()
        assertEquals(listOf("a"), probes.published.map { it.note })
    }
}
