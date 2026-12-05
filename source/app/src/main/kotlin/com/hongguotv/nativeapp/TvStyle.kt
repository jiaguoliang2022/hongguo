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
    // 纯黑单主题：全 App 只有这一套色板。取消跟随系统、取消米黄浅色，
    // 免得两套色互相串（暗夜页里冒出白底白字就是这么来的）。
    // 强调色用正红：珊瑚橙在黑底上偏粉，#E60012 又压不住纯黑，取中间那一档。
    val current: Palette = palette(
        "night", "纯黑",
        "#12100F", "#1A1715", "#241F1C", "#FF3B30", "#F5F1EC", "#B8AFA6", "#29FFFFFF",
    )
    private const val PREF = "appearance"
    private const val MODE_KEY = "themeMode"
    /** 旧版本存过 dark/cream/auto 的主题偏好，启动时清掉，避免残留值被别处读到。 */
    fun load(context: Context) {
        val prefs = context.getSharedPreferences(PREF, Context.MODE_PRIVATE)
        if (prefs.contains(MODE_KEY)) prefs.edit().remove(MODE_KEY).apply()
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
    /** 半透明控件底：深色底上一律用白。 */
    fun tint(alpha: Int): Int = Color.argb(alpha, 255, 255, 255)

    /** 主色上的文字/图标，统一白色。 */
    val onAccent: Int get() = Color.WHITE
    /** 选中胶囊/集数底色：全站只用强调色。 */
    val selection: Int get() = accent
    /** 现在只有纯黑一套，保留这个常量让旧调用点不必逐个改判断。 */
    val isLight: Boolean get() = false

    const val RADIUS_S = 8
    const val RADIUS_M = 12
    const val RADIUS_L = 18
    const val RADIUS_XL = 22
    const val RADIUS_FULL = 999
    /** 海报卡专用圆角：列表缩略图和网格大图同一档，不再 8/12/14/18 各一套。 */
    const val RADIUS_POSTER = 16

    const val PAD_PHONE = 20
    const val PAD_TV = 24
    const val GAP = 12
    // 纵向节奏三档：行内 8、块与块 16、分区之间 24。页面只允许用这三档，不再随手写 10/14/18/20。
    const val GAP_TIGHT = 8
    const val GAP_BLOCK = 16
    const val GAP_SECTION = 24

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
