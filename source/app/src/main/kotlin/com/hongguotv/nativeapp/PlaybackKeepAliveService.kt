package com.hongguotv.nativeapp

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.os.IBinder

/**
 * 播放前台服务：让 ExoPlayer 在锁屏 / 息屏 / 退到后台时继续播放，
 * 并把上一集、暂停播放、下一集暴露到锁屏媒体控制区。
 *
 * 播放器仍然由 MainActivity 持有，服务只负责保活、MediaSession 与通知，
 * 控制指令通过同进程的 [PlaybackControlBus] 回到 Activity。
 */
class PlaybackKeepAliveService : Service() {
    companion object {
        private const val CHANNEL = "playback_keep_alive"
        private const val NOTIFICATION_ID = 2101
        const val ACTION_START = "com.hongguotv.nativeapp.PLAYBACK_START"
        const val ACTION_STOP = "com.hongguotv.nativeapp.PLAYBACK_STOP"
        const val ACTION_SHUTDOWN = "com.hongguotv.nativeapp.PLAYBACK_SHUTDOWN"
        const val ACTION_TOGGLE = "com.hongguotv.nativeapp.PLAYBACK_TOGGLE"
        const val ACTION_PREV = "com.hongguotv.nativeapp.PLAYBACK_PREV"
        const val ACTION_NEXT = "com.hongguotv.nativeapp.PLAYBACK_NEXT"

        @Volatile
        var running = false
            private set

        @Volatile
        private var instance: PlaybackKeepAliveService? = null

        fun start(context: Context) {
            if (running) return
            val intent = Intent(context, PlaybackKeepAliveService::class.java).setAction(ACTION_START)
            if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(intent)
            else context.startService(intent)
        }

        fun stop(context: Context) {
            if (!running) return
            context.startService(Intent(context, PlaybackKeepAliveService::class.java).setAction(ACTION_SHUTDOWN))
        }

        fun update(
            title: String,
            episode: Int,
            duration: Long,
            position: Long,
            playing: Boolean,
            hasPrev: Boolean,
            hasNext: Boolean,
        ) {
            instance?.update(title, episode, duration, position, playing, hasPrev, hasNext)
        }
    }

    private lateinit var session: MediaSession
    private var foregroundStarted = false
    private var currentTitle = "唐三果"
    private var currentEpisode = 0
    private var currentDuration = 0L
    private var currentPosition = 0L
    private var playing = true
    private var hasPrev = false
    private var hasNext = false

    override fun onCreate() {
        super.onCreate()
        instance = this
        running = true
        createChannel()
        session =
            MediaSession(this, "tangsanguo-playback").apply {
                setCallback(
                    object : MediaSession.Callback() {
                        override fun onPlay() = PlaybackControlBus.play()
                        override fun onPause() = PlaybackControlBus.pause()
                        override fun onSkipToPrevious() = PlaybackControlBus.previous()
                        override fun onSkipToNext() = PlaybackControlBus.next()
                        override fun onStop() = PlaybackControlBus.stop()
                    },
                )
                isActive = true
            }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                PlaybackControlBus.stop()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_SHUTDOWN -> {
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_TOGGLE -> PlaybackControlBus.toggle()
            ACTION_PREV -> PlaybackControlBus.previous()
            ACTION_NEXT -> PlaybackControlBus.next()
        }
        if (!foregroundStarted) {
            startForeground(NOTIFICATION_ID, buildNotification())
            foregroundStarted = true
        }
        return START_STICKY
    }

