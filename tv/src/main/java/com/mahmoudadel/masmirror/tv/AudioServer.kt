package com.mahmoudadel.masmirror.tv

import android.util.Log
import java.io.BufferedOutputStream
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue

/**
 * Fast mode audio: a second connection carries the AAC stream, so the picture and the sound
 * never wait for each other.
 *
 * Playback capture is only allowed from apps that permit it. When Android refuses, the
 * reason is kept here and the phone shows it instead of pretending there is sound.
 */
object AudioHub {
    class Client(val socket: Socket) {
        val queue = LinkedBlockingQueue<ByteArray>(6)
        @Volatile var closed = false

        fun offer(packet: ByteArray) {
            if (!queue.offer(packet)) {
                queue.poll()
                queue.offer(packet)
            }
        }
    }

    private val clients = CopyOnWriteArrayList<Client>()

    @Volatile var running = false
    @Volatile var csd: ByteArray? = null
    @Volatile var error = ""
    @Volatile var frames = 0L

    fun register(client: Client) {
        if (clients.size < 2) clients.add(client)
    }

    fun unregister(client: Client) {
        clients.remove(client)
        client.closed = true
        client.queue.clear()
    }

    fun clientCount(): Int = clients.size

    /** The AAC config packet, so a client that joins late still gets it first. */
    fun csdPacket(): ByteArray? = csd?.let { packet(Wire.T_AUDIO_CSD, it) }

    fun publishCsd(bytes: ByteArray) {
        csd = bytes
        val packet = packet(Wire.T_AUDIO_CSD, bytes)
        for (client in clients) if (!client.closed) client.offer(packet)
    }

    /** tsNanos is on the TV clock, the same clock the video frames carry. */
    fun publishFrame(bytes: ByteArray, tsNanos: Long) {
        frames++
        val payload = ByteArray(8 + bytes.size)
        for (i in 0 until 8) payload[i] = (tsNanos ushr (56 - 8 * i)).toByte()
        System.arraycopy(bytes, 0, payload, 8, bytes.size)
        val packet = packet(Wire.T_AUDIO_FRAME, payload)
        for (client in clients) if (!client.closed) client.offer(packet)
    }

    private fun packet(type: Int, payload: ByteArray): ByteArray {
        val out = ByteArray(5 + payload.size)
        out[0] = type.toByte()
        out[1] = ((payload.size ushr 24) and 0xFF).toByte()
        out[2] = ((payload.size ushr 16) and 0xFF).toByte()
        out[3] = ((payload.size ushr 8) and 0xFF).toByte()
        out[4] = (payload.size and 0xFF).toByte()
        System.arraycopy(payload, 0, out, 5, payload.size)
        return out
    }

    fun reset() {
        running = false
        frames = 0
        csd = null
        for (client in clients) {
            client.closed = true
            client.queue.clear()
            try { client.socket.close() } catch (_: Throwable) {}
        }
        clients.clear()
    }
}

class AudioServer(private val port: Int = Wire.AUDIO_PORT) {
    private var server: ServerSocket? = null
    private var thread: Thread? = null

    @Volatile private var running = false

    fun start(): Boolean {
        if (running) return true
        return try {
            val socket = ServerSocket(port)
            socket.reuseAddress = true
            server = socket
            running = true
            thread = Thread({ acceptLoop(socket) }, "audio-server").apply { isDaemon = true; start() }
            true
        } catch (t: Throwable) {
            Log.e(TAG, "cannot listen on $port", t)
            AudioHub.error = "منفذ الصوت $port مقفول"
            false
        }
    }

    private fun acceptLoop(serverSocket: ServerSocket) {
        while (running) {
            val socket = try { serverSocket.accept() } catch (t: Throwable) { break }
            try { socket.tcpNoDelay = true } catch (_: Throwable) {}
            val client = AudioHub.Client(socket)
            AudioHub.register(client)
            Thread({ writeLoop(client) }, "audio-peer").apply { isDaemon = true; start() }
        }
    }

    private fun writeLoop(client: AudioHub.Client) {
        try {
            val out = BufferedOutputStream(client.socket.getOutputStream(), 32 * 1024)
            AudioHub.csdPacket()?.let {
                out.write(it)
                out.flush()
            }
            while (!client.closed) {
                val packet = try {
                    client.queue.poll(1, java.util.concurrent.TimeUnit.SECONDS)
                } catch (t: InterruptedException) {
                    null
                } ?: continue
                out.write(packet)
                out.flush()
            }
        } catch (t: Throwable) {
            Log.i(TAG, "audio peer ended: ${t.javaClass.simpleName}")
        } finally {
            AudioHub.unregister(client)
            try { client.socket.close() } catch (_: Throwable) {}
        }
    }

    fun stop() {
        running = false
        try { server?.close() } catch (_: Throwable) {}
        server = null
        thread?.interrupt()
        thread = null
    }

    companion object {
        private const val TAG = "MasMirrorTv/AudioNet"
    }
}
