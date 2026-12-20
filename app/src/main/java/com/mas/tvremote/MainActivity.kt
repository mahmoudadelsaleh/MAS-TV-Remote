package com.mas.tvremote

import android.Manifest
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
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
    private lateinit var discovery: TvDiscoveryManager
    private lateinit var lanRemote: TvLanRemoteClient

    private lateinit var statusText: TextView
    private lateinit var ipInput: EditText
    private lateinit var devicesContainer: LinearLayout
    private lateinit var contentFrame: FrameLayout
    private lateinit var castUrlText: TextView

    private val bgDark = Color.parseColor("#0B0C0F")
    private val panelDark = Color.parseColor("#14161C")

    private val prefs by lazy { getSharedPreferences("mas_tv_remote_prefs", Context.MODE_PRIVATE) }

    private val pickMediaLauncher = registerForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri != null) {
            val mime = contentResolver.getType(uri) ?: "video/mp4"
            mediaServer.setMedia(uri, mime)
            val url = mediaServer.getMediaUrl()
            castUrlText.text = "رابط البث المباشر (واي فاي / Hotspot):\n$url"
            Toast.makeText(this, "تم تجهيز الملف للبث", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        hid = HidController(this) { status ->
            runOnUiThread { statusText.text = status }
        }
        mediaServer = LocalMediaServer(this)
        mediaServer.start()

        lanRemote = TvLanRemoteClient { msg ->
            runOnUiThread { statusText.text = msg }
        }

        discovery = TvDiscoveryManager(
            context = this,
            onDevicesUpdated = { list -> runOnUiThread { renderDevices(list) } },
            onLog = { msg -> runOnUiThread { statusText.text = msg } }
        )

        setContentView(buildRootUi())
        checkPermissionsAndStart()
    }

    private fun checkPermissionsAndStart() {
        val perms = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            perms.add(Manifest.permission.BLUETOOTH_CONNECT)
            perms.add(Manifest.permission.BLUETOOTH_ADVERTISE)
            perms.add(Manifest.permission.BLUETOOTH_SCAN)
        } else {
            perms.add(Manifest.permission.ACCESS_FINE_LOCATION)
        }
        val missing = perms.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isNotEmpty()) {
            ActivityCompat.requestPermissions(this, missing.toTypedArray(), 101)
        } else {
            hid.start()
            discovery.startScan()
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 101) {
            hid.start()
            discovery.startScan()
        }
    }

    private fun tactileButton(
        text: String,
        accentGold: Boolean = false,
        danger: Boolean = false,
        holdMask: Int? = null,
        onClick: (() -> Unit)? = null
    ): Button {
        return Button(this).apply {
            this.text = text
            isAllCaps = false
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(
                when {
                    danger -> Color.WHITE
                    accentGold -> Color.parseColor("#161206")
                    else -> UiEffects.silverBright
                }
            )
            background = UiEffects.create3dButtonBackground(
                accentGold = accentGold,
                danger = danger,
                radiusPx = 28f
            )
            if (holdMask != null) {
                UiEffects.attachPressFeel(
                    view = this,
                    isHoldButton = true,
                    onPress = { hid.sendGamepad(holdMask) },
                    onRelease = { hid.sendGamepad(0) }
                )
            } else {
                UiEffects.attachPressFeel(view = this)
                setOnClickListener { onClick?.invoke() }
            }
        }
    }

    private fun buildRootUi(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(bgDark)
            setPadding(20, 32, 20, 20)
        }

        val title = TextView(this).apply {
            text = "MAS TV REMOTE PRO"
            setTextColor(UiEffects.goldBright)
            textSize = 21f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
        }
        statusText = TextView(this).apply {
            text = "جاري فحص الشبكة والبلوتوث..."
            setTextColor(UiEffects.silverMuted)
            textSize = 12f
            gravity = Gravity.CENTER
            setPadding(0, 6, 0, 12)
        }
        root.addView(title)
        root.addView(statusText)

        val scanBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(14, 14, 14, 14)
            background = GradientDrawable().apply {
                setColor(panelDark)
                cornerRadius = 22f
                setStroke(2, UiEffects.goldDark)
            }
        }

        val ipRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        ipInput = EditText(this).apply {
            hint = "IP الشاشة (مثال 192.168.1.222)"
            setText(prefs.getString("last_tv_ip", "") ?: "")
            setHintTextColor(UiEffects.silverMuted)
            setTextColor(Color.WHITE)
            textSize = 13f
            setPadding(18, 12, 18, 12)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#0B0C0F"))
                cornerRadius = 16f
                setStroke(1, UiEffects.goldBase)
            }
        }
        val scanBtn = tactileButton("🔍 بحث", accentGold = true) {
            val ip = ipInput.text.toString().trim()
            prefs.edit().putString("last_tv_ip", ip).apply()
            discovery.startScan(ip)
        }
        val pairBtn = tactileButton("🔗 اقتران") {
            val ip = ipInput.text.toString().trim()
            prefs.edit().putString("last_tv_ip", ip).apply()
            lanRemote.probeAndPair(ip) { resolvedIp ->
                runOnUiThread { showPinDialog(resolvedIp) }
            }
        }
        ipRow.addView(ipInput, LinearLayout.LayoutParams(0, 105, 1f).apply { setMargins(0, 0, 8, 0) })
        ipRow.addView(scanBtn, LinearLayout.LayoutParams(145, 105).apply { setMargins(0, 0, 8, 0) })
        ipRow.addView(pairBtn, LinearLayout.LayoutParams(155, 105))
        scanBox.addView(ipRow)

        val devicesScroll = HorizontalScrollView(this).apply {
            overScrollMode = View.OVER_SCROLL_NEVER
            setPadding(0, 10, 0, 0)
        }
        devicesContainer = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        devicesScroll.addView(devicesContainer)
        scanBox.addView(devicesScroll)

        root.addView(scanBox, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            setMargins(0, 0, 0, 14)
        })

        val tabs = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            weightSum = 3f
        }
        val tabParams = LinearLayout.LayoutParams(0, 108, 1f).apply { setMargins(5, 0, 5, 12) }
        tabs.addView(tactileButton("الريموت", accentGold = true) { showRemoteTab() }, tabParams)
        tabs.addView(tactileButton("الألعاب") { showGamepadTab() }, tabParams)
        tabs.addView(tactileButton("تطبيقات وبث") { showAppsTab() }, tabParams)
        root.addView(tabs)

        contentFrame = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        root.addView(contentFrame)

        showRemoteTab()
        return root
    }

    private fun showPinDialog(ip: String) {
        val savedPin = prefs.getString("pin_$ip", "") ?: ""
        val input = EditText(this).apply {
            hint = "أدخل رمز PIN الظاهر على الشاشة"
            setText(savedPin)
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_NORMAL
            setPadding(24, 18, 24, 18)
        }
        AlertDialog.Builder(this)
            .setTitle("اقتران Google TV ($ip)")
            .setView(input)
            .setPositiveButton("حفظ") { _, _ ->
                val pin = input.text.toString().trim()
                prefs.edit().putString("pin_$ip", pin).apply()
                statusText.text = if (pin.isNotEmpty()) {
                    "تم حفظ رمز PIN لـ $ip — استخدم البلوتوث HID أو أزرار التحكم"
                } else {
                    "لم يتم إدخال رمز PIN"
                }
            }
            .setNegativeButton("إلغاء", null)
            .show()
    }

    private fun sendRemoteKey(hidKeyCode: Int, androidKeyCode: Int) {
        val ip = ipInput.text.toString().trim()
        lanRemote.sendKeyCode(ip, androidKeyCode) {
            runOnUiThread { hid.sendKey(hidKeyCode) }
        }
    }

    private fun sendRemoteConsumer(usageCode: Int, androidKeyCode: Int) {
        val ip = ipInput.text.toString().trim()
        lanRemote.sendKeyCode(ip, androidKeyCode) {
            runOnUiThread { hid.sendConsumer(usageCode) }
        }
    }

    private fun renderDevices(list: List<DiscoveredDevice>) {
        devicesContainer.removeAllViews()
        if (list.isEmpty()) {
            val empty = TextView(this).apply {
                text = "لم تظهر شاشات بعد — اضغط بحث أو أدخل IP"
                setTextColor(UiEffects.silverMuted)
                textSize = 12f
            }
            devicesContainer.addView(empty)
            return
        }

        for (dev in list) {
            val chip = tactileButton("${if (dev.transport == "BT") "📶" else "📡"} ${dev.name}\n${dev.address}") {
                if (dev.transport == "WIFI") {
                    val cleanIp = dev.address.substringBefore(":")
                    ipInput.setText(cleanIp)
                    prefs.edit().putString("last_tv_ip", cleanIp).apply()
                }
                statusText.text = "تم تحديد: ${dev.name} (${dev.address})"
                Toast.makeText(this, "تم اختيار ${dev.name}", Toast.LENGTH_SHORT).show()
            }.apply {
                textSize = 11f
                setPadding(18, 8, 18, 8)
            }
            devicesContainer.addView(chip, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, 105).apply {
                setMargins(0, 0, 10, 0)
            })
        }
    }

    private fun showRemoteTab() {
        contentFrame.removeAllViews()
        val scroll = ScrollView(this)
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(4, 10, 4, 16)
        }

        val topRow = LinearLayout(this).apply { weightSum = 2f }
        topRow.addView(
            tactileButton("⏻ تشغيل/إيقاف", danger = true) { sendRemoteConsumer(0x0030, 26) },
            LinearLayout.LayoutParams(0, 132, 1f).apply { setMargins(8, 6, 8, 10) }
        )
        topRow.addView(
            tactileButton("🔇 كتم") { sendRemoteConsumer(0x00E2, 164) },
            LinearLayout.LayoutParams(0, 132, 1f).apply { setMargins(8, 6, 8, 10) }
        )
        layout.addView(topRow)

        layout.addView(
            tactileButton("▲") { sendRemoteKey(0x52, 19) },
            LinearLayout.LayoutParams(220, 136).apply { setMargins(0, 12, 0, 8) }
        )

        val midRow = LinearLayout(this).apply { gravity = Gravity.CENTER }
        midRow.addView(tactileButton("◀") { sendRemoteKey(0x50, 21) }, LinearLayout.LayoutParams(184, 136).apply { setMargins(8, 0, 8, 0) })
        midRow.addView(tactileButton("OK", accentGold = true) { sendRemoteKey(0x28, 23) }, LinearLayout.LayoutParams(188, 136).apply { setMargins(8, 0, 8, 0) })
        midRow.addView(tactileButton("▶") { sendRemoteKey(0x4F, 22) }, LinearLayout.LayoutParams(184, 136).apply { setMargins(8, 0, 8, 0) })
        layout.addView(midRow)

        layout.addView(
            tactileButton("▼") { sendRemoteKey(0x51, 20) },
            LinearLayout.LayoutParams(220, 136).apply { setMargins(0, 8, 0, 18) }
        )

        val navRow = LinearLayout(this).apply { weightSum = 3f }
        navRow.addView(tactileButton("↩ رجوع") { sendRemoteConsumer(0x0224, 4) }, LinearLayout.LayoutParams(0, 126, 1f).apply { setMargins(6, 6, 6, 6) })
        navRow.addView(tactileButton("⌂ الرئيسية") { sendRemoteConsumer(0x0223, 3) }, LinearLayout.LayoutParams(0, 126, 1f).apply { setMargins(6, 6, 6, 6) })
        navRow.addView(tactileButton("⏯ تشغيل") { sendRemoteConsumer(0x00CD, 85) }, LinearLayout.LayoutParams(0, 126, 1f).apply { setMargins(6, 6, 6, 6) })
        layout.addView(navRow)

        val volRow = LinearLayout(this).apply { weightSum = 2f }
        volRow.addView(tactileButton("🔊 صوت +") { sendRemoteConsumer(0x00E9, 24) }, LinearLayout.LayoutParams(0, 126, 1f).apply { setMargins(8, 12, 8, 8) })
        volRow.addView(tactileButton("🔉 صوت -") { sendRemoteConsumer(0x00EA, 25) }, LinearLayout.LayoutParams(0, 126, 1f).apply { setMargins(8, 12, 8, 8) })
        layout.addView(volRow)

        scroll.addView(layout)
        contentFrame.addView(scroll)
    }

    private fun showGamepadTab() {
        contentFrame.removeAllViews()
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(12, 12, 12, 12)
        }

        val shoulders = LinearLayout(this).apply { weightSum = 2f }
        shoulders.addView(tactileButton("L1", holdMask = 0x10), LinearLayout.LayoutParams(0, 122, 1f).apply { setMargins(8, 6, 8, 18) })
        shoulders.addView(tactileButton("R1", holdMask = 0x20), LinearLayout.LayoutParams(0, 122, 1f).apply { setMargins(8, 6, 8, 18) })
        layout.addView(shoulders)

        layout.addView(tactileButton("Y", accentGold = true, holdMask = 0x08), LinearLayout.LayoutParams(178, 138))
        val mid = LinearLayout(this).apply { gravity = Gravity.CENTER }
        mid.addView(tactileButton("X", holdMask = 0x04), LinearLayout.LayoutParams(178, 138).apply { setMargins(10, 10, 10, 10) })
        mid.addView(tactileButton("B", holdMask = 0x02), LinearLayout.LayoutParams(178, 138).apply { setMargins(10, 10, 10, 10) })
        layout.addView(mid)
        layout.addView(tactileButton("A", accentGold = true, holdMask = 0x01), LinearLayout.LayoutParams(178, 138))

        val sysRow = LinearLayout(this).apply { weightSum = 2f }
        sysRow.addView(tactileButton("SELECT", holdMask = 0x40), LinearLayout.LayoutParams(0, 114, 1f).apply { setMargins(8, 22, 8, 8) })
        sysRow.addView(tactileButton("START", holdMask = 0x80), LinearLayout.LayoutParams(0, 114, 1f).apply { setMargins(8, 22, 8, 8) })
        layout.addView(sysRow)

        contentFrame.addView(layout)
    }

    private fun showAppsTab() {
        contentFrame.removeAllViews()
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(12, 10, 12, 10)
        }

        for (name in listOf("YouTube", "Netflix", "Google Play Store", "Live TV")) {
            layout.addView(tactileButton("فتح $name") {
                sendRemoteConsumer(0x0223, 3)
                Toast.makeText(this, "تم إرسال أمر $name", Toast.LENGTH_SHORT).show()
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 118).apply { setMargins(0, 6, 0, 6) })
        }

        castUrlText = TextView(this).apply {
            text = "اختر صورة أو فيديو من الهاتف للبث عبر الواي فاي أو Hotspot"
            setTextColor(UiEffects.silverMuted)
            textSize = 13f
            setPadding(0, 20, 0, 10)
        }
        layout.addView(castUrlText)

        layout.addView(tactileButton("📁 اختيار ملف للبث", accentGold = true) {
            pickMediaLauncher.launch("*/*")
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 128).apply { setMargins(0, 4, 0, 10) })

        layout.addView(tactileButton("🔗 إعدادات العرض اللاسلكي") {
            startActivity(Intent(android.provider.Settings.ACTION_CAST_SETTINGS))
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 118))

        contentFrame.addView(layout)
    }

    override fun onDestroy() {
        discovery.stop()
        hid.stop()
        mediaServer.stop()
        UiEffects.release()
        super.onDestroy()
    }
}
