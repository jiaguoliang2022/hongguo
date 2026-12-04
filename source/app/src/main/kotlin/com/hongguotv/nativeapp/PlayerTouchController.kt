// SPDX-License-Identifier: GPL-3.0-only
package com.hongguotv.nativeapp

import android.app.Activity
import android.content.Context
import android.media.AudioManager
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewConfiguration
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * 播放页触摸手势（对标官方/i短剧的播放器手感）：
 *  - 单击：开合控制层
 *  - 双击：左 1/3 快退 10s、右 1/3 快进 10s（1.5s 内连续双击累加），中间切换竖屏/全屏
 *  - 长按：按住 2 倍速，松手还原
 *  - 左右半屏上下滑：亮度 / 音量（松手后 HUD 淡出）
 *  - 双指张开/捏合：适应 / 铺满 切换
 * 电视遥控仍走 KeyEvent，不会走到这里。
 */
internal class PlayerTouchController(
    private val activity: Activity,
    private val actions: Actions,
) : View.OnTouchListener {

    internal class Actions(
        val onTap: () -> Unit,
        val onSeekBy: (Long) -> Unit,
        val onTogglePlay: () -> Unit,
        val onFullscreen: () -> Unit,
        val onSpeedHold: (Boolean) -> Unit,
        val onBrightness: (Float) -> Unit,
        val onVolumeStep: (Int) -> Unit,
        val onFrameToggle: () -> Unit,
        val onHud: (String) -> Unit,
        val onBack: () -> Unit,
    )

    private val touchSlop = ViewConfiguration.get(activity).scaledTouchSlop
    private val audio = activity.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val density = activity.resources.displayMetrics.density

    // 边缘返回手势：全屏横屏时不少 ROM 会屏蔽系统侧边返回，这里自带一份兜底。
    private val edgeZonePx = 26f * density
    private val edgeTravelPx = 64f * density
    private var edgeSide = 0
    private var edgeBackFired = false

    private var accumulatedSeek = 0L
    private var lastSeekAt = 0L

    private var downX = 0f
    private var downY = 0f
    private var dragging = false
    private var dragBrightness = false
    private var startValue = 0f
    private var volumeSteps = 0
    private var longPressing = false

    private val detector = GestureDetector(activity, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent): Boolean = true

        override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
            actions.onTap()
            return true
        }

        override fun onDoubleTap(e: MotionEvent): Boolean {
            if (dragging) return true
            val width = activity.resources.displayMetrics.widthPixels.takeIf { it > 0 } ?: 1
            val now = System.currentTimeMillis()
            when {
                e.x < width * 0.35f -> seekStep(-10_000L, now, e.x)
                e.x > width * 0.65f -> seekStep(10_000L, now, e.x)
                else -> actions.onFullscreen()
            }
            return true
        }

        override fun onLongPress(e: MotionEvent) {
            if (dragging) return
            longPressing = true
            activity.window?.decorView?.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
            actions.onSpeedHold(true)
        }
    })

    private val scaleDetector = ScaleGestureDetector(activity, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        private var triggered = false

        override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
            triggered = false
            return true
        }

        override fun onScale(detector: ScaleGestureDetector): Boolean {
            if (!triggered && (detector.scaleFactor > 1.25f || detector.scaleFactor < 0.8f)) {
                triggered = true
                actions.onFrameToggle()
            }
            return true
        }
    })

    private fun seekStep(delta: Long, now: Long, x: Float) {
        accumulatedSeek = if (now - lastSeekAt < 1_500L) accumulatedSeek + delta else delta
        lastSeekAt = now
        actions.onSeekBy(accumulatedSeek)
        val seconds = abs(accumulatedSeek) / 1000
        actions.onHud(if (accumulatedSeek > 0) "快进 ${seconds} 秒" else "快退 ${seconds} 秒")
    }

    override fun onTouch(view: View, event: MotionEvent): Boolean {
        scaleDetector.onTouchEvent(event)
        detector.onTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downY = event.y
                dragging = false
                longPressing = false
                volumeSteps = 0
                edgeBackFired = false
                val width = view.width.coerceAtLeast(1)
                edgeSide = when {
                    event.x <= edgeZonePx -> -1
                    event.x >= width - edgeZonePx -> 1
                    else -> 0
                }
            }

            MotionEvent.ACTION_MOVE -> {
                if (longPressing || event.pointerCount > 1) return true
                val dx = abs(event.x - downX)
                val dy = abs(event.y - downY)
                if (!dragging) {
                    if (dy > touchSlop && dy > dx * 1.2f) {
                        dragging = true
                        dragBrightness = downX < view.width * 0.5f
                        startValue = currentBrightness()
                    } else if (dx > touchSlop && dx > dy) {
                        // 从屏幕左/右边缘向内横滑：系统侧边返回在横屏全屏时可能被 ROM 屏蔽，
                        // 这里自己判定一次，保证播放页任何方向都能手势返回。
                        if (!edgeBackFired && edgeSide != 0 && dx > dy * 1.6f) {
                            val inward = if (edgeSide < 0) event.x - downX else downX - event.x
                            if (inward > edgeTravelPx) {
                                edgeBackFired = true
                                actions.onBack()
                                return true
                            }
                        }
                        // 其余横向拖动交给控制层/系统，不抢事件。
                        return false
                    }
                }
                if (dragging) {
                    val height = max(view.height, 1)
                    val delta = (downY - event.y) / height
                    if (dragBrightness) {
                        val target = (startValue + delta * 1.4f).coerceIn(0.02f, 1f)
                        actions.onBrightness(target)
                        actions.onHud("亮度 ${(target * 100).toInt()}%")
                    } else {
                        val want = (delta * 12f).toInt()
                        val step = want - volumeSteps
                        if (step != 0) {
                            volumeSteps = want
                            actions.onVolumeStep(step)
                            val level = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
                            val maxLevel = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
                            actions.onHud("音量 ${(level * 100 / maxLevel)}%")
                        }
                    }
                }
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (longPressing) {
                    longPressing = false
                    actions.onSpeedHold(false)
                }
                dragging = false
            }
        }
        return true
    }

    private fun currentBrightness(): Float {
        val value = activity.window.attributes.screenBrightness
        return if (value < 0f) 0.5f else min(max(value, 0.02f), 1f)
    }
}
