// SPDX-License-Identifier: GPL-3.0-only
package com.hongguotv.nativeapp

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.hongguotv.core.AppUpdate
import com.hongguotv.core.AppUpdateRepository
import java.io.File

/**
 * 更新包下载改成前台服务：切后台、息屏、锁屏都不会被系统掐掉，
 * 这样“下到一半卡住”就不会再发生在 Activity 被回收的时机上。
 */
class UpdateDownloadService : Service() {

    companion object {
        const val ACTION_START = "com.hongguotv.nativeapp.UPDATE_START"
        const val ACTION_CANCEL = "com.hongguotv.nativeapp.UPDATE_CANCEL"
        private const val CHANNEL = "app_update_download"
        private const val NOTIFICATION_ID = 4101
        private const val EXTRA_VERSION_CODE = "versionCode"
        private const val EXTRA_VERSION_NAME = "versionName"
        private const val EXTRA_MIN_SDK = "minSdk"
        private const val EXTRA_FILE_NAME = "fileName"
        private const val EXTRA_SIZE = "size"
        private const val EXTRA_SHA = "sha256"
        private const val EXTRA_URL = "url"
        private const val EXTRA_MIRRORS = "mirrors"
        private const val EXTRA_ROUTE = "route"

        fun start(context: Context, update: AppUpdate, route: String) {
            val intent =
                Intent(context, UpdateDownloadService::class.java).apply {
                    action = ACTION_START
                    putExtra(EXTRA_VERSION_CODE, update.versionCode)
                    putExtra(EXTRA_VERSION_NAME, update.versionName)
                    putExtra(EXTRA_MIN_SDK, update.minSdk)
                    putExtra(EXTRA_FILE_NAME, update.fileName)
                    putExtra(EXTRA_SIZE, update.size)
                    putExtra(EXTRA_SHA, update.sha256)
                    putExtra(EXTRA_URL, update.url)
                    putStringArrayListExtra(EXTRA_MIRRORS, ArrayList(update.mirrors))
                    putExtra(EXTRA_ROUTE, route)
                }
            if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(intent)
            else context.startService(intent)
        }

        fun cancel(context: Context) {
            runCatching {
                context.startService(
                    Intent(context, UpdateDownloadService::class.java).setAction(ACTION_CANCEL)
                )
            }
        }
    }

    private var job: Thread? = null
    private var repository: AppUpdateRepository? = null
    private var lastNotificationAt = 0L
    private var finished = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_CANCEL) {
            UpdateDownloadHub.fail("下载已取消", cancelled = true)
            repository?.cancel()
            job?.interrupt()
            stopSelf()
            return START_NOT_STICKY
        }
        if (intent == null) {
            stopSelf()
            return START_NOT_STICKY
        }
        val update =
            AppUpdate(
                versionCode = intent.getLongExtra(EXTRA_VERSION_CODE, 0),
                versionName = intent.getStringExtra(EXTRA_VERSION_NAME).orEmpty(),
                minSdk = intent.getIntExtra(EXTRA_MIN_SDK, 21),
                fileName = intent.getStringExtra(EXTRA_FILE_NAME).orEmpty(),
                size = intent.getLongExtra(EXTRA_SIZE, 0),
                sha256 = intent.getStringExtra(EXTRA_SHA).orEmpty(),
                url = intent.getStringExtra(EXTRA_URL).orEmpty(),
                mirrors = intent.getStringArrayListExtra(EXTRA_MIRRORS) ?: emptyList(),
            )
        if (update.versionCode <= 0 || update.url.isBlank()) {
            stopSelf()
            return START_NOT_STICKY
        }
        begin(update, intent.getStringExtra(EXTRA_ROUTE) ?: "auto")
        return START_NOT_STICKY
    }

    private fun begin(update: AppUpdate, route: String) {
        if (job != null) return
        createChannel()
        startForeground(NOTIFICATION_ID, notification(update, 0, "准备下载"))
        UpdateDownloadHub.begin(update)
        val repo = AppUpdateRepository(Build.VERSION.SDK_INT, { route })
        repository = repo
        val target = File(cacheDir, "updates/update.apk").apply { parentFile?.mkdirs() }
        job =
            Thread({
                var failure: String? = null
                try {
                    var lastShown = -1
                    repo.download(update, target) { value ->
                        val shown = value.coerceIn(0, 100)
                        if (shown != lastShown) {
                            lastShown = shown
                            UpdateDownloadHub.progress(shown)
                            notifyProgress(update, shown)
                        }
                    }
                } catch (e: Throwable) {
                    failure = e.message ?: "下载失败"
                } finally {
                    finished = true
                    closeQuietly(repo)
                    if (failure == null) UpdateDownloadHub.complete()
                    else UpdateDownloadHub.fail(failure!!, cancelled = failure.contains("取消"))
                    stopSelf()
                }
            }, "tangsanguo-update-download").apply { isDaemon = true; start() }
    }

    private fun closeQuietly(repo: AppUpdateRepository) {
        runCatching { repo.close() }
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT < 26) return
        val manager = getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL) != null) return
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, "软件更新下载", NotificationManager.IMPORTANCE_LOW).apply {
                setShowBadge(false)
                enableVibration(false)
            }
        )
    }

    private fun notifyProgress(update: AppUpdate, percent: Int) {
        val now = System.currentTimeMillis()
        // 通知更新不要太频繁，1% 或 1.5 秒一次即可，避免低配电视刷通知掉帧。
        if (percent != 100 && now - lastNotificationAt < 1500) return
        lastNotificationAt = now
        val mb = String.format("%.0f", update.size * percent / 100.0 / 1048576.0)
        val total = String.format("%.0f", update.size / 1048576.0)
        runCatching {
            (getSystemService(NOTIFICATION_SERVICE) as NotificationManager)
                .notify(NOTIFICATION_ID, notification(update, percent, "已下载 $mb MB / $total MB"))
        }
    }

    private fun notification(update: AppUpdate, percent: Int, text: String): Notification {
        val builder =
            NotificationCompat.Builder(this, CHANNEL)
                .setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentTitle("正在下载 ${update.versionName}")
                .setContentText(text)
                .setOngoing(percent < 100)
                .setOnlyAlertOnce(true)
                .setPriority(NotificationCompat.PRIORITY_LOW)
        if (percent in 1..99) builder.setProgress(100, percent, false)
        else builder.setProgress(0, 0, percent == 0)
        return builder.build()
    }

    override fun onDestroy() {
        if (!finished) {
            repository?.cancel()
            job?.interrupt()
            UpdateDownloadHub.fail("下载被系统中断，可重试（已下载部分会续传）")
        }
        super.onDestroy()
    }
}

/** Service 与界面之间的进度总线；只在本进程内使用。 */
internal object UpdateDownloadHub {
    interface Listener {
        fun onUpdate(percent: Int)
        fun onFinished(error: String?, cancelled: Boolean)
    }

    @Volatile private var listener: Listener? = null
    @Volatile var percent: Int = 0
        private set
    @Volatile var running: Boolean = false
        private set
    @Volatile var update: AppUpdate? = null
        private set

    fun listen(target: Listener) {
        listener = target
    }

    fun clear(target: Listener) {
        if (listener === target) listener = null
    }

    fun begin(next: AppUpdate) {
        update = next
        percent = 0
        running = true
    }

    fun progress(value: Int) {
        percent = value
        listener?.onUpdate(value)
    }

    fun complete() {
        running = false
        percent = 100
        listener?.onFinished(null, false)
    }

    fun fail(message: String, cancelled: Boolean = false) {
        running = false
        listener?.onFinished(message, cancelled)
    }
}
