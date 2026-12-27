package com.mahmoudadel.masmirror.phone

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Handler
import android.os.Looper
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * Finds Android TVs on the LAN by three routes, because a home router often blocks multicast:
 * an mDNS browse, a /24 sweep for the pairing and remote ports, and manual entry in the UI.
 * Results stream out as they are found and the sweep can be stopped at any time.
 */
class TvFinder(private val context: Context) {

    data class Found(val host: String, val port: Int, val method: String)

    interface Listener {
        fun onFound(device: Found)
        fun onProgress(done: Int, total: Int)
        fun onFinished()
    }

    private val main = Handler(Looper.getMainLooper())
    private val pool = Executors.newFixedThreadPool(48)
    private val ownAddresses = HashSet<String>()
    private var nsd: NsdManager? = null
    private var discovery: NsdManager.DiscoveryListener? = null

    @Volatile
    private var stopped = false

    fun start(listener: Listener) {
        stopped = false
        browseMdns(listener)
        sweep(listener)
    }

    fun stop() {
        stopped = true
        discovery?.let { d -> try { nsd?.stopServiceDiscovery(d) } catch (_: Throwable) {} }
        discovery = null
        nsd = null
        try { pool.shutdownNow() } catch (_: Throwable) {}
    }

    // region mDNS

    private fun browseMdns(listener: Listener) {
        val manager = context.getSystemService(NsdManager::class.java) ?: return
        nsd = manager
        val d = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) = Unit
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
            override fun onDiscoveryStopped(serviceType: String) = Unit
            override fun onServiceLost(serviceInfo: NsdServiceInfo) = Unit

            override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                if (stopped) return
                try {
                    manager.resolveService(serviceInfo, object : NsdManager.ResolveListener {
                        override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) = Unit
                        override fun onServiceResolved(resolved: NsdServiceInfo) {
                            val host = resolved.host?.hostAddress ?: return
                            main.post { listener.onFound(Found(host, resolved.port, "mDNS")) }
                        }
                    })
                } catch (_: Throwable) {
                }
            }
        }
        discovery = d
        for (type in listOf(MDNS_REMOTE, MDNS_MIRROR)) {
            try {
                manager.discoverServices(type, NsdManager.PROTOCOL_DNS_SD, d)
                return
            } catch (_: Throwable) {
            }
        }
    }

    // endregion

    // region LAN sweep

    private fun sweep(listener: Listener) {
        val bases = localSubnets()
        if (bases.isEmpty()) {
            main.post { listener.onFinished() }
            return
        }
        val hosts = ArrayList<String>()
        for (base in bases) {
            for (i in 1..254) {
                val ip = "$base.$i"
                if (ip !in ownAddresses) hosts.add(ip)
            }
        }
        val total = hosts.size
        if (total == 0) {
            main.post { listener.onFinished() }
            return
        }
        val done = AtomicInteger(0)
        for (host in hosts) {
            try {
                pool.execute {
                    if (stopped) return@execute
                    val port = probe(host)
                    if (port > 0 && !stopped) {
                        main.post {
                            listener.onFound(
                                Found(host, port, if (port == PAIR_PORT) "LAN scan (6467)" else "LAN scan (6466)")
                            )
                        }
                    }
                    val progress = done.incrementAndGet()
                    if (progress % 16 == 0) main.post { listener.onProgress(progress, total) }
                    if (progress == total) main.post { listener.onFinished() }
                }
            } catch (_: Throwable) {
                return
            }
        }
    }

    private fun probe(host: String): Int {
        for (port in intArrayOf(PAIR_PORT, REMOTE_PORT)) {
            try {
                Socket().use { socket ->
                    socket.connect(InetSocketAddress(host, port), TIMEOUT_MS)
                    return port
                }
            } catch (_: Throwable) {
                // try the next port
            }
        }
        return 0
    }

    /**
     * Every /24 the phone can actually reach. Virtual interfaces (mobile data, VPN, Wi-Fi
     * Direct, p2p) are skipped: sweeping them wastes the whole budget and finds nothing.
     */
    private fun localSubnets(): List<String> {
        val bases = LinkedHashSet<String>()
        ownAddresses.clear()
        try {
            for (nif in NetworkInterface.getNetworkInterfaces()) {
                val name = nif.name.lowercase()
                if (!nif.isUp || nif.isLoopback) continue
                if (name.startsWith("rmnet") || name.startsWith("ccmni") || name.startsWith("tun") ||
                    name.startsWith("dummy") || name.startsWith("p2p") || name.startsWith("v4-")
                ) continue
                for (address in nif.inetAddresses) {
                    val v4 = address as? Inet4Address ?: continue
                    if (!v4.isSiteLocalAddress) continue
                    val bytes = v4.address
                    bases.add("${bytes[0].toInt() and 0xFF}.${bytes[1].toInt() and 0xFF}.${bytes[2].toInt() and 0xFF}")
                    v4.hostAddress?.let { ownAddresses.add(it) }
                }
            }
        } catch (_: Throwable) {
        }
        return bases.toList()
    }

    // endregion

    companion object {
        const val PAIR_PORT = 6467
        const val REMOTE_PORT = 6466
        private const val MDNS_REMOTE = "_androidtvremote2._tcp."
        private const val MDNS_MIRROR = Wire.SERVICE_TYPE
        private const val TIMEOUT_MS = 400
    }
}
