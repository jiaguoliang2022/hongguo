// SPDX-License-Identifier: GPL-3.0-only
package com.hongguotv.nativeapp

import android.content.Context

/**
 * 选集每页显示多少集。
 *
 * 大剧动辄 180+ 集，固定 20 集一页要翻十次；这里允许 10/20/30/50 四档，
 * 电视端格子少就用小档，手机竖屏可以拉满。存 SharedPreferences，不参与备份。
 */
internal object EpisodePages {
    private const val PREFS = "episode-pages"
    private const val KEY = "size"
    val options = listOf(10, 20, 30, 50)
    const val DEFAULT = 20

    fun size(context: Context): Int {
        val stored = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt(KEY, DEFAULT)
        return if (stored in options) stored else DEFAULT
    }

    fun save(context: Context, value: Int) {
        val next = if (value in options) value else DEFAULT
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putInt(KEY, next).apply()
    }
}
