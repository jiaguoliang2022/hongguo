// SPDX-License-Identifier: GPL-3.0-only
package com.hongguotv.nativeapp.mpv

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView

/**
 * 可选 MPV 内核播放页。
 *
 * 只在 ExoPlayer 解不了片源时由播放失败面板拉起，或用户主动选择 MPV 内核时进入。
 * 页面自带最简控制条：播放/暂停、拖动、倍速、重试。弹幕与下载仍由主播放器负责，
 * 两条链路互不抢状态，避免把现有播放器改坏。
 */
class MpvPlayerActivity : Activity() {
    companion object {
        const val EXTRA_URL = "mpv_url"
        const val EXTRA_TITLE = "mpv_title"
        const val EXTRA_POSITION = "mpv_position"
        const val EXTRA_EPISODE = "mpv_episode"
        const val EXTRA_PHONE = "mpv_phone"
    }

    private val main = Handler(Looper.getMainLooper())
    private var engine: MpvEngine? = null
    private var videoView: MpvVideoView? = null
    private var root: FrameLayout? = null
    private var topBar: View? = null
    private var bottomBar: View? = null
    private var centerButton: TextView? = null
    private var playButton: TextView? = null
    private var seekBar: SeekBar? = null
    private var timeLabel: TextView? = null
    private var speedButton: TextView? = null
    private var statusLabel: TextView? = null
    private var titleLabel: TextView? = null

    private var durationMs = 0L
    private var positionMs = 0L
    private var pendingSeek = 0L
    private var paused = false
    private var ended = false
    private var videoW = 0
    private var videoH = 0
    private var speed = 1f
    private var controlsVisible = true
    private var dragging = false
    private var hasRendered = false
    private var startPosition = 0L
    private var failed = false
    private var probeOnly = false

