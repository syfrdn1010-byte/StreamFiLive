package com.streamfi.live.streaming

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.streamfi.live.R
import com.streamfi.live.StreamFiApp
import com.streamfi.live.ui.MainActivity

/**
 * Foreground service keeping camera, microphone, and MediaProjection (Screen Capture Live Game)
 * active while streaming or recording, even when user switches to a game app.
 */
class LiveStreamService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_START, ACTION_UPDATE -> {
                val title = intent.getStringExtra(EXTRA_TITLE) ?: "StreamFi Live Aktif"
                val text = intent.getStringExtra(EXTRA_TEXT) ?: "Siaran langsung sedang berjalan..."
                val withMediaProjection = intent.getBooleanExtra(EXTRA_MEDIA_PROJECTION, false)
                val notification = buildNotification(title, text)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    val types = when {
                        Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && withMediaProjection ->
                            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION or
                                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                        Build.VERSION.SDK_INT >= Build.VERSION_CODES.R ->
                            ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA or
                                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                        withMediaProjection -> ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
                        else -> 0
                    }
                    startForeground(NOTIFICATION_ID, notification, types)
                } else {
                    startForeground(NOTIFICATION_ID, notification)
                }
            }
        }
        return START_STICKY
    }

    private fun buildNotification(title: String, text: String): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pendingOpen = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, StreamFiApp.CHANNEL_LIVE_STREAM)
            .setSmallIcon(R.drawable.ic_broadcast)
            .setContentTitle(title)
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(pendingOpen)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    companion object {
        private const val NOTIFICATION_ID = 1042
        const val ACTION_START = "com.streamfi.live.ACTION_START"
        const val ACTION_UPDATE = "com.streamfi.live.ACTION_UPDATE"
        const val ACTION_STOP = "com.streamfi.live.ACTION_STOP"
        const val EXTRA_TITLE = "extra_title"
        const val EXTRA_TEXT = "extra_text"
        const val EXTRA_MEDIA_PROJECTION = "extra_media_projection"

        fun startOrUpdate(
            context: Context,
            title: String,
            text: String,
            mediaProjection: Boolean = false
        ) {
            val intent = Intent(context, LiveStreamService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_TITLE, title)
                putExtra(EXTRA_TEXT, text)
                putExtra(EXTRA_MEDIA_PROJECTION, mediaProjection)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: Context) {
            val intent = Intent(context, LiveStreamService::class.java).apply {
                action = ACTION_STOP
            }
            runCatching { context.startService(intent) }
        }
    }
}
