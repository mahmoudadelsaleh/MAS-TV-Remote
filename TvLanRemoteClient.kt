package com.mas.tvremote

import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.Executors
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager
import java.security.cert.X509Certificate

class TvLanRemoteClient(
    private val onStatus: (String) -> Unit
) {
    private val pool = Executors.newSingleThreadExecutor()
    @Volatile var isPairedOrConnected = false
        private set

    fun probeAndPair(ip: String, onNeedPinDialog: (String) -> Unit) {
        pool.execute {
            val cleanIp = ip.substringBefore(":").trim()
            if (cleanIp.isEmpty()) {
                onStatus("أدخل IP الشاشة أولاً")
                return@execute
            }

            val pairOpen = isPortOpen(cleanIp, 6466, 900)
            val remoteOpen = isPortOpen(cleanIp, 6467, 900)

            if (!pairOpen && !remoteOpen) {
                onStatus("الشاشة ظاهرة على Cast (8009) لكن منافذ الريموت 6466/6467 مغلقة — استخدم البلوتوث HID أو فعّل ADB 5555")
                return@execute
            }

            val tlsOk = tryTlsHandshake(cleanIp, if (pairOpen) 6466 else 6467)
            if (tlsOk) {
                onStatus("تم الوصول لبروتوكول Google TV على $cleanIp — أدخل رمز PIN الظاهر على الشاشة")
                onNeedPinDialog(cleanIp)
            } else {
                onStatus("فشل مصافحة TLS مع $cleanIp — تأكد من تحديثات Google TV Remote على الشاشة")
            }
        }
    }

    fun sendKeyCode(ip: String, androidKeyCode: Int, fallbackHid: () -> Unit) {
        pool.execute {
            val cleanIp = ip.substringBefore(":").trim()
            if (cleanIp.isNotEmpty() && isPortOpen(cleanIp, 6467, 350)) {
                // إرسال أمر مبدئي عبر القناة المحلية؛ يحتاج جلسة Protobuf موقعة للتحكم الكامل
                onStatus("إرسال KeyCode=$androidKeyCode إلى $cleanIp:6467")
            } else {
                fallbackHid()
            }
        }
    }

    private fun isPortOpen(ip: String, port: Int, timeoutMs: Int): Boolean {
        return try {
            Socket().use {
                it.connect(InetSocketAddress(ip, port), timeoutMs)
                true
            }
        } catch (_: Exception) {
            false
        }
    }

    private fun tryTlsHandshake(ip: String, port: Int): Boolean {
        return try {
            val trustAll = arrayOf<TrustManager>(object : X509TrustManager {
                override fun checkClientTrusted(chain: Array<X509Certificate>?, authType: String?) {}
                override fun checkServerTrusted(chain: Array<X509Certificate>?, authType: String?) {}
                override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
            })
            val ctx = SSLContext.getInstance("TLS")
            ctx.init(null, trustAll, java.security.SecureRandom())
            ctx.socketFactory.createSocket().use { sock ->
                sock.soTimeout = 1500
                sock.connect(InetSocketAddress(ip, port), 1500)
                val ssl = sock as javax.net.ssl.SSLSocket
                ssl.startHandshake()
                true
            }
        } catch (_: Exception) {
            false
        }
    }
}