    private val hideControls = Runnable { setControlsVisible(false) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.setBackgroundDrawableResource(android.R.color.black)
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility =
            View.SYSTEM_UI_FLAG_FULLSCREEN or
                View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
                View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION

        val url = intent.getStringExtra(EXTRA_URL).orEmpty()
        startPosition = intent.getLongExtra(EXTRA_POSITION, 0).coerceAtLeast(0)
        pendingSeek = startPosition

        buildUi()
        if (url.isBlank()) {
            // 自检入口：只初始化内核与 GL 渲染上下文，不加载片源。
            probeOnly = true
            val probe = MpvEngine(
                onEvent = { name, value -> handleEvent(name, value) },
                onRender = { videoView?.requestRender() },
            )
            engine = probe
            centerButton?.visibility = View.GONE
            bottomBar?.visibility = View.GONE
            if (probe.isValid) {
                showStatus("MPV 内核已加载\narm64 + armeabi-v7a 双架构就绪")
            } else {
                showStatus("MPV 内核加载失败")
            }
            return
        }
        createEngine(url)
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt().coerceAtLeast(1)

    private fun buildUi() {
        val container = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        root = container
        setContentView(container)

        val view = MpvVideoView(this) { engine }
        videoView = view
        container.addView(
            view,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            ).apply { gravity = Gravity.CENTER },
        )

        topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(10), dp(16), dp(26))
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(Color.argb(190, 0, 0, 0), Color.TRANSPARENT),
            )
        }.also { bar ->
            val back = TextView(this).apply {
                text = "‹"
                textSize = 30f
                setTextColor(Color.WHITE)
                gravity = Gravity.CENTER
                isClickable = true
                contentDescription = "返回"
                setOnClickListener { finish() }
                setPadding(dp(8), 0, dp(8), 0)
            }
            bar.addView(back, LinearLayout.LayoutParams(dp(48), dp(48)))
            titleLabel = TextView(this).apply {
                text = intent.getStringExtra(EXTRA_TITLE).orEmpty().ifBlank { "MPV 播放" }
                textSize = 15f
                setTextColor(Color.WHITE)
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
            }
            bar.addView(titleLabel, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            val tag = TextView(this).apply {
                text = "MPV"
                textSize = 11f
                setTextColor(Color.rgb(255, 106, 74))
                setPadding(dp(8), dp(3), dp(8), dp(3))
                background = GradientDrawable().apply {
                    cornerRadius = dp(7).toFloat()
                    setColor(Color.argb(36, 255, 106, 74))
                    setStroke(dp(1), Color.argb(90, 255, 106, 74))
                }
            }
            bar.addView(tag)
        }
        container.addView(
            topBar,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { gravity = Gravity.TOP },
        )

        centerButton = TextView(this).apply {
            text = "❚❚"
            textSize = 34f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.argb(150, 20, 18, 16))
                setStroke(dp(1), Color.argb(80, 255, 255, 255))
            }
            isClickable = true
            isFocusable = true
            contentDescription = "播放或暂停"
            setOnClickListener { togglePause() }
        }
        container.addView(
            centerButton,
            FrameLayout.LayoutParams(dp(64), dp(64)).apply { gravity = Gravity.CENTER },
        )

        bottomBar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(28), dp(14), dp(14))
            background = GradientDrawable(
                GradientDrawable.Orientation.BOTTOM_TOP,
                intArrayOf(Color.argb(210, 0, 0, 0), Color.TRANSPARENT),
            )
        }.also { bar ->
            seekBar = SeekBar(this).apply {
                max = 1000
                progress = 0
                isFocusable = true
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                        if (fromUser) {
                            dragging = true
                            positionMs = durationMs * progress / 1000L
                            timeLabel?.text = "${clock(positionMs)} / ${clock(durationMs)}"
                        }
                    }

                    override fun onStartTrackingTouch(seekBar: SeekBar?) {
                        dragging = true
                        main.removeCallbacks(hideControls)
                    }

                    override fun onStopTrackingTouch(seekBar: SeekBar?) {
                        dragging = false
                        engine?.seek(durationMs * (seekBar?.progress ?: 0) / 1000L)
                        scheduleHide()
                    }
                })
            }
            bar.addView(seekBar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(34)))

            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            playButton = TextView(this).apply {
                text = "❚❚"
                textSize = 17f
                setTextColor(Color.WHITE)
                gravity = Gravity.CENTER
                isClickable = true
                isFocusable = true
                contentDescription = "播放或暂停"
                setOnClickListener { togglePause() }
            }
            row.addView(playButton, LinearLayout.LayoutParams(dp(42), dp(42)))

            timeLabel = TextView(this).apply {
                text = "00:00 / 00:00"
                textSize = 12f
                setTextColor(Color.argb(220, 255, 255, 255))
            }
            row.addView(timeLabel, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

            speedButton = TextView(this).apply {
                text = "1.0x"
                textSize = 13f
                setTextColor(Color.WHITE)
                gravity = Gravity.CENTER
                isClickable = true
                isFocusable = true
                setPadding(dp(10), dp(6), dp(10), dp(6))
                background = GradientDrawable().apply {
                    cornerRadius = dp(9).toFloat()
                    setColor(Color.argb(40, 255, 255, 255))
                    setStroke(dp(1), Color.argb(70, 255, 255, 255))
                }
                setOnClickListener { cycleSpeed() }
            }
            row.addView(speedButton)
            bar.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(44)))
        }
        container.addView(
            bottomBar,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { gravity = Gravity.BOTTOM },
        )

        statusLabel = TextView(this).apply {
            text = "正在打开片源…"
            textSize = 14f
            setTextColor(Color.argb(230, 255, 255, 255))
            gravity = Gravity.CENTER
            setPadding(dp(14), dp(10), dp(14), dp(10))
            background = GradientDrawable().apply {
                cornerRadius = dp(10).toFloat()
                setColor(Color.argb(160, 0, 0, 0))
            }
        }
        container.addView(
            statusLabel,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { gravity = Gravity.CENTER },
        )

        container.setOnClickListener { setControlsVisible(!controlsVisible) }
        view.setOnClickListener { setControlsVisible(!controlsVisible) }
    }

    private fun createEngine(url: String) {
        failed = false
        ended = false
        hasRendered = false
        engine?.release()
        val created = MpvEngine(
            onEvent = { name, value -> handleEvent(name, value) },
            onRender = { videoView?.requestRender() },
        )
        engine = created
        if (!created.isValid) {
            showStatus("MPV 内核初始化失败")
            failed = true
            return
        }
        created.option("user-agent", "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36")
        created.option("referrer", "https://www.hongguo.com/")
        created.option("hwdec", "no")
        created.option("cache", "yes")
        created.option("demuxer-readahead-secs", "20")
        created.option("video-sync", "audio")
        created.play(url, pendingSeek)
        showStatus("正在打开片源…")
        setControlsVisible(true)
        scheduleHide()
    }

    private fun handleEvent(name: String, value: String) {
        if (probeOnly) {
            if (name == "width") videoW = value.toIntOrNull() ?: videoW
            if (name == "height") videoH = value.toIntOrNull() ?: videoH
            return
        }
        when (name) {
            "time-pos" -> {
                val ms = ((value.toDoubleOrNull() ?: return) * 1000).toLong()
                positionMs = ms
                if (!dragging) {
                    seekBar?.progress = if (durationMs > 0) (ms * 1000 / durationMs).toInt().coerceIn(0, 1000) else 0
                    timeLabel?.text = "${clock(ms)} / ${clock(durationMs)}"
                }
                if (!hasRendered && ms > 0) {
                    hasRendered = true
                    statusLabel?.visibility = View.GONE
                }
            }
            "duration" -> {
                durationMs = ((value.toDoubleOrNull() ?: 0.0) * 1000).toLong()
                timeLabel?.text = "${clock(positionMs)} / ${clock(durationMs)}"
            }
            "pause" -> {
                paused = value == "yes"
                paintPlayState()
            }
            "eof-reached" -> {
                if (value == "yes") {
                    ended = true
                    showStatus("播放结束 · 点此重播")
                    statusLabel?.setOnClickListener { replay() }
                }
            }
            "width" -> videoW = value.toIntOrNull() ?: videoW
            "height" -> videoH = value.toIntOrNull() ?: videoH
            "core-idle" -> {
                if (value == "yes" && !ended) showStatus("缓冲中…")
            }
            "cache-buffering-state" -> {
                val pct = value.toDoubleOrNull() ?: 100.0
                if (pct < 99 && !ended) showStatus("缓冲中 ${pct.toInt()}%")
                else if (hasRendered) statusLabel?.visibility = View.GONE
            }
            "file-loaded" -> {
                showStatus("已加载，准备画面…")
                if (pendingSeek > 0) {
                    engine?.seek(pendingSeek)
                    pendingSeek = 0
                }
            }
            "end-file" -> {
                if (value != "0" && !ended) {
                    showStatus("播放中断，可点此重试")
                    failed = true
                    statusLabel?.setOnClickListener { createEngine(intent.getStringExtra(EXTRA_URL).orEmpty()) }
                }
            }
            "media-title" -> {
                if (!value.isBlank()) titleLabel?.text = value
            }
        }
        if (videoW > 0 && videoH > 0) applyVideoSize()
    }

    private fun applyVideoSize() {
        val view = videoView ?: return
        val parentW = (root?.width ?: 0).takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
        val parentH = (root?.height ?: 0).takeIf { it > 0 } ?: resources.displayMetrics.heightPixels
        val videoAspect = videoW.toFloat() / videoH.toFloat()
        val parentAspect = parentW.toFloat() / parentH.toFloat()
        val (w, h) = if (parentAspect > videoAspect) {
            (parentH * videoAspect).toInt() to parentH
        } else {
            parentW to (parentW / videoAspect).toInt()
        }
        val lp = view.layoutParams as? FrameLayout.LayoutParams ?: return
        if (lp.width == w && lp.height == h) return
        lp.width = w.coerceAtLeast(1)
        lp.height = h.coerceAtLeast(1)
        lp.gravity = Gravity.CENTER
        view.layoutParams = lp
    }

    private fun togglePause() {
        if (ended) {
            replay()
            return
        }
        paused = !paused
        engine?.pause(paused)
        paintPlayState()
        if (!paused) {
            scheduleHide()
        } else {
            setControlsVisible(true)
        }
    }

    private fun replay() {
        ended = false
        failed = false
        statusLabel?.setOnClickListener(null)
        engine?.seek(0)
        engine?.pause(false)
        paused = false
        paintPlayState()
        statusLabel?.visibility = View.GONE
    }

    private fun paintPlayState() {
        val icon = if (paused) "▶" else "❚❚"
        centerButton?.text = icon
        playButton?.text = icon
    }

    private fun cycleSpeed() {
        speed = when (speed) {
            1f -> 1.25f
            1.25f -> 1.5f
            1.5f -> 2f
            2f -> .75f
            else -> 1f
        }
        engine?.speed(speed)
        speedButton?.text = if (speed == 1f) "1.0x" else "${speed}x"
    }

    private fun showStatus(text: String) {
        statusLabel?.apply {
            this.text = text
            visibility = View.VISIBLE
            setOnClickListener(null)
        }
    }

    private fun setControlsVisible(visible: Boolean) {
        controlsVisible = visible
        topBar?.animate()?.alpha(if (visible) 1f else 0f)?.setDuration(180)?.start()
        bottomBar?.animate()?.alpha(if (visible) 1f else 0f)?.setDuration(180)?.start()
        centerButton?.animate()?.alpha(if (visible) 1f else 0f)?.setDuration(180)?.start()
        topBar?.visibility = if (visible) View.VISIBLE else View.INVISIBLE
        bottomBar?.visibility = if (visible) View.VISIBLE else View.INVISIBLE
        centerButton?.visibility = if (visible) View.VISIBLE else View.INVISIBLE
        if (visible && !paused) scheduleHide()
        if (!visible) main.removeCallbacks(hideControls)
    }

    private fun scheduleHide() {
        main.removeCallbacks(hideControls)
        if (!paused && !ended) main.postDelayed(hideControls, 4000)
    }

    private fun clock(ms: Long): String {
        val total = (ms.coerceAtLeast(0)) / 1000
        val h = total / 3600
        val m = total % 3600 / 60
        val s = total % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%02d:%02d".format(m, s)
    }

    override fun onPause() {
        super.onPause()
        videoView?.onPause()
        engine?.pause(true)
    }

    override fun onResume() {
        super.onResume()
        videoView?.onResume()
    }

    override fun onDestroy() {
        main.removeCallbacks(hideControls)
        engine?.renderDestroy()
        videoView?.let { runCatching { it.onPause() } }
        engine?.release()
        engine = null
        super.onDestroy()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                if (!controlsVisible) {
                    setControlsVisible(true)
                    return true
                }
            }
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
                togglePause()
                return true
            }
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_MEDIA_REWIND -> {
                engine?.seek((positionMs - 10_000).coerceAtLeast(0))
                return true
            }
            KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> {
                engine?.seek((positionMs + 10_000).coerceAtMost(durationMs.takeIf { it > 0 } ?: Long.MAX_VALUE))
                return true
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun finish() {
        val data = Intent().putExtra("position", positionMs)
        setResult(RESULT_OK, data)
        super.finish()
    }
}
