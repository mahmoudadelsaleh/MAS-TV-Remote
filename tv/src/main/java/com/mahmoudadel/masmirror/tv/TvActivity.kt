package com.mahmoudadel.masmirror.tv

import android.app.Activity
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.util.Log

/**
 * Invisible entry point. It has no UI at all: it either raises the system screen-capture
 * consent dialog, or opens one of the app's settings screens for the phone, and finishes.
 *
 * The app has no launcher icon; the phone reaches this activity through the Android TV
 * Remote protocol with a masmirror:// app link.
 */
class TvActivity : Activity() {
    private var askedConsent = false
    /** True when the consent dialog was raised for the fast (MJPEG) path. */
    private var pendingFast = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        handle(intent)
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        if (intent != null) handle(intent)
    }

    private fun handle(intent: Intent?) = try {
        dispatch(intent)
    } catch (t: Throwable) {
        android.util.Log.e(TAG, "launch failed", t)
        finish()
    }

    private fun dispatch(intent: Intent?) {
        val data: Uri? = intent?.data
        val host = data?.host
        Log.i(TAG, "launched host=$host")
        when {
            host == "settings" -> {
                openSettings(data?.getQueryParameter("screen"))
                finish()
            }
            host == "update" -> {
                UpdateService.start(this)
                finish()
            }
            host == "mjpeg" -> requestCapture(fast = true)
            else -> requestCapture()
        }
    }

    private fun requestCapture(fast: Boolean = false) {
        pendingFast = fast
        if (fast) {
            if (MjpegHub.running) {
                // Fast mode is already serving: nothing must appear on the TV.
                finish()
                return
            }
        } else if (CaptureService.state.running) {
            // Already capturing: nothing must appear on the TV.
            finish()
            return
        }
        if (askedConsent) return
        askedConsent = true
        val mpm = getSystemService(MediaProjectionManager::class.java)
        try {
            @Suppress("DEPRECATION")
            startActivityForResult(mpm.createScreenCaptureIntent(), REQUEST_CAPTURE)
        } catch (t: Throwable) {
            Log.e(TAG, "cannot show the capture consent dialog", t)
            finish()
        }
    }

    @Deprecated("Framework result API keeps this app free of AndroidX")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQUEST_CAPTURE) return
        if (resultCode == RESULT_OK && data != null) {
            if (pendingFast) {
                MjpegService.start(this, resultCode, data)
            } else {
                start(this, resultCode, data)
            }
        } else {
            Log.i(TAG, "capture consent denied")
        }
        // The service owns everything from here; this activity must not stay on screen.
        finish()
    }

    private fun openSettings(screen: String?) {
        val intent = when (screen) {
            "overlay" -> Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName")
            )
            "install" -> Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:$packageName")
            )
            else -> Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))
        }
        if (screen == "appinfo" || Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            intent.action = Settings.ACTION_APPLICATION_DETAILS_SETTINGS
            intent.data = Uri.parse("package:$packageName")
        }
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            startActivity(intent)
        } catch (t: Throwable) {
            Log.w(TAG, "cannot open settings $screen", t)
        }
    }

    companion object {
        private const val TAG = "MasMirrorTv/Activity"
        private const val REQUEST_CAPTURE = 1001

        fun start(context: android.content.Context, resultCode: Int, data: Intent) {
            val intent = Intent(context, CaptureService::class.java)
                .setAction(CaptureService.ACTION_START)
                .putExtra(CaptureService.EXTRA_RESULT_CODE, resultCode)
                .putExtra(CaptureService.EXTRA_RESULT_DATA, data)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }
    }
}
