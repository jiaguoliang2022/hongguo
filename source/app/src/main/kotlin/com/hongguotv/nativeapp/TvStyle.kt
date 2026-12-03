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
    val themes = listOf(
        palette("dark", "经典黑", "#090A0D", "#15161A", "#212228", "#FF5A44", "#F7F7FA", "#9698A2", "#2B2D34"),
        palette("light", "纯净白", "#F3F5F8", "#FFFFFF", "#E1E7F0", "#B83226", "#172033", "#526078", "#BCC6D5"),
        palette("sand", "暖米色", "#F4EFE5", "#FFFBF2", "#E8DDC9", "#984020", "#332A20", "#6D604E", "#C7B89D"),
        palette("forest", "森林绿", "#101E1A", "#192D26", "#2A4539", "#88D5A7", "#EFF8F1", "#AAC1B2", "#4B6858"),
        palette("ocean", "深海蓝", "#101B2D", "#192B43", "#2A405E", "#87C7FF", "#F0F6FF", "#ADBDD3", "#49617F"),
        palette("graphite", "石墨灰", "#141416", "#1F2023", "#2D2F33", "#FF6B4A", "#F4F4F5", "#A6A7AB", "#3A3C41"),
        palette("midnight", "午夜紫", "#151020", "#211A33", "#2E2547", "#B78CFF", "#F3EEFF", "#B0A3C8", "#443A61"),
        palette("pine", "松林绿", "#0F1B16", "#18291F", "#253D2E", "#7BD8A4", "#EEF9F2", "#A8C4B3", "#365944"),
        palette("brown", "暖棕夜", "#1B1410", "#2A2019", "#3A2B21", "#E8A06A", "#FFF3EA", "#C2A894", "#5A4232"),
        palette("wine", "酒红夜", "#1C1013", "#2A181D", "#3A222A", "#FF7A8A", "#FFF0F2", "#C8A2AA", "#5C3038"),
        palette("darkGold", "暗金岩", "#18150F", "#272117", "#382F20", "#E8B860", "#FFF7E8", "#C6B18A", "#5A4830"),
        palette("deepTeal", "深海青", "#0E1A1D", "#172A2E", "#233D42", "#6FD8D0", "#ECFFFD", "#A7C6C4", "#2F555A"),
        palette("steelBlue", "钢蓝夜", "#101722", "#1A2638", "#26364E", "#7FB4FF", "#EEF4FF", "#A8B8D0", "#3C5370"),
        palette("inkPurple", "墨紫夜", "#17121F", "#241B30", "#332545", "#C79BFF", "#F7F0FF", "#B4A5C8", "#493A5E"),
        palette("hazeBlue", "雾霾蓝", "#E8EEF4", "#F5F9FC", "#D9E2EC", "#3E6E9C", "#1B2A3A", "#5E7185", "#C2D0DE"),
        palette("cream", "奶油米", "#F7F1E3", "#FFFDF8", "#EDE2CC", "#B46A2A", "#33291D", "#6D604E", "#D5C4A6"),
        palette("mint", "薄荷浅", "#EAF6F1", "#F8FFFC", "#D7EDE4", "#2E8B6E", "#173A30", "#527A6C", "#BBDACE"),
        palette("sakura", "樱粉浅", "#F9EEF1", "#FFF8FA", "#EED7DE", "#C05676", "#3A2028", "#7D5A64", "#E2C3CC"),
        palette("lavender", "薰衣浅", "#F1EEF8", "#FAF8FF", "#E2DBF2", "#7556B8", "#2A203D", "#65587D", "#D0C5E5"),
        palette("sky", "天青浅", "#EAF3F7", "#F8FCFE", "#D6E7F0", "#34789A", "#18313D", "#557384", "#BFD9E5"),
        palette("oatmeal", "燕麦灰", "#EFECE6", "#FAF8F4", "#DED8CD", "#8A6A43", "#2D271F", "#6D665A", "#CFC6B5"),
        palette("lemon", "浅柠檬", "#F7F5D9", "#FFFEF2", "#EDE9C2", "#9A8A1F", "#33301A", "#6F6B4A", "#DDD7A8"),
        palette("coral", "浅珊瑚", "#FBEEE8", "#FFF9F6", "#F3D8CC", "#D85A3A", "#3A211A", "#7A5C52", "#E8C3B5"),
        palette("sage", "浅灰绿", "#EEF2EC", "#FAFCF8", "#DCE5D7", "#5C7A52", "#263026", "#657361", "#C9D5C4"),
    )
    var current: Palette = themes.first()
        private set
    fun load(context: Context) {
        val id = context.getSharedPreferences("appearance", Context.MODE_PRIVATE).getString("theme", "dark")
        current = themes.firstOrNull { it.id == id } ?: themes.first()
    }
    fun select(context: Context, palette: Palette) {
        current = palette
        context.getSharedPreferences("appearance", Context.MODE_PRIVATE).edit().putString("theme", palette.id).apply()
    }
    val background get() = current.background
    val surface get() = current.surface
    val raised get() = current.raised
    val accent get() = current.accent
    val text get() = current.text
    val muted get() = current.muted
    val outline get() = current.outline
    val isLight: Boolean get() = Color.luminance(background) > .55f
    const val POSTER_ASPECT = .7f

    /** 深色液态玻璃：半透明底 + 细描边，避免整块纯黑显得死板。 */
    fun glass(
        context: Context,
        radius: Int = 24,
        strong: Boolean = false,
        light: Boolean = false,
    ) = GradientDrawable().apply {
        setColor(
            if (light) Color.argb(240, 244, 244, 247)
            else if (strong) Color.argb(248, 24, 25, 30)
            else Color.argb(224, 19, 20, 24)
        )
        cornerRadius = radius * context.resources.displayMetrics.density
        setStroke(
            maxOf(1, (1 * context.resources.displayMetrics.density).toInt()),
            if (light) Color.argb(26, 0, 0, 0) else Color.argb(44, 255, 255, 255),
        )
    }

    fun shape(context: Context, color: Int, border: Int = Color.TRANSPARENT, radius: Int = 10) =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = radius * context.resources.displayMetrics.density
            setStroke((2 * context.resources.displayMetrics.density).toInt(), border)
        }

    fun card(context: Context, focused: Boolean, selected: Boolean = false) =
        GradientDrawable().apply {
            setColor(if (focused) raised else if (selected) raised else surface)
            cornerRadius = 7 * context.resources.displayMetrics.density
            setStroke(maxOf(1, (2 * context.resources.displayMetrics.density).toInt()),
                if (focused) text else Color.TRANSPARENT)
        }
}
