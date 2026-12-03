// SPDX-License-Identifier: GPL-3.0-only
package com.hongguotv.nativeapp

/**
 * 全应用统一的字号与控件尺寸。
 *
 * 之前每个页面各自写 12.5、13.5、14.5、15、16、17、19、22、23，
 * 相邻字号只差 0.5–1sp，拼在一起就显得大小不一。这里收成 7 档字号，
 * 所有文本按最接近的一档落位；按钮高度也统一成 44/48 两个主尺寸。
 */
object UiType {
    const val CAPTION = 12f
    const val META = 13f
    const val BODY = 14f
    const val LABEL = 16f
    const val TITLE = 18f
    const val HEADING = 20f
    const val HERO = 24f

    /** 把任意历史字号收敛到统一档位，避免同一屏出现 12/12.5/13/13.5。 */
    fun snap(size: Float): Float = when {
        size <= 12.5f -> CAPTION
        size <= 13.5f -> META
        size <= 14.5f -> BODY
        size <= 17.5f -> LABEL
        size <= 18.5f -> TITLE
        size <= 22.5f -> HEADING
        else -> HERO
    }
}

object UiSize {
    /** 普通按钮、胶囊按钮。 */
    const val CONTROL = 44

    /** 设置行、列表行。 */
    const val ROW = 48

    /** 小标签、筛选项。 */
    const val CHIP = 40

    /** 页面左右安全边距：手机 16dp，电视/横屏 20dp。 */
    const val PHONE_PAD = 16
    const val WIDE_PAD = 20

    const val RADIUS = 12
}
