// SPDX-License-Identifier: GPL-3.0-only
package com.hongguotv.nativeapp

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import com.hongguotv.core.ContentRepository
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 预约提醒：只在本地检查内容站点的公开数据，不走任何自有服务器。
 * 已预约的剧一旦能取到分集（即已上线），就发一条本机通知并把该条标记为已提醒。
 */
internal object ReservationCenter {
    const val CHANNEL = "reservation_ready"
    private const val ALARM_STARTED = "reservation_alarm_started"
    private val running = AtomicBoolean(false)

    fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT < 26) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL) != null) return
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, "预约上线提醒", NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "预约的短剧上线时提醒你"
                enableVibration(true)
            }
        )
    }

    /** 每 6 小时醒一次；系统重启后由开机广播补挂。 */
    fun schedule(context: Context) {
        val manager = context.getSystemService(AlarmManager::class.java) ?: return
        val pending =
            PendingIntent.getBroadcast(
                context, 7301,
                Intent(context, ReservationAlarmReceiver::class.java).setAction(ReservationAlarmReceiver.ACTION_CHECK),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        val first = System.currentTimeMillis() + 20 * 60 * 1000L
        runCatching {
            manager.setInexactRepeating(AlarmManager.RTC, first, AlarmManager.INTERVAL_HOUR * 6, pending)
        }
        context.getSharedPreferences("reservations", Context.MODE_PRIVATE)
            .edit().putBoolean(ALARM_STARTED, true).apply()
    }

    /** 通知被点开：直接落到那部剧的详情。 */
    fun openSeriesId(intent: Intent?): String? =
        intent?.getStringExtra(EXTRA_SERIES_ID)?.takeIf { it.isNotBlank() }

    fun notifyReady(context: Context, reservation: WatchReservation) {
        ensureChannel(context)
        val intent =
            Intent(context, MainActivity::class.java).apply {
                action = Intent.ACTION_VIEW
                putExtra(EXTRA_SERIES_ID, reservation.id)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
        val pending =
            PendingIntent.getActivity(
                context, reservation.id.hashCode(), intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        val notification =
            NotificationCompat.Builder(context, CHANNEL)
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle("《${reservation.title}》上线了")
                .setContentText(if (reservation.note.isBlank()) "你预约的剧已经可以看了，点开直接进详情" else reservation.note)
                .setAutoCancel(true)
                .setContentIntent(pending)
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                .build()
        runCatching {
            (context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager)
                .notify(reservation.id.hashCode(), notification)
        }
    }

    /** 检查所有未提醒的预约；只在后台线程调用。 */
    fun check(context: Context) {
        if (!running.compareAndSet(false, true)) return
        try {
            val book = ReservationBook(context)
            val pending = book.active().filter { !it.notified }
            if (pending.isEmpty()) return
            val repository = ContentRepository()
            pending.take(30).forEach { reservation ->
                val online =
                    runCatching { repository.detail(reservation.id).episodes.isNotEmpty() }
                        .getOrDefault(false)
                if (!online) return@forEach
                book.markNotified(reservation.id)
                notifyReady(context, reservation)
            }
        } finally {
            running.set(false)
        }
    }

    const val EXTRA_SERIES_ID = "reservation_series_id"
}

/** 预约巡检闹钟入口；顺带处理开机后重新挂上闹钟。 */
class ReservationAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        when (intent?.action) {
            Intent.ACTION_BOOT_COMPLETED -> ReservationCenter.schedule(context)
            ACTION_CHECK -> {
                val pending = goAsync()
                Thread({
                    try {
                        ReservationCenter.check(context)
                    } finally {
                        pending.finish()
                    }
                }, "tangsanguo-reservation-check").apply { isDaemon = true }.start()
            }
        }
    }

    companion object {
        const val ACTION_CHECK = "com.hongguotv.nativeapp.RESERVATION_CHECK"
    }
}
