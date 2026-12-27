package com.mahmoudadel.masmirror.phone

import android.app.Application

class MirrorApp : Application() {
    override fun onCreate() {
        super.onCreate()
        try {
            StepLog.add(this, "Application.onCreate")
            CrashLog.install(this)
            // The TV client is a singleton; create it here so no screen can reach it first.
            AtvHub.get(this)
        } catch (t: Throwable) {
            try { CrashLog.write(this, android.util.Log.getStackTraceString(t)) } catch (_: Throwable) {}
        }
    }
}
