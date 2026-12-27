package com.mahmoudadel.masmirror.tv

import android.content.Context
import android.util.Log
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.ServerSocket
import java.net.Socket
import java.security.SecureRandom
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * Fast mode: the TV app publishes the screen as a stream of JPEG frames on its own port,
 * and the phone decodes the frames itself.
 *
 * There is no pairing and no H.264 negotiation here. It is the shortest path to a picture
 * and it also separates "pairing is broken" from "the stream is broken": if the fast mode
 * shows a picture, the network and the TV app are fine.
 */

/**
 * The four digits in the stream path. It is a session token so that a random device on the
 * same network does not land on the stream by accident. It is not a security boundary:
 * anyone who can see the network can read it off the URL.
 */
object MjpegPin {
    private const val PREFS = "masmirror_tv"
    private const val KEY = "mjpeg_pin"
    private val random = SecureRandom()

    @Synchronized
    fun get(context: Context): String {
        val store = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val existing = store.getString(KEY, null)
        if (existing != null && existing.length == 4) return existing
        return rotate(context)
    }

    @Synchronized
    fun rotate(context: Context): String {
        val fresh = "%04d".format(random.nextInt(10000))
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, fresh).apply()
        return fresh
    }
}

/** One fan-out point: the encoder publishes a JPEG once, every connected phone gets the same bytes. */
object MjpegHub {
    private const val MAX_CLIENTS = 2

    class Frame(val jpeg: ByteArray, val tsNanos: Long)

    class Client(val socket: Socket) {
        val queue = LinkedBlockingQueue<Frame>(2)
        @Volatile var closed = false

        fun offer(frame: Frame) {
            if (!queue.offer(frame)) {
                queue.poll()
                queue.offer(frame)
            }
        }
    }

    private val clients = CopyOnWriteArrayList<Client>()

    @Volatile var running = false
    @Volatile var width = 1280
    @Volatile var height = 720
    @Volatile var quality = 55
    @Volatile var maxFps = 10
    @Volatile var encodedFrames = 0L
    @Volatile var encodedBytes = 0L
    @Volatile var skippedFrames = 0L
    @Volatile var lastError = ""
    @Volatile var lastFrameAt = 0L
    @Volatile var audioActive = false
    @Volatile var audioError = ""

    fun register(client: Client): Boolean {
        if (clients.size >= MAX_CLIENTS) return false
        clients.add(client)
        return true
    }

    fun unregister(client: Client) {
        clients.remove(client)
        client.closed = true
        client.queue.clear()
    }

    fun clientCount(): Int = clients.size

    fun publish(frame: Frame) {
        encodedFrames++
        encodedBytes += frame.jpeg.size
        lastFrameAt = System.currentTimeMillis()
        for (client in clients) if (!client.closed) client.offer(frame)
    }

    fun reset() {
        running = false
        encodedFrames = 0
        encodedBytes = 0
        skippedFrames = 0
        lastFrameAt = 0
        for (client in clients) {
            client.closed = true
            client.queue.clear()
            try { client.socket.close() } catch (_: Throwable) {}
        }
        clients.clear()
    }

    /** What the phone reads over the control port: where the stream is and what it needs. */
    fun status(context: Context, consent: Boolean = false, withPin: Boolean = true): JSONObject = JSONObject().apply {
        put("running", running)
        put("port", Wire.MJPEG_PORT)
        // The open /status route on the HTTP port never carries the PIN; the control port does.
        if (withPin) put("pin", MjpegPin.get(context))
        put("res", "${width}x${height}")
        put("fps", maxFps)
        put("quality", quality)
        put("clients", clientCount())
        put("frames", encodedFrames)
        put("skipped", skippedFrames)
        put("error", lastError)
        put("audio", audioActive)
        put("audioError", audioError)
        put("consent", consent)
    }
}

/**
 * A deliberately small HTTP server: one stream route and one status route.
 *
 * GET /                -> status JSON, no PIN in it
 * GET /s/<pin>?q=55&fps=10 -> multipart/x-mixed-replace of JPEG frames
 */
