package com.mahmoudadel.masmirror.phone

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import java.io.BufferedInputStream
import java.io.IOException
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket

/**
 * Fast mode on the phone: read the multipart stream the TV app serves, pull each JPEG out
 * of it and decode it here.
 *
 * A WebView with an <img> tag is not used on purpose: Chromium removed
 * multipart/x-mixed-replace for images, so that path shows nothing at all.
 */
class MjpegClient(
    private val host: String,
    private val pin: String,
    private val quality: Int,
    private val fps: Int,
    private val listener: Listener
) {
    interface Listener {
        fun onFrame(bitmap: Bitmap)
        fun onState(text: String)
        fun onStats(text: String)
    }

    @Volatile private var running = false
    private var socket: Socket? = null
    private var thread: Thread? = null
    private var reusable: Bitmap? = null

    fun start() {
        if (running) return
        running = true
        thread = Thread({ loop() }, "mjpeg-client").apply { isDaemon = true; start() }
    }

    fun stop() {
        running = false
        try { socket?.close() } catch (_: Throwable) {}
        socket = null
        thread?.interrupt()
        thread = null
        val old = reusable
        reusable = null
        try { old?.recycle() } catch (_: Throwable) {}
    }

    private fun loop() {
        var backoff = 600L
        while (running) {
            try {
                readStream()
                if (running) listener.onState("انقطع البث، بنعيد المحاولة ...")
            } catch (t: Throwable) {
                if (running) {
                    Log.w(TAG, "fast mode read failed: ${t.javaClass.simpleName} ${t.message}")
                    listener.onState("مش قادر أقرأ البث: ${t.message ?: t.javaClass.simpleName}")
                }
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

    private fun readStream() {
        val target = Socket()
        target.tcpNoDelay = true
        target.connect(InetSocketAddress(host, Wire.MJPEG_PORT), 6000)
        target.soTimeout = 15000
        socket = target
        try {
            val out = target.getOutputStream()
            val request = "GET /s/$pin?q=$quality&fps=$fps HTTP/1.1\r\n" +
                "Host: $host\r\nAccept: */*\r\nConnection: close\r\n\r\n"
            out.write(request.toByteArray(Charsets.US_ASCII))
            out.flush()

            val input = BufferedInputStream(target.getInputStream(), 64 * 1024)
            val statusLine = readLine(input) ?: throw IOException("التلفزيون قفل قبل الرد")
            if (!statusLine.contains(" 200")) throw IOException("التلفزيون رد: ${statusLine.take(80)}")
            // Each part carries its own Content-Length, so the boundary never needs parsing.
            while (true) {
                val header = readLine(input) ?: break
                if (header.isEmpty()) break
            }
            listener.onState("الوضع السريع شغال على $host")

            var frames = 0
            var bytes = 0L
            var windowStart = System.currentTimeMillis()
            while (running) {
                val separator = readLine(input) ?: break
                if (separator.isEmpty()) continue
                var length = -1
                while (true) {
                    val header = readLine(input) ?: return
                    if (header.isEmpty()) break
                    if (header.startsWith("Content-Length", true)) {
                        length = header.substringAfter(':').trim().toIntOrNull() ?: -1
                    } else if (header.startsWith("X-Ts", true)) {
                        // The TV's own timestamp: the phone lines the sound up against it.
                        header.substringAfter(':').trim().toLongOrNull()?.let { AvClock.onVideoFrame(it) }
                    }
                }
                if (length <= 0 || length > 8 * 1024 * 1024) {
                    throw IOException("part غير مفهوم (${if (length < 0) "بدون طول" else length})")
                }
                val jpeg = ByteArray(length)
                readFully(input, jpeg)
                val bitmap = decode(jpeg) ?: continue
                frames++
                bytes += length
                listener.onFrame(bitmap)
                val now = System.currentTimeMillis()
                val elapsed = now - windowStart
                if (elapsed >= 1000) {
                    val rate = frames * 1000.0 / elapsed
                    val kbps = (bytes * 8 / elapsed).toInt()
                    listener.onStats("MJPEG ${quality}% · ${"%.1f".format(rate)} fps · $kbps kbps")
                    frames = 0
                    bytes = 0
                    windowStart = now
                }
            }
        } finally {
            try { target.close() } catch (_: Throwable) {}
            socket = null
        }
    }

    private fun decode(jpeg: ByteArray): Bitmap? {
        val options = BitmapFactory.Options().apply {
            inPreferredConfig = Bitmap.Config.ARGB_8888
            val reuse = reusable
            if (reuse != null && !reuse.isRecycled) {
                inMutable = true
                inBitmap = reuse
            }
        }
        return try {
            BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, options)?.also { reusable = it }
        } catch (t: Throwable) {
            reusable = null
            try {
                BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size)
            } catch (t2: Throwable) {
                null
            }
        }
    }

    private fun readFully(input: InputStream, target: ByteArray) {
        var got = 0
        while (got < target.size) {
            val n = input.read(target, got, target.size - got)
            if (n < 0) throw IOException("البث اتقطع في نص الفريم")
            got += n
        }
    }

    private fun readLine(input: InputStream): String? {
        val builder = StringBuilder()
        while (true) {
            val b = input.read()
            if (b < 0) return if (builder.isEmpty()) null else builder.toString()
            if (b == '\n'.code) return builder.toString().trimEnd('\r')
            if (builder.length < 4096) builder.append(b.toChar())
        }
    }

    companion object {
        private const val TAG = "MasMirror/Mjpeg"
    }
}
