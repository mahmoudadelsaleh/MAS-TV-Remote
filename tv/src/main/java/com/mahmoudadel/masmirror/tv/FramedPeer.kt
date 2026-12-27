package com.mahmoudadel.masmirror.tv

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.EOFException
import java.net.Socket

/** One framed connection to the phone. Writes are serialized; reads are single-reader. */
class FramedPeer(private val socket: Socket) {
    private val out = BufferedOutputStream(socket.getOutputStream(), 64 * 1024)
    private val inp = BufferedInputStream(socket.getInputStream(), 16 * 1024)
    private val writeLock = Any()

    @Volatile
    var closed = false
        private set

    val remoteAddress: String
        get() = socket.inetAddress?.hostAddress ?: "?"

    fun send(type: Int, data: ByteArray, offset: Int = 0, length: Int = data.size) {
        if (closed) return
        synchronized(writeLock) {
            try {
                out.write(type)
                out.write((length ushr 24) and 0xFF)
                out.write((length ushr 16) and 0xFF)
                out.write((length ushr 8) and 0xFF)
                out.write(length and 0xFF)
                out.write(data, offset, length)
                out.flush()
            } catch (t: Throwable) {
                closed = true
            }
        }
    }

    fun sendText(type: Int, text: String) = send(type, text.toByteArray(Charsets.UTF_8))

    fun readPacket(): Packet? {
        return try {
            val type = inp.read()
            if (type < 0) return null
            val b = ByteArray(4)
            var read = 0
            while (read < 4) {
                val n = inp.read(b, read, 4 - read)
                if (n < 0) throw EOFException()
                read += n
            }
            val len = ((b[0].toInt() and 0xFF) shl 24) or ((b[1].toInt() and 0xFF) shl 16) or
                ((b[2].toInt() and 0xFF) shl 8) or (b[3].toInt() and 0xFF)
            if (len < 0 || len > 256 * 1024 * 1024) return null
            val payload = ByteArray(len)
            var got = 0
            while (got < len) {
                val n = inp.read(payload, got, len - got)
                if (n < 0) throw EOFException()
                got += n
            }
            Packet(type, payload)
        } catch (t: Throwable) {
            null
        }
    }

    fun close() {
        closed = true
        try { socket.close() } catch (_: Throwable) {}
    }

    class Packet(val type: Int, val payload: ByteArray)
}
