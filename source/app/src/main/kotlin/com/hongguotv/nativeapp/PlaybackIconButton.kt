// SPDX-License-Identifier: GPL-3.0-only
package com.hongguotv.nativeapp

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.widget.TextView

/** Icon-only transport control; text remains the accessible action name. */
internal class PlaybackIconButton(context: Context, private val action: String) : TvTextView(context) {
    /** 播放控件永远压在视频/深色玻璃上，默认用白色图标；白色播放底板再单独切深色。 */
    var iconInk: Int = Color.WHITE
    var plateColor: Int = Color.TRANSPARENT
    init {
        id = generateViewId()
        isFocusable = true
        // 触摸模式下若允许抢焦点，第一次点按只会获得焦点而不会触发点击（谷歌手势里常见坑）。
        isFocusableInTouchMode = false
        isClickable = true
        setOnFocusChangeListener { _, _ -> paintFocus() }
        paintFocus()
    }
    private fun paintFocus() {
        val ring = if (plateColor == Color.WHITE) Color.rgb(13, 16, 22) else Color.WHITE
        background = TvStyle.shape(context, plateColor,
            if (hasFocus()) ring else Color.TRANSPARENT, radius = if (plateColor != Color.TRANSPARENT) 24 else 12)
        invalidate()
    }
    override fun onTextChanged(text: CharSequence?, start: Int, lengthBefore: Int, lengthAfter: Int) {
        super.onTextChanged(text, start, lengthBefore, lengthAfter)
        contentDescription = text
        invalidate()
    }
    override fun onDraw(canvas: Canvas) {
        if (action == "speed") {
            val label = text.toString().substringAfterLast(' ')
            val pen = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                color = iconInk
                textSize = 24 * resources.displayMetrics.scaledDensity
                typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
                textAlign = android.graphics.Paint.Align.CENTER
            }
            canvas.drawText(label, width / 2f, height / 2f - (pen.ascent() + pen.descent()) / 2f, pen)
            return
        }
        if (action == "assistant") {
            val pen = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                color = iconInk
                textSize = 20 * resources.displayMetrics.scaledDensity
                typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.BOLD)
                textAlign = android.graphics.Paint.Align.CENTER
            }
            canvas.drawText("小智", width / 2f, height / 2f - (pen.ascent() + pen.descent()) / 2f, pen)
            return
        }
        val kind = when (action) {
            "transport-play" -> if (text.toString() == "暂停") 11 else 10
            "episodes" -> 1
            "danmaku" -> 13
            "comments" -> 14
            "seek-back" -> 21
            "seek-forward" -> 22
            "prev" -> 23
            "next" -> 24
            "fullscreen" -> 25
            "lock" -> 26
            else -> 4
        }
        val size = (minOf(width, height) * .62f).toInt()
        TvGlyph(kind, size, iconInk).apply {
            setBounds((width - size) / 2, (height - size) / 2, (width + size) / 2, (height + size) / 2)
            draw(canvas)
        }
    }
}
