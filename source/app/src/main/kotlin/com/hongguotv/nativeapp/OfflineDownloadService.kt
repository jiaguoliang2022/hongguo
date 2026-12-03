// SPDX-License-Identifier: GPL-3.0-only
package com.hongguotv.nativeapp

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.IBinder
import com.hongguotv.core.ContentRepository
import android.os.Looper

/** Keeps the queue alive while the app is in the background and mirrors progress in the shade. */
class OfflineDownloadService : Service() {
    private var listener: (() -> Unit)? = null
    private val main = Handler(Looper.getMainLooper())

    override fun onCreate() {
        super.onCreate()
        instance = this
        createChannel()
        OfflineDownloads.init(applicationContext)
        CodecCapabilities.init(this)
        ContentRepository.deviceStore = PreferencesPlayerDeviceStore(
            getSharedPreferences("native-player-device", MODE_PRIVATE)
        )
        val onChange = {
            refresh(applicationContext)
        }
        listener = onChange
        OfflineDownloads.addListener(onChange)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(NOTIFICATION_ID, notification())
        OfflineDownloads.startQueued()
        refresh(applicationContext)
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        listener?.let { OfflineDownloads.removeListener(it) }
        listener = null
        if (instance === this) instance = null
        super.onDestroy()
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT < 26) return
        val manager = getSystemService(NotificationManager::class.java)
        val channel = NotificationChannel(
            CHANNEL,
            "离线下载",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "显示唐三果的下载队列与进度"
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    private fun notification(): Notification {
        val active = OfflineDownloads.activeTask()
        val completed = OfflineDownloads.completedCount()
        val builder = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, CHANNEL) else Notification.Builder(this)
        val open = PendingIntent.getActivity(
            this,
            0,
            Intent(this, DownloadManagerActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        builder
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(if (active != null) "正在下载 · ${active.label}" else "离线下载")
            .setContentText(
                when {
                    active != null && active.totalBytes > 0 ->
                        "${active.title} · ${(active.progress * 100).toInt()}% · 已完成 $completed 集"
                    active != null -> "${active.title} · 正在准备"
                    OfflineDownloads.hasActive() -> "下载队列处理中 · 已完成 $completed 集"
                    else -> "已完成 $completed 集，点此管理离线缓存"
                }
            )
            .setContentIntent(open)
            .setOngoing(active != null || OfflineDownloads.hasActive())
            .setOnlyAlertOnce(true)
        if (active != null && active.totalBytes > 0) {
            builder.setProgress(100, (active.progress * 100).toInt(), false)
        } else {
            builder.setProgress(0, 0, true)
        }
        return builder.build()
    }

    companion object {
        private const val CHANNEL = "offline-download"
        private const val NOTIFICATION_ID = 4101
        @Volatile private var instance: OfflineDownloadService? = null

        fun start(context: Context) {
            try {
                val intent = Intent(context, OfflineDownloadService::class.java)
                if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(intent)
                else context.startService(intent)
            } catch (_: Exception) {
                // A background start can be denied; the in-process queue retries when the app returns.
            }
        }

        fun refresh(context: Context) {
            val service = instance ?: return
            service.main.post {
                try {
                    if (!OfflineDownloads.hasActive()) {
                        service.stopForeground(true)
                        service.stopSelf()
                        return@post
                    }
                    service.startForeground(NOTIFICATION_ID, service.notification())
                } catch (_: Exception) {
                }
            }
        }
    }
}
