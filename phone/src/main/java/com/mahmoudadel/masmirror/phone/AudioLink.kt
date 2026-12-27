package com.mahmoudadel.masmirror.phone

import android.util.Log
import java.io.BufferedInputStream
import java.io.IOException
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket

/**
 * Fast mode sound: the AAC stream arrives on its own connection and is played against the
 * picture's clock, so a slow JPEG frame does not hold the audio back and a stalled video
 * frame does not silence it.
 */
class AudioLink(
    private val host: String,
    private val listener: Listener
) {
    interface Listener {
        fun onState(text: String)
        fun onActive(active: Boolean)
    }

    private class Frame(val tsNanos: Long, val data: ByteArray)

    private val player = AudioPlayer()
    private val pending = ArrayDeque<Frame>()
    private val lock = Any()

    private var socket: Socket? = null
    private var reader: Thread? = null
    private var playerThread: Thread? = null

    @Volatile private var running = false
    @Volatile var active = false
        private set

    fun start() {
        if (running) return
        running = true
        reader = Thread({ readLoop() }, "audio-link").apply { isDaemon = true; start() }
        playerThread = Thread({ playLoop() }, "audio-play").apply { isDaemon = true; start() }
    }

    fun stop() {
        running = false
        try { socket?.close() } catch (_: Throwable) {}
        socket = null
        reader?.interrupt()
        playerThread?.interrupt()
        reader = null
        playerThread = null
        synchronized(lock) { pending.clear() }
        player.release()
        active = false
    }

    private fun readLoop() {
        var backoff = 800L
        while (running) {
            try {
                val target = Socket()
                target.tcpNoDelay = true
                target.connect(InetSocketAddress(host, Wire.AUDIO_PORT), 5000)
                target.soTimeout = 10000
                socket = target
                val input = BufferedInputStream(target.getInputStream(), 32 * 1024)
                backoff = 800
                while (running) {
                    val type = input.read()
                    if (type < 0) break
                    val length = readLength(input)
                    if (length < 0 || length > 512 * 1024) throw IOException("حزمة صوت غير مفهومة")
                    val payload = ByteArray(length)
                    readFully(input, payload)
                    when (type) {
                        Wire.T_AUDIO_CSD -> {
                            player.onCsd(payload)
                            active = true
                            listener.onActive(true)
                            listener.onState("الصوت شغال")
                        }
                        Wire.T_AUDIO_FRAME -> if (payload.size > 8) {
                            val ts = readTs(payload)
                            val data = payload.copyOfRange(8, payload.size)
                            synchronized(lock) {
                                while (pending.size > 40) pending.removeFirst()
                                pending.addLast(Frame(ts, data))
                            }
                        }
                    }
                }
            } catch (t: Throwable) {
                if (running) {
                    Log.w(TAG, "audio link: ${t.javaClass.simpleName} ${t.message}")
                    active = false
                    listener.onActive(false)
                    listener.onState("الصوت: ${t.message ?: t.javaClass.simpleName}")
                }
            } finally {
                try { socket?.close() } catch (_: Throwable) {}
                socket = null
            }
            if (!running) break
            try {
                Thread.sleep(backoff)
            } catch (t: InterruptedException) {
                break
            }
            backoff = (backoff * 2).coerceAtMost(4000)
        }
    }

    /** Video is the master clock: play a frame when the picture has reached its timestamp. */
    private fun playLoop() {
        while (running) {
            val frame = synchronized(lock) { pending.firstOrNull() }
            if (frame == null) {
                try { Thread.sleep(5) } catch (t: InterruptedException) { break }
                continue
            }
            val clock = AvClock.now()
            if (clock != 0L && frame.tsNanos - clock > 30_000_000L) {
                try { Thread.sleep(5) } catch (t: InterruptedException) { break }
                continue
            }
            synchronized(lock) { pending.removeFirst() }
            // More than half a second behind the picture: drop it rather than play it late.
            if (clock != 0L && clock - frame.tsNanos > 500_000_000L) continue
            player.onFrame(frame.data)
        }
    }

    private fun readLength(input: InputStream): Int {
        val header = ByteArray(4)
        readFully(input, header)
        return ((header[0].toInt() and 0xFF) shl 24) or ((header[1].toInt() and 0xFF) shl 16) or
            ((header[2].toInt() and 0xFF) shl 8) or (header[3].toInt() and 0xFF)
    }

    private fun readTs(payload: ByteArray): Long {
        var value = 0L
        for (i in 0 until 8) value = (value shl 8) or (payload[i].toLong() and 0xFF)
        return value
    }

    private fun readFully(input: InputStream, target: ByteArray) {
        var got = 0
        while (got < target.size) {
            val n = input.read(target, got, target.size - got)
            if (n < 0) throw IOException("الصوت اتقطع")
            got += n
        }
    }

    companion object {
        private const val TAG = "MasMirror/AudioLink"
    }
}
