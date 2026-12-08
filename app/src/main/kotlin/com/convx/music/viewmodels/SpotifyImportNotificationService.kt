package com.convx.music.viewmodels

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
import androidx.core.content.ContextCompat
import com.convx.music.MainActivity
import com.convx.music.R

class SpotifyImportNotificationService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        createChannel()
        when (intent?.action) {
            ACTION_UPDATE -> {
                val title = intent.getStringExtra(EXTRA_TITLE).orEmpty().ifBlank { "Spotify" }
                val detail = intent.getStringExtra(EXTRA_DETAIL).orEmpty()
                val progress = intent.getIntExtra(EXTRA_PROGRESS, 0).coerceIn(0, 100)
                notificationManager().notify(NOTIFICATION_ID, buildNotification(title, detail, progress, true))
            }
            ACTION_FINISH -> {
                val success = intent.getBooleanExtra(EXTRA_SUCCESS, true)
                val detail = intent.getStringExtra(EXTRA_DETAIL)
                    ?: if (success) "All selected playlists have been imported" else "The import could not be completed"
                val notification = buildNotification(
                    if (success) "Spotify import complete" else "Spotify import stopped",
                    detail,
                    100,
                    false,
                )
                notificationManager().notify(NOTIFICATION_ID, notification)
                stopForeground(STOP_FOREGROUND_DETACH)
                stopSelf(startId)
            }
            ACTION_STOP -> {
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf(startId)
            }
            else -> {
                val notification = buildNotification(
                    "Importing Spotify playlists",
                    "Preparing selected playlists…",
                    0,
                    true,
                )
                if (Build.VERSION.SDK_INT >= 29) {
                    startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
                } else {
                    startForeground(NOTIFICATION_ID, notification)
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            notificationManager().createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Spotify import", NotificationManager.IMPORTANCE_LOW).apply {
                    description = "Shows the progress of Spotify playlist imports"
                }
            )
        }
    }

    private fun notificationManager() = getSystemService(NotificationManager::class.java)

    private fun buildNotification(title: String, detail: String, progress: Int, ongoing: Boolean): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            7412,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.convx_notification)
            .setContentTitle(title)
            .setContentText(detail)
            .setStyle(NotificationCompat.BigTextStyle().bigText(detail))
            .setProgress(100, progress, false)
            .setOngoing(ongoing)
            .setOnlyAlertOnce(true)
            .setAutoCancel(!ongoing)
            .setContentIntent(openIntent)
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "spotify_playlist_import"
        private const val NOTIFICATION_ID = 7412
        private const val ACTION_START = "com.convx.music.spotify_import.START"
        private const val ACTION_UPDATE = "com.convx.music.spotify_import.UPDATE"
        private const val ACTION_FINISH = "com.convx.music.spotify_import.FINISH"
        private const val ACTION_STOP = "com.convx.music.spotify_import.STOP"
        private const val EXTRA_TITLE = "title"
        private const val EXTRA_DETAIL = "detail"
        private const val EXTRA_PROGRESS = "progress"
        private const val EXTRA_SUCCESS = "success"

        fun start(context: Context) {
            val intent = Intent(context, SpotifyImportNotificationService::class.java).setAction(ACTION_START)
            ContextCompat.startForegroundService(context, intent)
        }

        fun update(context: Context, title: String, detail: String, progress: Int) {
            context.startService(
                Intent(context, SpotifyImportNotificationService::class.java)
                    .setAction(ACTION_UPDATE)
                    .putExtra(EXTRA_TITLE, title)
                    .putExtra(EXTRA_DETAIL, detail)
                    .putExtra(EXTRA_PROGRESS, progress)
            )
        }

        fun finish(context: Context, success: Boolean, detail: String? = null) {
            context.startService(
                Intent(context, SpotifyImportNotificationService::class.java)
                    .setAction(ACTION_FINISH)
                    .putExtra(EXTRA_SUCCESS, success)
                    .putExtra(EXTRA_DETAIL, detail)
            )
        }

        fun stop(context: Context) {
            context.startService(Intent(context, SpotifyImportNotificationService::class.java).setAction(ACTION_STOP))
        }
    }
}
