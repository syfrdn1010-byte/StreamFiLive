package com.streamfi.live

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.Build

class StreamFiApp : Application() {

    override fun onCreate() {
        super.onCreate()
        createNotificationChannels()
    }

    private fun createNotificationChannels() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_LIVE_STREAM,
                getString(R.string.channel_live_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.channel_live_desc)
                setShowBadge(false)
            }
            val manager = getSystemService(NotificationManager::class.java)
            manager?.createNotificationChannel(channel)
        }
    }

    companion object {
        const val CHANNEL_LIVE_STREAM = "streamfi_live_channel"
    }
}
