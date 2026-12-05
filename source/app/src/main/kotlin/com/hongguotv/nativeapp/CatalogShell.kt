// SPDX-License-Identifier: GPL-3.0-only
package com.hongguotv.nativeapp

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.view.KeyEvent
import android.view.View
import android.widget.LinearLayout
import android.widget.ImageView
import android.widget.Space
import android.widget.TextView

internal interface HandlesHorizontalKeys

/** Fixed navigation rail. Content geometry never changes when the rail gains focus. */
internal class CatalogShell(context: Context, private val phoneLayout: Boolean = false, private val phone: (View) -> Unit = {}, private val navigate: (Int) -> Unit) : LinearLayout(context) {
    val body = LinearLayout(context).apply { orientation = VERTICAL }
    private val rail = LinearLayout(context).apply { orientation = VERTICAL }
    private val destinations = listOf(
        0 to "发现",
        3 to "追剧",
        4 to "最近观看",
        2 to "排行榜",
        8 to "刷一刷",
        1 to "找剧",
        7 to "搜索",
        9 to "手机遥控",
        6 to "设置",
    )
    /** 手机底栏对齐参考：发现 / 追剧 / 最近观看 / 设置 + 独立搜索圆钮。 */
    private val phoneDestinations = listOf(0 to "发现", 3 to "追剧", 4 to "最近观看", 6 to "设置")
    private val buttons = linkedMapOf<Int, TextView>()
    private lateinit var searchButton: TextView
    private var remembered: View? = null
    private var selectedDestination = 0

    /** 内容页按 tab 号取导航项；手机端未上栏的栏目就近映射。 */
    val navigation: List<TextView>
        get() = (0..9).map { index ->
            when (index) {
                7 -> buttons[7] ?: buttons.getValue(0)
                1 -> buttons[7] ?: buttons[3]
                5 -> buttons[3]
                8, 2 -> buttons[0]
                9 -> buttons[6]
                else -> buttons[index]
            } ?: buttons[3] ?: buttons.getValue(0)
        }

    val hasNavigationFocus: Boolean get() = rail.hasFocus()

    /** 手机端按页面调整内容留白：发现页让 Banner 顶到状态栏，其余页面避开状态栏与边缘。 */
    fun updatePhoneChrome(home: Boolean) {
        if (!phoneLayout) return
        val status = statusBarHeight()
        if (home) {
            body.setPadding(0, 0, 0, 0)
            body.clipToPadding = false
            body.clipChildren = false
        } else {
            body.setPadding(0, status, 0, 0)
        }
    }

    /** 手机端刷一刷全屏时隐藏悬浮底栏，退出该页自动恢复。 */
    fun updateImmersive(hideNavigation: Boolean) {
        if (!phoneLayout) return
        rail.visibility = if (hideNavigation) View.GONE else View.VISIBLE
    }

