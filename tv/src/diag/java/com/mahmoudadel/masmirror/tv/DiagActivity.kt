package com.mahmoudadel.masmirror.tv

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.net.Inet4Address
import java.net.NetworkInterface

/**
 * Diagnostic build only.
 *
 * The shipping TV app has no launcher entry on purpose, which means nothing can start it
 * until the phone is paired. This build is the same code with a visible launcher entry, so
 * the app can be opened once by hand with the TV remote and the fast mode can be tested
 * end to end without any pairing at all.
 *
 * It is a separate application id (…tv.diag), so it never replaces the hidden app.
 */
class DiagActivity : Activity() {

    private lateinit var status: TextView
    private lateinit var pinLine: TextView
    private lateinit var startButton: Button
    private val main = Handler(Looper.getMainLooper())
    private var asked = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(buildUi())
        try {
            ControlHub.ensureStarted(applicationContext)
        } catch (t: Throwable) {
            Log.w(TAG, "control hub did not start", t)
        }
        main.post(ticker)
    }

    private fun buildUi(): android.view.View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(32), dp(32), dp(32), dp(32))
            setBackgroundColor(Color.parseColor("#0E1216"))
        }
        root.addView(text("Mas Mirror TV — تشخيص", 26f, Color.WHITE))
        root.addView(text("نسخة للتشخيص بس: بتفتح من قايمة التطبيقات عشان تقدر تشغل الوضع السريع من غير ربط.", 13f, Color.parseColor("#9FB3C8")))
        root.addView(text("الخطوات: ١) دوس «ابدأ الوضع السريع» ٢) اقبل نافذة التصوير ٣) افتح Mas Mirror على الموبايل واكتب IP التلفزيون ودوس «شغّل الوضع السريع».", 13f, Color.parseColor("#9FB3C8")))

        pinLine = text("PIN: ----", 22f, Color.parseColor("#8AB4F8"))
        root.addView(pinLine)

        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        startButton = button("ابدأ الوضع السريع") { requestCapture() }
        row.addView(startButton)
        row.addView(button("أوقف") {
            MjpegService.stop(this)
            MjpegHub.lastError = ""
        })
        row.addView(button("PIN جديد") { MjpegPin.rotate(this) })
        root.addView(row)
        root.addView(button("حول التطبيق") { showAbout() })

        status = text("", 14f, Color.WHITE)
        root.addView(status)

        root.addView(text(
            "الـ PIN مجرد رمز للجلسة مش حماية حقيقية. الوضع السريع بيبعت صورة الشاشة JPEG على المنفذ ${Wire.MJPEG_PORT}.",
            12f,
            Color.parseColor("#607080")
        ))
        return ScrollView(this).apply { addView(root) }
    }

    private fun text(value: String, size: Float, color: Int): TextView = TextView(this).apply {
        text = value
        textSize = size
        setTextColor(color)
        gravity = Gravity.CENTER
        setPadding(0, dp(6), 0, dp(6))
    }

    private fun showAbout() {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(20), dp(16), dp(20), dp(16))
        }
        val avatar = android.widget.ImageView(this)
        Avatar.circular(this, R.drawable.mas_about, dp(92))?.let { avatar.setImageBitmap(it) }
        box.addView(avatar, LinearLayout.LayoutParams(dp(92), dp(92)))
        box.addView(text("محمود عادل", 20f, Color.WHITE))
        box.addView(text("Mahmoud Adel", 12f, Color.parseColor("#9FB3C8")))
        box.addView(text("Mas Mirror TV — الإصدار " + versionName(), 14f, Color.parseColor("#8AB4F8")))
        box.addView(text("تطبيق التلفزيون: بيبث الشاشة والصوت للموبايل ويتحكم فيه من الموبايل.", 12f, Color.parseColor("#9FB3C8")))
        box.addView(text("كود الجهاز: " + DeviceCode.of(this), 12f, Color.parseColor("#607080")))
        android.app.AlertDialog.Builder(this)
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

    private fun button(label: String, action: () -> Unit): Button = Button(this).apply {
        text = label
        textSize = 16f
        setOnClickListener { action() }
        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        setPadding(dp(8), dp(8), dp(8), dp(8))
    }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), resources.displayMetrics).toInt()

    private fun requestCapture() {
        if (asked) return
        asked = true
        val manager = getSystemService(MediaProjectionManager::class.java)
        try {
            @Suppress("DEPRECATION")
            startActivityForResult(manager.createScreenCaptureIntent(), REQUEST_CAPTURE)
        } catch (t: Throwable) {
            asked = false
            status.text = "مش قادر أعرض نافذة التصوير: ${t.javaClass.simpleName}"
        }
    }

    @Deprecated("Framework result API keeps this app free of AndroidX")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQUEST_CAPTURE) return
        asked = false
        if (resultCode == RESULT_OK && data != null) {
            MjpegService.start(this, resultCode, data)
        } else {
            status.text = "رفضت التصوير، جرّب تاني"
        }
    }

    private val ticker = object : Runnable {
        override fun run() {
            status.text = buildString {
                append(if (MjpegHub.running) "الوضع السريع شغال" else "الوضع السريع واقف")
                append("\n${MjpegHub.width}x${MjpegHub.height} · ${MjpegHub.maxFps} fps · JPEG ${MjpegHub.quality}%")
                append("\nفريمات ${MjpegHub.encodedFrames} · متجاهلة ${MjpegHub.skippedFrames} · متصلين ${MjpegHub.clientCount()}")
                append("\nعنوان التلفزيون: ${addresses()}")
                if (MjpegHub.lastError.isNotBlank()) append("\nآخر مشكلة: ${MjpegHub.lastError}")
            }
            pinLine.text = "PIN: ${MjpegPin.get(this@DiagActivity)}   ·   المنفذ ${Wire.MJPEG_PORT}"
            main.postDelayed(this, 1000)
        }
    }

    private fun addresses(): String = try {
        NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && !it.isLoopback }
            .flatMap { it.inetAddresses.toList() }
            .filterIsInstance<Inet4Address>()
            .joinToString(" · ") { it.hostAddress ?: "" }
            .ifBlank { "مفيش شبكة" }
    } catch (t: Throwable) {
        "مش معروف"
    }

    override fun onDestroy() {
        main.removeCallbacks(ticker)
        super.onDestroy()
    }

    companion object {
        private const val TAG = "MasMirrorTv/Diag"
        private const val REQUEST_CAPTURE = 2001
    }
}
