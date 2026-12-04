// SPDX-License-Identifier: GPL-3.0-only
package com.hongguotv.nativeapp

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.*

/** Shared episode ranges, grid and focus paths for detail and playback. */
internal class EpisodeSelectorView(
    context: Context,
    count: Int,
    current: Int,
    val group: Int,
    lastWatched: Int?,
    lastCompleted: Boolean,
    onGroup: (Int) -> Unit,
    onJump: (Int, View) -> Unit,
    onSelect: (Int) -> Unit,
    private val transparent: Boolean = false,
    private val showJump: Boolean = false,
) : LinearLayout(context) {
    val groupButtons = mutableListOf<TextView>()
    val episodes = mutableListOf<View>()
    val jump: TextView
    private val pageSize = EpisodePages.size(context)
    private var focusedEpisode = if (current / pageSize == group) current else group * pageSize
    private fun dp(n: Int) = (n * resources.displayMetrics.density).toInt()
    // 触摸布局不抢焦点：避免点击第一下只点亮焦点；电视布局保留遥控焦点。
    private val touchUi = context.touchUi()
    private val darkPanel = transparent
    private val ink = if (darkPanel) Color.WHITE else TvStyle.text
    private val soft = if (darkPanel) Color.argb(210, 255, 255, 255) else TvStyle.muted
    private val hairline = if (darkPanel) Color.argb(64, 255, 255, 255) else TvStyle.outline
    private val onAccent = if (Color.luminance(TvStyle.accent) > .55f) Color.rgb(20, 16, 14) else Color.WHITE
    private fun button(value: String, selected: Boolean = false, radius: Int = dp(10), action: () -> Unit) = TvTextView(context).apply {
        id = View.generateViewId()
        text = value
        textSize = UiType.LABEL
        gravity = Gravity.CENTER
        isFocusable = !touchUi
        isFocusableInTouchMode = false
        isClickable = true
        isSelected = selected
        setTextColor(ink)
        setPadding(dp(14), dp(3), dp(14), dp(3))
        fun paint() {
            val fill = when {
                isSelected -> TvStyle.selection
                hasFocus() -> if (darkPanel) 0x33FFFFFF else TvStyle.raised
                darkPanel -> 0x1FFFFFFF
                else -> TvStyle.surface
            }
            background = TvStyle.shape(
                context,
                fill,
                when {
                    hasFocus() -> ink
                    isSelected -> TvStyle.selection
                    else -> hairline
                },
                radius = radius,
            )
            setTextColor(if (isSelected) onAccent else ink)
            setTypeface(null, if (isSelected) Typeface.BOLD else Typeface.NORMAL)
        }
        setOnFocusChangeListener { _, _ -> paint() }
        setOnClickListener { action() }
        paint()
    }

    init {
        orientation = VERTICAL
        val ranges = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
        val strip = LinearLayout(context)
        val scroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            isHorizontalFadingEdgeEnabled = true
            setFadingEdgeLength(dp(18))
            isFocusable = false
            addView(strip)
        }
        ranges.addView(scroll, LayoutParams(0, dp(44), 1f).apply { if (!touchUi) rightMargin = dp(12) })
        val maxGroup = (count - 1).coerceAtLeast(0) / pageSize
        for (index in 0..maxGroup) {
            val start = index * pageSize + 1
            val end = minOf((index + 1) * pageSize, count)
            val cell = button("$start–$end", index == group, radius = dp(20)) {
                if (index != group) onGroup(index)
            }.apply {
                tag = "episode-group-$index"
                contentDescription = buildString {
                    append("第 $start 至 $end 集分组")
                    if (index == group) append("，当前分组")
                }
                textSize = UiType.CAPTION
                minWidth = dp(58)
                setPadding(dp(8), 0, dp(8), 0)
            }
            groupButtons += cell
            strip.addView(cell, LayoutParams(-2, dp(36)).apply { rightMargin = dp(6) })
        }
        jump = button("跳转集数") { onJump(focusedEpisode, jump) }
        addView(ranges, LayoutParams(-1, dp(44)))
        if (showJump) {
            if (touchUi) {
                // 手机分组条占满整行，跳转按钮另起一行右侧，避免压住最后一个分组。
                val jumpRow = LinearLayout(context).apply { gravity = Gravity.END }
                jumpRow.addView(jump, LayoutParams(-2, dp(36)))
                addView(jumpRow, LayoutParams(-1, dp(44)).apply { topMargin = dp(2) })
            } else {
                ranges.addView(jump, LayoutParams(-2, dp(44)))
            }
        }
        addView(TvTextView(context).apply {
            text =
                if (touchUi)
                    "高亮为当前集 · 上次为续播位置 · 点击集数播放"
                else
                    "高亮为当前集 · 上次为续播位置 · 方向键选择，确定播放"
            textSize = UiType.CAPTION
            setTextColor(soft)
            setPadding(0, 0, 0, dp(6))
        })
        // 手机选集改成接近正方形的圆角格；8 列能把 1～187 集压到可接受的滚动长度。
        val columns = if (touchUi) 8 else 10
        val gap = dp(6)
        val available = resources.displayMetrics.widthPixels - dp(28)
        val cellWidth = ((available - gap * (columns - 1)) / columns).coerceAtLeast(dp(36))
        val cellHeight = if (touchUi) cellWidth else dp(40)
        (group * pageSize until minOf((group + 1) * pageSize, count)).toList().chunked(columns).forEach { numbers ->
            val row = LinearLayout(context)
            numbers.forEach { index ->
                val isLast = lastWatched == index && !lastCompleted && index != current
                val cell = button("${index + 1}", index == current, radius = dp(12)) { onSelect(index) }.apply {
                    tag = "episode-$index"
                    textSize = UiType.BODY
                    includeFontPadding = false
                    setPadding(dp(2), dp(2), dp(2), dp(2))
                    contentDescription = buildString {
                        append("第 ${index + 1} 集")
                        if (index == current) append("，当前播放")
                        else if (isLast) append("，上次续播位置")
                    }
                    if (isLast) {
                        val dot = GradientDrawable().apply {
                            shape = GradientDrawable.OVAL
                            setColor(TvStyle.accent)
                            setSize(dp(5), dp(5))
                        }
                        setCompoundDrawables(null, null, null, dot)
                        compoundDrawablePadding = dp(1)
                    }
                    val paint = onFocusChangeListener
                    setOnFocusChangeListener { view, focused ->
                        paint?.onFocusChange(view, focused)
                        if (focused) focusedEpisode = index
                    }
                }
                row.addView(cell, LayoutParams(cellWidth, cellHeight).apply { rightMargin = gap })
                episodes += cell
            }
            repeat(columns - numbers.size) {
                row.addView(
                    Space(context),
                    LayoutParams(cellWidth, cellHeight).apply { rightMargin = gap },
                )
            }
            addView(row, LayoutParams(-1, cellHeight + gap))
        }
        val activeGroup = groupButtons[group.coerceIn(groupButtons.indices)]
        groupButtons.forEachIndexed { i, cell ->
            cell.nextFocusLeftId = groupButtons.getOrNull(i - 1)?.id ?: cell.id
            cell.nextFocusRightId = groupButtons.getOrNull(i + 1)?.id ?: if (showJump) jump.id else cell.id
            cell.nextFocusUpId = cell.id
            cell.nextFocusDownId = episodes.firstOrNull()?.id ?: cell.id
        }
        jump.nextFocusLeftId = groupButtons.last().id
        jump.nextFocusRightId = jump.id
        jump.nextFocusUpId = jump.id
        jump.nextFocusDownId = episodes.firstOrNull()?.id ?: jump.id
        episodes.forEachIndexed { i, cell ->
            cell.nextFocusLeftId = if (i % columns == 0) cell.id else episodes[i - 1].id
            cell.nextFocusRightId = if (i % columns == columns - 1 || i == episodes.lastIndex) cell.id else episodes[i + 1].id
            cell.nextFocusUpId = if (i >= columns) episodes[i - columns].id else activeGroup.id
            cell.nextFocusDownId = episodes.getOrNull(i + columns)?.id ?: cell.id
        }
        scroll.post { scroll.scrollTo((activeGroup.left - scroll.width / 2 + activeGroup.width / 2).coerceAtLeast(0), 0) }
    }
}
