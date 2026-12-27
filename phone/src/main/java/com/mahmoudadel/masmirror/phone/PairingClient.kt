package com.mahmoudadel.masmirror.phone

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.KeyPair
import java.security.MessageDigest
import java.security.cert.X509Certificate
import java.security.interfaces.RSAPublicKey
import javax.net.ssl.SSLSocket

/**
 * Google TV pairing ("polo" protocol) on port 6466.
 *
 * The code shown on the TV is checked against a SHA-256 over both public keys plus the
 * code, exactly as the Google pairing library does it. The TV shows the client name from
 * the request, so the dialog he accepts says "Mas Mirror".
 */
class PairingClient(
    private val host: String,
    private val keyPair: KeyPair,
    private val certificate: X509Certificate,
    private val clientName: String
) {
    class Result(val serverPublicKey: RSAPublicKey)

    fun pair(code: String, log: (String) -> Unit): Result {
        if (code.length != 6 || code.toIntOrNull(16) == null) {
            throw IOException("الكود لازم يكون ٦ أرقام أو حروف من شاشة التلفزيون")
        }
        val context = Certs.sslContext(keyPair, certificate, pin = null, trustAnything = true)
        val socket = context.socketFactory.createSocket(host, PORT) as SSLSocket
        socket.soTimeout = 12_000
        try {
            socket.startHandshake()
            val serverCertificate = socket.session.peerCertificates.first() as X509Certificate
            val out = socket.outputStream
            val inp = socket.inputStream
            send(out, request())
            log("بعتناه طلب الربط")
            while (true) {
                val message = readMessage(inp) ?: throw IOException("التلفزيون قفل الاتصال")
                val status = message.int(2, 0)
                if (status != 0 && status != 200) throw IOException("التلفزيون رفض الربط (كود $status)")
                when {
                    message.has(11) -> {
                        send(out, options())
                        log("اتفقنا على طريقة التشفير")
                    }
                    message.has(20) -> {
                        send(out, configuration())
                        log("تم ضبط الجلسة")
                    }
                    message.has(31) -> {
                        send(out, secret(computeSecret(serverCertificate, code)))
                        log("بعتنا الكود")
                    }
                    message.has(41) -> {
                        log("التلفزيون أكد الربط")
                        return Result(serverCertificate.publicKey as RSAPublicKey)
                    }
                }
            }
        } finally {
            try { socket.close() } catch (_: Throwable) {}
        }
    }

    private fun computeSecret(serverCertificate: X509Certificate, code: String): ByteArray {
        val clientKey = certificate.publicKey as RSAPublicKey
        val serverKey = serverCertificate.publicKey as RSAPublicKey
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(Certs.modulusBytes(clientKey))
        digest.update(Certs.exponentBytes(clientKey))
        digest.update(Certs.modulusBytes(serverKey))
        digest.update(Certs.exponentBytes(serverKey))
        digest.update(hexToBytes(code.substring(2)))
        val hash = digest.digest()
        if ((hash[0].toInt() and 0xFF) != code.substring(0, 2).toInt(16)) {
            throw IOException("الكود مش مطابق للي على شاشة التلفزيون")
        }
        return hash
    }

    private fun hexToBytes(text: String): ByteArray {
        val out = ByteArray(text.length / 2)
        for (i in out.indices) {
            out[i] = text.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }
        return out
    }

    private fun request(): ByteArray = envelope {
        message(10) {
            string(1, "atvremote")
            string(2, clientName)
        }
    }

    private fun options(): ByteArray = envelope {
        message(20) {
            message(1) {
                int(1, 3)
                int(2, 6)
            }
            int(3, 1)
        }
    }

    private fun configuration(): ByteArray = envelope {
        message(30) {
            message(1) {
                int(1, 3)
                int(2, 6)
            }
            int(2, 1)
        }
    }

    private fun secret(secret: ByteArray): ByteArray = envelope {
        message(40) { bytes(1, secret) }
    }

    private fun envelope(body: ProtoWriter.() -> Unit): ByteArray {
        val writer = ProtoWriter()
        writer.int(1, 2)
        writer.int(2, 200)
        writer.body()
        return ProtoFraming.frame(writer.toByteArray())
    }

    private fun send(out: OutputStream, framed: ByteArray) {
        out.write(framed)
        out.flush()
    }

    private fun readMessage(inp: InputStream): ProtoReader? {
        val length = readVarint(inp) ?: return null
        if (length <= 0 || length > 1_000_000) return null
        val body = ByteArray(length.toInt())
        var read = 0
        while (read < body.size) {
            val n = inp.read(body, read, body.size - read)
            if (n < 0) return null
            read += n
        }
        return ProtoReader(body)
    }

    private fun readVarint(inp: InputStream): Long? {
        var result = 0L
        var shift = 0
        while (shift <= 63) {
            val b = inp.read()
            if (b < 0) return null
            result = result or ((b and 0x7F).toLong() shl shift)
            if (b and 0x80 == 0) return result
            shift += 7
        }
        return null
    }

    companion object {
        const val PORT = 6466
    }
}
