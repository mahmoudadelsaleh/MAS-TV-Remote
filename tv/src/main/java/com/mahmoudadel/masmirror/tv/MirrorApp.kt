package com.mahmoudadel.masmirror.tv

import android.app.Application

class MirrorApp : Application() {
    override fun onCreate() {
        super.onCreate()
        CrashLog.install(this)
    }
}
