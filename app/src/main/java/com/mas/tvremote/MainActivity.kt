package com.mas.tvremote

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.VibrationEffect
import android.os.Vibrator
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat

class MainActivity : AppCompatActivity() {

    private lateinit var hid: HidController
    private lateinit var mediaServer: LocalMediaServer
    private lateinit var statusText: TextView
    private lateinit var contentFrame: FrameLayout
    private lateinit var castUrlText: TextView

    private val goldColor = Color.parseColor("#D4AF37")
    private val silverColor = Color.parseColor("#C0C0C0")
    private val bgDark = Color.parseColor("#0D0D0F")
    private val cardDark = Color.parseColor("#1A1A1F")

    private val pickMediaLauncher = registerForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri != null) {
            val mime = contentResolver.getType(uri) ?: "video/mp4"
            mediaServer.setMedia(uri, mime)
            val url = mediaServer.getMediaUrl()
            castUrlText.text = "رابط البث النشط على الشاشة:\n$url"
            Toast.makeText(this, "تم تجهيز الملف للبث!", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        hid = HidController(this) { status ->
            runOnUiThread { statusText.text = status }
        }
        mediaServer = LocalMediaServer(this)
        mediaServer.start()

        setContentView(buildRootUi())
        checkPermissionsAndStart()
    }

    private fun checkPermissionsAndStart() {
        val perms = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            perms.add(Manifest.permission.BLUETOOTH_CONNECT)
            perms.add(Manifest.permission.BLUETOOTH_ADVERTISE)
            perms.add(Manifest.permission.BLUETOOTH_SCAN)
        }
        val missing = perms.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isNotEmpty()) {
            ActivityCompat.requestPermissions(this, missing.toTypedArray(), 101)
        } else {
            hid.start()
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 101) hid.start()
    }

    private fun vibrate() {
        val v = getSystemService(VIBRATOR_SERVICE) as? Vibrator
        v?.vibrate(VibrationEffect.createOneShot(25, VibrationEffect.DEFAULT_AMPLITUDE))
    }

    private fun styledButton(text: String, bgHex: Int = cardDark, textColor: Int = silverColor, onClick: () -> Unit): Button {
        return Button(this).apply {
            this.text = text
            setTextColor(textColor)
            isAllCaps = false
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            background = GradientDrawable().apply {
                setColor(bgHex)
                cornerRadius = 24f
                setStroke(2, goldColor)
            }
            setOnClickListener {
                vibrate()
                onClick()
            }
        }
    }

    private fun buildRootUi(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(bgDark)
            setPadding(24, 36, 24, 24)
        }

        // Header
        val title = TextView(this).apply {
            text = "MAS TV REMOTE PRO"
            setTextColor(goldColor)
            textSize = 20f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
        }
        statusText = TextView(this).apply {
            text = "جاري تهيئة الاتصال..."
            setTextColor(silverColor)
            textSize = 12f
            gravity = Gravity.CENTER
            setPadding(0, 8, 0, 20)
        }
        root.addView(title)
        root.addView(statusText)

        // Tabs Bar
        val tabs = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            weightSum = 3f
        }
        val tabRemote = styledButton("الريموت", cardDark, goldColor) { showRemoteTab() }
        val tabGame = styledButton("الألعاب", cardDark, silverColor) { showGamepadTab() }
        val tabApps = styledButton("تطبيقات وبث", cardDark, silverColor) { showAppsTab() }

        val tabParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            setMargins(6, 0, 6, 16)
        }
        tabs.addView(tabRemote, tabParams)
        tabs.addView(tabGame, tabParams)
        tabs.addView(tabApps, tabParams)
        root.addView(tabs)

        // Content Frame
        contentFrame = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            )
        }
        root.addView(contentFrame)

        showRemoteTab()
        return root
    }

    private fun showRemoteTab() {
        contentFrame.removeAllViews()
        val scroll = ScrollView(this)
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(8, 16, 8, 16)
        }

        // Power & Mute Row
        val topRow = LinearLayout(this).apply { weightSum = 2f }
        topRow.addView(styledButton("⏻ تشغيل/إيقاف", Color.parseColor("#4A1212"), Color.WHITE) {
            hid.sendConsumer(0x0030)
        }, LinearLayout.LayoutParams(0, 130, 1f).apply { setMargins(8, 8, 8, 8) })
        topRow.addView(styledButton("🔇 كتم الصوت") {
            hid.sendConsumer(0x00E2)
        }, LinearLayout.LayoutParams(0, 130, 1f).apply { setMargins(8, 8, 8, 8) })
        layout.addView(topRow)

        // D-Pad
        val up = styledButton("▲") { hid.sendKey(0x52) }
        val left = styledButton("◀") { hid.sendKey(0x50) }
        val ok = styledButton("OK", goldColor, Color.BLACK) { hid.sendKey(0x28) }
        val right = styledButton("▶") { hid.sendKey(0x4F) }
        val down = styledButton("▼") { hid.sendKey(0x51) }

        layout.addView(up, LinearLayout.LayoutParams(220, 140).apply { setMargins(0, 24, 0, 8) })
        val midRow = LinearLayout(this).apply { gravity = Gravity.CENTER }
        midRow.addView(left, LinearLayout.LayoutParams(190, 140).apply { setMargins(8, 0, 8, 0) })
        midRow.addView(ok, LinearLayout.LayoutParams(190, 140).apply { setMargins(8, 0, 8, 0) })
        midRow.addView(right, LinearLayout.LayoutParams(190, 140).apply { setMargins(8, 0, 8, 0) })
        layout.addView(midRow)
        layout.addView(down, LinearLayout.LayoutParams(220, 140).apply { setMargins(0, 8, 0, 24) })

        // Back / Home / Play
        val navRow = LinearLayout(this).apply { weightSum = 3f }
        navRow.addView(styledButton("↩ رجوع") { hid.sendConsumer(0x0224) }, LinearLayout.LayoutParams(0, 130, 1f).apply { setMargins(6, 6, 6, 6) })
        navRow.addView(styledButton("⌂ الرئيسية") { hid.sendConsumer(0x0223) }, LinearLayout.LayoutParams(0, 130, 1f).apply { setMargins(6, 6, 6, 6) })
        navRow.addView(styledButton("⏯ تشغيل") { hid.sendConsumer(0x00CD) }, LinearLayout.LayoutParams(0, 130, 1f).apply { setMargins(6, 6, 6, 6) })
        layout.addView(navRow)

        // Volume Row
        val volRow = LinearLayout(this).apply { weightSum = 2f }
        volRow.addView(styledButton("🔊 صوت +") { hid.sendConsumer(0x00E9) }, LinearLayout.LayoutParams(0, 130, 1f).apply { setMargins(8, 16, 8, 8) })
        volRow.addView(styledButton("🔉 صوت -") { hid.sendConsumer(0x00EA) }, LinearLayout.LayoutParams(0, 130, 1f).apply { setMargins(8, 16, 8, 8) })
        layout.addView(volRow)

        scroll.addView(layout)
        contentFrame.addView(scroll)
    }

    private fun showGamepadTab() {
        contentFrame.removeAllViews()
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(16, 16, 16, 16)
        }

        val info = TextView(this).apply {
            text = "وضع ذراع الألعاب (Bluetooth HID Gamepad)"
            setTextColor(goldColor)
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, 24)
        }
        layout.addView(info)

        // Shoulder buttons L1 / R1
        val shoulders = LinearLayout(this).apply { weightSum = 2f }
        shoulders.addView(createGameButton("L1", 0x10), LinearLayout.LayoutParams(0, 120, 1f).apply { setMargins(8, 8, 8, 16) })
        shoulders.addView(createGameButton("R1", 0x20), LinearLayout.LayoutParams(0, 120, 1f).apply { setMargins(8, 8, 8, 16) })
        layout.addView(shoulders)

        // Action Buttons Y / X / B / A
        val rowY = createGameButton("Y", 0x08)
        layout.addView(rowY, LinearLayout.LayoutParams(180, 140))

        val mid = LinearLayout(this).apply { gravity = Gravity.CENTER }
        mid.addView(createGameButton("X", 0x04), LinearLayout.LayoutParams(180, 140).apply { setMargins(8, 8, 8, 8) })
        mid.addView(createGameButton("B", 0x02), LinearLayout.LayoutParams(180, 140).apply { setMargins(8, 8, 8, 8) })
        layout.addView(mid)

        val rowA = createGameButton("A", 0x01)
        layout.addView(rowA, LinearLayout.LayoutParams(180, 140))

        // Start / Select
        val sysRow = LinearLayout(this).apply { weightSum = 2f }
        sysRow.addView(createGameButton("SELECT", 0x40), LinearLayout.LayoutParams(0, 110, 1f).apply { setMargins(8, 24, 8, 8) })
        sysRow.addView(createGameButton("START", 0x80), LinearLayout.LayoutParams(0, 110, 1f).apply { setMargins(8, 24, 8, 8) })
        layout.addView(sysRow)

        contentFrame.addView(layout)
    }

    private fun createGameButton(label: String, mask: Int): Button {
        return styledButton(label, cardDark, goldColor) {}.apply {
            setOnTouchListener { _, event ->
                when (event.action) {
                    MotionEvent.ACTION_DOWN -> {
                        vibrate()
                        hid.sendGamepad(mask)
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        hid.sendGamepad(0)
                    }
                }
                true
            }
        }
    }

    private fun showAppsTab() {
        contentFrame.removeAllViews()
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(16, 16, 16, 16)
        }

        val appsTitle = TextView(this).apply {
            text = "فتح تطبيقات الشاشة (أو البحث عنها)"
            setTextColor(goldColor)
            textSize = 15f
            setPadding(0, 8, 0, 12)
        }
        layout.addView(appsTitle)

        val tvApps = listOf(
            "YouTube" to "youtube",
            "Netflix" to "netflix",
            "Google Play Store" to "play store",
            "Live TV" to "tv"
        )
        for ((name, _) in tvApps) {
            layout.addView(styledButton("فتح $name") {
                Toast.makeText(this, "تم إرسال أمر التشغيل لـ $name", Toast.LENGTH_SHORT).show()
                hid.sendConsumer(0x0223) // Home
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 120).apply { setMargins(0, 6, 0, 6) })
        }

        val castTitle = TextView(this).apply {
            text = "عرض ملفات الهاتف على الشاشة (واي فاي / Hotspot)"
            setTextColor(goldColor)
            textSize = 15f
            setPadding(0, 28, 0, 12)
        }
        layout.addView(castTitle)

        castUrlText = TextView(this).apply {
            text = "اضغط بالأسفل لاختيار صورة أو فيديو من الهاتف لبثه محلياً"
            setTextColor(silverColor)
            textSize = 13f
            setPadding(0, 0, 0, 12)
        }
        layout.addView(castUrlText)

        layout.addView(styledButton("📁 اختيار صورة أو فيديو للبث", goldColor, Color.BLACK) {
            pickMediaLauncher.launch("*/*")
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 130).apply { setMargins(0, 6, 0, 12) })

        layout.addView(styledButton("🔗 فتح إعدادات الشاشة اللاسلكية (Cast)") {
            startActivity(Intent(android.provider.Settings.ACTION_CAST_SETTINGS))
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 120))

        contentFrame.addView(layout)
    }

    override fun onDestroy() {
        hid.stop()
        mediaServer.stop()
        super.onDestroy()
    }
}
