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
 * The DNS servers the guest uses. Android's servers for the current network are asked first, and only those
 * that answer the guest are kept: some networks' servers ignore it. With none left, it uses public ones.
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

    /** A query for the root's name servers: it names no site. */
    fun query(id: Int): ByteArray = byteArrayOf(
        (id shr 8).toByte(), id.toByte(),
        0x01, 0x00, // recursion desired
        0, 1, 0, 0, 0, 0, 0, 0, // one question
        0, // the root
        0, 2, // NS
        0, 1, // IN
    )

    /** A reply to [query] with this [id] and no error. */
    fun isAnswer(id: Int, reply: ByteArray, length: Int = reply.size): Boolean =
        length >= HEADER_SIZE &&
            reply[0] == (id shr 8).toByte() && reply[1] == id.toByte() &&
            reply[2].toInt() and 0x80 != 0 &&
            reply[3].toInt() and 0x0f == 0

    /** Whether [server] answers within [timeoutMs], asked through [network] (the default one when null). */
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

    @Volatile private var current: Pair<List<String>, Choice>? = null
    private var watching = false
    private val probes = Executors.newCachedThreadPool { Thread(it, "dns-probe").apply { isDaemon = true } }

    /** The servers to write now: the last checked choice for Android's current servers, or an unchecked one. */
    fun servers(context: Context): Choice {
        val android = androidServers(context)
        current?.let { (checked, choice) -> if (checked == android) return choice }
        return choose(android, null)
    }

    /** Checks Android's servers whenever the network changes, and gives each new choice to [changed]. */
    @Synchronized
    fun watch(context: Context, changed: (Choice) -> Unit) {
        if (watching) return
        val manager = context.getSystemService(ConnectivityManager::class.java) ?: return
        watching = true
        manager.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            override fun onLinkPropertiesChanged(network: Network, properties: LinkProperties) {
                val android = properties.dnsServers.mapNotNull { it.hostAddress }
                if (current?.first == android) return
                probes.execute {
                    val choice = choose(android, answering(android, network))
                    current = android to choice
                    changed(choice)
                }
            }
        })
    }

    private fun answering(servers: List<String>, network: Network): Set<String> =
        servers.map { server ->
            server.substringBefore('%') to probes.submit<Boolean> {
                runCatching { answers(InetAddress.getByName(server), network) }.getOrDefault(false)
            }
        }.filter { (_, answered) -> answered.get() }.map { it.first }.toSet()

    private fun androidServers(context: Context): List<String> {
        val manager = context.getSystemService(ConnectivityManager::class.java) ?: return emptyList()
        val network = manager.activeNetwork ?: return emptyList()
        return manager.getLinkProperties(network)?.dnsServers?.mapNotNull { it.hostAddress }.orEmpty()
    }
}
