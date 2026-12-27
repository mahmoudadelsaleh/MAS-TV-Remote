package com.mahmoudadel.masmirror.phone

import android.content.Context
import android.util.Base64
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.math.BigInteger
import java.net.InetSocketAddress
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.security.interfaces.RSAPublicKey
import java.util.Date
import java.util.concurrent.Executors
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager
import kotlin.concurrent.thread

/** ترميز/فك protobuf يدوياً (يكفي لرسائل Android TV Remote v2). */
object Pb {
    class Field(val num: Int, val wire: Int, val long: Long, val bytes: ByteArray?)

    fun varint(v0: Long): ByteArray {
        var v = v0
        val o = ByteArrayOutputStream()
        while (true) {
            if ((v and 0x7FL.inv()) == 0L) { o.write(v.toInt()); break }
            o.write(((v and 0x7F) or 0x80).toInt())
            v = v ushr 7
        }
        return o.toByteArray()
    }

    private fun tag(field: Int, wire: Int) = varint(((field shl 3) or wire).toLong())
    fun int(field: Int, v: Long): ByteArray = tag(field, 0) + varint(v)
    fun bytes(field: Int, b: ByteArray): ByteArray = tag(field, 2) + varint(b.size.toLong()) + b
    fun str(field: Int, s: String): ByteArray = bytes(field, s.toByteArray(Charsets.UTF_8))
    fun frame(msg: ByteArray): ByteArray = varint(msg.size.toLong()) + msg

    fun parse(b: ByteArray): List<Field> {
        val out = ArrayList<Field>()
        var i = 0
        while (i < b.size) {
            var shift = 0
            var tag = 0L
            while (i < b.size) {
                val x = b[i++].toInt() and 0xFF
                tag = tag or ((x and 0x7F).toLong() shl shift)
                if (x < 0x80) break
                shift += 7
            }
            val num = (tag ushr 3).toInt()
            val wire = (tag and 7L).toInt()
            when (wire) {
                0 -> {
                    var v = 0L
                    shift = 0
                    while (i < b.size) {
                        val x = b[i++].toInt() and 0xFF
                        v = v or ((x and 0x7F).toLong() shl shift)
                        if (x < 0x80) break
                        shift += 7
                    }
                    out.add(Field(num, 0, v, null))
                }
                2 -> {
                    var len = 0
                    shift = 0
                    while (i < b.size) {
                        val x = b[i++].toInt() and 0xFF
                        len = len or ((x and 0x7F) shl shift)
                        if (x < 0x80) break
                        shift += 7
                    }
                    val end = minOf(i + len, b.size)
                    out.add(Field(num, 2, 0, b.copyOfRange(i, end)))
                    i = end
                }
                1 -> i += 8
                5 -> i += 4
                else -> return out
            }
        }
        return out
    }

    fun readFrame(ins: InputStream): ByteArray? {
        var len = 0
        var shift = 0
        while (true) {
            val x = ins.read()
            if (x < 0) return null
            len = len or ((x and 0x7F) shl shift)
            if (x < 0x80) break
            shift += 7
        }
        val buf = ByteArray(len)
        var got = 0
        while (got < len) {
            val n = ins.read(buf, got, len - got)
            if (n < 0) return null
            got += n
        }
        return buf
    }
}

/** هوية العميل (مفتاح وشهادة موقّعة ذاتياً) تُحفظ بعد أول إنشاء كي يبقى الإقران صالحاً. */
object AtvIdentity {
    val PWD = "satlive".toCharArray()

    fun load(ctx: Context): KeyStore {
        val p = ctx.getSharedPreferences("atv", Context.MODE_PRIVATE)
        val ks = KeyStore.getInstance("PKCS12")
        val stored = p.getString("p12", null)
        if (stored != null) {
            try {
                ks.load(ByteArrayInputStream(Base64.decode(stored, Base64.NO_WRAP)), PWD)
                return ks
            } catch (e: Exception) { }
        }
        val ks2 = KeyStore.getInstance("PKCS12")
        ks2.load(null, null)
        val kpg = KeyPairGenerator.getInstance("RSA")
        kpg.initialize(2048)
        val kp = kpg.generateKeyPair()
        val name = X500Name("CN=SatLiveMas")
        val now = Date()
        val builder = JcaX509v3CertificateBuilder(
            name, BigInteger.valueOf(System.currentTimeMillis()), now,
            Date(now.time + 20L * 365 * 24 * 3600 * 1000), name, kp.public
        )
        val signer = JcaContentSignerBuilder("SHA256withRSA").build(kp.private)
        val cert = JcaX509CertificateConverter().getCertificate(builder.build(signer))
        ks2.setKeyEntry("atv", kp.private, PWD, arrayOf(cert))
        val bo = ByteArrayOutputStream()
        ks2.store(bo, PWD)
        p.edit().putString("p12", Base64.encodeToString(bo.toByteArray(), Base64.NO_WRAP)).apply()
        return ks2
    }
}

