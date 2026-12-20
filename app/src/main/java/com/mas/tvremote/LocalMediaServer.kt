package com.mas.tvremote

import android.content.Context
import android.net.Uri
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.util.concurrent.Executors

class LocalMediaServer(private val context: Context) {
    private var serverSocket: ServerSocket? = null
    private var currentUri: Uri? = null
    private var currentMime: String = "video/mp4"
    private val executor = Executors.newCachedThreadPool()
    val port = 8899

    fun setMedia(uri: Uri, mimeType: String) {
        currentUri = uri
        currentMime = mimeType
    }

    fun getMediaUrl(): String {
        val ip = getLocalIpAddress() ?: "127.0.0.1"
        return "http://$ip:$port/media"
    }

    fun start() {
        executor.execute {
            try {
                serverSocket = ServerSocket(port)
                while (serverSocket != null && !serverSocket!!.isClosed) {
                    val client = serverSocket!!.accept()
                    executor.execute {
                        try {
                            val reader = BufferedReader(InputStreamReader(client.getInputStream()))
                            reader.readLine() // Consume GET line
                            val uri = currentUri
                            val out = client.getOutputStream()
                            if (uri != null) {
                                val input = context.contentResolver.openInputStream(uri)
                                val headers = "HTTP/1.1 200 OK\r\n" +
                                        "Content-Type: $currentMime\r\n" +
                                        "Connection: close\r\n\r\n"
                                out.write(headers.toByteArray())
                                input?.copyTo(out)
                                input?.close()
                            } else {
                                out.write("HTTP/1.1 404 Not Found\r\n\r\n".toByteArray())
                            }
                            out.flush()
                            client.close()
                        } catch (_: Exception) {}
                    }
                }
            } catch (_: Exception) {}
        }
    }

    fun stop() {
        try { serverSocket?.close() } catch (_: Exception) {}
    }

    private fun getLocalIpAddress(): String? {
        try {
            val interfaces = NetworkInterface.getNetworkInterfaces()
            for (intf in interfaces) {
                for (addr in intf.inetAddresses) {
                    if (!addr.isLoopbackAddress && addr is Inet4Address) {
                        return addr.hostAddress
                    }
                }
            }
        } catch (_: Exception) {}
        return null
    }
}
