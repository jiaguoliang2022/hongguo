// SPDX-License-Identifier: GPL-3.0-only
package com.hongguotv.nativeapp

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.AttributeSet
import android.widget.TextView
import kotlin.math.sin

/**
 * 「按住说话」按钮：文字保持普通 TextView 行为，录音时在右侧画一组实时声纹竖条。
 * 只负责显示，录音开始/结束仍由 MainActivity 的触摸事件控制。
 */
internal class VoiceWaveTextView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : TvTextView(context, attrs) {
    private var talking = false
    private var level = 0f
    private var phase = 0f
    private val basePad = (10 * resources.displayMetrics.density).toInt()
    private val barGap = (4 * resources.displayMetrics.density).toFloat()
    private val barWidth = (3 * resources.displayMetrics.density).toFloat()
    private val painter =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            strokeWidth = barWidth
            strokeCap = Paint.Cap.ROUND
        }
    private val ticker =
        object : Runnable {
            override fun run() {
                if (!talking) return
                phase += 0.16f
                invalidate()
                postOnAnimationDelayed(this, 16)
            }
        }

    fun setTalking(on: Boolean) {
        if (talking == on) return
        talking = on
        if (on) {
            setPadding(basePad, paddingTop, dp(66), paddingBottom)
            phase = 0f
            removeCallbacks(ticker)
            postOnAnimation(ticker)
        } else {
            setPadding(basePad, paddingTop, basePad, paddingBottom)
            removeCallbacks(ticker)
            level = 0f
            invalidate()
        }
    }

    fun setLevel(value: Float) {
        val target = value.coerceIn(0f, 1f)
        level = level * 0.65f + target * 0.35f
        if (talking) invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (!talking) return
        val count = 8
        val total = count * barWidth + (count - 1) * barGap
        val startX = width - dp(12) - total + barWidth / 2f
        val centerY = height / 2f
        val maxHalf = (height * 0.26f).coerceAtLeast(dp(8).toFloat())
        val energy = 0.22f + 0.78f * level
        for (i in 0 until count) {
            val wave = (sin(phase + i * 0.85f) + 1f) / 2f
            val half = dp(2).toFloat() + maxHalf * energy * (0.35f + 0.65f * wave)
            val x = startX + i * (barWidth + barGap)
            canvas.drawLine(x, centerY - half, x, centerY + half, painter)
        }
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(ticker)
        super.onDetachedFromWindow()
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
