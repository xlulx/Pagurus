package io.github.xlulx.pagurus.adb

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import java.net.InetAddress
import java.net.NetworkInterface

/**
 * Finds this device's wireless debugging ports. Android picks new ports each time wireless debugging starts and
 * announces them over mDNS; other devices on the network announce theirs too.
 */
object WirelessDebugging {
    /** Announced only while the "Pair device with pairing code" dialog is open. */
    const val PAIRING = "_adb-tls-pairing._tcp"
    const val CONNECT = "_adb-tls-connect._tcp"

    /** Calls [onFound] for each [type] service of this device until closed. */
    fun discover(context: Context, type: String, onFound: (Endpoint) -> Unit): AutoCloseable {
        val nsd = context.getSystemService(NsdManager::class.java)
        val resolver = Resolver(nsd) { info ->
            val local = localAddresses()
            info.addresses().firstOrNull { isThisDevice(it, local) }?.let { onFound(Endpoint(it.hostAddress!!, info.port)) }
        }
        val listener = object : NsdManager.DiscoveryListener {
            override fun onServiceFound(info: NsdServiceInfo) = resolver.resolve(info)
            override fun onServiceLost(info: NsdServiceInfo) = Unit
            override fun onDiscoveryStarted(type: String) = Unit
            override fun onDiscoveryStopped(type: String) = Unit
            override fun onStartDiscoveryFailed(type: String, error: Int) = Unit
            override fun onStopDiscoveryFailed(type: String, error: Int) = Unit
        }
        nsd.discoverServices(type, NsdManager.PROTOCOL_DNS_SD, listener)
        return AutoCloseable { runCatching { nsd.stopServiceDiscovery(listener) } }
    }

    /** null if wireless debugging is off or this device is not on Wi-Fi. */
    suspend fun find(context: Context, type: String, timeoutMs: Long = FIND_TIMEOUT_MS): Endpoint? {
        val found = CompletableDeferred<Endpoint>()
        val discovery = discover(context, type) { found.complete(it) }
        return try {
            withTimeoutOrNull(timeoutMs) { found.await() }
        } finally {
            discovery.close()
        }
    }

    fun isThisDevice(address: InetAddress, local: Collection<InetAddress>) = address.isLoopbackAddress || address in local

    private fun localAddresses(): Set<InetAddress> = runCatching {
        NetworkInterface.getNetworkInterfaces().toList().flatMap { it.inetAddresses.toList() }.toSet()
    }.getOrDefault(emptySet())

    @Suppress("DEPRECATION")
    private fun NsdServiceInfo.addresses(): List<InetAddress> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) hostAddresses else listOfNotNull(host)

    /** Before Android 14 NsdManager resolves one service at a time. */
    private class Resolver(private val nsd: NsdManager, private val onResolved: (NsdServiceInfo) -> Unit) {
        private val queue = ArrayDeque<NsdServiceInfo>()
        private var busy = false

        @Synchronized
        fun resolve(info: NsdServiceInfo) {
            queue.addLast(info)
            if (!busy) next()
        }

        @Synchronized
        private fun next() {
            val info = queue.removeFirstOrNull() ?: run { busy = false; return }
            busy = true
            @Suppress("DEPRECATION")
            nsd.resolveService(info, object : NsdManager.ResolveListener {
                override fun onServiceResolved(resolved: NsdServiceInfo) {
                    onResolved(resolved)
                    next()
                }

                override fun onResolveFailed(failed: NsdServiceInfo, error: Int) = next()
            })
        }
    }

    private const val FIND_TIMEOUT_MS = 8_000L
}