    override fun onDestroy() {
        running = false
        if (instance === this) instance = null
        session.isActive = false
        session.release()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun update(
        title: String,
        episode: Int,
        duration: Long,
        position: Long,
        playing: Boolean,
        hasPrev: Boolean,
        hasNext: Boolean,
    ) {
        currentTitle = title
        currentEpisode = episode
        currentDuration = duration.coerceAtLeast(0)
        currentPosition = position.coerceAtLeast(0)
        this.playing = playing
        this.hasPrev = hasPrev
        this.hasNext = hasNext
        session.setMetadata(
            MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, title)
                .putString(MediaMetadata.METADATA_KEY_ARTIST, "第 ${episode + 1} 集")
                .putLong(MediaMetadata.METADATA_KEY_DURATION, currentDuration)
                .build(),
        )
        session.setPlaybackState(
            PlaybackState.Builder()
                .setActions(
                    PlaybackState.ACTION_PLAY or
                        PlaybackState.ACTION_PAUSE or
                        PlaybackState.ACTION_PLAY_PAUSE or
                        PlaybackState.ACTION_SKIP_TO_PREVIOUS or
                        PlaybackState.ACTION_SKIP_TO_NEXT or
                        PlaybackState.ACTION_STOP,
                )
                .setState(
                    if (playing) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED,
                    currentPosition,
                    if (playing) 1f else 0f,
                )
                .build(),
        )
        if (foregroundStarted) {
            (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager)
                .notify(NOTIFICATION_ID, buildNotification())
        }
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT < 26) return
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, "后台播放", NotificationManager.IMPORTANCE_LOW).apply {
                description = "锁屏与息屏时继续播放短剧"
                setShowBadge(false)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            },
        )
    }

    private fun buildNotification(): Notification {
        val content =
            PendingIntent.getActivity(
                this,
                0,
                Intent(this, MainActivity::class.java).apply {
                    action = Intent.ACTION_MAIN
                    addCategory(Intent.CATEGORY_LAUNCHER)
                    flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        fun action(code: String, request: Int): PendingIntent =
            PendingIntent.getService(
                this,
                request,
                Intent(this, PlaybackKeepAliveService::class.java).setAction(code),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        val builder =
            if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, CHANNEL)
            else Notification.Builder(this)
        builder
            .setSmallIcon(R.drawable.ic_stat_play)
            .setContentTitle(currentTitle)
            .setContentText("第 ${currentEpisode + 1} 集 · ${if (playing) "正在播放" else "已暂停"}")
            .setContentIntent(content)
            .setDeleteIntent(action(ACTION_STOP, 9))
            .setCategory(Notification.CATEGORY_TRANSPORT)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setOngoing(playing)
            .addAction(
                Notification.Action.Builder(
                    android.R.drawable.ic_media_previous,
                    "上一集",
                    action(ACTION_PREV, 1),
                ).build(),
            )
            .addAction(
                Notification.Action.Builder(
                    if (playing) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play,
                    if (playing) "暂停" else "播放",
                    action(ACTION_TOGGLE, 2),
                ).build(),
            )
            .addAction(
                Notification.Action.Builder(
                    android.R.drawable.ic_media_next,
                    "下一集",
                    action(ACTION_NEXT, 3),
                ).build(),
            )
            .setStyle(
                Notification.MediaStyle()
                    .setMediaSession(session.sessionToken)
                    .setShowActionsInCompactView(0, 1, 2),
            )
        if (currentDuration > 0) builder.setProgress(1000, (currentPosition * 1000 / currentDuration).toInt().coerceIn(0, 1000), false)
        return builder.build()
    }
}

/** 同进程控制总线：服务 / 通知 / 锁屏按钮 -> Activity 播放器。 */
object PlaybackControlBus {
    @Volatile var onPlay: (() -> Unit)? = null
    @Volatile var onPause: (() -> Unit)? = null
    @Volatile var onNext: (() -> Unit)? = null
    @Volatile var onPrevious: (() -> Unit)? = null
    @Volatile var onStop: (() -> Unit)? = null

    fun play() {
        onPlay?.invoke()
    }

    fun pause() {
        onPause?.invoke()
    }

    fun toggle() {
        onToggle?.invoke() ?: onPause?.invoke()
    }

    fun next() {
        onNext?.invoke()
    }

    fun previous() {
        onPrevious?.invoke()
    }

    fun stop() {
        onStop?.invoke()
    }

    /** Activity 注册的精确切换，避免服务猜测当前状态。 */
    @Volatile var onToggle: (() -> Unit)? = null
}