    private fun statusBarHeight(): Int {
        val id = resources.getIdentifier("status_bar_height", "dimen", "android")
        return if (id > 0) resources.getDimensionPixelSize(id) else dp(24)
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
    private val visibleTabs = (if (phoneLayout) phoneDestinations else destinations).map { it.first }
    init {
        val compact = resources.configuration.screenHeightDp < 480
        orientation = VERTICAL
        setBackgroundColor(TvStyle.background)
        rail.orientation = HORIZONTAL
        rail.setPadding(
            dp(if (phoneLayout) 10 else 18),
            dp(if (phoneLayout) 6 else 8),
            dp(if (phoneLayout) 10 else 18),
            dp(if (phoneLayout) 8 else 8),
        )
        rail.setBackgroundColor(Color.TRANSPARENT)
        if (!phoneLayout) {
            rail.background = null
        }
        val allLabels = mapOf(
            0 to "发现", 1 to "找剧", 2 to "排行榜", 3 to "追剧", 4 to "最近观看",
            5 to "预约", 6 to "设置", 7 to "搜索", 8 to "刷一刷", 9 to "扫码",
        )
        val phoneLabels = mapOf(0 to "发现", 1 to "发现", 3 to "追剧", 4 to "最近观看", 6 to "设置", 7 to "搜索")
        if (!phoneLayout) {
            rail.addView(
                TvTextView(context).apply {
                    text = "唐三果"
                    textSize = UiType.snap(24f)
                    setTextColor(TvStyle.text)
                    typeface = android.graphics.Typeface.create("sans-serif", android.graphics.Typeface.BOLD)
                    gravity = android.view.Gravity.CENTER_VERTICAL
                    letterSpacing = .02f
                    setPadding(dp(8), 0, dp(28), 0)
                },
                LayoutParams(0, dp(44), 1f),
            )
        }
        visibleTabs.forEach { index ->
            val label = if (phoneLayout) phoneLabels[index] ?: allLabels.getValue(index) else allLabels.getValue(index)
            val button = TvTextView(context).apply {
                id = View.generateViewId()
                text = label
                if (index == 9) contentDescription = "手机扫码控制"
                if (phoneLayout) {
                    // 底栏属于固定框架，不跟「UI 大小」放大。
                    setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, UiType.CAPTION)
                } else {
                    textSize = UiType.snap(14f)
                }
                maxLines = 1
                isFocusable = true
                isClickable = true
                gravity = android.view.Gravity.CENTER
                if (phoneLayout) {
                    // 官方底栏：指南针/书签/时钟/齿轮/搜索。
                    val glyph = when (index) {
                        0 -> 12
                        3 -> 16
                        4 -> 15
                        7 -> 7
                        else -> 6
                    }
                    setPadding(dp(2), dp(5), dp(2), dp(5))
                    setCompoundDrawablesWithIntrinsicBounds(null, TvGlyph(glyph, dp(24), TvStyle.muted), null, null)
                    compoundDrawablePadding = dp(1)
                } else {
                    setPadding(dp(18), dp(9), dp(18), dp(9))
                    compoundDrawablePadding = 0
                    setCompoundDrawablesWithIntrinsicBounds(null, null, null, null)
                }
                isSelected = index == selectedDestination
                setOnFocusChangeListener { _, _ -> paintNavigation(this) }
                setOnClickListener { if (index == 9) phone(this) else if (index != selectedDestination) navigate(index) else restoreContent() }
                paintNavigation(this)
            }
            buttons[index] = button
            if (phoneLayout) {
                rail.addView(button, LayoutParams(0, dp(52), 1f).apply { leftMargin = dp(3); rightMargin = dp(3) })
            } else {
                rail.addView(
                    button,
                    LayoutParams(-2, dp(44)).apply {
                        leftMargin = dp(2)
                        rightMargin = dp(2)
                    },
                )
            }
        }
        body.setPadding(
            dp(if (phoneLayout) UiSize.PHONE_PAD else UiSize.WIDE_PAD),
            dp(if (phoneLayout) 10 else 18),
            dp(if (phoneLayout) UiSize.PHONE_PAD else UiSize.WIDE_PAD),
            dp(if (phoneLayout) 10 else 16),
        )
        if (phoneLayout) {
            addView(body, LayoutParams(-1, 0, 1f))
            // 参考版底栏：左侧四格玻璃胶囊，右侧独立搜索圆钮。
            val bottom = LinearLayout(context).apply {
                orientation = HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL
                setPadding(dp(12), 0, dp(12), dp(12))
            }
            rail.background = TvStyle.glass(context, radius = TvStyle.RADIUS_XL)
            rail.setPadding(dp(6), dp(6), dp(6), dp(6))
            bottom.addView(rail, LayoutParams(0, dp(62), 1f))
            searchButton =
                SearchGlyphButton(context, TvGlyph(7, dp(24), TvStyle.muted)).apply {
                    id = View.generateViewId()
                    isFocusable = true
                    isClickable = true
                    contentDescription = "搜索"
                    setOnFocusChangeListener { _, _ -> paintNavigation(this) }
                    setOnClickListener {
                        if (selectedDestination == 7) restoreContent() else navigate(7)
                    }
                }.also {
                    buttons[7] = it
                    it.isSelected = selectedDestination == 7
                    paintNavigation(it)
                }
            bottom.addView(
                searchButton,
                LayoutParams(dp(62), dp(62)).apply { leftMargin = dp(10) },
            )
            addView(bottom, LayoutParams(-1, dp(74)))
            body.setPadding(0, 0, 0, 0)
            updatePhoneChrome(true)
        } else {
            // 电视横版：顶部悬浮胶囊导航，内容整体下移，不再使用左侧竖栏。
            addView(
                rail,
                LayoutParams(-1, dp(68)).apply {
                    leftMargin = dp(24)
                    rightMargin = dp(24)
                    topMargin = dp(12)
                    bottomMargin = dp(4)
                },
            )
            addView(body, LayoutParams(-1, 0, 1f))
        }
    }

