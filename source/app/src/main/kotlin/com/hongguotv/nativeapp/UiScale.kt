// SPDX-License-Identifier: GPL-3.0-only
package com.hongguotv.nativeapp

import android.content.Context
import android.content.res.Configuration

/** 手机界面：全局字号缩放 + 海报列表每行张数。两者都落在 appearance 偏好里。 */
internal object UiScale {
    private const val FILE = "appearance"
    // 上限 1.3：再大就会把固定高度的大字 Banner、底栏和 6 列卡片挤坏。
    val sizes = listOf("0.9", "1.0", "1.1", "1.2", "1.3")
    // 手机竖屏和 TV 横屏各自独立，互不联动。
    val phoneColumnOptions = listOf("1 列", "2 列", "3 列")
    val tvColumnOptions = listOf("4 列", "5 列", "6 列", "8 列")

    private fun prefs(context: Context) = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun value(context: Context): Float =
        prefs(context).getFloat("uiScale", 1f).coerceIn(0.9f, 1.3f)

    fun setValue(context: Context, value: Float) {
        prefs(context).edit().putFloat("uiScale", value.coerceIn(0.9f, 1.3f)).apply()
    }

    fun sizeLabel(context: Context): String = String.format(java.util.Locale.US, "%.1f", value(context))

    private fun legacyIndex(context: Context): Int =
        prefs(context).getInt("listColumns", -1)

    /** 手机竖屏：1/2/3 列，默认 3 列。 */
    fun phoneColumns(context: Context): Int {
        val stored = prefs(context).getInt("phoneColumns", -1)
        val fallback = legacyIndex(context).takeIf { it >= 0 }?.plus(1) ?: 3
        return (if (stored > 0) stored else fallback).coerceIn(1, 3)
    }

    fun setPhoneColumns(context: Context, value: Int) {
        prefs(context).edit().putInt("phoneColumns", value.coerceIn(1, 3)).apply()
    }

    /** TV 横屏：4/5/6/8 列，默认 6 列。 */
    fun tvColumns(context: Context): Int {
        val stored = prefs(context).getInt("tvColumns", -1)
        val fallback = legacyIndex(context).takeIf { it >= 0 }?.plus(4) ?: 6
        return (if (stored > 0) stored else fallback).coerceIn(4, 8)
    }

    fun setTvColumns(context: Context, value: Int) {
        prefs(context).edit().putInt("tvColumns", value.coerceIn(4, 8)).apply()
    }

    fun phoneColumnLabel(context: Context): String = "${phoneColumns(context)} 列"

    fun tvColumnLabel(context: Context): String = "${tvColumns(context)} 列"

    /** 把字号缩放塞进 Activity 的 Configuration；只给手机，电视/平板保持原始字号。 */
    fun wrap(base: Context): Context {
        // 电视盒子最小宽度普遍 >=600dp；全局 fontScale 会把 TV 的 6 列卡片标题挤成一字一行。
        if (base.resources.configuration.smallestScreenWidthDp >= 600) return base
        val config = Configuration(base.resources.configuration)
        config.fontScale = value(base)
        return base.createConfigurationContext(config)
    }
}
