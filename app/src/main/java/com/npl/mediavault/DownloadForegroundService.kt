package com.npl.mediavault

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class DownloadForegroundService : Service() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    companion object {
        const val CHANNEL_ID = "mediavault_download_channel"
        const val NOTIF_ID = 1001
        const val EXTRA_URLS = "extra_urls"
        const val EXTRA_QUALITY = "extra_quality"
        const val EXTRA_MULTI = "extra_multi"

        fun startDownloadUrls(context: Context, urls: List<String>, quality: QualityOption, includeMulti: Boolean) {
            val intent = Intent(context, DownloadForegroundService::class.java).apply {
                putStringArrayListExtra(EXTRA_URLS, ArrayList(urls))
                putExtra(EXTRA_QUALITY, quality.name)
                putExtra(EXTRA_MULTI, includeMulti)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val urls = intent?.getStringArrayListExtra(EXTRA_URLS)?.toList().orEmpty()
        val qualityName = intent?.getStringExtra(EXTRA_QUALITY) ?: QualityOption.MAX.name
        val includeMulti = intent?.getBooleanExtra(EXTRA_MULTI, true) ?: true
        val quality = runCatching { QualityOption.valueOf(qualityName) }.getOrDefault(QualityOption.MAX)

        val notification = buildNotification("準備下載 ${urls.size} 個項目...", 0, true)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(NOTIF_ID, notification)
        }

        serviceScope.launch {
            val result = DownloadEngine.downloadUrls(
                context = applicationContext,
                urls = urls,
                quality = quality,
                includeThreadReplies = includeMulti
            ) { pct, status ->
                updateNotification(status, pct.toInt().coerceIn(0, 100), pct <= 0f)
            }

            result.onSuccess { newRecords ->
                val current = HistoryRepository.loadHistory(applicationContext)
                val merged = (newRecords + current).distinctBy { it.id }
                HistoryRepository.saveHistory(applicationContext, merged)
                val okCount = newRecords.count { it.isSuccess }
                showFinalNotification("任務結束：成功 $okCount 項（共 ${newRecords.size} 項）")
            }.onFailure { err ->
                showFinalNotification("下載中止：${err.message}")
            }
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf(startId)
        }

        return START_NOT_STICKY
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.notif_channel_name),
                NotificationManager.IMPORTANCE_LOW
            )
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(text: String, progress: Int, indeterminate: Boolean): Notification {
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(text)
            .setProgress(100, progress, indeterminate)
            .setOngoing(true)
            .build()
    }

    private fun updateNotification(text: String, progress: Int, indeterminate: Boolean) {
        val manager = getSystemService(NotificationManager::class.java)
        manager.notify(NOTIF_ID, buildNotification(text, progress, indeterminate))
    }

    private fun showFinalNotification(summary: String) {
        val manager = getSystemService(NotificationManager::class.java)
        val doneNotif = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(summary)
            .setAutoCancel(true)
            .build()
        manager.notify(NOTIF_ID + 1, doneNotif)
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
