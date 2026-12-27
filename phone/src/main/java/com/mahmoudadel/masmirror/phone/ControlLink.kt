package com.mahmoudadel.masmirror.phone

import java.io.IOException
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket

/**
 * One short request/answer on the TV's control port (47811). Same framing as the rest of
 * the app: one byte type, four byte length, payload.
 */
object ControlLink {
    class Reply(val type: Int, val body: String)

    fun request(host: String, type: Int, payload: ByteArray = ByteArray(0), timeoutMs: Int = 5000): Reply {
        Socket().use { socket ->
            socket.tcpNoDelay = true
            socket.connect(InetSocketAddress(host, Wire.CONTROL_PORT), timeoutMs)
            socket.soTimeout = timeoutMs
            val out = socket.getOutputStream()
            val header = ByteArray(5)
            header[0] = type.toByte()
            header[1] = ((payload.size ushr 24) and 0xFF).toByte()
            header[2] = ((payload.size ushr 16) and 0xFF).toByte()
            header[3] = ((payload.size ushr 8) and 0xFF).toByte()
            header[4] = (payload.size and 0xFF).toByte()
            out.write(header)
            if (payload.isNotEmpty()) out.write(payload)
            out.flush()
            val input = socket.getInputStream()
            val replyType = input.read()
            if (replyType < 0) throw IOException("التلفزيون قفل الاتصال")
            val length = readLength(input)
            val body = ByteArray(length)
            var got = 0
            while (got < length) {
                val n = input.read(body, got, length - got)
                if (n < 0) throw IOException("رد ناقص من التلفزيون")
                got += n
            }
            return Reply(replyType, String(body, Charsets.UTF_8))
        }
    }

    private fun readLength(input: InputStream): Int {
        val b = ByteArray(4)
        var read = 0
        while (read < 4) {
            val n = input.read(b, read, 4 - read)
            if (n < 0) throw IOException("رد ناقص من التلفزيون")
            read += n
        }
        return ((b[0].toInt() and 0xFF) shl 24) or ((b[1].toInt() and 0xFF) shl 16) or
            ((b[2].toInt() and 0xFF) shl 8) or (b[3].toInt() and 0xFF)
    }
}