class MjpegServer(private val context: Context, private val port: Int = Wire.MJPEG_PORT) {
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
            thread = Thread({ acceptLoop(socket) }, "mjpeg-server").apply { isDaemon = true; start() }
            true
        } catch (t: Throwable) {
            Log.e(TAG, "cannot listen on $port", t)
            MjpegHub.lastError = "المنفذ $port مقفول (${t.javaClass.simpleName})"
            false
        }
    }

    private fun acceptLoop(serverSocket: ServerSocket) {
        while (running) {
            val socket = try { serverSocket.accept() } catch (t: Throwable) { break }
            try {
                socket.tcpNoDelay = true
                socket.sendBufferSize = 256 * 1024
            } catch (_: Throwable) {}
            Thread({ handle(socket) }, "mjpeg-peer").apply { isDaemon = true; start() }
        }
    }

    private fun handle(socket: Socket) {
        try {
            val input = BufferedInputStream(socket.getInputStream())
            val out = socket.getOutputStream()
            val requestLine = readLine(input) ?: return
            while (true) {
                val header = readLine(input) ?: break
                if (header.isEmpty()) break
            }
            val path = requestLine.split(' ').getOrNull(1) ?: "/"
            val route = path.substringBefore('?')
            val query = path.substringAfter('?', "")
            when {
                route == "/" || route == "/status" ->
                    respondText(out, 200, MjpegHub.status(context, withPin = false).toString())
                route.startsWith("/s/") -> {
                    val pin = route.removePrefix("/s/").trim('/')
                    if (pin != MjpegPin.get(context)) {
                        respondText(out, 403, "PIN غلط")
                        return
                    }
                    applyParams(query)
                    if (!MjpegHub.running) {
                        respondText(out, 409, "التصوير مش شغال على التلفزيون")
                        return
                    }
                    stream(socket, out)
                }
                else -> respondText(out, 404, "not found")
            }
        } catch (t: Throwable) {
            Log.w(TAG, "mjpeg peer failed: ${t.javaClass.simpleName}")
        } finally {
            try { socket.close() } catch (_: Throwable) {}
        }
    }

    /** Quality and frame cap are live: the encoder reads them for every frame. */
    private fun applyParams(query: String) {
        for (pair in query.split('&')) {
            val key = pair.substringBefore('=')
            val value = pair.substringAfter('=', "").toIntOrNull() ?: continue
            when (key) {
                "q" -> MjpegHub.quality = value.coerceIn(20, 90)
                "fps" -> MjpegHub.maxFps = value.coerceIn(1, 30)
            }
        }
    }

    private fun stream(socket: Socket, out: OutputStream) {
        val client = MjpegHub.Client(socket)
        if (!MjpegHub.register(client)) {
            respondText(out, 503, "في جهاز تاني متصل بالفعل")
            return
        }
        try {
            val head = "HTTP/1.1 200 OK\r\n" +
                "Content-Type: multipart/x-mixed-replace; boundary=$BOUNDARY\r\n" +
                "Cache-Control: no-store\r\nPragma: no-cache\r\nConnection: close\r\n\r\n"
            out.write(head.toByteArray(Charsets.US_ASCII))
            out.flush()
            while (!client.closed && MjpegHub.running) {
                val frame = try {
                    client.queue.poll(1, TimeUnit.SECONDS)
                } catch (t: InterruptedException) {
                    null
                } ?: continue
                val part = "--$BOUNDARY\r\nContent-Type: image/jpeg\r\nContent-Length: ${frame.jpeg.size}\r\n" +
                    "X-Ts: ${frame.tsNanos}\r\n\r\n"
                out.write(part.toByteArray(Charsets.US_ASCII))
                out.write(frame.jpeg)
                out.write(CRLF)
                out.flush()
            }
        } catch (t: Throwable) {
            Log.i(TAG, "stream ended: ${t.javaClass.simpleName}")
        } finally {
            MjpegHub.unregister(client)
        }
    }

    private fun respondText(out: OutputStream, code: Int, body: String) {
        val bytes = body.toByteArray(Charsets.UTF_8)
        val head = "HTTP/1.1 $code ${if (code == 200) "OK" else "ERR"}\r\n" +
            "Content-Type: text/plain; charset=utf-8\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n"
        try {
            out.write(head.toByteArray(Charsets.US_ASCII))
            out.write(bytes)
            out.flush()
        } catch (_: Throwable) {}
    }

    private fun readLine(input: InputStream): String? {
        val buffer = StringBuilder()
        while (true) {
            val b = input.read()
            if (b < 0) return if (buffer.isEmpty()) null else buffer.toString()
            if (b == '\n'.code) return buffer.toString().trimEnd('\r')
            if (buffer.length < 4096) buffer.append(b.toChar())
        }
    }

    fun stop() {
        running = false
        MjpegHub.reset()
        try { server?.close() } catch (_: Throwable) {}
        server = null
        thread?.interrupt()
        thread = null
    }

    companion object {
        private const val TAG = "MasMirrorTv/Mjpeg"
        private const val BOUNDARY = "masframe"
        private val CRLF = "\r\n".toByteArray(Charsets.US_ASCII)
    }
}
