package com.mahmoudadel.masmirror.tv

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import android.util.Log

/** Receives the PackageInstaller result and keeps it for the phone to read. */
class InstallResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        val message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: ""
        Log.i(TAG, "install status=$status message=$message")
        when (status) {
            PackageInstaller.STATUS_SUCCESS -> {
                InstallState.code = Wire.INSTALL_OK
                InstallState.message = "تم تثبيت النسخة الجديدة"
                InstallState.stage = "done"
            }
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)?.let { confirm ->
                        confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        try { context.startActivity(confirm) } catch (t: Throwable) { Log.w(TAG, "cannot show confirm", t) }
                    }
                } else {
                    @Suppress("DEPRECATION")
                    (intent.getParcelableExtra(Intent.EXTRA_INTENT) as? Intent)?.let { confirm ->
                        confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        try { context.startActivity(confirm) } catch (t: Throwable) { Log.w(TAG, "cannot show confirm", t) }
                    }
                }
                InstallState.code = Wire.INSTALL_CONFIRM_ON_TV
                InstallState.message = "أكد التثبيت على شاشة التلفزيون"
                InstallState.stage = "confirm_on_tv"
            }
            else -> {
                InstallState.code = Wire.INSTALL_FAILED
                InstallState.message = message.ifEmpty { "فشل التثبيت (كود $status)" }
                InstallState.stage = "failed"
            }
        }
    }

    companion object {
        private const val TAG = "MasMirrorTv/Install"
    }
}
