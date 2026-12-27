package com.mahmoudadel.masmirror.phone

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Handler
import android.os.Looper

/** Finds the TV by its mDNS advertisement, so the IP does not have to be typed. */
object NsdFinder {
    fun findFirst(context: Context, timeoutMs: Long, callback: (String?) -> Unit) {
        val manager = context.getSystemService(NsdManager::class.java)
        if (manager == null) {
            callback(null)
            return
        }
        val handler = Handler(Looper.getMainLooper())
        var finished = false
        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) = Unit
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                if (!finished) {
                    finished = true
                    callback(null)
                }
            }

            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
            override fun onDiscoveryStopped(serviceType: String) = Unit
            override fun onServiceLost(serviceInfo: NsdServiceInfo) = Unit
            override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                if (finished) return
                manager.resolveService(serviceInfo, object : NsdManager.ResolveListener {
                    override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) = Unit
                    override fun onServiceResolved(resolved: NsdServiceInfo) {
                        if (finished) return
                        finished = true
                        callback(resolved.host?.hostAddress)
                    }
                })
            }
        }
        try {
            manager.discoverServices(Wire.SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener)
        } catch (t: Throwable) {
            callback(null)
            return
        }
        handler.postDelayed({
            if (!finished) {
                finished = true
                try { manager.stopServiceDiscovery(listener) } catch (_: Throwable) {}
                callback(null)
            }
        }, timeoutMs)
    }
}
