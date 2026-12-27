package com.mahmoudadel.masmirror.phone

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.util.TypedValue
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import org.json.JSONObject
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket

/**
 * Updates the TV app from the phone: pick the new APK, it is uploaded to the TV app over
 * the LAN, and the TV hands it to Android's installer. Android shows its confirmation on
 * the TV screen; the D-pad on the previous screen presses it.
 */
class UpdateActivity : Activity() {
    private lateinit var prefs: Prefs
    private lateinit var info: TextView
    private lateinit var progress: TextView
    private var apkUri: Uri? = null
    private var apkName: String = ""
    private var apkSize: Long = 0
    private val main = Handler(Looper.getMainLooper())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        setContentView(buildUi())
    }

    private fun buildUi(): android.view.View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(16))
            setBackgroundColor(Color.parseColor("#0E1216"))
        }
        root.addView(textView("تحديث تطبيق التلفزيون", 22f, Color.WHITE))
        info = textView("اختار ملف APK الجديد لتطبيق Mas Mirror TV", 14f, Color.parseColor("#9FB3C8"))
        root.addView(info)
        progress = textView("", 14f, Color.parseColor("#8AB4F8"))
        root.addView(progress)
        root.addView(row(button("اختار ملف APK") { pickApk() }, button("ارسل وثبّت") { upload() }))
        root.addView(row(button("صلاحيات التثبيت") { openTvSetting("install") }, button("صلاحيات الرسم") { openTvSetting("overlay") }))
        root.addView(textView(
            "التلفزيون هيعرض تأكيد التثبيت على شاشته، وانت بتأكده بأزرار الريموت من التطبيق. " +
                "لو ظهر رفض للتثبيت، استخدم زر الصلاحيات فوق.",
            11f,
            Color.parseColor("#607080")
        ))
        return ScrollView(this).apply { addView(root) }
    }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), resources.displayMetrics).toInt()

    private fun textView(text: String, size: Float, color: Int): TextView = TextView(this).apply {
        this.text = text
        textSize = size
        setTextColor(color)
        setPadding(0, dp(6), 0, dp(6))
    }

    private fun button(text: String, action: () -> Unit): Button = Button(this).apply {
        this.text = text
        textSize = 12f
        setOnClickListener { action() }
        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        minWidth = 0
    }

    private fun row(vararg views: Button): android.view.View {
        val layout = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        views.forEach { layout.addView(it) }
        return layout
    }

    private fun pickApk() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
        }
        startActivityForResult(intent, REQUEST_PICK)
    }

    @Deprecated("Framework result API keeps this app free of AndroidX")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQUEST_PICK || resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        apkUri = uri
        var size = 0L
        contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE)
                if (nameIndex >= 0) apkName = cursor.getString(nameIndex) ?: ""
                if (sizeIndex >= 0) size = cursor.getLong(sizeIndex)
            }
        }
        apkSize = size
        info.text = "$apkName · ${size / 1024 / 1024} MB"
    }

    private fun upload() {
        val uri = apkUri ?: run {
            Toast.makeText(this, "اختار ملف APK الأول", Toast.LENGTH_SHORT).show()
            return
        }
        val host = prefs.host
        if (host.isBlank()) {
            progress.text = "لازم تربط مع التلفزيون الأول"
            return
        }
        progress.text = "بنجهز الملف ..."
        Thread {
            try {
                // The picker often reports no size at all for a content URI, and the TV only
                // installs when the byte count it was promised actually arrives. Copy the file
                // first and measure the real bytes.
                val staged = java.io.File(cacheDir, "tv-update.apk")
                if (staged.exists()) staged.delete()
                val opened = contentResolver.openInputStream(uri)
                    ?: throw IllegalStateException("مش قادر أقرأ الملف")
                opened.use { input -> staged.outputStream().use { output -> input.copyTo(output) } }
                val size = staged.length()
                if (size <= 0) throw IllegalStateException("الملف فاضي أو مش مقروء")
                apkSize = size
                post("الملف ${size / 1024} KB — بنرفع ...")

                Socket().use { socket ->
                    socket.tcpNoDelay = true
                    socket.connect(InetSocketAddress(host, Wire.CONTROL_PORT), 6000)
                    socket.soTimeout = 8000
                    val out = socket.getOutputStream()
                    val input = socket.getInputStream()
                    val begin = JSONObject().put("size", size).put("name", apkName)
                    send(out, Wire.C_APK_BEGIN, begin.toString().toByteArray())
                    readStatus(input)
                    staged.inputStream().use { stream ->
                        val buffer = ByteArray(64 * 1024)
                        var sent = 0L
                        while (true) {
                            val read = stream.read(buffer)
                            if (read <= 0) break
                            send(out, Wire.C_APK_CHUNK, buffer.copyOf(read))
                            sent += read
                            post("الرفع ${sent * 100 / size}%")
                        }
                    }
                    var last = readStatus(input)
                    var attempts = 0
                    while (attempts < 120) {
                        Thread.sleep(1500)
                        send(out, Wire.C_INSTALL_STATUS, ByteArray(0))
                        last = readStatus(input)
                        val stage = last?.optString("stage") ?: ""
                        val message = last?.optString("message") ?: ""
                        val code = last?.optInt("code", -1) ?: -1
                        val allowed = last?.optBoolean("allowed", true) ?: true
                        post(describe(stage, message, code, allowed))
                        if (code == Wire.INSTALL_OK || code == Wire.INSTALL_FAILED || code == Wire.INSTALL_NEEDS_PERMISSION) break
                        attempts++
                    }
                }
                staged.delete()
            } catch (t: Throwable) {
                post("فشل: ${t.message}")
            }
        }.start()
    }

    private fun describe(stage: String, message: String, code: Int, allowed: Boolean = true): String = when {
        !allowed -> "التلفزيون مش مسموح له يثبت تطبيقات. دوس «صلاحيات التثبيت» واسمح لـ Mas Mirror TV، وبعدين ابعت تاني."
        code == Wire.INSTALL_OK -> "تم التثبيت على التلفزيون"
        code == Wire.INSTALL_NEEDS_PERMISSION -> "التلفزيون رافض التثبيت: $message"
        code == Wire.INSTALL_FAILED -> "فشل التثبيت: $message"
        stage == "uploading" -> "جاري الرفع"
        else -> "أكد التثبيت على شاشة التلفزيون، واستخدم أزرار الريموت"
    }

    private fun readStatus(input: InputStream): JSONObject? {
        val type = input.read()
        if (type < 0) return null
        val header = ByteArray(4)
        var read = 0
        while (read < 4) {
            val n = input.read(header, read, 4 - read)
            if (n < 0) return null
            read += n
        }
        val length = ((header[0].toInt() and 0xFF) shl 24) or ((header[1].toInt() and 0xFF) shl 16) or
            ((header[2].toInt() and 0xFF) shl 8) or (header[3].toInt() and 0xFF)
        if (length <= 0 || length > 1_000_000) return null
        val body = ByteArray(length)
        var got = 0
        while (got < length) {
            val n = input.read(body, got, length - got)
            if (n < 0) return null
            got += n
        }
        return try { JSONObject(String(body, Charsets.UTF_8)) } catch (t: Throwable) { null }
    }

    private fun send(out: java.io.OutputStream, type: Int, payload: ByteArray) {
        out.write(type)
        out.write((payload.size ushr 24) and 0xFF)
        out.write((payload.size ushr 16) and 0xFF)
        out.write((payload.size ushr 8) and 0xFF)
        out.write(payload.size and 0xFF)
        out.write(payload)
        out.flush()
    }

    private fun post(text: String) {
        main.post { progress.text = text }
    }

    private fun openTvSetting(screen: String) {
        Thread {
            try {
                Socket().use { socket ->
                    socket.connect(InetSocketAddress(prefs.host, Wire.CONTROL_PORT), 5000)
                    val type = if (screen == "install") Wire.C_OPEN_INSTALL_SETTINGS else Wire.C_OPEN_OVERLAY_SETTINGS
                    send(socket.getOutputStream(), type, ByteArray(0))
                    post("بعتنا أمر فتح الإعدادات على التلفزيون")
                }
            } catch (t: Throwable) {
                post("مش قادر أوصل للتلفزيون: ${t.message}")
            }
        }.start()
    }

    companion object {
        private const val REQUEST_PICK = 2001
    }
}