/**
 * عميل بروتوكول Android TV Remote v2 (منفذ 6467 للإقران و6466 للتحكم).
 * مكتوب من معرفة بالبروتوكول وغير مجرّب على جهاز حقيقي.
 */
class AtvClient(private val ctx: Context) {
    class PairSession(val sock: SSLSocket, val serverKey: RSAPublicKey)

    private val sender = Executors.newSingleThreadExecutor()
    private val lock = Any()
    @Volatile private var out: OutputStream? = null
    @Volatile private var sock: SSLSocket? = null
    @Volatile var ready = false
        private set
    @Volatile var state = "غير متصل"
        private set
    @Volatile var onState: ((String) -> Unit)? = null

    private fun setState(s: String) {
        state = s
        PairingTrace.add("الريموت: $s")
        onState?.invoke(s)
    }

    private fun factory(): SSLSocketFactory {
        val ks = AtvIdentity.load(ctx)
        val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
        kmf.init(ks, AtvIdentity.PWD)
        // شهادة التلفاز موقّعة ذاتياً؛ نقبلها لهذا الاتصال المحلي فقط، والإقران نفسه يربط الكود بمفاتيح الطرفين.
        val tm = arrayOf<TrustManager>(object : X509TrustManager {
            override fun checkClientTrusted(c: Array<X509Certificate>?, a: String?) {}
            override fun checkServerTrusted(c: Array<X509Certificate>?, a: String?) {}
            override fun getAcceptedIssuers(): Array<X509Certificate> = arrayOf()
        })
        val sc = SSLContext.getInstance("TLS")
        sc.init(kmf.keyManagers, tm, SecureRandom())
        return sc.socketFactory
    }

    private fun openSocket(host: String, port: Int): SSLSocket {
        val s = factory().createSocket() as SSLSocket
        s.connect(InetSocketAddress(host, port), 6000)
        s.soTimeout = 20000
        s.startHandshake()
        PairingTrace.add(
            "TLS تمام على المنفذ $port: ${s.session.protocol} · ${s.session.cipherSuite} · شهادة التلفزيون: " +
                ((s.session.peerCertificates.firstOrNull() as? X509Certificate)?.subjectDN?.name ?: "غير معروفة")
        )
        return s
    }

    private fun unsigned(b: BigInteger): ByteArray {
        val a = b.toByteArray()
        return if (a.size > 1 && a[0].toInt() == 0) a.copyOfRange(1, a.size) else a
    }

    // ───── الإقران ─────

    /** المرحلة الأولى: بعدها يعرض التلفاز كوداً من 6 خانات (0-9 وA-F). */
    fun startPairing(host: String): PairSession {
        val s = openSocket(host, 6467)
        val ins = s.inputStream
        val os = s.outputStream
        val serverKey = (s.session.peerCertificates[0] as X509Certificate).publicKey as RSAPublicKey
        fun send(inner: ByteArray) {
            val frame = Pb.frame(Pb.int(1, 2) + Pb.int(2, 200) + inner)
            PairingTrace.hex("بعتنا", frame)
            os.write(frame)
            os.flush()
        }
        fun expect(field: Int) {
            while (true) {
                val f = Pb.readFrame(ins) ?: throw IOException("أغلق التلفاز الاتصال")
                PairingTrace.hex("رد التلفزيون", f)
                val fs = Pb.parse(f)
                val st = fs.firstOrNull { it.num == 2 }?.long ?: 200L
                PairingTrace.add("status=$st، منتظرين الحقل $field")
                if (st != 200L) throw IOException("التلفزيون رفض الربط (حالة $st)")
                if (fs.any { it.num == field }) return
            }
        }
        send(Pb.bytes(10, Pb.str(1, "atvremote") + Pb.str(2, "SatLiveMas")))
        expect(11)
        send(Pb.bytes(20, Pb.bytes(1, Pb.int(1, 3) + Pb.int(2, 6)) + Pb.int(3, 1)))
        expect(20)
        send(Pb.bytes(30, Pb.bytes(1, Pb.int(1, 3) + Pb.int(2, 6)) + Pb.int(2, 1)))
        expect(31)
        return PairSession(s, serverKey)
    }

