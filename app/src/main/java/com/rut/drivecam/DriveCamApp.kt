package com.rut.drivecam

import android.app.Application

class DriveCamApp : Application() {
    override fun onCreate() {
        super.onCreate()
        AppLog.init(this)
        AppLog.installCrashHandler(this)
    }
}
