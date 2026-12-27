package com.mahmoudadel.masmirror.phone

import java.io.InputStream
import java.io.OutputStream
import java.security.KeyPair
import java.security.cert.X509Certificate
import java.security.interfaces.RSAPublicKey
import javax.net.ssl.SSLSocket

/**
 * Android TV Remote protocol v2 over TLS on port 6467.
 *
 * The TV validates the client certificate it paired with; this side pins the TV
 * certificate's public key, so a different device on that IP is rejected.
 */
class RemoteClient(
    private val host: String,
    private val keyPair: KeyPair,
    private val certificate: X509Certificate,
    private val pin: RSAPublicKey,
    private val listener: Listener
) {
    interface Listener {
        fun onReady(deviceName: String)
        fun onPower(isOn: Boolean)
        fun onVolume(level: Int, max: Int, muted: Boolean)
        fun onVoiceSession(sessionId: Int)
        fun onError(text: String)
        fun onClosed(text: String)
    }

    private var socket: SSLSocket? = null
    private var out: OutputStream? = null
    private val writeLock = Any()
    private var readerThread: Thread? = null

    @Volatile
    var isReady = false
        private set

    @Volatile
    private var activeFeatures = 0

    @Volatile
    private var pendingVoice = false

    private var imeCounter = 0
    private var fieldCounter = 0
    private var deviceName = "Android TV"

    fun connect() {
        val context = Certs.sslContext(keyPair, certificate, pin, false)
        val sslSocket = context.socketFactory.createSocket(host, PORT) as SSLSocket
        sslSocket.soTimeout = 0
        sslSocket.startHandshake()
        socket = sslSocket
        out = sslSocket.outputStream
        readerThread = Thread({ readLoop(sslSocket.inputStream) }, "remote-reader").apply {
            isDaemon = true
            start()
        }
    }

    private fun readLoop(input: InputStream) {
        try {
            while (true) {
                val message = readMessage(input) ?: break
                handle(message)
            }
            listener.onClosed("التلفزيون قفل الاتصال")
        } catch (t: Throwable) {
            listener.onClosed(t.message ?: "انقطع الاتصال بالتلفزيون")
        } finally {
            isReady = false
            closeQuietly()
        }
    }

    private fun handle(message: ProtoReader) {
        when {
            message.has(1) -> {
                val configure = ProtoReader(message.bytes(1) ?: ByteArray(0))
                val supported = configure.int(1, 0)
                deviceName = configure.bytes(2)?.let { info ->
                    val device = ProtoReader(info)
                    listOf(device.string(2) ?: "", device.string(1) ?: "").filter { it.isNotBlank() }
                        .joinToString(" ").ifBlank { "Android TV" }
                } ?: "Android TV"
                val wanted = WANTED_FEATURES
                activeFeatures = if (supported == 0) wanted else wanted and supported
                val writer = ProtoWriter()
                writer.message(1) {
                    int(1, activeFeatures)
                    message(2) {
                        int(3, 1)
                        string(4, "1")
                        string(5, "masmirror")
                        string(6, "0.1.0")
                    }
                }
                write(writer)
            }
            message.has(2) -> {
                val writer = ProtoWriter()
                writer.message(2) { int(1, activeFeatures) }
                write(writer)
            }
            message.has(8) -> {
                val request = ProtoReader(message.bytes(8) ?: ByteArray(0))
                val writer = ProtoWriter()
                writer.message(9) { int(1, request.int(1, 0)) }
                write(writer)
            }
            message.has(40) -> {
                val start = ProtoReader(message.bytes(40) ?: ByteArray(0))
                listener.onPower(start.bool(1))
                if (!isReady) {
                    isReady = true
                    listener.onReady(deviceName)
                }
            }
            message.has(50) -> {
                val volume = ProtoReader(message.bytes(50) ?: ByteArray(0))
                listener.onVolume(volume.int(7), volume.int(6), volume.bool(8))
            }
            message.has(30) -> {
                val voice = ProtoReader(message.bytes(30) ?: ByteArray(0))
                val session = voice.int(1, 0)
                if (pendingVoice) {
                    pendingVoice = false
                    val writer = ProtoWriter()
                    writer.message(30) { int(1, session) }
                    write(writer)
                    listener.onVoiceSession(session)
                }
            }
            message.has(3) -> listener.onError("التلفزيون بلغ عن خطأ في الأمر")
            message.has(20) -> {
                val inject = ProtoReader(message.bytes(20) ?: ByteArray(0))
                imeCounter = ProtoReader(inject.bytes(1) ?: ByteArray(0)).int(1, imeCounter)
            }
        }
    }

    fun sendKey(keyCode: Int, direction: Int = 3) {
        val writer = ProtoWriter()
        writer.message(10) {
            int(1, keyCode)
            int(2, direction)
        }
        write(writer)
    }

    fun sendAppLink(link: String) {
        val writer = ProtoWriter()
        writer.message(90) { string(1, link) }
        write(writer)
    }

    fun sendText(text: String) {
        if (text.isEmpty()) return
        val writer = ProtoWriter()
        writer.message(21) {
            int(1, imeCounter)
            int(2, fieldCounter)
            message(3) {
                int(1, 1)
                message(2) {
                    int(1, text.length)
                    int(2, text.length)
                    string(3, text)
                }
            }
        }
        write(writer)
    }

    fun startVoice() {
        pendingVoice = true
        sendKey(Keys.SEARCH)
    }

    fun sendVoiceChunk(pcm: ByteArray, sessionId: Int) {
        var offset = 0
        while (offset < pcm.size) {
            val size = minOf(VOICE_CHUNK, pcm.size - offset)
            var chunk = pcm.copyOfRange(offset, offset + size)
            if (chunk.size < VOICE_MIN_CHUNK) chunk = chunk.copyOf(VOICE_MIN_CHUNK)
            val writer = ProtoWriter()
            writer.message(31) {
                int(1, sessionId)
                bytes(2, chunk)
            }
            write(writer)
            offset += size
        }
    }

    fun endVoice(sessionId: Int) {
        val writer = ProtoWriter()
        writer.message(32) { int(1, sessionId) }
        write(writer)
    }

    private fun write(writer: ProtoWriter) {
        val stream = out ?: return
        synchronized(writeLock) {
            try {
                stream.write(ProtoFraming.frame(writer.toByteArray()))
                stream.flush()
            } catch (_: Throwable) {
            }
        }
    }

    private fun readMessage(input: InputStream): ProtoReader? {
        var length = 0L
        var shift = 0
        while (shift <= 63) {
            val b = input.read()
            if (b < 0) return null
            length = length or ((b and 0x7F).toLong() shl shift)
            if (b and 0x80 == 0) break
            shift += 7
        }
        if (length <= 0 || length > 4_000_000) return null
        val body = ByteArray(length.toInt())
        var read = 0
        while (read < body.size) {
            val n = input.read(body, read, body.size - read)
            if (n < 0) return null
            read += n
        }
        return ProtoReader(body)
    }

    fun close() {
        closeQuietly()
    }

    private fun closeQuietly() {
        try { socket?.close() } catch (_: Throwable) {}
        socket = null
        out = null
    }

    companion object {
        const val PORT = 6466

        /**
         * KEY | IME | VOICE | POWER | VOLUME | APP_LINK = 622, the same mask the SatLive ATV
         * client sends. Ping requests are still answered whether or not the bit is advertised.
         */
        const val WANTED_FEATURES = Features.KEY or Features.IME or Features.VOICE or
            Features.POWER or Features.VOLUME or Features.APP_LINK
        private const val VOICE_CHUNK = 20 * 1024
        private const val VOICE_MIN_CHUNK = 8 * 1024
    }
}
