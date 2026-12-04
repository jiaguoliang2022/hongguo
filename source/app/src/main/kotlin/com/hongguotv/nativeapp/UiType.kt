// SPDX-License-Identifier: GPL-3.0-only
package com.hongguotv.nativeapp

/**
 * 全应用统一的字号与控件尺寸。
 *
 * 以前每个页面各写 12.5、13.5、15、17、22 等字号，相邻档只差 0.5–1sp。
 * 这里统一收成 12 / 14 / 16 / 20 / 24 / 28 六档，按钮高度收成 52 / 44 / 36。
 */
object UiType {
    /** 全站只允许这 6 档字号，页面不得再写数字字面量。 */
    const val CAPTION = 12f
    const val BODY = 14f
    const val LABEL = 16f
    const val TITLE = 20f
    const val HEADING = 24f
    const val HERO = 28f

    /** 把历史字号收敛到 6 档，不再保留 13/18/22 这类中间值。 */
    fun snap(size: Float): Float = when {
        size <= 12.5f -> CAPTION
        size <= 14.5f -> BODY
        size <= 17.5f -> LABEL
        size <= 20.5f -> TITLE
        size <= 24.5f -> HEADING
        else -> HERO
    }
}

/** 字体只用系统字重 400 / 700 / 900，不再用 DEFAULT_BOLD 伪粗。 */
object TvType {
    val regular: android.graphics.Typeface = android.graphics.Typeface.create("sans-serif", android.graphics.Typeface.NORMAL)
    val strong: android.graphics.Typeface = android.graphics.Typeface.create("sans-serif", android.graphics.Typeface.BOLD)

    /** 大标题用 Black 字重，原版标题的厚重感主要来自 900 + 负字距。 */
    val display: android.graphics.Typeface = runCatching {
        android.graphics.Typeface.create("sans-serif-black", android.graphics.Typeface.NORMAL)
    }.getOrDefault(strong)
}

object UiSize {
    /** 主按钮 52dp，次按钮/输入框 44dp，chip 36dp。 */
    const val PRIMARY = 52
    const val CONTROL = 44

    /** 设置行、列表行。 */
    const val ROW = 48

    /** 小标签、筛选项。 */
    const val CHIP = 36

    /** 页面左右安全边距：手机 20dp，电视/横屏 24dp。 */
    const val PHONE_PAD = 20
    const val WIDE_PAD = 24

    const val RADIUS = 12
}