    private fun paintNavigation(button: TextView) {
        // 手机底栏：选中项 accent 胶囊 + 白字，电视画 1dp 焦点框。
        if (phoneLayout) {
            val selected = button.isSelected
            val search = this::searchButton.isInitialized && button === searchButton
            button.background =
                if (selected)
                    TvStyle.shape(
                        context,
                        TvStyle.selection,
                        TvStyle.selection,
                        TvStyle.RADIUS_FULL,
                    )
                else if (search) TvStyle.glass(context, radius = TvStyle.RADIUS_FULL)
                else TvStyle.shape(context, Color.TRANSPARENT, radius = TvStyle.RADIUS_FULL)
            val ink = if (selected) TvStyle.onAccent else TvStyle.muted
            button.setTextColor(ink)
            button.typeface = if (selected) android.graphics.Typeface.create("sans-serif", android.graphics.Typeface.BOLD) else TvType.regular
            if (button is SearchGlyphButton) button.setGlyphInk(ink)
            else (button.compoundDrawables[0] as? TvGlyph)?.let { it.ink = ink; it.invalidateSelf() }
            // 选中态不再"啪"地换色：胶囊先略微收一下再弹回，切换有回弹手感。
            if (selected) {
                button.animate().cancel()
                button.scaleX = .94f
                button.scaleY = .94f
                button
                    .animate()
                    .scaleX(1f)
                    .scaleY(1f)
                    .setDuration(240)
                    .setInterpolator(android.view.animation.OvershootInterpolator(2.4f))
                    .start()
            } else {
                button.animate().cancel()
                button.scaleX = 1f
                button.scaleY = 1f
            }
            return
        }
        val focused = button.hasFocus()
        val selected = button.isSelected
        val ink = if (selected) TvStyle.accent else TvStyle.text
        button.background =
            TvStyle.shape(
                context,
                if (focused || selected) TvStyle.raised else Color.TRANSPARENT,
                border = if (focused) TvStyle.text else TvStyle.outline,
                radius = TvStyle.RADIUS_FULL,
            )
        button.scaleX = if (focused) 1.05f else 1f
        button.scaleY = if (focused) 1.05f else 1f
        button.setTextColor(ink)
        button.typeface =
            if (selected || focused) android.graphics.Typeface.create("sans-serif", android.graphics.Typeface.BOLD)
            else TvType.regular
        (button.compoundDrawables[0] as? TvGlyph)?.let {
            it.ink = ink
            it.invalidateSelf()
        }
    }

    fun select(index: Int) {
        selectedDestination =
            when {
                index == 5 && phoneLayout -> 3
                !phoneLayout && index == 5 -> 3
                else -> index
            }
        body.animate().cancel()
        body.alpha = 0f
        body.translationY = dp(if (phoneLayout) 12 else 0).toFloat()
        body
            .animate()
            .alpha(1f)
            .translationY(0f)
            .setDuration(if (phoneLayout) 210 else 160)
            .setInterpolator(android.view.animation.DecelerateInterpolator())
            .start()
        buttons.forEach { (tab, button) ->
            button.isSelected = tab == selectedDestination
            paintNavigation(button)
        }
    }

    private fun navTarget(): View =
        navigation.getOrNull(selectedDestination) ?: navigation.first()

    fun clearBody() {
        remembered = null
        body.removeAllViews()
    }

    private fun inContent(view: View?): Boolean {
        var current = view
        while (current != null) {
            if (current === body) return true
            current = current.parent as? View
        }
        return false
    }

    override fun requestChildFocus(child: View, focused: View) {
        if (inContent(focused)) remembered = focused
        super.requestChildFocus(child, focused)
    }

