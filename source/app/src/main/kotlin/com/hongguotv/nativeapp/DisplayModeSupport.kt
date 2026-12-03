// SPDX-License-Identifier: GPL-3.0-only
package com.hongguotv.nativeapp

import android.content.Context
import android.content.res.Configuration
import android.content.pm.PackageManager
import android.app.UiModeManager

/**
 * 唐三果是手机 / 电视自适应客户端：
 * 设置里可以选「自动识别」「电视模式」「手机模式」，手动模式优先于识别结果。
 */
internal object DisplayModeSupport {
    fun isPhone(context: Context, preference: DisplayMode): Boolean = when (preference) {
        DisplayMode.PHONE -> true
        DisplayMode.TV -> false
        DisplayMode.AUTO -> looksLikeTouch(context)
    }

    /** 触摸大屏（平板 / 折叠屏展开）沿用触摸界面，只放宽栏数，不走电视遥控布局。 */
    fun isTablet(context: Context, preference: DisplayMode): Boolean =
        isPhone(context, preference) && context.resources.configuration.smallestScreenWidthDp >= 600

    /** 读取用户保存的界面模式；读取下载等二级页面时也用它，保证和主界面同一套横竖屏规则。 */
    fun preferred(context: Context): DisplayMode {
        val raw = context.getSharedPreferences("native-library-v1", Context.MODE_PRIVATE)
            .getString("displayMode", null)
        return DisplayMode.entries.firstOrNull { it.name == raw } ?: DisplayMode.AUTO
    }

    fun isTv(context: Context): Boolean = !isPhone(context, preferred(context))

    /** 当前设备是不是真正的触摸设备。用来判断手动选的模式和设备是否互相打架。 */
    fun deviceLooksTouch(context: Context): Boolean = looksLikeTouch(context)

    fun modeLabel(context: Context, preference: DisplayMode): String = when (preference) {
        DisplayMode.PHONE -> "手机模式"
        DisplayMode.TV -> "电视模式"
        DisplayMode.AUTO -> when {
            !looksLikeTouch(context) -> "自动识别 · 当前电视"
            isTablet(context, preference) -> "自动识别 · 当前平板"
            else -> "自动识别 · 当前手机"
        }
    }

    private fun looksLikeTouch(context: Context): Boolean {
        val pm = context.packageManager
        val television = pm.hasSystemFeature(PackageManager.FEATURE_TELEVISION) ||
            pm.hasSystemFeature(PackageManager.FEATURE_LEANBACK)
        if (television) return false
        val uiMode = (context.getSystemService(Context.UI_MODE_SERVICE) as? UiModeManager)?.currentModeType
        if (uiMode == Configuration.UI_MODE_TYPE_TELEVISION) return false
        // 电视盒子 / 投屏盒常被误判为触摸设备，没有触摸屏就直接按遥控布局处理。
        return pm.hasSystemFeature(PackageManager.FEATURE_TOUCHSCREEN)
    }
}
