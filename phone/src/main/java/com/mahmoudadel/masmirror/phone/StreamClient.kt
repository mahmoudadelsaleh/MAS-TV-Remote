package com.mahmoudadel.masmirror.phone

import android.util.Log
import android.view.Surface
import org.json.JSONObject
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket

/**
 * Receives the TV screen: framed video/audio packets, the TV's live stats and a clock
 * ping so the phone can show real end-to-end latency. Quality commands travel back on
 * the same socket, so a level change never drops the session.
 */
class StreamClient(
    private val host: String,
    private val listener: Listener
) {
    interface Listener {
        fun onStats(stats: Stats)
        fun onVideoSize(width: Int, height: Int)
        fun onClosed(reason: String)
        fun onAudio(active: Boolean)
    }

    data class Stats(
        val resolution: String = "",
        val level: String = "",
        val fps: Double = 0.0,
        val kbps: Int = 0,
        val queue: Int = 0,
        val dropped: Long = 0,
        val audio: Boolean = false,
        val auto: Boolean = true
    )

    private var socket: Socket? = null
    private var out: OutputStream? = null
    private val writeLock = Any()
    private var reader: Thread? = null
    private var pinger: Thread? = null

    private val decoder = VideoDecoder()
    private val audio = AudioPlayer()

    @Volatile private var running = false
    @Volatile private var clockOffsetNanos = 0L
    @Volatile var lastLatencyMs = 0L
        private set

    val videoDropped: Long
        get() = decoder.dropped

    fun setSurface(surface: Surface?) = decoder.setSurface(surface)

    fun connect() {
        val s = Socket()
        s.tcpNoDelay = true
        s.connect(InetSocketAddress(host, Wire.VIDEO_PORT), 6000)
        socket = s
        out = s.getOutputStream()
        running = true
        decoder.onSize = { width, height -> listener.onVideoSize(width, height) }
        reader = Thread({ readLoop(s.getInputStream()) }, "stream-reader").apply { isDaemon = true; start() }
        pinger = Thread({ pingLoop() }, "stream-ping").apply { isDaemon = true; start() }
    }

    private fun readLoop(input: InputStream) {
        val header = ByteArray(4)
        try {
            while (running) {
                val type = input.read()
                if (type < 0) break
                var read = 0
                while (read < 4) {
                    val n = input.read(header, read, 4 - read)
                    if (n < 0) return
                    read += n
                }
                val length = ((header[0].toInt() and 0xFF) shl 24) or ((header[1].toInt() and 0xFF) shl 16) or
                    ((header[2].toInt() and 0xFF) shl 8) or (header[3].toInt() and 0xFF)
                if (length < 0 || length > 32 * 1024 * 1024) break
                val payload = ByteArray(length)
                var got = 0
                while (got < length) {
                    val n = input.read(payload, got, length - got)
                    if (n < 0) return
                    got += n
                }
                when (type) {
                    Wire.T_VIDEO_CSD -> decoder.onCsd(payload)
                    Wire.T_VIDEO_FRAME -> {
                        if (payload.size > 8) {
                            var stamp = 0L
                            for (i in 0 until 8) stamp = (stamp shl 8) or (payload[i].toLong() and 0xFF)
                            lastLatencyMs = ((System.nanoTime() + clockOffsetNanos - stamp) / 1_000_000L).coerceAtLeast(0)
                            decoder.onFrame(payload.copyOfRange(8, payload.size))
                        }
                    }
                    Wire.T_AUDIO_CSD -> {
                        audio.onCsd(payload)
                        listener.onAudio(true)
                    }
                    Wire.T_AUDIO_FRAME -> audio.onFrame(payload)
                    Wire.T_PONG -> onPong(payload)
                    Wire.T_STAT -> {
                        val json = try { JSONObject(String(payload, Charsets.UTF_8)) } catch (t: Throwable) { null }
                        if (json != null) {
                            listener.onStats(
                                Stats(
                                    resolution = json.optString("res"),
                                    level = json.optString("level"),
                                    fps = json.optDouble("fps", 0.0),
                                    kbps = json.optInt("kbps"),
                                    queue = json.optInt("queue"),
                                    dropped = json.optLong("dropped"),
                                    audio = json.optBoolean("audio"),
                                    auto = json.optBoolean("auto", true)
                                )
                            )
                        }
                    }
                }
            }
            listener.onClosed("التلفزيون قفل البث")
        } catch (t: Throwable) {
            if (running) listener.onClosed(t.message ?: "انقطع البث")
        } finally {
            running = false
            audio.release()
        }
    }

    private fun pingLoop() {
        val payload = ByteArray(8)
        while (running) {
            val now = System.nanoTime()
            for (i in 0 until 8) payload[i] = (now ushr (56 - 8 * i)).toByte()
            send(Wire.T_PING, payload)
            try { Thread.sleep(1000) } catch (t: InterruptedException) { return }
        }
    }

    /** Called with a T_PONG payload: the echoed phone stamp plus the TV's clock. */
    fun onPong(payload: ByteArray) {
        if (payload.size < 16) return
        var phoneStamp = 0L
        var tvStamp = 0L
        for (i in 0 until 8) phoneStamp = (phoneStamp shl 8) or (payload[i].toLong() and 0xFF)
        for (i in 0 until 8) tvStamp = (tvStamp shl 8) or (payload[8 + i].toLong() and 0xFF)
        val now = System.nanoTime()
        val rtt = now - phoneStamp
        clockOffsetNanos = tvStamp - (phoneStamp + rtt / 2)
    }

    fun sendQuality(quality: Quality) {
        sendCommand("""{"cmd":"quality","level":"${quality.name}"}""")
    }

    fun sendAuto(on: Boolean, fallback: Quality) {
        sendCommand("""{"cmd":"auto","on":$on,"level":"${fallback.name}"}""")
    }

    fun sendAudio(on: Boolean) {
        sendCommand("""{"cmd":"audio","on":$on}""")
    }

    fun requestKeyFrame() = sendCommand("""{"cmd":"keyframe"}""")

    private fun sendCommand(json: String) {
        send(Wire.T_CMD, json.toByteArray(Charsets.UTF_8))
    }

    fun send(type: Int, payload: ByteArray) {
        val stream = out ?: return
        synchronized(writeLock) {
            try {
                stream.write(type)
                stream.write((payload.size ushr 24) and 0xFF)
                stream.write((payload.size ushr 16) and 0xFF)
                stream.write((payload.size ushr 8) and 0xFF)
                stream.write(payload.size and 0xFF)
                stream.write(payload)
                stream.flush()
            } catch (t: Throwable) {
                Log.w(TAG, "send failed", t)
            }
        }
    }

    fun close() {
        running = false
        pinger?.interrupt()
        try { socket?.close() } catch (_: Throwable) {}
        socket = null
        out = null
        decoder.release()
        audio.release()
    }

    companion object {
        private const val TAG = "MasMirror/Stream"
    }
}
