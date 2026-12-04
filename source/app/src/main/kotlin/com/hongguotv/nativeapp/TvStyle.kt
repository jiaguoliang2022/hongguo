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
    // 只保留两套：纯黑夜 + 米黄日间。其余配色全部删除，避免维护多套对比度。
    val themes = listOf(
        palette("night", "纯黑", "#000000", "#181818", "#242424", "#FF7761", "#FFFFFF", "#B4B5BE", "#1AFFFFFF"),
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
        val mode = context.getSharedPreferences(PREF, Context.MODE_PRIVATE).getString(MODE_KEY, MODE_AUTO).orEmpty()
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
    /** 选中胶囊/集数底色：固定正红，不随主题变成棕红。 */
    val selection: Int get() = Color.parseColor("#E60012")
    val isLight: Boolean get() = Color.luminance(background) > .55f

    const val RADIUS_S = 8
    const val RADIUS_M = 12
    const val RADIUS_L = 16
    const val RADIUS_XL = 24
    const val RADIUS_FULL = 999

    const val PAD_PHONE = 20
    const val PAD_TV = 24
    const val GAP = 12

    /** 全站唯一海报比例：3:4。 */
    const val POSTER_ASPECT = .75f

    /** 深色液态玻璃：半透明底 + 细描边，避免整块纯黑显得死板。 */
    fun glass(
        context: Context,
        radius: Int = RADIUS_XL,
        strong: Boolean = false,
        light: Boolean = false,
    ) = GradientDrawable().apply {
        // 玻璃控件必须跟随主题：米黄主题不能继续画深色玻璃，否则按钮会一直是黑的。
        val lightSurface = light || isLight
        setColor(
            if (lightSurface) Color.argb(if (strong) 248 else 230, 255, 253, 247)
            else Color.argb(if (strong) 242 else 224, 24, 24, 24)
        )
        cornerRadius = radius * context.resources.displayMetrics.density
        setStroke(
            maxOf(1, (1 * context.resources.displayMetrics.density).toInt()),
            if (lightSurface) Color.argb(34, 60, 45, 28) else Color.argb(26, 255, 255, 255),
        )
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
