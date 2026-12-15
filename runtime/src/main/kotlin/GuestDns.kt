package io.github.xlulx.pagurus.runtime

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet6Address
import java.net.InetAddress
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Some networks' servers ignore the guest, so only Android's servers that reply to it are kept; with none left, public
 * ones.
 */
object GuestDns {
    /** glibc reads at most three. */
    const val MAX_SERVERS = 3
    const val PROBE_TIMEOUT_MS = 1000

    data class Choice(val servers: List<String>, val note: String)

    /** Nothing answers there, so lookups fail at once until the next network is known, and none go out elsewhere. */
    val NO_NETWORK = Choice(listOf("127.0.0.1"), "the network was lost")

    /** How a server took the probe. A refusal still shows it is reachable: it may serve only a private zone. */
    enum class Reply { ANSWERED, REFUSED, SILENT }

    /**
     * [replies] null: not probed yet, so the public servers follow Android's in case they do not answer. A server that
     * refused only fills a place no answering server needs, so the guest keeps every server it had before. With none
     * answering, the ones that refused are followed by a public server: glibc asks the next server when one refuses.
     */
    fun choose(android: List<String>, replies: Map<String, Reply>?): Choice {
        val usable = android.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        if (usable.isEmpty()) return Choice(GuestFiles.FALLBACK_DNS, "Android reports no servers")
        if (replies == null) {
            return Choice((usable.take(MAX_SERVERS - 1) + GuestFiles.FALLBACK_DNS.first()).distinct(), "not checked yet")
        }
        val answered = usable.filter { replies[it] == Reply.ANSWERED }
        val refused = usable.filter { replies[it] == Reply.REFUSED }
        return when {
            answered.isEmpty() && refused.isEmpty() ->
                Choice(GuestFiles.FALLBACK_DNS, "Android's servers did not answer: ${usable.joinToString()}")
            answered.isEmpty() -> {
                val kept = refused.take(MAX_SERVERS - 1)
                val public = GuestFiles.FALLBACK_DNS.firstOrNull { it !in kept }
                Choice(kept + listOfNotNull(public), "none of ${usable.size} of Android's servers answered, ${refused.size} refused")
            }
            else -> {
                val kept = (answered.take(MAX_SERVERS) + refused).take(MAX_SERVERS).toSet()
                val refusedKept = refused.count { it in kept }
                val note = "${answered.size} of ${usable.size} of Android's servers answered" +
                    if (refusedKept > 0) ", $refusedKept refused" else ""
                Choice(usable.filter { it in kept }, note)
            }
        }
    }

    /** It names no site. */
    fun query(id: Int): ByteArray = byteArrayOf(
        (id shr 8).toByte(), id.toByte(),
        0x01, 0x00, // recursion desired
        0, 1, 0, 0, 0, 0, 0, 0, // one question
        0, // the root
        0, 2, // NS
        0, 1, // IN
    )

    /** Null unless [reply] is the server's reply to [id]. */
    fun reply(id: Int, reply: ByteArray, length: Int = reply.size): Reply? = when {
        length < HEADER_SIZE || reply[0] != (id shr 8).toByte() || reply[1] != id.toByte() -> null
        reply[2].toInt() and 0x80 == 0 -> null
        reply[3].toInt() and 0x0f == 0 -> Reply.ANSWERED
        else -> Reply.REFUSED
    }

