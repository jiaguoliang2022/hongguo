// SPDX-License-Identifier: GPL-3.0-only
package com.hongguotv.nativeapp

// 手机端三件套（顶栏 / 胶囊 / 海报卡）的唯一实现。
// 以前每个页面各写一套：返回键 44 / 40 / 36 三种，胶囊有红底白字也有深卡红字，
// 海报圆角 8 / 12 / 14 / 18 四种。这里收成一套，页面只允许调用，不再自己拼。

import android.app.Activity
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.drawable.ColorDrawable
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.TextView

internal object PhoneKit {
    const val BAR_HEIGHT = 56
    const val TOUCH = 40
    const val CHIP_HEIGHT = 36

    private fun dp(context: Context, value: Int) =
        (value * context.resources.displayMetrics.density).toInt()

    /** 40dp 圆底返回键，玻璃底 + 24dp 字形；全站返回只用这一个。 */
    fun back(activity: Activity, onClick: () -> Unit): View =
        ImageView(activity).apply {
            id = View.generateViewId()
            setImageDrawable(TvGlyph(30, dp(activity, 24), TvStyle.text))
            scaleType = ImageView.ScaleType.CENTER
            background = TvStyle.glass(activity, radius = TvStyle.RADIUS_FULL)
            isClickable = true
            isFocusable = activity.resources.configuration.let { !activity.touchUi() }
            contentDescription = "返回"
            setOnClickListener { onClick() }
        }

    /** 右上角圆钮：可以放字形、放点，也可以放自定义 View。 */
    fun action(activity: Activity, content: View, description: String, onClick: () -> Unit): FrameLayout =
        FrameLayout(activity).apply {
            id = View.generateViewId()
            background = TvStyle.glass(activity, radius = TvStyle.RADIUS_FULL)
            isClickable = true
            contentDescription = description
            addView(content, FrameLayout.LayoutParams(-1, -1).apply { gravity = Gravity.CENTER })
            setOnClickListener { onClick() }
        }

