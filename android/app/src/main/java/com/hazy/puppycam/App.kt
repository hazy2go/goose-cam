package com.hazy.puppycam

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import com.hazy.puppycam.net.Account

class App : Application() {
    lateinit var account: Account; private set

    override fun onCreate() {
        super.onCreate()
        it = this
        account = Account(this)
        getSystemService(NotificationManager::class.java).createNotificationChannels(listOf(
            NotificationChannel(CH_CAMERA, "Camera is on", NotificationManager.IMPORTANCE_LOW).apply { setShowBadge(false) },
            NotificationChannel(CH_ALERT, "Loud noises", NotificationManager.IMPORTANCE_HIGH).apply { enableVibration(true); description = "When the tablet hears something above your limit" },
            NotificationChannel(CH_STATUS, "Camera problems", NotificationManager.IMPORTANCE_HIGH).apply { description = "Camera offline, tablet battery low" },
        ))
    }

    companion object {
        lateinit var it: App; private set
        const val CH_CAMERA = "camera"; const val CH_ALERT = "noise"; const val CH_STATUS = "status"
    }
}
