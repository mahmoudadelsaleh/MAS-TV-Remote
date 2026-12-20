package com.mas.tvremote

import android.annotation.SuppressLint
import android.bluetooth.*
import android.content.Context
import java.util.concurrent.Executors

@SuppressLint("MissingPermission")
class HidController(
    private val context: Context,
    private val onStatusChange: (String) -> Unit
) {
    private val bluetoothManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
    private val bluetoothAdapter: BluetoothAdapter? = bluetoothManager.adapter
    private var hidDevice: BluetoothHidDevice? = null
    private var hostDevice: BluetoothDevice? = null

    // Report ID 1: Keyboard | Report ID 2: Consumer Control (TV Remote) | Report ID 3: Gamepad
    private val descriptor = byteArrayOf(
        // === Report ID 1: Keyboard ===
        0x05, 0x01, 0x09, 0x06, 0xA1.toByte(), 0x01,
        0x85.toByte(), 0x01,
        0x05, 0x07, 0x19, 0xE0.toByte(), 0x29, 0xE7.toByte(),
        0x15, 0x00, 0x25, 0x01, 0x75, 0x01, 0x95.toByte(), 0x08, 0x81.toByte(), 0x02,
        0x95.toByte(), 0x01, 0x75, 0x08, 0x81.toByte(), 0x01,
        0x95.toByte(), 0x06, 0x75, 0x08, 0x15, 0x00, 0x25, 0x65,
        0x05, 0x07, 0x19, 0x00, 0x29, 0x65, 0x81.toByte(), 0x00,
        0xC0.toByte(),

        // === Report ID 2: Consumer Control (Media & TV Buttons) ===
        0x05, 0x0C, 0x09, 0x01, 0xA1.toByte(), 0x01,
        0x85.toByte(), 0x02,
        0x19, 0x00, 0x2A, 0xFF.toByte(), 0x03,
        0x15, 0x00, 0x26, 0xFF.toByte(), 0x03,
        0x75, 0x10, 0x95.toByte(), 0x01, 0x81.toByte(), 0x00,
        0xC0.toByte(),

        // === Report ID 3: Gamepad (16 Buttons + X/Y Axes) ===
        0x05, 0x01, 0x09, 0x05, 0xA1.toByte(), 0x01,
        0x85.toByte(), 0x03,
        0x05, 0x09, 0x19, 0x01, 0x29, 0x10,
        0x15, 0x00, 0x25, 0x01, 0x75, 0x01, 0x95.toByte(), 0x10, 0x81.toByte(), 0x02,
        0x05, 0x01, 0x09, 0x30, 0x09, 0x31,
        0x15, 0x81.toByte(), 0x25, 0x7F, 0x75, 0x08, 0x95.toByte(), 0x02, 0x81.toByte(), 0x02,
        0xC0.toByte()
    )

    private val callback = object : BluetoothHidDevice.Callback() {
        override fun onAppStatusChanged(pluggedDevice: BluetoothDevice?, registered: Boolean) {
            if (registered) {
                onStatusChange("جاهز للاقتران عبر البلوتوث (افتح بلوتوث الشاشة واقترن بالهاتف)")
            } else {
                onStatusChange("تم إلغاء تسجيل خدمة الريموت")
            }
        }

        override fun onConnectionStateChanged(device: BluetoothDevice?, state: Int) {
            when (state) {
                BluetoothProfile.STATE_CONNECTED -> {
                    hostDevice = device
                    onStatusChange("متصل الآن بالشاشة: ${device?.name ?: "TV"}")
                }
                BluetoothProfile.STATE_DISCONNECTED -> {
                    hostDevice = null
                    onStatusChange("تم قطع الاتصال بالبلوتوث")
                }
            }
        }
    }

    fun start() {
        if (bluetoothAdapter == null || !bluetoothAdapter.isEnabled) {
            onStatusChange("يرجى تشغيل البلوتوث أولاً")
            return
        }
        bluetoothAdapter.getProfileProxy(context, object : BluetoothProfile.ServiceListener {
            override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) {
                hidDevice = proxy as BluetoothHidDevice
                val sdp = BluetoothHidDeviceAppSdpSettings(
                    "MAS TV Remote & Gamepad",
                    "Android TV / Google TV Remote",
                    "MAS",
                    BluetoothHidDevice.SUBCLASS1_COMBO,
                    descriptor
                )
                hidDevice?.registerApp(sdp, null, null, Executors.newSingleThreadExecutor(), callback)
            }

            override fun onServiceDisconnected(profile: Int) {
                hidDevice = null
            }
        }, BluetoothProfile.HID_DEVICE)
    }

    fun sendKey(keyCode: Int) {
        val device = hostDevice ?: return
        val press = byteArrayOf(0, 0, keyCode.toByte(), 0, 0, 0, 0, 0)
        val release = ByteArray(8)
        hidDevice?.sendReport(device, 1, press)
        hidDevice?.sendReport(device, 1, release)
    }

    fun sendConsumer(usageCode: Int) {
        val device = hostDevice ?: return
        val low = (usageCode and 0xFF).toByte()
        val high = ((usageCode shr 8) and 0xFF).toByte()
        hidDevice?.sendReport(device, 2, byteArrayOf(low, high))
        hidDevice?.sendReport(device, 2, byteArrayOf(0, 0))
    }

    fun sendGamepad(buttonsMask: Int, x: Int = 0, y: Int = 0) {
        val device = hostDevice ?: return
        val bLow = (buttonsMask and 0xFF).toByte()
        val bHigh = ((buttonsMask shr 8) and 0xFF).toByte()
        hidDevice?.sendReport(device, 3, byteArrayOf(bLow, bHigh, x.toByte(), y.toByte()))
    }

    fun stop() {
        hidDevice?.unregisterApp()
        bluetoothAdapter?.closeProfileProxy(BluetoothProfile.HID_DEVICE, hidDevice)
    }
}
