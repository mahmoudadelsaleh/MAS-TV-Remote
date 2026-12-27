package com.mahmoudadel.masmirror.phone

import java.io.InputStream
import java.io.OutputStream
import java.security.KeyPair
import java.security.MessageDigest
import java.security.cert.X509Certificate
import java.security.interfaces.RSAPublicKey
import javax.net.ssl.SSLSocket

/** Why pairing failed, in words a person can act on. */
class PairingException(val kind: Kind, override val message: String) : Exception(message) {
    enum class Kind { REFUSED, TIMEOUT, TLS, CODE, TV, OTHER }
}

/**
 * Google TV pairing ("polo" protocol).
 *
 * The TV listens for pairing on **6467** and for remote commands on 6466; mixing the two
 * connects fine and then goes nowhere, which is exactly what a TV that never shows a code
 * looks like. The client certificate is presented during the TLS handshake because the TV
 * computes the pairing hash from its public key.
 */
class PairingClient(
    private val host: String,
    private val keyPair: KeyPair,
    private val certificate: X509Certificate,
    private val clientName: String
) {
    class Result(val serverPublicKey: RSAPublicKey)

    fun pair(code: String, log: (String) -> Unit): Result {
        PairingTrace.clear()
        PairingTrace.add("بداية الربط مع $host:$PORT")
        if (code.length != 6 || code.toIntOrNull(16) == null) {
            throw PairingException(
                PairingException.Kind.CODE,
                "الكود لازم يكون ٦ خانات (أرقام أو حروف) زي اللي على شاشة التلفزيون"
            )
        }
        val context = Certs.sslContext(keyPair, certificate, pin = null, trustAnything = true)
        val socket = try {
            context.socketFactory.createSocket(host, PORT) as SSLSocket
        } catch (t: Throwable) {
            PairingTrace.add("فشل فتح المقبس: ${t.javaClass.simpleName} ${t.message}")
            throw translate(t)
        }
        socket.soTimeout = 12_000
        PairingTrace.add("اتصلنا على $host:$PORT، بنبدأ TLS")
        try {
            socket.startHandshake()
        } catch (t: Throwable) {
            PairingTrace.add("فشل TLS: ${t.javaClass.simpleName} ${t.message}")
            try { socket.close() } catch (_: Throwable) {}
            throw PairingException(
                PairingException.Kind.TLS,
                "التلفزيون رفض الاتصال المشفر على 6467. اتأكد إن خدمة ريموت التلفزيون شغالة " +
                    "(الإعدادات > الريموت والأجهزة > ريموت التلفزيون)."
            )
        }
        val session = socket.session
        val serverCertificate = try {
            session.peerCertificates.first() as X509Certificate
        } catch (t: Throwable) {
            PairingTrace.add("مفيش شهادة من التلفزيون: ${t.message}")
            null
        }
        PairingTrace.add(
            "TLS تمام: ${session.protocol} · ${session.cipherSuite} · شهادة التلفزيون: " +
                (serverCertificate?.subjectDN?.name ?: "غير معروفة")
        )
        if (serverCertificate == null) {
            try { socket.close() } catch (_: Throwable) {}
            throw PairingException(PairingException.Kind.TLS, "التلفزيون مبعش شهادته، فمش ممكن نكمل الربط")
        }
        try {
            val out = socket.outputStream
            val inp = socket.inputStream
            send(out, request(), "طلب الربط")
            log("بعتناه طلب الربط")
            while (true) {
                val raw = readFrame(inp) ?: throw PairingException(
                    PairingException.Kind.TV,
                    "التلفزيون قفل الاتصال قبل ما يرد. غالباً الطلب مش مقبول، شوف التفاصيل."
                )
                PairingTrace.hex("رد التلفزيون", raw)
                val message = ProtoReader(raw)
                val status = message.int(2, 0)
                PairingTrace.add("status=${statusName(status)}")
                if (status != 0 && status != 200) {
                    throw PairingException(
                        PairingException.Kind.TV,
                        "التلفزيون رفض الربط: ${statusName(status)}. غالباً الكود قديم، خده من الشاشة من جديد."
                    )
                }
                when {
                    message.has(11) -> {
                        send(out, options(), "خيارات التشفير")
                        log("اتفقنا على طريقة التشفير")
                    }
                    message.has(20) -> {
                        send(out, configuration(), "ضبط الجلسة")
                        log("تم ضبط الجلسة")
                    }
                    message.has(31) -> {
                        send(out, secret(computeSecret(serverCertificate, code)), "الكود المشفر")
                        log("بعتنا الكود")
                    }
                    message.has(41) -> {
                        log("التلفزيون أكد الربط")
                        PairingTrace.add("الربط نجح")
                        return Result(serverCertificate.publicKey as RSAPublicKey)
                    }
                    else -> PairingTrace.add("رسالة غير معروفة من التلفزيون")
                }
            }
        } finally {
            try { socket.close() } catch (_: Throwable) {}
        }
    }

    private fun statusName(status: Int): String = when (status) {
        0, 200 -> "OK"
        400 -> "ERROR (رفض عام)"
        401 -> "BAD_CONFIGURATION (إعدادات مش مقبولة)"
        402 -> "BAD_SECRET (كود غلط)"
        else -> "كود $status"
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
            PairingTrace.add("الكود مش مطابق: ${String.format("%02x", hash[0])} != ${code.substring(0, 2)}")
            throw PairingException(
                PairingException.Kind.CODE,
                "الكود مش مطابق لللي على شاشة التلفزيون. اتأكد إنك بتقراه صح وجربه تاني."
            )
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

    private fun send(out: OutputStream, framed: ByteArray, label: String) {
        PairingTrace.hex("بعتنا $label", framed)
        out.write(framed)
        out.flush()
    }

    private fun readFrame(inp: InputStream): ByteArray? {
        var length = 0L
        var shift = 0
        while (shift <= 63) {
            val b = inp.read()
            if (b < 0) return null
            length = length or ((b and 0x7F).toLong() shl shift)
            if (b and 0x80 == 0) break
            shift += 7
        }
        if (length <= 0 || length > 1_000_000) return null
        val body = ByteArray(length.toInt())
        var read = 0
        while (read < body.size) {
            val n = inp.read(body, read, body.size - read)
            if (n < 0) return null
            read += n
        }
        return body
    }

    private fun translate(t: Throwable): PairingException = when (t) {
        is java.net.ConnectException, is java.net.NoRouteToHostException -> PairingException(
            PairingException.Kind.REFUSED,
            "مفيش حاجة بتسمع على $host:6467. اتأكد إن الـ IP صح وإن التلفزيون على نفس الشبكة، " +
                "وإن ريموت التلفزيون مفعّل في إعداداته."
        )
        is java.net.SocketTimeoutException -> PairingException(
            PairingException.Kind.TIMEOUT,
            "التلفزيون ماردش على $host:6467 في الوقت المتوقع. جرب تقرب من الراوتر."
        )
        is java.net.UnknownHostException -> PairingException(
            PairingException.Kind.REFUSED,
            "العنوان $host مش صالح. اكتب IP زي 192.168.1.23"
        )
        else -> PairingException(
            PairingException.Kind.OTHER,
            "فشل الاتصال بـ $host:6467 (${t.javaClass.simpleName}: ${t.message})"
        )
    }

    companion object {
        const val PORT = 6467
    }
}
