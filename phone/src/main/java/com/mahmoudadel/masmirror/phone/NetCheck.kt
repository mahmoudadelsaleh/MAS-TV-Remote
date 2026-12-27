package com.mahmoudadel.masmirror.phone

import java.net.Inet4Address
import java.net.NetworkInterface

/**
 * Is the phone on the same kind of network as the TV?
 *
 * A carrier address (10.x over rmnet) can never reach 192.168.1.222, and trying anyway
 * only produces a timeout that looks like a broken TV. This says it up front instead.
 */
object NetCheck {
    data class Local(val address: String?, val iface: String?, val onLan: Boolean)

    fun local(): Local {
        var fallback: Local? = null
        try {
            for (nif in NetworkInterface.getNetworkInterfaces()) {
                if (!nif.isUp || nif.isLoopback) continue
                val name = nif.name.lowercase()
                val lan = name.startsWith("wlan") || name.startsWith("eth") ||
                    name.startsWith("wifi") || name.startsWith("ap")
                val mobile = name.startsWith("rmnet") || name.startsWith("ccmni") ||
                    name.startsWith("pdp") || name.startsWith("clat")
                for (address in nif.inetAddresses) {
                    val v4 = address as? Inet4Address ?: continue
                    if (!v4.isSiteLocalAddress) continue
                    val host = v4.hostAddress ?: continue
                    if (lan) return Local(host, nif.name, true)
                    if (!mobile && fallback == null) fallback = Local(host, nif.name, false)
                }
            }
        } catch (_: Throwable) {
        }
        return fallback ?: Local(null, null, false)
    }

    fun subnet(ip: String?): String? {
        if (ip.isNullOrBlank()) return null
        val dot = ip.lastIndexOf('.')
        if (dot <= 0) return null
        return ip.substring(0, dot)
    }

    fun sameSubnet(a: String?, b: String?): Boolean {
        val sa = subnet(a) ?: return false
        val sb = subnet(b) ?: return false
        return sa == sb
    }
}
