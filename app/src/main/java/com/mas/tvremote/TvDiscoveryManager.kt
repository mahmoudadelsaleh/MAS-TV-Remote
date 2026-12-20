package com.mas.tvremote

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.Executors

data class DiscoveredDevice(
    val name: String,
    val address: String,
    val transport: String // "WIFI" أو "BT"
)

@SuppressLint("MissingPermission")
class TvDiscoveryManager(
    private val context: Context,
    private val onDevicesUpdated: (List<DiscoveredDevice>) -> Unit,
    private val onLog: (String) -> Unit
) {
    private val found = LinkedHashMap<String, DiscoveredDevice>()
    private val pool = Executors.newCachedThreadPool()
    private var nsdManager: NsdManager? = null
    private var discoveryListener: NsdManager.DiscoveryListener? = null
    private var btReceiverRegistered = false

    private val btAdapter: BluetoothAdapter? by lazy {
        val mgr = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        mgr?.adapter
    }

    private val btReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            if (intent?.action == BluetoothDevice.ACTION_FOUND) {
                val device: BluetoothDevice? = intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
                val addr = device?.address ?: return
                val name = device.name ?: "Bluetooth Device"
                addDevice(DiscoveredDevice(name, addr, "BT"))
            }
        }
    }

    private fun addDevice(dev: DiscoveredDevice) {
        val key = "${dev.transport}:${dev.address}"
        if (found[key] == dev) return
        found[key] = dev
        onDevicesUpdated(found.values.toList())
    }

    fun startScan(manualSubnetHint: String? = null) {
        found.clear()
        onDevicesUpdated(emptyList())
        scanBluetooth()
        startMdnsScan()
        scanQuickTvPorts(manualSubnetHint)
    }

    private fun scanBluetooth() {
        val adapter = btAdapter ?: return
        if (!adapter.isEnabled) {
            onLog("البلوتوث مغلق؛ تعذر مسح أجهزة البلوتوث")
            return
        }

        adapter.bondedDevices?.forEach { dev ->
            addDevice(DiscoveredDevice("${dev.name ?: "TV"} (مقترن)", dev.address, "BT"))
        }

        if (!btReceiverRegistered) {
            val filter = IntentFilter(BluetoothDevice.ACTION_FOUND)
            context.registerReceiver(btReceiver, filter)
            btReceiverRegistered = true
        }
        if (adapter.isDiscovering) adapter.cancelDiscovery()
        adapter.startDiscovery()
        onLog("جاري البحث عن الشاشات عبر البلوتوث...")
    }

    private fun startMdnsScan() {
        try {
            nsdManager = context.getSystemService(Context.NSD_SERVICE) as NsdManager
            stopMdnsScan()

            val serviceTypes = listOf("_googlecast._tcp.", "_androidtvremote2._tcp.", "_adb-tls-connect._tcp.")
            discoveryListener = object : NsdManager.DiscoveryListener {
                override fun onDiscoveryStarted(regType: String) {
                    onLog("مفحص الشبكة mDNS يعمل...")
                }

                override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                    nsdManager?.resolveService(serviceInfo, object : NsdManager.ResolveListener {
                        override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) {}
                        override fun onServiceResolved(info: NsdServiceInfo) {
                            val host = info.host?.hostAddress ?: return
                            val label = info.serviceName ?: "Google TV"
                            addDevice(DiscoveredDevice(label, "$host:${info.port}", "WIFI"))
                        }
                    })
                }

                override fun onServiceLost(serviceInfo: NsdServiceInfo) {}
                override fun onDiscoveryStopped(serviceInfo: String) {}
                override fun onStartDiscoveryFailed(serviceInfo: String, errorCode: Int) {}
                override fun onStopDiscoveryFailed(serviceInfo: String, errorCode: Int) {}
            }

            serviceTypes.forEach { type ->
                nsdManager?.discoverServices(type, NsdManager.PROTOCOL_DNS_SD, discoveryListener)
            }
        } catch (e: Exception) {
            onLog("تعذر بدء mDNS: ${e.message}")
        }
    }

    private fun scanQuickTvPorts(manualSubnetHint: String?) {
        val basePrefix = when {
            !manualSubnetHint.isNullOrBlank() && manualSubnetHint.contains(".") ->
                manualSubnetHint.substringBeforeLast(".")
            else -> "192.168.43" // النطاق الشائع لنقطة اتصال أندرويد (Hotspot)
        }

        val prefixes = listOf(basePrefix, "192.168.1", "192.168.0").distinct()
        val ports = listOf(6466, 6467, 5555, 8009)

        pool.execute {
            for (prefix in prefixes) {
                for (lastOctet in 1..254) {
                    val ip = "$prefix.$lastOctet"
                    for (port in ports) {
                        pool.execute {
                            try {
                                Socket().use { sock ->
                                    sock.connect(InetSocketAddress(ip, port), 140)
                                    addDevice(DiscoveredDevice("TV Host (:$port)", "$ip:$port", "WIFI"))
                                }
                            } catch (_: Exception) {}
                        }
                    }
                }
            }
        }
    }

    private fun stopMdnsScan() {
        try {
            discoveryListener?.let { nsdManager?.stopServiceDiscovery(it) }
        } catch (_: Exception) {}
        discoveryListener = null
    }

    fun stop() {
        stopMdnsScan()
        try {
            btAdapter?.cancelDiscovery()
            if (btReceiverRegistered) {
                context.unregisterReceiver(btReceiver)
                btReceiverRegistered = false
            }
        } catch (_: Exception) {}
    }
}
