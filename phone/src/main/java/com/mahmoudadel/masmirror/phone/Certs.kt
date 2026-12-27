package com.mahmoudadel.masmirror.phone

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.math.BigInteger
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.CertificateException
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.interfaces.RSAPublicKey
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

/**
 * The pairing handshake needs a client certificate, and Android has no public API to mint
 * one, so the DER is assembled here by hand: a self-signed v3 certificate with
 * CN=masmirror and basicConstraints CA:true, signed with SHA256withRSA.
 *
 * The key pair and certificate are kept forever: the TV remembers the certificate it
 * paired with, so regenerating it would break the pairing.
 */
object Certs {
    private const val CLIENT_CN = "masmirror"
    private val PASSWORD = "masmirror".toCharArray()

    fun loadOrCreateKeyPair(dir: File): KeyPair {
        val privateFile = File(dir, "client-key.der")
        val publicFile = File(dir, "client-pub.der")
        if (privateFile.exists() && publicFile.exists()) {
            try {
                val factory = KeyFactory.getInstance("RSA")
                val private = factory.generatePrivate(PKCS8EncodedKeySpec(privateFile.readBytes()))
                val public = factory.generatePublic(X509EncodedKeySpec(publicFile.readBytes()))
                return KeyPair(public, private)
            } catch (_: Throwable) {
                // fall through and make a new pair
            }
        }
        val generator = KeyPairGenerator.getInstance("RSA")
        generator.initialize(2048, SecureRandom())
        val pair = generator.generateKeyPair()
        privateFile.writeBytes(pair.private.encoded)
        publicFile.writeBytes(pair.public.encoded)
        return pair
    }

    fun certificateFor(keyPair: KeyPair): X509Certificate {
        val factory = CertificateFactory.getInstance("X.509")
        return factory.generateCertificate(ByteArrayInputStream(buildSelfSigned(keyPair))) as X509Certificate
    }

    fun sslContext(
        keyPair: KeyPair,
        certificate: X509Certificate,
        pin: RSAPublicKey?,
        trustAnything: Boolean
    ): SSLContext {
        val store = KeyStore.getInstance("PKCS12")
        store.load(null, null)
        store.setKeyEntry("client", keyPair.private, PASSWORD, arrayOf(certificate))
        val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
        kmf.init(store, PASSWORD)
        val trust = PinnedTrust(pin, trustAnything)
        val context = SSLContext.getInstance("TLS")
        context.init(kmf.keyManagers, arrayOf<TrustManager>(trust), SecureRandom())
        return context
    }

    fun modulusBytes(publicKey: RSAPublicKey): ByteArray = minimal(publicKey.modulus)
    fun exponentBytes(publicKey: RSAPublicKey): ByteArray = minimal(publicKey.publicExponent)

    private fun minimal(value: BigInteger): ByteArray {
        val raw = value.toByteArray()
        var start = 0
        while (start < raw.size - 1 && raw[start] == 0.toByte()) start++
        return raw.copyOfRange(start, raw.size)
    }

    /** Accepts any server certificate, or only the one the TV had when it was paired. */
    private class PinnedTrust(
        private val pin: RSAPublicKey?,
        private val trustAnything: Boolean
    ) : X509TrustManager {
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit

        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
            if (trustAnything) return
            val cert = chain?.firstOrNull() ?: throw CertificateException("no server certificate")
            if (pin == null) return
            val public = cert.publicKey as? RSAPublicKey
                ?: throw CertificateException("TV certificate is not RSA")
            if (public.modulus != pin.modulus) {
                throw CertificateException("TV certificate changed, pair again")
            }
        }

        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }

    // region DER building

    private fun tlv(tag: Int, content: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(tag)
        val length = content.size
        if (length < 0x80) {
            out.write(length)
        } else {
            var value = length
            val bytes = ArrayList<Int>()
            while (value > 0) {
                bytes.add(0, value and 0xFF)
                value = value ushr 8
            }
            out.write(0x80 or bytes.size)
            for (b in bytes) out.write(b)
        }
        out.write(content)
        return out.toByteArray()
    }

    private fun seq(vararg parts: ByteArray): ByteArray {
        val body = ByteArrayOutputStream()
        for (part in parts) body.write(part)
        return tlv(0x30, body.toByteArray())
    }

    private fun oid(dotted: String): ByteArray {
        val parts = dotted.split('.').map { it.toLong() }
        val body = ByteArrayOutputStream()
        body.write((parts[0] * 40 + parts[1]).toInt())
        for (i in 2 until parts.size) {
            var value = parts[i]
            val stack = ArrayList<Int>()
            do {
                stack.add(0, (value and 0x7F).toInt())
                value = value shr 7
            } while (value > 0)
            for (j in stack.indices) {
                val b = stack[j] or if (j < stack.size - 1) 0x80 else 0
                body.write(b)
            }
        }
        return tlv(0x06, body.toByteArray())
    }

    private fun utcTime(millis: Long): String {
        val format = SimpleDateFormat("yyMMddHHmmss'Z'", Locale.US)
        format.timeZone = TimeZone.getTimeZone("UTC")
        return format.format(Date(millis))
    }

    private fun buildSelfSigned(keyPair: KeyPair): ByteArray {
        val algorithm = seq(oid("1.2.840.113549.1.1.11"), tlv(0x05, ByteArray(0)))
        val name = seq(tlv(0x31, seq(oid("2.5.4.3"), tlv(0x0C, CLIENT_CN.toByteArray(Charsets.UTF_8)))))
        val notBefore = tlv(0x17, utcTime(System.currentTimeMillis() - 24 * 3600_000L).toByteArray(Charsets.US_ASCII))
        val notAfter = tlv(0x17, utcTime(System.currentTimeMillis() + 20L * 365 * 24 * 3600_000L).toByteArray(Charsets.US_ASCII))
        val validity = seq(notBefore, notAfter)
        val publicKeyInfo = keyPair.public.encoded
        val serial = tlv(0x02, byteArrayOf(0x0A, 0x0B, 0x0C))
        val basicConstraints = seq(
            oid("2.5.29.19"),
            tlv(0x01, byteArrayOf(0xFF.toByte())),
            tlv(0x04, seq(tlv(0x01, byteArrayOf(0xFF.toByte()))))
        )
        val extensions = tlv(0xA3, seq(basicConstraints))
        val tbs = seq(
            tlv(0xA0, tlv(0x02, byteArrayOf(0x02))),
            serial,
            algorithm,
            name,
            validity,
            name,
            publicKeyInfo,
            extensions
        )
        val signature = Signature.getInstance("SHA256withRSA").run {
            initSign(keyPair.private)
            update(tbs)
            sign()
        }
        return seq(tbs, algorithm, tlv(0x03, byteArrayOf(0x00) + signature))
    }

    // endregion
}
