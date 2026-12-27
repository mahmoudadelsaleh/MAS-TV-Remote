package com.mahmoudadel.masmirror.tv

import android.util.Log
import java.net.ServerSocket
import java.net.Socket

/** Accepts exactly one phone at a time on the video port. */
class VideoServer(private val port: Int, private val listener: Listener) {
    interface Listener {
        fun onPeerConnected(peer: FramedPeer)
        fun onPeerDisconnected(peer: FramedPeer)
    }

    private var server: ServerSocket? = null
    private var thread: Thread? = null
    private var current: FramedPeer? = null

    @Volatile
    var running = false
        private set

    fun start(): Boolean {
        if (running) return true
        return try {
            val s = ServerSocket(port)
            s.reuseAddress = true
            server = s
            running = true
            thread = Thread({ acceptLoop(s) }, "video-server").apply { isDaemon = true; start() }
            true
        } catch (t: Throwable) {
            Log.e(TAG, "cannot listen on $port", t)
            false
        }
    }

    private fun acceptLoop(s: ServerSocket) {
        while (running) {
            val socket: Socket = try {
                s.accept()
            } catch (t: Throwable) {
                break
            }
            try {
                socket.tcpNoDelay = true
                socket.soTimeout = 0
            } catch (_: Throwable) {}
            val peer = FramedPeer(socket)
            current?.close()
            current = peer
            Log.i(TAG, "phone connected from ${peer.remoteAddress}")
            listener.onPeerConnected(peer)
        }
    }

    fun stop() {
        running = false
        current?.close()
        current = null
        try { server?.close() } catch (_: Throwable) {}
        server = null
        thread?.interrupt()
        thread = null
    }

    companion object {
        private const val TAG = "MasMirrorTv/Server"
    }
}