    /** المرحلة الثانية: إرسال الكود الظاهر على التلفاز. */
    fun finishPairing(sess: PairSession, code: String): Boolean {
        return try {
            val c = code.trim().uppercase()
            if (c.length != 6 || !c.all { it in '0'..'9' || it in 'A'..'F' }) return false
            val codeBytes = ByteArray(3) { c.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
            val clientKey = (AtvIdentity.load(ctx).getCertificate("atv") as X509Certificate).publicKey as RSAPublicKey
            val md = MessageDigest.getInstance("SHA-256")
            md.update(unsigned(clientKey.modulus))
            md.update(unsigned(clientKey.publicExponent))
            md.update(unsigned(sess.serverKey.modulus))
            md.update(unsigned(sess.serverKey.publicExponent))
            md.update(codeBytes, 1, 2)
            val hash = md.digest()
            if (hash[0] != codeBytes[0]) {
                PairingTrace.add("الكود مش مطابق: ${String.format("%02x", hash[0])} != ${String.format("%02x", codeBytes[0])}")
                return false
            }
            val os = sess.sock.outputStream
            val ins = sess.sock.inputStream
            val frame = Pb.frame(Pb.int(1, 2) + Pb.int(2, 200) + Pb.bytes(40, Pb.bytes(1, hash)))
            PairingTrace.hex("بعتنا الكود المشفر", frame)
            os.write(frame)
            os.flush()
            var ok = false
            while (true) {
                val f = Pb.readFrame(ins) ?: break
                PairingTrace.hex("رد التلفزيون بعد الكود", f)
                val fs = Pb.parse(f)
                if (fs.any { it.num == 41 }) { ok = true; break }
                val st = fs.firstOrNull { it.num == 2 }?.long ?: 200L
                if (st != 200L) break
            }
            try { sess.sock.close() } catch (e: Exception) { }
            PairingTrace.add(if (ok) "الربط نجح" else "التلفزيون مأكدش الربط")
            ok
        } catch (e: Exception) {
            false
        }
    }

    // ───── التحكم ─────

    private fun configureMsg(): ByteArray = Pb.bytes(
        1, Pb.int(1, 622) + Pb.bytes(
            2, Pb.str(1, "SatLiveMas") + Pb.str(2, "MAS") + Pb.int(3, 1) + Pb.str(4, "1") +
                Pb.str(5, "com.mas.satlive") + Pb.str(6, "1.0")
        )
    )

    fun connect(host: String) {
        close()
        thread(name = "atv-remote") {
            try {
                setState("جارٍ الاتصال بـ $host …")
                val s = openSocket(host, 6466)
                s.soTimeout = 0
                sock = s
                out = s.outputStream
                setState("متصل، جارٍ التهيئة…")
                val ins = s.inputStream
                while (true) {
                    val f = Pb.readFrame(ins) ?: break
                    for (fl in Pb.parse(f)) {
                        when (fl.num) {
                            1 -> send(configureMsg())
                            2 -> { send(Pb.bytes(2, Pb.int(1, 622))); ready = true; setState("جاهز") }
                            8 -> {
                                val v = Pb.parse(fl.bytes ?: ByteArray(0)).firstOrNull { it.num == 1 }?.long ?: 0L
                                send(Pb.bytes(9, Pb.int(1, v)))
                            }
                            3 -> setState("رفض التلفاز (قد تحتاج لإقران جديد)")
                        }
                    }
                }
                setState("انقطع الاتصال")
            } catch (e: Exception) {
                setState("تعذّر الاتصال: ${e.javaClass.simpleName} ${e.message ?: ""}")
            } finally {
                ready = false
                out = null
            }
        }
    }

    fun close() {
        ready = false
        try { sock?.close() } catch (e: Exception) { }
        sock = null
        out = null
    }

    private fun send(msg: ByteArray) {
        synchronized(lock) {
            val o = out ?: throw IOException("غير متصل")
            o.write(Pb.frame(msg))
            o.flush()
        }
    }

    /** dir: 3 ضغطة قصيرة، 1 بدء الضغط، 2 إنهاء الضغط. */
    fun key(code: Int, dir: Int = 3) {
        sender.execute {
            try {
                send(Pb.bytes(10, Pb.int(1, code.toLong()) + Pb.int(2, dir.toLong())))
            } catch (e: Exception) {
                setState("فشل الإرسال: ${e.javaClass.simpleName}")
            }
        }
    }

    fun openLink(link: String) {
        sender.execute {
            try { send(Pb.bytes(90, Pb.str(1, link))) } catch (e: Exception) { setState("فشل الإرسال") }
        }
    }
}

object AtvHub {
    @Volatile private var c: AtvClient? = null

    /** Why the last creation attempt failed, so the UI can say it instead of "not ready". */
    @Volatile
    var lastError: String? = null
        private set

    fun get(ctx: Context): AtvClient {
        c?.let { return it }
        synchronized(this) {
            c?.let { return it }
            return try {
                AtvClient(ctx.applicationContext).also {
                    c = it
                    lastError = null
                }
            } catch (t: Throwable) {
                lastError = "${t.javaClass.simpleName}: ${t.message ?: "بدون تفاصيل"}"
                throw t
            }
        }
    }
}