    fun restoreContent(): Boolean {
        val target = remembered?.takeIf { inContent(it) && it.isShown && it.isFocusable }
            ?: body.getFocusables(FOCUS_FORWARD).firstOrNull()
        return target?.requestFocus() == true
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val focused = findFocus()
        val focusedTab = buttons.entries.firstOrNull { it.value === focused }?.key ?: -1
        val position = if (phoneLayout && focusedTab == 7) visibleTabs.size else visibleTabs.indexOf(focusedTab)
        if (position >= 0 && event.keyCode in listOf(KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN,
                KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT)) {
            if (event.action == KeyEvent.ACTION_DOWN) {
                val phoneBack = phoneLayout && event.keyCode == KeyEvent.KEYCODE_DPAD_LEFT
                val phoneForward = phoneLayout && event.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT
                when {
                    phoneBack -> buttons[visibleTabs[(position - 1).coerceAtLeast(0)]]?.requestFocus()
                    phoneForward ->
                        if (position >= visibleTabs.lastIndex) buttons[7]?.requestFocus()
                        else buttons[visibleTabs[(position + 1).coerceAtMost(visibleTabs.lastIndex)]]?.requestFocus()
                    phoneLayout -> if (event.keyCode == KeyEvent.KEYCODE_DPAD_UP) restoreContent()
                    event.keyCode == KeyEvent.KEYCODE_DPAD_LEFT ->
                        buttons[visibleTabs[(position - 1).coerceAtLeast(0)]]?.requestFocus()
                    event.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT ->
                        buttons[visibleTabs[(position + 1).coerceAtMost(visibleTabs.lastIndex)]]?.requestFocus()
                    event.keyCode == KeyEvent.KEYCODE_DPAD_DOWN -> restoreContent()
                    else -> Unit
                }
            }
            return true
        }
        // Resolve vertical movement inside the content first, independent of the rail's
        // geometry and stale nextFocus IDs. At the top, provide a direct route home.
        val vertical = event.keyCode == KeyEvent.KEYCODE_DPAD_UP || event.keyCode == KeyEvent.KEYCODE_DPAD_DOWN
        if (event.action == KeyEvent.ACTION_DOWN && vertical && inContent(focused) &&
            focused !is android.widget.AbsListView) {
            val direction = if (event.keyCode == KeyEvent.KEYCODE_DPAD_UP) FOCUS_UP else FOCUS_DOWN
            val next = focused?.focusSearch(direction)
            if (next == null || next === focused || !inContent(next)) {
                val contentTarget = android.view.FocusFinder.getInstance()
                    .findNextFocus(body, focused, direction)
                    ?.takeIf { it !== focused && inContent(it) }
                if (contentTarget != null) contentTarget.requestFocus()
                else if (direction == FOCUS_UP) navTarget().requestFocus()
                return true
            }
        }
        if (event.action == KeyEvent.ACTION_DOWN && event.keyCode == KeyEvent.KEYCODE_DPAD_LEFT &&
            inContent(focused) && focused !is android.widget.AbsListView && focused !is HandlesHorizontalKeys) {
            val next = focused?.focusSearch(FOCUS_LEFT)
            if (next == null || !inContent(next) || next === focused) {
                navTarget().requestFocus()
                return true
            }
        }
        val handled = super.dispatchKeyEvent(event)
        if (event.action == KeyEvent.ACTION_DOWN && vertical && inContent(focused) && !inContent(findFocus())) {
            focused?.requestFocus()
            return true
        }
        return handled
    }
}



/** 只有图标的圆钮：直接按 View 中心绘制，避免 compoundDrawable 被文字行高顶偏。 */
private class SearchGlyphButton(
    context: Context,
    private val glyph: TvGlyph,
) : TvTextView(context) {
    init {
        text = ""
        gravity = android.view.Gravity.CENTER
        includeFontPadding = false
    }

    fun setGlyphInk(color: Int) {
        glyph.ink = color
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val d = glyph
        val left = (width - d.intrinsicWidth) / 2
        val top = (height - d.intrinsicHeight) / 2
        d.setBounds(left, top, left + d.intrinsicWidth, top + d.intrinsicHeight)
        d.draw(canvas)
    }
}