    /**
     * 统一顶栏：56dp 高、左右 16dp、标题 24sp 加粗。
     * 标题左对齐紧跟返回键，右侧最多两个动作钮；不再出现 26/30sp 的"大标题 + 小副标"两行式。
     */
    fun appBar(
        activity: Activity,
        title: String,
        onBack: (() -> Unit)? = null,
        trailing: List<View> = emptyList(),
        subtitle: String? = null,
    ): LinearLayout =
        LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(activity, 16), 0, dp(activity, 12), 0)
            layoutParams = LinearLayout.LayoutParams(-1, dp(activity, BAR_HEIGHT))
            if (onBack != null) {
                addView(back(activity, onBack), LinearLayout.LayoutParams(dp(activity, TOUCH), dp(activity, TOUCH)))
            }
            val titles = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
            titles.addView(
                TvTextView(activity).apply {
                    text = title
                    textSize = UiType.snap(24f)
                    typeface = TvType.strong
                    setTextColor(TvStyle.text)
                    includeFontPadding = false
                    maxLines = 1
                },
            )
            if (!subtitle.isNullOrBlank()) {
                titles.addView(
                    TvTextView(activity).apply {
                        text = subtitle
                        textSize = UiType.CAPTION
                        setTextColor(TvStyle.muted)
                        includeFontPadding = false
                        maxLines = 1
                    },
                )
            }
            addView(
                titles,
                LinearLayout.LayoutParams(0, -2).apply {
                    weight = 1f
                    leftMargin = if (onBack != null) dp(activity, 12) else 0
                },
            )
            trailing.forEachIndexed { index, view ->
                addView(
                    view,
                    LinearLayout.LayoutParams(dp(activity, TOUCH), dp(activity, TOUCH)).apply {
                        if (index > 0) leftMargin = dp(activity, 6)
                    },
                )
            }
        }

    /** 36dp 胶囊：选中 = 实心强调色 + 白字，未选 = 卡片底 + 1dp 描边。 */
    fun chip(context: Context, label: String, textSize: Float = 14f): TextView =
        TvTextView(context).apply {
            id = View.generateViewId()
            text = label
            this.textSize = UiType.snap(textSize)
            includeFontPadding = false
            maxLines = 1
            gravity = Gravity.CENTER
            isClickable = true
            setPadding(dp(context, 16), 0, dp(context, 16), 0)
            minHeight = dp(context, CHIP_HEIGHT)
            minimumHeight = dp(context, CHIP_HEIGHT)
            paintChip(this, false, false)
        }

    /**
     * 胶囊的唯一状态画法。[pressed] 只在触点按下时给一点点压暗，
     * 焦点态（TV 遥控）与选中态分开处理，避免"选中了又像没选"。
     */
    fun paintChip(chip: TextView, selected: Boolean, pressed: Boolean = false, focused: Boolean = false) {
        val context = chip.context
        val fill =
            when {
                pressed && selected -> TvStyle.accentPressed
                selected -> TvStyle.selection
                pressed -> TvStyle.raised
                else -> TvStyle.surface
            }
        val border =
            when {
                selected -> android.graphics.Color.TRANSPARENT
                focused -> TvStyle.text
                else -> TvStyle.outline
            }
        chip.isSelected = selected
        chip.setTextColor(if (selected) TvStyle.onAccent else TvStyle.text)
        chip.background = TvStyle.shape(context, fill, border, TvStyle.RADIUS_FULL)
    }

    /** 三点钮：和排行榜右上角同一枚，画三个实心点（文字省略号有基线偏移，不用）。 */
    fun dots(activity: Activity): View =
        object : View(activity) {
            private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = TvStyle.text }

            override fun onDraw(canvas: Canvas) {
                val d = resources.displayMetrics.density
                val r = 1.9f * d
                val gap = 5.8f * d
                for (i in -1..1) canvas.drawCircle(width / 2f + i * gap, height / 2f, r, paint)
            }
        }

    /**
     * 海报卡：3:4、16dp 圆角、1dp 描边、标题两行 + 一行角标。
     * 返回外层可点区域，[onArtwork] 用来把这张图交给封面加载器/转场种子。
     */
    fun poster(
        activity: Activity,
        title: String,
        badge: String,
        width: Int,
        onArtwork: (ImageView) -> Unit,
    ): LinearLayout {
        val card =
            LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                isClickable = true
                contentDescription = title
            }
        val frame =
            FrameLayout(activity).apply {
                background = TvStyle.shape(activity, TvStyle.raised, TvStyle.outline, TvStyle.RADIUS_POSTER)
                clipToOutline = true
            }
        val image =
            ImageView(activity).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
        frame.addView(image, FrameLayout.LayoutParams(-1, -1))
        card.addView(frame, LinearLayout.LayoutParams(width, (width / TvStyle.POSTER_ASPECT).toInt()))
        card.addView(
            TvTextView(activity).apply {
                text = title
                textSize = UiType.snap(13.5f)
                setTextColor(TvStyle.text)
                maxLines = 2
                minLines = 2
                ellipsize = android.text.TextUtils.TruncateAt.END
                setPadding(0, dp(activity, 7), 0, 0)
            },
            LinearLayout.LayoutParams(-1, -2),
        )
        card.addView(
            TvTextView(activity).apply {
                text = badge.ifBlank { "查看剧集" }
                textSize = UiType.snap(11f)
                setTextColor(TvStyle.muted)
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                setPadding(0, dp(activity, 3), 0, 0)
            },
            LinearLayout.LayoutParams(-1, -2),
        )
        onArtwork(image)
        return card
    }

    /** 分区标题：红条 + 18sp 标题 + 右侧"查看全部 ›"，整行可点。三个分类区、推荐区共用。 */
    fun section(
        activity: Activity,
        title: String,
        action: String? = "查看全部",
        onAction: (() -> Unit)? = null,
    ): LinearLayout =
        LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(activity, 16), dp(activity, TvStyle.GAP_SECTION), dp(activity, 16), dp(activity, TvStyle.GAP_TIGHT))
            if (onAction != null) {
                isClickable = true
                contentDescription = "$action$title"
                setOnClickListener { onAction() }
            }
            addView(
                View(activity).apply {
                    background = TvStyle.shape(activity, TvStyle.accent, radius = 2)
                },
                LinearLayout.LayoutParams(dp(activity, 3), dp(activity, 16)).apply { rightMargin = dp(activity, 8) },
            )
            addView(
                TvTextView(activity).apply {
                    text = title
                    textSize = UiType.snap(18f)
                    typeface = TvType.strong
                    setTextColor(TvStyle.text)
                    includeFontPadding = false
                },
                LinearLayout.LayoutParams(0, -2).apply { weight = 1f },
            )
            if (!action.isNullOrBlank()) {
                addView(
                    TvTextView(activity).apply {
                        text = "$action ›"
                        textSize = UiType.CAPTION
                        setTextColor(TvStyle.muted)
                        includeFontPadding = false
                        isClickable = false
                        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                        setPadding(dp(activity, 8), dp(activity, 6), 0, dp(activity, 6))
                    },
                )
            }
        }

    /** 次要入口菜单：深色浮层 + 44dp 行 + 分隔线，三点钮统一弹这个。 */
    fun menu(activity: Activity, widthDp: Int, rows: List<Pair<View, () -> Unit>>): PopupWindow {
        val popup = PopupWindow(activity)
        val menu =
            LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(activity, 8), dp(activity, 6), dp(activity, 8), dp(activity, 6))
                background = TvStyle.shape(activity, TvStyle.surface, TvStyle.outline, TvStyle.RADIUS_L)
            }
        rows.forEachIndexed { index, (content, action) ->
            if (index > 0) {
                menu.addView(View(activity).apply { setBackgroundColor(TvStyle.outline) }, LinearLayout.LayoutParams(-1, dp(activity, 1)))
            }
            menu.addView(
                content.apply {
                    isClickable = true
                    setOnClickListener {
                        popup.dismiss()
                        action()
                    }
                },
                LinearLayout.LayoutParams(-1, dp(activity, 44)),
            )
        }
        popup.contentView = menu
        popup.setBackgroundDrawable(ColorDrawable(android.graphics.Color.TRANSPARENT))
        popup.width = dp(activity, widthDp)
        popup.height = -2
        popup.isOutsideTouchable = true
        popup.isFocusable = true
        popup.elevation = dp(activity, 9).toFloat()
        popup.isClippingEnabled = false
        return popup
    }
}