    fun probe(server: InetAddress, network: Network?, timeoutMs: Int = PROBE_TIMEOUT_MS, port: Int = 53): Reply = try {
        DatagramSocket().use { socket ->
            network?.bindSocket(socket)
            socket.soTimeout = timeoutMs
            val id = (Math.random() * 0xffff).toInt()
            val request = query(id)
            socket.send(DatagramPacket(request, request.size, server, port))
            val buffer = ByteArray(512)
            val packet = DatagramPacket(buffer, buffer.size)
            val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs.toLong())
            var reply: Reply? = null
            while (reply == null && System.nanoTime() < deadline) {
                socket.receive(packet)
                if (packet.address == server) reply = reply(id, buffer, packet.length)
            }
            reply ?: Reply.SILENT
        }
    } catch (e: Exception) {
        Reply.SILENT
    }

    private const val HEADER_SIZE = 12

    private val probes = Executors.newCachedThreadPool { Thread(it, "dns-probe").apply { isDaemon = true } }
    private var tracker: DnsTracker<Network>? = null

    /** With no network nothing is reachable, and public servers would be asked first once one comes. */
    private fun servers(network: Network?, android: List<String>): Choice =
        if (network == null) NO_NETWORK else tracker?.cached(network, android) ?: choose(android, null)

    fun servers(context: Context): Choice {
        val manager = context.getSystemService(ConnectivityManager::class.java) ?: return choose(emptyList(), null)
        val network = manager.activeNetwork
        return servers(network, android(manager, network))
    }

    private fun android(manager: ConnectivityManager, network: Network?): List<String> =
        network?.let { manager.getLinkProperties(it) }?.dnsServers?.map(::text).orEmpty()

    /**
     * [write] runs in turn with the watcher's: a choice read before one it publishes is never written after it, and the
     * watcher then knows the network it was for, so news of an earlier network does not replace it.
     */
    fun install(context: Context, write: (Choice) -> Unit) {
        val manager = context.getSystemService(ConnectivityManager::class.java) ?: return write(choose(emptyList(), null))
        fun launch() {
            val network = manager.activeNetwork
            val android = android(manager, network)
            tracker?.launched(network, android)
            write(servers(network, android))
            tracker?.wrote(network)
        }
        val watching = tracker ?: return launch()
        watching.inTurn { launch() }
    }

    @Synchronized
    /** [changed] says whether it wrote the choice. */
    fun watch(context: Context, changed: (Choice) -> Boolean) {
        if (tracker != null) return
        val manager = context.getSystemService(ConnectivityManager::class.java) ?: return
        val watching = DnsTracker<Network>(
            probe = { network, android -> choose(android, replies(android, network)) },
            run = probes::execute,
            changed = changed,
        )
        tracker = watching
        manager.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            override fun onLinkPropertiesChanged(network: Network, properties: LinkProperties) {
                watching.reported(network, properties.dnsServers.map(::text))
            }

            override fun onLost(network: Network) = watching.lost(network)
        })
    }

    private fun replies(servers: List<String>, network: Network): Map<String, Reply> =
        servers.map { server ->
            server to probes.submit<Reply> {
                runCatching { probe(InetAddress.getByName(server), network) }.getOrDefault(Reply.SILENT)
            }
        }.associate { (server, reply) -> server to reply.get() }

    /**
     * A link-local server keeps its zone as a number: glibc cannot reach it without one, and may be unable to look up
     * the interface by name.
     */
    internal fun text(address: InetAddress): String {
        val plain = address.hostAddress.orEmpty().substringBefore('%')
        val zone = (address as? Inet6Address)?.scopeId ?: 0
        return if (zone > 0) "$plain%$zone" else plain
    }

}

/**
 * A choice holds for one network and the servers it reported: another network can report the same addresses and
 * answer differently. Only the latest report's choice is published, whichever probe finishes first.
 */
internal class DnsTracker<N>(
    private val probe: (N, List<String>) -> GuestDns.Choice,
    private val run: (Runnable) -> Unit,
    private val changed: (GuestDns.Choice) -> Boolean,
) {
    private class Checked<N>(val network: N, val servers: List<String>, val choice: GuestDns.Choice)

    private val lock = Any()
    private var latest = 0
    private var latestNetwork: N? = null
    private var latestServers: List<String>? = null

    @Volatile private var current: Checked<N>? = null

    /** The network whose servers were written last; until anything is written, what the file holds is unknown. */
    private var installed: N? = null
    private var installedKnown = false

    /** Recorded only once written: a write that failed leaves the servers that were there. */
    private fun install(network: N?, choice: GuestDns.Choice) {
        if (changed(choice)) wrote(network)
    }

    fun wrote(network: N?) = synchronized(lock) {
        installed = network
        installedKnown = true
    }

    fun cached(network: N?, servers: List<String>): GuestDns.Choice? =
        current?.takeIf { it.network == network && it.servers == servers }?.choice

    fun <T> inTurn(block: () -> T): T = synchronized(lock, block)

    /**
     * A probe still running for [network] must not publish after it is gone, and its servers are replaced at once: a
     * link-local one would otherwise reach whatever answers at that address on the next network, and public ones would
     * be asked names meant for the lost network's servers.
     */
    fun lost(network: N) = synchronized(lock) {
        if (current?.network == network) current = null
        val wasLatest = latestNetwork == network
        if (wasLatest) {
            latest++
            latestNetwork = null
            latestServers = null
        }
        // Another network's servers, written since, stay.
        if (installed == network || (!installedKnown && wasLatest)) install(null, GuestDns.NO_NETWORK)
    }

    /**
     * A launch is about to write [network]'s [servers], or none: a probe still running for another network, or for
     * servers it no longer reports, no longer holds.
     */
    fun launched(network: N?, servers: List<String>) = synchronized(lock) {
        if (network == null || network != latestNetwork || servers != latestServers) {
            latest++
            latestNetwork = network
            latestServers = servers
        }
    }

    fun reported(network: N, servers: List<String>) {
        val mine = synchronized(lock) {
            // Also outdates a probe still running for another network: what was published last holds again.
            latest++
            latestNetwork = network
            latestServers = servers
            // Published again: a launch on another network may have written its own choice since.
            cached(network, servers)?.let {
                install(network, it)
                return
            }
            latest
        }
        run(
            Runnable {
                val choice = probe(network, servers)
                // Published under the lock, so an older choice can never follow a newer one.
                synchronized(lock) {
                    if (mine != latest) return@Runnable
                    current = Checked(network, servers, choice)
                    install(network, choice)
                }
            },
        )
    }
}
