package com.mahmoudadel.masmirror.tv

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.util.Log

/** Advertises the control port so the phone can find the TV without typing an IP. */
object Discovery {
    private var manager: NsdManager? = null
    private var listener: NsdManager.RegistrationListener? = null

    fun register(context: Context, port: Int) {
        unregister()
        val nsd = context.getSystemService(NsdManager::class.java) ?: return
        val info = NsdServiceInfo().apply {
            serviceName = "Mas Mirror TV"
            serviceType = Wire.SERVICE_TYPE
            setPort(port)
        }
        val l = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(serviceInfo: NsdServiceInfo) {
                Log.i(TAG, "advertised as ${serviceInfo.serviceName}")
            }

            override fun onRegistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                Log.w(TAG, "advertise failed: $errorCode")
            }

            override fun onServiceUnregistered(serviceInfo: NsdServiceInfo) {}

            override fun onUnregistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {}
        }
        try {
            nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, l)
            manager = nsd
            listener = l
        } catch (t: Throwable) {
            Log.w(TAG, "cannot advertise", t)
        }
    }

    fun unregister() {
        val m = manager ?: return
        val l = listener ?: return
        try { m.unregisterService(l) } catch (_: Throwable) {}
        manager = null
        listener = null
    }

    private const val TAG = "MasMirrorTv/Nsd"
}
