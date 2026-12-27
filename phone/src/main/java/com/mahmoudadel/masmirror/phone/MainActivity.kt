package com.mahmoudadel.masmirror.phone

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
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
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.io.File

/**
 * The phone side: pair once, then control the TV, watch its screen and update its app.
 * Every label is Arabic; protocol terms stay in Latin script.
 */
class MainActivity : Activity(), RemoteClient.Listener, StreamClient.Listener {

    private lateinit var prefs: Prefs
    private lateinit var status: TextView
    private lateinit var stats: TextView
    private lateinit var hostField: EditText
    private lateinit var surfaceView: SurfaceView

    private var remote: RemoteClient? = null
    private var stream: StreamClient? = null
    private var keyPair = null as java.security.KeyPair?
    private var certificate = null as java.security.cert.X509Certificate?

    private val main = Handler(Looper.getMainLooper())
    private var voiceSession = -1
    private var voiceRecord: AudioRecord? = null
    private var voiceThread: Thread? = null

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
            setBackgroundColor(Color.parseColor("#0E1216"))
            setPadding(dp(24), dp(24), dp(24), dp(24))
        }
        root.addView(TextView(this).apply {
            text = "Mas Mirror"
            textSize = 26f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
        })
        root.addView(TextView(this).apply {
            text = "جاري التحضير ..."
            textSize = 13f
            setTextColor(Color.parseColor("#9FB3C8"))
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
                setTextColor(Color.WHITE)
                setBackgroundColor(Color.parseColor("#0E1216"))
                setPadding(dp(16), dp(16), dp(16), dp(16))
                setTextIsSelectable(true)
            })
        } catch (_: Throwable) {
        }
    }

    /** Key pair and certificate are made on first use, never on the startup path. */
    private fun ensureKeys(onReady: () -> Unit) {
        if (keyPair != null && certificate != null) {
            onReady()
            return
        }
        setStatus("بجهز مفاتيح الربط ...")
        Thread {
            try {
                val pair = Certs.loadOrCreateKeyPair(File(filesDir, "certs").apply { mkdirs() })
                val cert = Certs.certificateFor(pair)
                main.post {
                    keyPair = pair
                    certificate = cert
                    onReady()
                }
            } catch (t: Throwable) {
                main.post { setStatus("تعذر تجهيز مفاتيح الربط: ${t.message}") }
            }
        }.start()
    }

    // region UI

    private fun buildUi(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(24))
            setBackgroundColor(Color.parseColor("#0E1216"))
        }

        root.addView(label("Mas Mirror", 24f, Color.WHITE))
        status = label("", 14f, Color.parseColor("#9FB3C8"))
        root.addView(status)

        val hostRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        hostField = EditText(this).apply {
            hint = "IP التلفزيون (192.168.1.23)"
            inputType = InputType.TYPE_CLASS_TEXT
            setTextColor(Color.WHITE)
            setHintTextColor(Color.parseColor("#607080"))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        hostRow.addView(hostField)
        hostRow.addView(button("ربط") { startPairing() })
        hostRow.addView(button("بحث في الشبكة") { showFinder() })
        root.addView(hostRow)

        val box = AspectBox(this).apply {
            setBackgroundColor(Color.BLACK)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        surfaceView = SurfaceView(this)
        box.addView(surfaceView, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        root.addView(box)

        stats = label("مفيش بث", 12f, Color.parseColor("#8AB4F8"))
        root.addView(stats)

        val qualityRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        qualityRow.addView(button("تلقائي") { setAuto(true) })
        qualityRow.addView(button("1080p") { setQuality(Quality.P1080) })
        qualityRow.addView(button("720p") { setQuality(Quality.P720) })
        qualityRow.addView(button("480p") { setQuality(Quality.P480) })
        root.addView(qualityRow)

        val actionRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        actionRow.addView(button("افتح تطبيق التلفزيون") { launchTvApp() })
        actionRow.addView(button("ابدأ البث") { startStream() })
        actionRow.addView(button("إيقاف") { stopStream() })
        root.addView(actionRow)

        root.addView(dpad())

        val navRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        navRow.addView(button("رجوع") { key(Keys.BACK) })
        navRow.addView(button("الرئيسية") { key(Keys.HOME) })
        navRow.addView(button("قائمة") { key(Keys.MENU) })
        navRow.addView(button("تشغيل") { key(Keys.MEDIA_PLAY_PAUSE) })
        root.addView(navRow)

        val volRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        volRow.addView(button("صوت +") { key(Keys.VOLUME_UP) })
        volRow.addView(button("صوت -") { key(Keys.VOLUME_DOWN) })
        volRow.addView(button("كتم") { key(Keys.VOLUME_MUTE) })
        volRow.addView(button("تشغيل/إطفاء") { key(Keys.POWER) })
        root.addView(volRow)

        val voiceRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        voiceRow.addView(button("🎙 اضغط واتكلم") { pushToTalk() })
        voiceRow.addView(button(if (prefs.tvVoice) "صوت التلفزيون" else "تعرف على الموبايل") {
            prefs.tvVoice = !prefs.tvVoice
            Toast.makeText(this, if (prefs.tvVoice) "الصوت هيتبعت للتلفزيون" else "التعرف هيشتغل على الموبايل", Toast.LENGTH_SHORT).show()
            recreate()
        })
        root.addView(voiceRow)

        val extraRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        extraRow.addView(button("تحديث تطبيق التلفزيون") {
            startActivity(Intent(this, UpdateActivity::class.java))
        })
        extraRow.addView(button("إعدادات التلفزيون") { tvSettings() })
        extraRow.addView(button("سجل أعطال التلفزيون") { fetchTvCrashLog() })
        extraRow.addView(button("تفاصيل الربط") { showPairingTrace() })
        root.addView(extraRow)

        root.addView(label(
            "ملاحظات: الشاشات المحمية بـ DRM تطلع سوداء، ولازم تقبل نافذة التصوير على التلفزيون مرة كل جلسة.",
            11f,
            Color.parseColor("#607080")
        ))

        return ScrollView(this).apply { addView(root) }
    }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), resources.displayMetrics).toInt()

    private fun label(text: String, size: Float, color: Int): TextView = TextView(this).apply {
        this.text = text
        textSize = size
        setTextColor(color)
        setPadding(0, dp(4), 0, dp(4))
    }

    private fun button(text: String, action: () -> Unit): Button = Button(this).apply {
        this.text = text
        textSize = 12f
        setOnClickListener { action() }
        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        minWidth = 0
        minimumWidth = 0
        setPadding(dp(4), dp(8), dp(4), dp(8))
    }

    private fun dpad(): View {
        val grid = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        grid.addView(dpadRow(listOf("" to { }, "▲" to { key(Keys.DPAD_UP) }, "" to { })))
        grid.addView(dpadRow(listOf("◀" to { key(Keys.DPAD_LEFT) }, "OK" to { key(Keys.DPAD_CENTER) }, "▶" to { key(Keys.DPAD_RIGHT) })))
        grid.addView(dpadRow(listOf("" to { }, "▼" to { key(Keys.DPAD_DOWN) }, "" to { })))
        return grid
    }

    private fun dpadRow(items: List<Pair<String, () -> Unit>>): View {
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        for ((text, action) in items) {
            if (text.isEmpty()) {
                row.addView(View(this), LinearLayout.LayoutParams(0, dp(48), 1f))
            } else {
                row.addView(button(text, action))
            }
        }
        return row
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

    private fun startPairing() {
        val host = hostField.text.toString().trim()
        if (host.isEmpty()) {
            Toast.makeText(this, "اكتب IP التلفزيون الأول", Toast.LENGTH_SHORT).show()
            return
        }
        val input = EditText(this).apply {
            hint = "الكود اللي على شاشة التلفزيون"
            inputType = InputType.TYPE_CLASS_TEXT
        }
        AlertDialog.Builder(this)
            .setTitle("كود الربط")
            .setMessage("على التلفزيون: الإعدادات > الريموت والأجهزة > ريموت التلفزيون، هتلاقي كود ٦ خانات.")
            .setView(input)
            .setPositiveButton("ربط") { _, _ -> pair(host, input.text.toString().trim()) }
            .setNegativeButton("إلغاء", null)
            .show()
    }

    private fun pair(host: String, code: String) {
        setStatus("جاري الربط مع $host ...")
        ensureKeys {
            val pair = keyPair
            val cert = certificate
            if (pair == null || cert == null) {
                setStatus("مش قادر أجهز مفاتيح الربط")
                return@ensureKeys
            }
            Thread {
                try {
                    val result = PairingClient(host, pair, cert, "Mas Mirror").pair(code) { line ->
                        setStatus(line)
                    }
                    prefs.host = host
                    prefs.savePin(result.serverPublicKey)
                    prefs.paired = true
                    setStatus("تم الربط مع $host")
                    connectRemote()
                } catch (t: PairingException) {
                    setStatus(t.message)
                    main.post {
                        Toast.makeText(this, t.message, Toast.LENGTH_LONG).show()
                        showPairingTrace()
                    }
                } catch (t: Throwable) {
                    setStatus("فشل الربط: ${t.javaClass.simpleName} ${t.message}")
                }
            }.start()
        }
    }

    private fun connectRemote() {
        val pin = prefs.loadPin()
        if (!prefs.paired || pin == null) {
            setStatus("محتاج تربط مع التلفزيون الأول")
            return
        }
        ensureKeys {
            val pair = keyPair
            val cert = certificate
            if (pair == null || cert == null) {
                setStatus("مش قادر أجهز مفاتيح الربط")
                return@ensureKeys
            }
            remote?.close()
            val client = RemoteClient(prefs.host, pair, cert, pin, this)
            remote = client
            Thread {
                try {
                    client.connect()
                } catch (t: Throwable) {
                    setStatus("مش قادر أتصل بالتلفزيون: ${t.message}")
                }
            }.start()
        }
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
            setTextColor(Color.parseColor("#9FB3C8"))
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
                    setTextColor(Color.parseColor("#8AB4F8"))
                    setPadding(0, dp(12), 0, dp(12))
                    setOnClickListener {
                        hostField.setText(device.host)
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
        val client = remote
        if (client == null || !client.isReady) {
            setStatus("الريموت مش متصل")
            return
        }
        client.sendKey(code)
    }

    private fun launchTvApp() {
        val client = remote ?: return
        client.sendAppLink(Wire.APP_LINK_START)
        setStatus("بعتنا أمر فتح تطبيق التلفزيون")
    }

    private fun tvSettings() {
        val client = remote ?: return
        AlertDialog.Builder(this)
            .setTitle("إعدادات التلفزيون")
            .setItems(arrayOf("السماح بالرسم فوق التطبيقات", "السماح بتثبيت التطبيقات", "صفحة التطبيق")) { _, which ->
                val screen = when (which) {
                    0 -> "overlay"
                    1 -> "install"
                    else -> "appinfo"
                }
                client.sendAppLink(Wire.settingsLink(screen))
                setStatus("فتحنا إعدادات $screen على التلفزيون")
            }
            .show()
    }

    // endregion

    // region streaming

    private fun startStream() {
        if (stream != null) return
        val host = prefs.host.ifBlank { hostField.text.toString().trim() }
        if (host.isEmpty()) {
            setStatus("اكتب IP التلفزيون")
            return
        }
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

    // region remote callbacks

    override fun onReady(deviceName: String) {
        prefs.tvName = deviceName
        setStatus("الريموت متصل: $deviceName")
    }

    override fun onPower(isOn: Boolean) {
        main.post { setStatus(if (isOn) "التلفزيون شغال" else "التلفزيون في وضع الاستعداد") }
    }

    override fun onVolume(level: Int, max: Int, muted: Boolean) {
        main.post { setStatus("الصوت $level/$max${if (muted) " (مكتوم)" else ""}") }
    }

    override fun onVoiceSession(sessionId: Int) {
        voiceSession = sessionId
        startVoiceRecording()
    }

    override fun onError(text: String) = setStatus(text)

    // endregion

    // region voice

    private fun pushToTalk() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 42)
            return
        }
        if (prefs.tvVoice && remote?.isReady == true) {
            setStatus("بجهز ميكروفون التلفزيون ...")
            voiceSession = -1
            remote?.startVoice()
            main.postDelayed({
                if (voiceSession < 0) {
                    setStatus("التلفزيون ماردش على الصوت، هنستخدم التعرف على الموبايل")
                    startPhoneRecognition()
                }
            }, 2500)
        } else {
            startPhoneRecognition()
        }
    }

    private fun startVoiceRecording() {
        val sampleRate = 8000
        val minBuf = AudioRecord.getMinBufferSize(
            sampleRate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
        )
        val record = try {
            AudioRecord.Builder()
                .setAudioSource(MediaRecorder.AudioSource.MIC)
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(sampleRate)
                        .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                        .build()
                )
                .setBufferSizeInBytes(maxOf(minBuf * 2, 8192))
                .build()
        } catch (t: Throwable) {
            setStatus("الميكروفون مش متاح")
            return
        }
        voiceRecord = record
        record.startRecording()
        setStatus("بتكلم التلفزيون ...")
        voiceThread = Thread({
            val buffer = ByteArray(4096)
            var started = System.currentTimeMillis()
            while (System.currentTimeMillis() - started < 8000 && voiceSession >= 0) {
                val read = record.read(buffer, 0, buffer.size)
                if (read > 0) remote?.sendVoiceChunk(buffer.copyOf(read), voiceSession)
            }
            finishVoice()
        }, "ptt").apply { start() }
    }

    private fun finishVoice() {
        val session = voiceSession
        voiceSession = -1
        try { voiceRecord?.stop() } catch (_: Throwable) {}
        try { voiceRecord?.release() } catch (_: Throwable) {}
        voiceRecord = null
        if (session >= 0) remote?.endVoice(session)
        setStatus("خلصت الكلام")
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
            command.contains("يوتيوب") || command.contains("youtube") -> remote?.sendAppLink("https://www.youtube.com/tv")
            command.contains("نتفليكس") || command.contains("netflix") -> remote?.sendAppLink("https://www.netflix.com/tv")
            else -> key(Keys.DPAD_CENTER)
        }
    }

    // endregion

    override fun onResume() {
        super.onResume()
        try {
            if (prefs.paired && remote?.isReady != true) connectRemote()
        } catch (t: Throwable) {
            setStatus("تعذر الاتصال: ${t.message}")
        }
    }

    override fun onDestroy() {
        stopStream()
        remote?.close()
        finishVoice()
        super.onDestroy()
    }

    companion object {
        private const val REQUEST_VOICE = 3001
    }
}
