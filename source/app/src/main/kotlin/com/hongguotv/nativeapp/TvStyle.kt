// SPDX-License-Identifier: GPL-3.0-only
package com.hongguotv.nativeapp

// TV 界面的公共颜色及背景样式；调整公共外观时优先查看此处。

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable

/** Shared native colors and shapes; no live blur or focus animation. */
object TvStyle {
    data class Palette(
        val id: String, val label: String, val background: Int, val surface: Int,
        val raised: Int, val accent: Int, val text: Int, val muted: Int, val outline: Int,
    )
    private fun palette(id: String, label: String, vararg colors: String) =
        colors.map { Color.parseColor(it) }.let {
            Palette(id, label, it[0], it[1], it[2], it[3], it[4], it[5], it[6])
        }
    // 只保留两套：暗夜玻璃 + 米黄日间。暗夜色板取自原版规格：暖黑底 + 卡面 + 珊瑚橙。
    val themes = listOf(
        palette("night", "暗夜玻璃", "#12100F", "#1A1715", "#241F1C", "#FF6A4A", "#F5F1EC", "#A39A92", "#1CFFFFFF"),
        palette("cream", "米黄", "#F5EFE2", "#FFFDF8", "#EADFCA", "#A94D2C", "#2B2118", "#6D5F4E", "#22000000"),
    )
    private const val PREF = "appearance"
    private const val MODE_KEY = "themeMode"
    private const val MODE_AUTO = "auto"
    var current: Palette = themes.first()
        private set
    var followsSystem: Boolean = true
        private set
    private fun systemLight(context: Context): Boolean =
        (context.resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
            android.content.res.Configuration.UI_MODE_NIGHT_NO
    fun load(context: Context) {
        val mode = context.getSharedPreferences(PREF, Context.MODE_PRIVATE).getString(MODE_KEY, "night").orEmpty()
        followsSystem = mode == MODE_AUTO || mode.isBlank()
        current = when (mode) {
            "night" -> themes[0]
            "cream" -> themes[1]
            else -> if (systemLight(context)) themes[1] else themes[0]
        }
    }
    fun select(context: Context, palette: Palette) {
        current = palette
        followsSystem = false
        context.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().putString(MODE_KEY, palette.id).apply()
    }
    fun followSystem(context: Context) {
        followsSystem = true
        context.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().putString(MODE_KEY, MODE_AUTO).apply()
        load(context)
    }
    val background get() = current.background
    val surface get() = current.surface
    val raised get() = current.raised
    val accent get() = current.accent
    val text get() = current.text
    val muted get() = current.muted
    val outline get() = current.outline
    /** 按压态：主色压暗约 8%，不新增色值。 */
    val accentPressed: Int
        get() = Color.rgb(
            (Color.red(accent) * .92f).toInt(),
            (Color.green(accent) * .92f).toInt(),
            (Color.blue(accent) * .92f).toInt(),
        )
    /** 深色主题的白色半透明控件底；浅色主题换成淡墨色，避免按钮在米黄背景上消失。 */
    fun tint(alpha: Int): Int =
        if (isLight) Color.argb((alpha * .55f).toInt().coerceAtLeast(8), 60, 45, 28)
        else Color.argb(alpha, 255, 255, 255)

    /** 主色上的文字/图标，统一白色。 */
    val onAccent: Int get() = Color.WHITE
    /** 选中胶囊/集数底色：暗夜玻璃用珊瑚橙，米黄保留原鲜红，避免两套色板串色。 */
    val selection: Int
        get() = if (current.id == "night") accent else Color.parseColor("#E60012")
    val isLight: Boolean get() = Color.luminance(background) > .55f

    const val RADIUS_S = 8
    const val RADIUS_M = 12
    const val RADIUS_L = 18
    const val RADIUS_XL = 22
    const val RADIUS_FULL = 999

    const val PAD_PHONE = 20
    const val PAD_TV = 24
    const val GAP = 12

    /** 全站唯一海报比例：3:4。 */
    const val POSTER_ASPECT = .75f

    /** 液态玻璃：半透明底 + 四边吸光 + 顶部内高光 + 1px 描边（见 GlassDrawable）。 */
    fun glass(
        context: Context,
        radius: Int = RADIUS_XL,
        strong: Boolean = false,
        light: Boolean = false,
    ): GlassDrawable {
        val d = context.resources.displayMetrics.density
        return GlassDrawable(radius * d, dark = !(light || isLight), strong = strong, density = d)
    }

    fun shape(context: Context, color: Int, border: Int = Color.TRANSPARENT, radius: Int = RADIUS_M) =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = radius * context.resources.displayMetrics.density
            setStroke((1 * context.resources.displayMetrics.density).toInt(), border)
        }

    fun card(context: Context, focused: Boolean, selected: Boolean = false) =
        GradientDrawable().apply {
            setColor(if (focused) raised else if (selected) raised else surface)
            cornerRadius = RADIUS_L * context.resources.displayMetrics.density
            setStroke(maxOf(1, (1 * context.resources.displayMetrics.density).toInt()),
                if (focused) text else Color.TRANSPARENT)
        }
}
