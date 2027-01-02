package com.clipforge.ai

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.os.Build
import android.os.IBinder

/**
 * Keeps the app process at foreground-service priority while MainActivity's
 * download coroutine performs the yt-dlp and FFmpeg work. The actual progress
 * notification is updated by MainActivity.
 */
class DownloadKeepAliveService : Service() {
    private val channelId = "clipforge_download_service"
    private val notificationId = 5106

    override fun onCreate() {
        super.onCreate()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                channelId,
                "Работа загрузчика ClipForge",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Служебное уведомление для продолжения загрузки в фоне"
                setShowBadge(false)
            }
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val notification = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, channelId)
        } else {
            Notification.Builder(this)
        }.setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("ClipForge • загрузка продолжается")
            .setContentText("Можно свернуть приложение — загрузка продолжится в фоне.")
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()

        startForeground(notificationId, notification)
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        getSystemService(NotificationManager::class.java).cancel(notificationId)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
