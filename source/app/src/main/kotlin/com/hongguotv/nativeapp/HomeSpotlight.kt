// SPDX-License-Identifier: GPL-3.0-only
package com.hongguotv.nativeapp

import android.content.Context
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.hongguotv.core.Series

/** 电视首页主视觉：左侧标题与遥控按钮，右侧海报。高度固定，避免标题被裁掉。 */
internal class HomeSpotlight(
    context: Context,
    series: Series,
    status: String,
    resume: Boolean,
    cover: (ImageView, String) -> Unit,
    open: (Boolean) -> Unit,
) : LinearLayout(context) {
    val play: TextView
    val detail: TextView
    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        clipChildren = false
        clipToPadding = false
        minimumHeight = dp(132)
        setPadding(dp(16), dp(10), dp(16), dp(10))
        background = TvStyle.shape(context, TvStyle.surface)
        val info = LinearLayout(context).apply {
            orientation = VERTICAL
            gravity = Gravity.CENTER_VERTICAL
        }
        fun label(value: String, size: Float, color: Int, lines: Int = 1) = TvTextView(context).apply {
            text = value
            textSize = UiType.snap(size)
            setTextColor(color)
            maxLines = lines
            ellipsize = TextUtils.TruncateAt.END
            includeFontPadding = false
            gravity = Gravity.CENTER_VERTICAL
        }
        info.addView(
            label(if (resume) "接着上次的故事" else "今日精选", 11f, TvStyle.accent),
            LayoutParams(-1, dp(18)),
        )
        info.addView(
            label(series.title, 20f, TvStyle.text),
            LayoutParams(-1, dp(30)).apply { topMargin = dp(2) },
        )
        info.addView(
            label(status.ifBlank { series.tags }, 11f, TvStyle.muted),
            LayoutParams(-1, dp(16)).apply { topMargin = dp(1) },
        )
        val actions = LinearLayout(context)
        fun action(value: String, proceed: () -> Unit) = label(value, 13f, TvStyle.text).apply {
            id = View.generateViewId()
            isFocusable = true
            isClickable = true
            minHeight = dp(44)
            gravity = Gravity.CENTER
            setPadding(dp(13), dp(6), dp(13), dp(6))
            background = TvStyle.card(context, false)
            setOnFocusChangeListener { _, focus -> background = TvStyle.card(context, focus) }
            setOnClickListener { proceed() }
        }
        play = action(if (resume) "▶ 继续观看" else "▶ 开始观看") { open(true) }.apply {
            contentDescription = if (resume) "继续观看" else "开始观看"
        }
        detail = action("查看详情") { open(false) }
        play.tag = "home:spotlight:play"
        detail.tag = "home:spotlight:detail"
        actions.addView(play)
        actions.addView(detail, LayoutParams(-2, -2).apply { leftMargin = dp(10) })
        play.nextFocusRightId = detail.id
        detail.nextFocusLeftId = play.id
        info.addView(actions, LayoutParams(-1, -2).apply { topMargin = dp(8) })
        addView(info, LayoutParams(0, -2, 1f))
        val image = ImageView(context).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        addView(image, LayoutParams(dp(86), dp(112)).apply { leftMargin = dp(18) })
        cover(image, series.cover)
    }
}
