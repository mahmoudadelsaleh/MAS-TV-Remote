package com.mahmoudadel.masmirror.phone

import com.mahmoudadel.masmirror.R
import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognizerIntent
import android.text.InputType
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import org.json.JSONObject
import java.io.File

/**
 * The phone side: pair once, then control the TV, watch its screen and update its app.
 * Every label is Arabic; protocol terms stay in Latin script.
 */
class MainActivity : Activity(), StreamClient.Listener {

    private lateinit var prefs: Prefs
    private lateinit var status: TextView
    private lateinit var netLine: TextView
    private lateinit var stats: TextView
    private lateinit var hostField: EditText
    private lateinit var surfaceView: SurfaceView
    private lateinit var imageView: ImageView
    private lateinit var fastLine: TextView
    private lateinit var audioLine: TextView
    private var mjpeg: MjpegClient? = null
    private var audio: AudioLink? = null
    private var mic: MicLoop? = null

    /** Always the one singleton from AtvHub; created on first use, never a field that can be unset. */
    private val atv: AtvClient
        get() = AtvHub.get(this)
    private var stream: StreamClient? = null

    private val main = Handler(Looper.getMainLooper())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        StepLog.add(this, "MainActivity.onCreate enter")
        // The very first frame is a plain static screen. No storage, no crypto, no
        // network, no dialog: anything that can throw runs after this frame is up.
        setContentView(welcome())
        StepLog.add(this, "first frame set")
        main.post { startRealUi() }
    }

    private fun welcome(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(Color.parseColor("#0A0E14"))
            setPadding(dp(24), dp(24), dp(24), dp(24))
        }
        root.addView(TextView(this).apply {
            text = "Mas Mirror"
            textSize = 26f
            setTextColor(0xFFEEF3F9.toInt())
            gravity = Gravity.CENTER
        })
        root.addView(TextView(this).apply {
            text = "جاري التحضير ..."
            textSize = 13f
            setTextColor(Color.parseColor("#93A1B5"))
            gravity = Gravity.CENTER
            setPadding(0, dp(10), 0, 0)
        })
        return root
    }

    /** Everything else, after the first frame, and never allowed to kill the app. */
    private fun startRealUi() {
        try {
            StepLog.add(this, "startRealUi")
            prefs = Prefs(this)
            StepLog.add(this, "prefs ok")
            setContentView(buildUi())
            StepLog.add(this, "ui built")
            hostField.setText(prefs.host)
            setStatus(if (prefs.paired) "مربوط مع ${prefs.tvName.ifBlank { "التلفزيون" }}" else "مش مربوط لسه")
            main.post { showLastCrash() }
        } catch (t: Throwable) {
            showTrace(t)
        }
    }

    private fun showTrace(t: Throwable) {
        val trace = android.util.Log.getStackTraceString(t)
        try { CrashLog.write(this, trace) } catch (_: Throwable) {}
        try {
            setContentView(TextView(this).apply {
                text = "حصلت مشكلة والتطبيق مش قادر يكمل:\n\n$trace"
                textSize = 11f
                setTextColor(0xFFEEF3F9.toInt())
                setBackgroundColor(Color.parseColor("#0A0E14"))
                setPadding(dp(16), dp(16), dp(16), dp(16))
                setTextIsSelectable(true)
            })
        } catch (_: Throwable) {
        }
    }

    // region UI

    private fun buildUi(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(12), dp(12), dp(24))
            setBackgroundColor(Color.parseColor("#0A0E14"))
        }

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(8))
        }
        header.addView(TextView(this).apply {
            text = "M"
            textSize = 20f
            gravity = Gravity.CENTER
            setTextColor(0xFF06111F.toInt())
            background = surface(0xFF4DA3FF.toInt(), 12, 0xFF4DA3FF.toInt())
            layoutParams = LinearLayout.LayoutParams(dp(42), dp(42))
        })
        val titles = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), 0, 0, 0)
        }
        titles.addView(label("Mas Mirror", 24f, 0xFFEEF3F9.toInt()))
        titles.addView(label("بث شاشة التلفزيون وتحكم كامل · نفس الشبكة", 12f, 0xFF93A1B5.toInt()))
        header.addView(titles, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        root.addView(header)
        status = label("", 13f, 0xFF93A1B5.toInt())
        root.addView(status)
        netLine = label("", 11f, 0xFF6E7C90.toInt())
        root.addView(netLine)

        // بحث / إقران / اتصال, the same three actions as his SatLive remote screen
        val hostRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        hostField = EditText(this).apply {
            hint = "IP التلفزيون (192.168.1.222)"
            inputType = InputType.TYPE_CLASS_TEXT
            setTextColor(0xFFEEF3F9.toInt())
            setHintTextColor(Color.parseColor("#6E7C90"))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.6f)
        }
        hostRow.addView(hostField)
        hostRow.addView(button("بحث") { showFinder() })
        hostRow.addView(button("إقران") { startPairing() })
        hostRow.addView(button("اتصال") { connectRemote() })
        root.addView(hostRow)

        val box = AspectBox(this).apply {
            setBackgroundColor(Color.BLACK)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        surfaceView = SurfaceView(this)
        box.addView(surfaceView, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        // Fast mode draws decoded JPEG frames here instead of through a decoder surface.
        imageView = ImageView(this).apply {
            visibility = View.GONE
            scaleType = ImageView.ScaleType.FIT_CENTER
            setBackgroundColor(Color.BLACK)
        }
        box.addView(imageView, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        root.addView(box)

        stats = label("مفيش بث", 12f, Color.parseColor("#4DA3FF"))
        root.addView(stats)

        root.addView(buttonRow("افتح تطبيق التلفزيون" to { launchTvApp() }, "ابدأ البث" to { startStream() }, "إيقاف" to { stopStream() }))
        root.addView(buttonRow("تلقائي" to { setAuto(true) }, "1080p" to { setQuality(Quality.P1080) }, "720p" to { setQuality(Quality.P720) }, "480p" to { setQuality(Quality.P480) }))

        // The second path: a picture without pairing at all. Slower and heavier on the TV,
        // but it needs nothing from the remote protocol, so it also tells us where a
        // problem is: if this shows a picture, the network and the TV app are fine.
        root.addView(label("وضع سريع (MJPEG)", 16f, 0xFFEEF3F9.toInt()))
        fastLine = label("مش شغال", 11f, Color.parseColor("#93A1B5"))
        root.addView(fastLine)
        audioLine = label("الصوت: لسه", 11f, Color.parseColor("#93A1B5"))
        root.addView(audioLine)
        root.addView(buttonRow("شغّل الوضع السريع" to { startFast() }, "إيقاف" to { stopFast() }, "PIN جديد" to { rotateFastPin() }))
        root.addView(buttonRow("صوت من ميكروفون الموبايل" to { toggleMic() }))
        root.addView(buttonRow("حول التطبيق" to { showAbout() }))
        root.addView(label(
            "الوضع السريع مش محتاج ربط: بيقرا صورة الشاشة من تطبيق التلفزيون على المنفذ 47812. " +
                "الـ PIN مجرد رمز للجلسة مش حماية حقيقية، وأي حد على نفس الشبكة يقدر يقراه. " +
                "محتاج تطبيق التلفزيون يكون مفتوح، ومحتاج توافق على نافذة التصوير على التلفزيون مرة كل جلسة.",
            11f,
            Color.parseColor("#6E7C90")
        ))

        val grid = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        grid.addView(row(listOf("" to {}, "▲" to { key(Keys.DPAD_UP) }, "" to {})))
        grid.addView(row(listOf("◀" to { key(Keys.DPAD_LEFT) }, "OK" to { key(Keys.DPAD_CENTER) }, "▶" to { key(Keys.DPAD_RIGHT) })))
        grid.addView(row(listOf("" to {}, "▼" to { key(Keys.DPAD_DOWN) }, "" to {})))
        root.addView(grid)

        root.addView(buttonRow("رجوع" to { key(Keys.BACK) }, "الرئيسية" to { key(Keys.HOME) }, "قائمة" to { key(Keys.MENU) }))
        root.addView(buttonRow("INPUT" to { key(Keys.TV_INPUT) }, "إعدادات" to { key(Keys.SETTINGS) }, "بحث" to { key(Keys.SEARCH) }))
        root.addView(buttonRow("VOL-" to { key(Keys.VOLUME_DOWN) }, "MUTE" to { key(Keys.VOLUME_MUTE) }, "VOL+" to { key(Keys.VOLUME_UP) }))
        root.addView(buttonRow("CH-" to { key(Keys.CHANNEL_DOWN) }, "CH+" to { key(Keys.CHANNEL_UP) }, "TV" to { key(Keys.TV) }))
        root.addView(buttonRow("دليل" to { key(Keys.GUIDE) }, "⏪" to { key(Keys.MEDIA_REWIND) }, "⏯" to { key(Keys.MEDIA_PLAY_PAUSE) }, "⏩" to { key(Keys.MEDIA_FAST_FORWARD) }))
        root.addView(buttonRow("⏮" to { key(Keys.MEDIA_PREVIOUS) }, "⏭" to { key(Keys.MEDIA_NEXT) }, "⏹" to { key(Keys.MEDIA_STOP) }, "تشغيل/إطفاء" to { key(Keys.POWER) }))
        root.addView(buttonRow("يوتيوب" to { atv.openLink("https://www.youtube.com/tv") }, "نتفليكس" to { atv.openLink("https://www.netflix.com/tv") }))
        root.addView(buttonRow("🎙 اتكلم" to { pushToTalk() }, "تحديث تطبيق التلفزيون" to {
            startActivity(Intent(this, UpdateActivity::class.java))
        }))
        root.addView(buttonRow("إعدادات التلفزيون" to { tvSettings() }, "تفاصيل الربط" to { showPairingTrace() }, "سجل الأعطال" to { fetchTvCrashLog() }))

        root.addView(label(
            "ملاحظات: الشاشات المحمية بـ DRM تطلع سوداء، ولازم تقبل نافذة التصوير على التلفزيون مرة كل جلسة.",
            11f,
            Color.parseColor("#6E7C90")
        ))

        return ScrollView(this).apply { addView(root) }
    }

    private fun buttonRow(vararg items: Pair<String, () -> Unit>): View {
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        for ((text, action) in items) row.addView(button(text, action))
        return row
    }

    private fun row(items: List<Pair<String, () -> Unit>>): View {
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        for ((text, action) in items) {
            if (text.isEmpty()) {
                row.addView(View(this), LinearLayout.LayoutParams(0, dp(52), 1f))
            } else {
                row.addView(button(text, action))
            }
        }
        return row
    }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), resources.displayMetrics).toInt()

    private fun showAbout() {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(20), dp(16), dp(20), dp(16))
        }
        val avatar = ImageView(this)
        Avatar.circular(this, R.drawable.mas_about, dp(92))?.let { avatar.setImageBitmap(it) }
        box.addView(avatar, LinearLayout.LayoutParams(dp(92), dp(92)))
        box.addView(label("محمود عادل", 18f, 0xFFEEF3F9.toInt()))
        box.addView(label("Mahmoud Adel", 12f, Color.parseColor("#93A1B5")))
        box.addView(label("Mas Mirror — الإصدار " + versionName(), 13f, Color.parseColor("#4DA3FF")))
        box.addView(label("بث شاشة التلفزيون على الموبايل مع تحكم كامل من الموبايل.", 12f, Color.parseColor("#93A1B5")))
        box.addView(label("كود الجهاز: " + DeviceCode.of(this), 12f, Color.parseColor("#6E7C90")))
        AlertDialog.Builder(this)
            .setTitle("حول التطبيق")
            .setView(box)
            .setPositiveButton("قفل", null)
            .show()
    }

    private fun versionName(): String = try {
        packageManager.getPackageInfo(packageName, 0).versionName ?: "?"
    } catch (t: Throwable) {
        "?"
    }

    private fun label(text: String, size: Float, color: Int): TextView = TextView(this).apply {
        this.text = text
        textSize = size
        setTextColor(color)
        setPadding(0, dp(4), 0, dp(4))
    }

    private fun button(text: String, action: () -> Unit): Button = Button(this).apply {
        this.text = text
        textSize = 12f
        setTextColor(0xFFEEF3F9.toInt())
        isAllCaps = false
        stateListAnimator = null
        background = surface(0xFF131A24.toInt(), 14, 0xFF24303F.toInt())
        setOnClickListener { action() }
        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        minWidth = 0
        minimumWidth = 0
        setPadding(dp(4), dp(11), dp(4), dp(11))
    }

    private fun surface(fill: Int, radiusDp: Int, stroke: Int): android.graphics.drawable.GradientDrawable =
        android.graphics.drawable.GradientDrawable().apply {
            shape = android.graphics.drawable.GradientDrawable.RECTANGLE
            cornerRadius = dp(radiusDp).toFloat()
            setColor(fill)
            setStroke(dp(1).coerceAtLeast(1), stroke)
        }

    private fun setStatus(text: String) {
        main.post { status.text = text }
    }

    /** The step-by-step pairing log with the TV's raw answers, in hex. */
    private fun showPairingTrace() {
        val text = PairingTrace.text().ifBlank { "لسه مفيش محاولة ربط في الجلسة دي." }
        AlertDialog.Builder(this)
            .setTitle("تفاصيل الربط")
            .setMessage(text.take(8000))
            .setPositiveButton("تمام", null)
            .setNeutralButton("انسخ") { _, _ ->
                val clipboard = getSystemService(android.content.ClipboardManager::class.java)
                clipboard?.setPrimaryClip(android.content.ClipData.newPlainText("pairing", text))
                Toast.makeText(this, "اتنسخ", Toast.LENGTH_SHORT).show()
            }
            .show()
    }

    private fun showLastCrash() {
        val crash = CrashLog.read(this)
        val steps = StepLog.read(this)
        if (crash == null && steps.isBlank()) return
        val body = buildString {
            if (crash != null) append("آخر عطل:\n").append(crash.take(2500)).append("\n\n")
            append("آخر خطوات:\n").append(steps.takeLast(1500))
        }
        AlertDialog.Builder(this)
            .setTitle("تقرير آخر تشغيل")
            .setMessage(body)
            .setPositiveButton("امسح") { _, _ ->
                CrashLog.clear(this)
                StepLog.clear(this)
            }
            .setNegativeButton("سيبها", null)
            .show()
    }

    private fun fetchTvCrashLog() {
        val host = prefs.host.ifBlank { hostField.text.toString().trim() }
        if (host.isEmpty()) {
            setStatus("اكتب IP التلفزيون")
            return
        }
        Thread {
            val text = try {
                java.net.Socket().use { socket ->
                    socket.connect(java.net.InetSocketAddress(host, Wire.CONTROL_PORT), 5000)
                    socket.soTimeout = 5000
                    val out = socket.getOutputStream()
                    out.write(Wire.C_CRASH_LOG)
                    out.write(byteArrayOf(0, 0, 0, 0))
                    out.flush()
                    val input = socket.getInputStream()
                    val type = input.read()
                    val header = ByteArray(4)
                    var read = 0
                    while (read < 4) {
                        val n = input.read(header, read, 4 - read)
                        if (n < 0) break
                        read += n
                    }
                    if (type < 0) "none" else {
                        val length = ((header[0].toInt() and 0xFF) shl 24) or ((header[1].toInt() and 0xFF) shl 16) or
                            ((header[2].toInt() and 0xFF) shl 8) or (header[3].toInt() and 0xFF)
                        val body = ByteArray(length.coerceAtLeast(0))
                        var got = 0
                        while (got < body.size) {
                            val n = input.read(body, got, body.size - got)
                            if (n < 0) break
                            got += n
                        }
                        String(body, Charsets.UTF_8)
                    }
                }
            } catch (t: java.net.SocketTimeoutException) {
                "تطبيق التلفزيون مش شغال (مفيش رد على 47811). افتحه من زر افتح تطبيق التلفزيون الأول."
            } catch (t: java.net.ConnectException) {
                "تطبيق التلفزيون مش شغال (المنفذ 47811 مقفول). افتحه من زر افتح تطبيق التلفزيون الأول."
            } catch (t: Throwable) {
                "مش قادر أجيب السجل: ${t.message}"
            }
            main.post {
                AlertDialog.Builder(this)
                    .setTitle("سجل أعطال التلفزيون")
                    .setMessage(text.take(4000))
                    .setPositiveButton("تمام", null)
                    .show()
            }
        }.start()
    }

    // endregion

    // region pairing

    private fun atvOrNull(): AtvClient? = try {
        atv
    } catch (t: Throwable) {
        val reason = AtvHub.lastError ?: "${t.javaClass.simpleName}: ${t.message}"
        setStatus("تعذر تجهيز الريموت: $reason")
        main.post { showPairingTrace() }
        null
    }

    /** Shows the phone's own address next to the TV's and says when they cannot meet. */
    private fun refreshNet() {
        val local = NetCheck.local()
        val tv = hostField.text.toString().trim().ifBlank { prefs.host }
        val phone = local.address ?: "مش على واي فاي"
        val same = if (local.address != null && tv.isNotBlank()) {
            if (NetCheck.sameSubnet(local.address, tv)) "نفس الشبكة" else "شبكة مختلفة"
        } else {
            "غير معروف"
        }
        netLine.text = "الموبايل: $phone · التلفزيون: ${tv.ifBlank { "?" }} · $same"
    }

    private fun requireLan(tvHost: String): Boolean {
        val local = NetCheck.local()
        if (!local.onLan || local.address == null) {
            setStatus("انت مش على نفس شبكة التلفزيون — وصّل الواي فاي الأول")
            return false
        }
        if (tvHost.isNotBlank() && !NetCheck.sameSubnet(local.address, tvHost)) {
            setStatus(
                "الموبايل على ${NetCheck.subnet(local.address)}.x والتلفزيون على " +
                    "${NetCheck.subnet(tvHost)}.x — لازم يكونوا على نفس الراوتر"
            )
            return false
        }
        return true
    }

    private fun startPairing() {
        val host = hostField.text.toString().trim()
        if (host.isEmpty()) {
            Toast.makeText(this, "اكتب IP التلفزيون الأول", Toast.LENGTH_SHORT).show()
            return
        }
        val client = atvOrNull() ?: return
        if (!requireLan(host)) return
        PairingTrace.clear()
        setStatus("بنتصل بـ $host عشان التلفزيون يعرض الكود ...")
        Thread {
            try {
                val session = client.startPairing(host)
                prefs.host = host
                main.post { askForCode(host, session) }
            } catch (t: Throwable) {
                setStatus("فشل بدء الربط: ${t.javaClass.simpleName} ${t.message ?: ""}")
                main.post { showPairingTrace() }
            }
        }.start()
    }

    /** The TV shows the code only after the pairing request, so it is asked for in a second step. */
    private fun askForCode(host: String, session: AtvClient.PairSession) {
        val client = atvOrNull() ?: return
        val input = EditText(this).apply {
            hint = "الكود اللي على شاشة التلفزيون"
            inputType = InputType.TYPE_CLASS_TEXT
        }
        AlertDialog.Builder(this)
            .setTitle("الكود من شاشة التلفزيون")
            .setMessage("بص على شاشة التلفزيون: هيظهر كود ٦ خانات (٠-٩ و A-F). اكتبه هنا بسرعة، الاتصال مفتوح دلوقتي.")
            .setView(input)
            .setPositiveButton("ربط") { _, _ ->
                val code = input.text.toString().trim()
                Thread {
                    val ok = client.finishPairing(session, code)
                    if (ok) {
                        prefs.paired = true
                        setStatus("تم الربط مع $host")
                        client.connect(host)
                    } else {
                        setStatus("الكود مش مطابق أو التلفزيون رفض. جرب تاني واقرأ الكود من الشاشة.")
                        main.post { showPairingTrace() }
                    }
                }.start()
            }
            .setNegativeButton("إلغاء") { _, _ ->
                try { session.sock.close() } catch (_: Throwable) {}
                setStatus("ألغينا الربط")
            }
            .show()
    }

    private fun connectRemote() {
        if (!prefs.paired || prefs.host.isBlank()) {
            setStatus("محتاج تربط مع التلفزيون الأول")
            return
        }
        val client = atvOrNull() ?: return
        if (!requireLan(prefs.host)) return
        client.connect(prefs.host)
    }

    /**
     * Three ways to find the TV, because a router that blocks multicast is normal:
     * mDNS, a /24 sweep of the pairing and remote ports, and typing the IP by hand.
     * Results appear as they are found and the sweep can be stopped.
     */
    private fun showFinder() {
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val status = TextView(this).apply {
            text = "بندور على التلفزيون في الشبكة ..."
            textSize = 12f
            setTextColor(Color.parseColor("#93A1B5"))
            setPadding(0, dp(8), 0, dp(8))
        }
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(8))
            addView(status)
            addView(ScrollView(this@MainActivity).apply { addView(list) })
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle("اختار التلفزيون")
            .setView(container)
            .setNegativeButton("إيقاف", null)
            .create()
        val finder = TvFinder(this)
        val seen = HashSet<String>()
        finder.start(object : TvFinder.Listener {
            override fun onFound(device: TvFinder.Found) {
                if (!seen.add(device.host)) return
                val row = TextView(this@MainActivity).apply {
                    text = "${device.host}   ·   ${device.method}"
                    textSize = 16f
                    setTextColor(Color.parseColor("#4DA3FF"))
                    setPadding(0, dp(12), 0, dp(12))
                    setOnClickListener {
                        hostField.setText(device.host)
                        prefs.host = device.host
                        setStatus("اخترنا ${device.host}")
                        finder.stop()
                        dialog.dismiss()
                    }
                }
                list.addView(row)
            }

            override fun onProgress(done: Int, total: Int) {
                status.text = "بندور ... $done من $total"
            }

            override fun onFinished() {
                status.text = if (seen.isEmpty()) {
                    "مالقينا حاجة. اكتب IP التلفزيون بنفسك من إعداداته."
                } else {
                    "خلصنا البحث. دوس على التلفزيون اللي عايزه."
                }
            }
        })
        dialog.setOnDismissListener { finder.stop() }
        dialog.show()
    }

    // endregion

    // region remote commands

    private fun key(code: Int) {
        if (!atv.ready) {
            setStatus("الريموت مش متصل")
            return
        }
        atv.key(code)
    }

    private fun launchTvApp() {
        if (!atv.ready) {
            setStatus("الريموت مش متصل")
            return
        }
        atv.openLink(Wire.APP_LINK_START)
        setStatus("بعتنا أمر فتح تطبيق التلفزيون")
    }

    private fun tvSettings() {
        if (!atv.ready) {
            setStatus("الريموت مش متصل")
            return
        }
        AlertDialog.Builder(this)
            .setTitle("إعدادات التلفزيون")
            .setItems(arrayOf("السماح بالرسم فوق التطبيقات", "السماح بتثبيت التطبيقات", "صفحة التطبيق")) { _, which ->
                val screen = when (which) {
                    0 -> "overlay"
                    1 -> "install"
                    else -> "appinfo"
                }
                atv.openLink(Wire.settingsLink(screen))
                setStatus("فتحنا إعدادات $screen على التلفزيون")
            }
            .show()
    }

    // endregion

    // region fast mode (MJPEG)

    /**
     * Asks the TV app over the control port to start the fast mode, waits for it to come
     * up (the TV shows the system capture dialog first), then reads the stream here.
     */
    private fun startFast() {
        val host = prefs.host.ifBlank { hostField.text.toString().trim() }
        if (host.isEmpty()) {
            setStatus("اكتب IP التلفزيون")
            return
        }
        if (!requireLan(host)) return
        stopStream()
        stopFast()
        fastLine.text = "بنسأل التلفزيون عن الوضع السريع ..."
        Thread {
            val first = try {
                ControlLink.request(host, Wire.C_MJPEG_START)
            } catch (t: Throwable) {
                null
            }
            if (first == null) {
                main.post {
                    fastLine.text = "تطبيق التلفزيون مش شغال (مفيش رد على 47811). " +
                        "افتحه من «افتح تطبيق التلفزيون» لو مربوط، أو من إعدادات التلفزيون."
                }
                try { if (atv.ready) atv.openLink(Wire.APP_LINK_MJPEG) } catch (_: Throwable) {}
                return@Thread
            }
            var json = try { JSONObject(first.body) } catch (t: Throwable) { null }
            if (json == null) {
                main.post { fastLine.text = "رد التلفزيون مش مفهوم" }
                return@Thread
            }
            var runningNow = json.optBoolean("running")
            var tries = 0
            var nudged = false
            while (!runningNow && tries < 20) {
                if (json?.optBoolean("consent") == true) {
                    main.post { fastLine.text = "اقبل نافذة التصوير على شاشة التلفزيون بالريموت" }
                    // Android can block a background activity start; if the remote is
                    // paired, ask for the app link too so the TV really shows the dialog.
                    if (!nudged) {
                        nudged = true
                        try { if (atv.ready) atv.openLink(Wire.APP_LINK_MJPEG) } catch (_: Throwable) {}
                    }
                }
                try { Thread.sleep(1000) } catch (t: InterruptedException) { break }
                val next = try { ControlLink.request(host, Wire.C_MJPEG_STATUS) } catch (t: Throwable) { null } ?: break
                json = try { JSONObject(next.body) } catch (t: Throwable) { null } ?: break
                runningNow = json.optBoolean("running")
                tries++
            }
            val audioOk = json?.optBoolean("audio") ?: false
            val audioError = json?.optString("audioError") ?: ""
            main.post {
                audioLine.text = when {
                    audioOk -> "الصوت شغال"
                    audioError.isNotBlank() -> "مفيش صوت: $audioError"
                    else -> "مفيش صوت"
                }
            }
            val pin = json?.optString("pin", "") ?: ""
            if (!runningNow) {
                val reason = (json?.optString("error") ?: "").ifBlank { "لسه مستني الموافقة على التلفزيون — دوس تاني بعد ما تقبل" }
                main.post { fastLine.text = reason }
                return@Thread
            }
            if (pin.length != 4) {
                main.post { fastLine.text = "التلفزيون مش باعت PIN" }
                return@Thread
            }
            prefs.mjpegPin = pin
            main.post { connectFast(host, pin) }
        }.start()
    }

    private fun connectFast(host: String, pin: String) {
        val client = MjpegClient(host, pin, prefs.mjpegQuality, prefs.mjpegFps, object : MjpegClient.Listener {
            override fun onFrame(bitmap: Bitmap) {
                main.post { imageView.setImageBitmap(bitmap) }
            }

            override fun onState(text: String) {
                main.post { fastLine.text = text }
            }

            override fun onStats(text: String) {
                main.post { stats.text = text }
            }
        })
        mjpeg = client
        startAudioLink(host)
        surfaceView.visibility = View.GONE
        imageView.visibility = View.VISIBLE
        fastLine.text = "الوضع السريع: $host · PIN $pin · ${prefs.mjpegQuality}% · ${prefs.mjpegFps} fps"
        client.start()
    }

    /** Sound on its own connection, lined up against the picture's clock. */
    private fun startAudioLink(host: String) {
        audio?.stop()
        val link = AudioLink(host, object : AudioLink.Listener {
            override fun onState(text: String) {
                main.post { audioLine.text = text }
            }

            override fun onActive(active: Boolean) {
                main.post {
                    audioLine.text = if (active) "الصوت شغال" else "مفيش صوت"
                }
            }
        })
        audio = link
        link.start()
    }

    /** Fallback when the TV refuses playback capture: the phone's mic hears the TV. */
    private fun toggleMic() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 43)
            return
        }
        val current = mic
        if (current != null) {
            current.stop()
            mic = null
            audioLine.text = "ميكروفون الموبايل وقف"
            return
        }
        val loop = MicLoop()
        if (loop.start()) {
            mic = loop
            audioLine.text = "بنسجل صوت التلفزيون بميكروفون الموبايل (جودة أقل)"
        } else {
            audioLine.text = "مش قادر أستخدم ميكروفون الموبايل"
        }
    }

    private fun stopFast() {
        mjpeg?.stop()
        mjpeg = null
        audio?.stop()
        audio = null
        mic?.stop()
        mic = null
        try {
            if (this::imageView.isInitialized) {
                imageView.visibility = View.GONE
                imageView.setImageDrawable(null)
            }
            if (this::surfaceView.isInitialized) surfaceView.visibility = View.VISIBLE
        } catch (_: Throwable) {}
    }

    private fun rotateFastPin() {
        val host = prefs.host.ifBlank { hostField.text.toString().trim() }
        if (host.isEmpty()) {
            setStatus("اكتب IP التلفزيون")
            return
        }
        Thread {
            val reply = try { ControlLink.request(host, Wire.C_MJPEG_ROTATE) } catch (t: Throwable) { null }
            val pin = reply?.let {
                try { JSONObject(it.body).optString("pin", "") } catch (t: Throwable) { "" }
            } ?: ""
            main.post {
                if (pin.length == 4) {
                    prefs.mjpegPin = pin
                    fastLine.text = "PIN جديد: $pin — اقفل الوضع السريع وشغله تاني"
                } else {
                    fastLine.text = "مش قادر أغير الـ PIN (تطبيق التلفزيون مش شغال؟)"
                }
            }
        }.start()
    }

    // endregion

    // region streaming

    private fun startStream() {
        if (stream != null) return
        stopFast()
        val host = prefs.host.ifBlank { hostField.text.toString().trim() }
        if (host.isEmpty()) {
            setStatus("اكتب IP التلفزيون")
            return
        }
        if (!requireLan(host)) return
        val client = StreamClient(host, this)
        stream = client
        client.setSurface(surfaceView.holder.surface)
        surfaceView.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) = client.setSurface(holder.surface)
            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) =
                client.setSurface(holder.surface)
            override fun surfaceDestroyed(holder: SurfaceHolder) = client.setSurface(null)
        })
        Thread {
            try {
                client.connect()
                client.sendAuto(prefs.auto, Quality.byName(prefs.quality) ?: Quality.P720)
                client.sendAudio(prefs.audio)
                setStatus("البث بدأ")
            } catch (t: Throwable) {
                setStatus("مش قادر أستقبل البث: ${t.message} (افتح تطبيق التلفزيون واقبل التصوير)")
                stopStream()
            }
        }.start()
    }

    private fun stopStream() {
        stream?.close()
        stream = null
        setStatus("البث وقف")
    }

    private fun setQuality(quality: Quality) {
        prefs.quality = quality.name
        prefs.auto = false
        stream?.sendQuality(quality)
        setStatus("الجودة: ${quality.label} (${quality.bitrate / 1000} kbps)")
    }

    private fun setAuto(on: Boolean) {
        prefs.auto = on
        stream?.sendAuto(on, Quality.byName(prefs.quality) ?: Quality.P720)
        setStatus(if (on) "الجودة تلقائية" else "الجودة يدوية")
    }

    override fun onStats(stats: StreamClient.Stats) {
        val latency = stream?.lastLatencyMs ?: 0
        val dropped = stream?.videoDropped ?: 0
        main.post {
            this.stats.text = buildString {
                append("${stats.resolution} · ${stats.kbps} kbps · ${"%.1f".format(stats.fps)} fps")
                append("\nتأخير ${latency}ms · فريمات ضايعة ${dropped + stats.dropped} · طابور ${stats.queue}")
                append(if (stats.auto) " · تلقائي" else " · يدوي")
                if (!stats.audio) append(" · بدون صوت")
            }
        }
    }

    override fun onVideoSize(width: Int, height: Int) {
        main.post { stats.text = "${width}x${height}" }
    }

    override fun onAudio(active: Boolean) = Unit

    /** Shared by both listeners: a stream drop and a remote drop land in the same status line. */
    override fun onClosed(reason: String) {
        main.post { setStatus("انقطع الاتصال: $reason") }
    }

    // endregion

    // endregion

    // region voice

    private fun pushToTalk() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 42)
            return
        }
        // The SatLive client speaks keys and app links only; voice goes through the phone.
        startPhoneRecognition()
    }

    private fun startPhoneRecognition() {
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ar-EG")
            putExtra(RecognizerIntent.EXTRA_PROMPT, "اتكلم: فوق، تحت، يمين، شمال، موافق، رجوع، يوتيوب")
        }
        try {
            startActivityForResult(intent, REQUEST_VOICE)
        } catch (t: Throwable) {
            setStatus("التعرف على الصوت مش متاح على الموبايل")
        }
    }

    @Deprecated("Framework result API keeps this app free of AndroidX")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQUEST_VOICE || resultCode != RESULT_OK) return
        val text = data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull() ?: return
        applyVoiceCommand(text)
    }

    private fun applyVoiceCommand(text: String) {
        val command = text.lowercase()
        setStatus("سمعت: $text")
        when {
            command.contains("فوق") || command.contains("up") -> key(Keys.DPAD_UP)
            command.contains("تحت") || command.contains("down") -> key(Keys.DPAD_DOWN)
            command.contains("يمين") || command.contains("right") -> key(Keys.DPAD_RIGHT)
            command.contains("شمال") || command.contains("يسار") || command.contains("left") -> key(Keys.DPAD_LEFT)
            command.contains("رجوع") || command.contains("back") -> key(Keys.BACK)
            command.contains("رئيسي") || command.contains("home") -> key(Keys.HOME)
            command.contains("صوت") && command.contains("علي") -> key(Keys.VOLUME_UP)
            command.contains("يوتيوب") || command.contains("youtube") -> atv.openLink("https://www.youtube.com/tv")
            command.contains("نتفليكس") || command.contains("netflix") -> atv.openLink("https://www.netflix.com/tv")
            else -> key(Keys.DPAD_CENTER)
        }
    }

    // endregion

    override fun onResume() {
        super.onResume()
        try {
            if (this::netLine.isInitialized) refreshNet()
            if (prefs.paired && !atv.ready) connectRemote()
        } catch (t: Throwable) {
            setStatus("تعذر الاتصال: ${t.message}")
        }
    }

    override fun onDestroy() {
        stopStream()
        stopFast()
        try { atv.close() } catch (_: Throwable) {}
        super.onDestroy()
    }

    companion object {
        private const val REQUEST_VOICE = 3001
    }
}
