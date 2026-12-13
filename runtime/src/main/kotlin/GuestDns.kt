package io.github.xlulx.pagurus.runtime

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Some networks' servers ignore the guest, so only Android's servers that answer it are kept; with none left, public
 * ones.
 */
object GuestDns {
    /** glibc reads at most three. */
    const val MAX_SERVERS = 3
    const val PROBE_TIMEOUT_MS = 1000

    data class Choice(val servers: List<String>, val note: String)

    /** [answering] null: not probed yet, so the public servers follow Android's in case they do not answer. */
    fun choose(android: List<String>, answering: Set<String>?): Choice {
        val usable = android.map { it.trim().substringBefore('%') }.filter { it.isNotEmpty() }.distinct()
        return when {
            usable.isEmpty() -> Choice(GuestFiles.FALLBACK_DNS, "Android reports no servers")
            answering == null -> Choice((usable.take(MAX_SERVERS - 1) + GuestFiles.FALLBACK_DNS.first()).distinct(), "not checked yet")
            else -> {
                val answered = usable.filter { it in answering }
                if (answered.isEmpty()) {
                    Choice(GuestFiles.FALLBACK_DNS, "Android's servers did not answer: ${usable.joinToString()}")
                } else {
                    Choice(answered.take(MAX_SERVERS), "${answered.size} of ${usable.size} of Android's servers answered")
                }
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

    fun isAnswer(id: Int, reply: ByteArray, length: Int = reply.size): Boolean =
        length >= HEADER_SIZE &&
            reply[0] == (id shr 8).toByte() && reply[1] == id.toByte() &&
            reply[2].toInt() and 0x80 != 0 &&
            reply[3].toInt() and 0x0f == 0

    fun answers(server: InetAddress, network: Network?, timeoutMs: Int = PROBE_TIMEOUT_MS, port: Int = 53): Boolean = try {
        DatagramSocket().use { socket ->
            network?.bindSocket(socket)
            socket.soTimeout = timeoutMs
            val id = (Math.random() * 0xffff).toInt()
            val request = query(id)
            socket.send(DatagramPacket(request, request.size, server, port))
            val reply = ByteArray(512)
            val packet = DatagramPacket(reply, reply.size)
            val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs.toLong())
            var answered = false
            while (!answered && System.nanoTime() < deadline) {
                socket.receive(packet)
                answered = packet.address == server && isAnswer(id, reply, packet.length)
            }
            answered
        }
    } catch (e: Exception) {
        false
    }

    private const val HEADER_SIZE = 12

    private val probes = Executors.newCachedThreadPool { Thread(it, "dns-probe").apply { isDaemon = true } }
    private var tracker: DnsTracker<Network>? = null

    fun servers(context: Context): Choice {
        val manager = context.getSystemService(ConnectivityManager::class.java) ?: return choose(emptyList(), null)
        val network = manager.activeNetwork
        val android = network?.let { manager.getLinkProperties(it) }?.dnsServers?.mapNotNull { it.hostAddress }.orEmpty()
        return tracker?.cached(network, android) ?: choose(android, null)
    }

    /** [write] runs in turn with the watcher's: a choice read before one it publishes is never written after it. */
    fun install(context: Context, write: (Choice) -> Unit) {
        val watching = tracker ?: return write(servers(context))
        watching.inTurn { write(servers(context)) }
    }

    @Synchronized
    fun watch(context: Context, changed: (Choice) -> Unit) {
        if (tracker != null) return
        val manager = context.getSystemService(ConnectivityManager::class.java) ?: return
        val watching = DnsTracker<Network>(
            probe = { network, android -> choose(android, answering(android, network)) },
            run = probes::execute,
            changed = changed,
        )
        tracker = watching
        manager.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            override fun onLinkPropertiesChanged(network: Network, properties: LinkProperties) {
                watching.reported(network, properties.dnsServers.mapNotNull { it.hostAddress })
            }
        })
    }

    private fun answering(servers: List<String>, network: Network): Set<String> =
        servers.map { server ->
            server.substringBefore('%') to probes.submit<Boolean> {
                runCatching { answers(InetAddress.getByName(server), network) }.getOrDefault(false)
            }
        }.filter { (_, answered) -> answered.get() }.map { it.first }.toSet()

}

/**
 * A choice holds for one network and the servers it reported: another network can report the same addresses and
 * answer differently. Only the latest report's choice is published, whichever probe finishes first.
 */
internal class DnsTracker<N>(
    private val probe: (N, List<String>) -> GuestDns.Choice,
    private val run: (Runnable) -> Unit,
    private val changed: (GuestDns.Choice) -> Unit,
) {
    private class Checked<N>(val network: N, val servers: List<String>, val choice: GuestDns.Choice)

    private val lock = Any()
    private var latest = 0

    @Volatile private var current: Checked<N>? = null

    fun cached(network: N?, servers: List<String>): GuestDns.Choice? =
        current?.takeIf { it.network == network && it.servers == servers }?.choice

    fun <T> inTurn(block: () -> T): T = synchronized(lock, block)

    fun reported(network: N, servers: List<String>) {
        val mine = synchronized(lock) {
            // Also outdates a probe still running for another network: what was published last holds again.
            latest++
            // Published again: a launch on another network may have written its own choice since.
            cached(network, servers)?.let {
                changed(it)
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
                    changed(choice)
                }
            },
        )
    }
}
