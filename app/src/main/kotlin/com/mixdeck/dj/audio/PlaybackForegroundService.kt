package com.mixdeck.dj.audio

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.mixdeck.dj.MainActivity
import com.mixdeck.dj.R

class PlaybackForegroundService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            else -> {
                val statusText = intent?.getStringExtra(EXTRA_STATUS_TEXT) ?: "Audio engine active"
                val notification = buildNotification(statusText)
                val isStemTask = intent?.getBooleanExtra(EXTRA_DATA_SYNC, false) == true
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    val fgType = if (isStemTask) {
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK or ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                    } else {
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
                    }
                    startForeground(NOTIFICATION_ID, notification, fgType)
                } else {
                    startForeground(NOTIFICATION_ID, notification)
                }
            }
        }
        return START_STICKY
    }

    private fun createChannel() {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "MixDeck Engine",
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = "Keeps DJ playback, recording, and stem separation active"
                setShowBadge(false)
            }
            nm.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(statusText: String): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pi = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("MixDeck")
            .setContentText(statusText)
            .setContentIntent(pi)
            .setOngoing(true)
            .setSilent(true)
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "mixdeck_engine"
        private const val NOTIFICATION_ID = 1001
        private const val ACTION_UPDATE = "com.mixdeck.dj.action.UPDATE_FG"
        private const val ACTION_STOP = "com.mixdeck.dj.action.STOP_FG"
        private const val EXTRA_STATUS_TEXT = "status_text"
        private const val EXTRA_DATA_SYNC = "data_sync"

        fun startOrUpdate(context: Context, statusText: String, includeDataSync: Boolean = false) {
            try {
                val intent = Intent(context, PlaybackForegroundService::class.java).apply {
                    action = ACTION_UPDATE
                    putExtra(EXTRA_STATUS_TEXT, statusText)
                    putExtra(EXTRA_DATA_SYNC, includeDataSync)
                }
                context.startForegroundService(intent)
            } catch (_: Exception) {
                // Gracefully ignore if OS denies FG start in unusual background state
            }
        }

        fun stop(context: Context) {
            try {
                val intent = Intent(context, PlaybackForegroundService::class.java).apply {
                    action = ACTION_STOP
                }
                context.startService(intent)
            } catch (_: Exception) {}
        }
    }
}
