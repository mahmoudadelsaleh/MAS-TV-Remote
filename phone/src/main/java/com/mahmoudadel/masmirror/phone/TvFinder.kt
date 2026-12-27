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
    private val ownAddresses = HashSet<String>()
    private var nsd: NsdManager? = null
    private var discovery: NsdManager.DiscoveryListener? = null

    @Volatile
    private var stopped = false

    fun start(listener: Listener) {
        stopped = false
        collectOwnAddresses()
        browseMdns(listener)
        sweep(listener)
    }

    fun stop() {
        stopped = true
        discovery?.let { d -> try { nsd?.stopServiceDiscovery(d) } catch (_: Throwable) {} }
        discovery = null
        nsd = null
        // per-pass pools are shut down inside sweepPass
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

    /**
     * Pass 1 is exactly the sweep that found his TV in 0.1.4: the first site-local IPv4
     * interface, that /24, 24 threads, 300 ms. Only if it finds nothing does pass 2 try the
     * other interfaces, so the extra interfaces can never hide a TV that pass 1 would find.
     */
    private fun sweep(listener: Listener) {
        val primary = localPrefix()
        if (primary == null) {
            main.post { listener.onFinished() }
            return
        }
        Thread {
            val hits = sweepPass(primary, 24, 300, "LAN scan", listener)
            if (hits > 0 || stopped) return@Thread
            val others = localSubnets().filter { it != primary }
            for (base in others) {
                if (stopped) return@Thread
                sweepPass(base, 48, 400, "LAN scan 2", listener)
            }
        }.start()
    }

    private fun sweepPass(
        base: String,
        threads: Int,
        timeoutMs: Int,
        label: String,
        listener: Listener
    ): Int {
        val hosts = (1..254).map { "$base.$it" }.filter { it !in ownAddresses }
        val total = hosts.size
        if (total == 0) return 0
        val pool = Executors.newFixedThreadPool(threads)
        val done = AtomicInteger(0)
        val hits = AtomicInteger(0)
        val latch = java.util.concurrent.CountDownLatch(total)
        for (host in hosts) {
            try {
                pool.execute {
                    try {
                        if (stopped) return@execute
                        val port = probe(host, timeoutMs)
                        if (port > 0 && !stopped) {
                            hits.incrementAndGet()
                            main.post {
                                listener.onFound(
                                    Found(host, port, if (port == PAIR_PORT) "$label (6467)" else "$label (6466)")
                                )
                            }
                        }
                        val progress = done.incrementAndGet()
                        if (progress % 16 == 0) main.post { listener.onProgress(progress, total) }
                    } finally {
                        latch.countDown()
                    }
                }
            } catch (_: Throwable) {
                latch.countDown()
            }
        }
        try {
            latch.await(30, java.util.concurrent.TimeUnit.SECONDS)
        } catch (_: Throwable) {
        }
        try { pool.shutdownNow() } catch (_: Throwable) {}
        return hits.get()
    }

    private fun probe(host: String, timeoutMs: Int = 300): Int {
        for (port in intArrayOf(PAIR_PORT, REMOTE_PORT)) {
            try {
                Socket().use { socket ->
                    socket.connect(InetSocketAddress(host, port), timeoutMs)
                    return port
                }
            } catch (_: Throwable) {
                // try the next port
            }
        }
        return 0
    }

    /** 0.1.4 behaviour: the first site-local IPv4 address the phone has. */
    private fun localPrefix(): String? {
        try {
            for (nif in NetworkInterface.getNetworkInterfaces()) {
                if (!nif.isUp || nif.isLoopback) continue
                for (address in nif.inetAddresses) {
                    val v4 = address as? Inet4Address ?: continue
                    if (!v4.isSiteLocalAddress) continue
                    val bytes = v4.address
                    return "${bytes[0].toInt() and 0xFF}.${bytes[1].toInt() and 0xFF}.${bytes[2].toInt() and 0xFF}"
                }
            }
        } catch (_: Throwable) {
        }
        return null
    }

    /**
     * Every /24 the phone can actually reach. Virtual interfaces (mobile data, VPN, Wi-Fi
     * Direct, p2p) are skipped: sweeping them wastes the whole budget and finds nothing.
     */
    private fun collectOwnAddresses() {
        ownAddresses.clear()
        try {
            for (nif in NetworkInterface.getNetworkInterfaces()) {
                for (address in nif.inetAddresses) {
                    if (address is Inet4Address) address.hostAddress?.let { ownAddresses.add(it) }
                }
            }
        } catch (_: Throwable) {
        }
    }

    private fun localSubnets(): List<String> {
        val bases = LinkedHashSet<String>()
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
