package com.mahmoudadel.masmirror.phone

import android.app.Application

class MirrorApp : Application() {
    override fun onCreate() {
        super.onCreate()
        CrashLog.install(this)
    }
}
