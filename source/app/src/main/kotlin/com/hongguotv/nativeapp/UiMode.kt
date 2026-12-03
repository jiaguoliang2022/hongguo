// SPDX-License-Identifier: GPL-3.0-only
package com.hongguotv.nativeapp

import android.content.Context

/**
 * 触摸布局判断：手机 / 平板走触摸（第一下点击直接生效），
 * 电视与遥控盒子走焦点导航。不能只看屏幕宽度，1080p 电视的高度只有 540dp。
 */
internal fun Context.touchUi(): Boolean =
    (this as? MainActivity)?.isTouchUi()
        ?: (resources.configuration.smallestScreenWidthDp < 600)
