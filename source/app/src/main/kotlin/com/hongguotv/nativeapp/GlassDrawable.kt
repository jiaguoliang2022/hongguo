// SPDX-License-Identifier: GPL-3.0-only
package com.hongguotv.nativeapp

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable

/**
 * 液态玻璃底：半透明底 + 内侧四边吸光 + 顶部内高光 + 1px 描边。
 *
 * 原版用 GLSL 做折射，这里用四层绘制逼近同样的光学观感：
 * 1. 5.5% 白底纹，让暗背景不至于变成纯黑块；
 * 2. 四边向内渐隐的暗边，制造玻璃厚度；
 * 3. 顶部 1/3 高度的高光带，模拟斜上方光源；
 * 4. 1px 白 11% 描边，暗色背景上也能勾出边界。
 */
class GlassDrawable(
    private val radiusPx: Float,
    private val dark: Boolean,
    private val strong: Boolean,
    private val density: Float,
) : Drawable() {
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shade = Paint(Paint.ANTI_ALIAS_FLAG)
    private val highlight = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private val rect = RectF()

    init {
        stroke.style = Paint.Style.STROKE
        stroke.strokeWidth = maxOf(1f, density)
        stroke.color = if (dark) Color.argb(28, 255, 255, 255) else Color.argb(34, 60, 45, 28)
    }

    override fun onBoundsChange(bounds: Rect) {
        rect.set(bounds)
        path.reset()
        path.addRoundRect(rect, radiusPx, radiusPx, Path.Direction.CW)
        buildShaders()
    }

    private fun buildShaders() {
        if (rect.isEmpty) return
        val edge = 14f * density
        // 四边吸光：左右各一层，上下一层，边缘暗、内侧透明。
        val left = LinearGradient(rect.left, 0f, rect.left + edge, 0f,
            if (dark) Color.argb(58, 0, 0, 0) else Color.argb(26, 90, 70, 50),
            Color.TRANSPARENT, Shader.TileMode.CLAMP)
        val right = LinearGradient(rect.right, 0f, rect.right - edge, 0f,
            if (dark) Color.argb(58, 0, 0, 0) else Color.argb(26, 90, 70, 50),
            Color.TRANSPARENT, Shader.TileMode.CLAMP)
        val top = LinearGradient(0f, rect.top, 0f, rect.top + edge,
            if (dark) Color.argb(42, 0, 0, 0) else Color.argb(18, 90, 70, 50),
            Color.TRANSPARENT, Shader.TileMode.CLAMP)
        val bottom = LinearGradient(0f, rect.bottom, 0f, rect.bottom - edge,
            if (dark) Color.argb(70, 0, 0, 0) else Color.argb(22, 90, 70, 50),
            Color.TRANSPARENT, Shader.TileMode.CLAMP)
        // 用一个 shader 只能画一层，这里在 onDraw 里按四条边分别切换。
        highlight.shader = LinearGradient(
            0f, rect.top, 0f, rect.top + rect.height() * .42f,
            if (dark) Color.argb(20, 255, 255, 255) else Color.argb(10, 255, 255, 255),
            Color.TRANSPARENT, Shader.TileMode.CLAMP,
        )
        edges = arrayOf(left, right, top, bottom)
    }

    private var edges: Array<Shader>? = null

    override fun draw(canvas: Canvas) {
        if (rect.isEmpty) return
        canvas.save()
        canvas.clipPath(path)
        fill.color = if (dark) {
            Color.argb(if (strong) 236 else 214, 26, 23, 21)
        } else {
            Color.argb(if (strong) 248 else 232, 255, 253, 247)
        }
        canvas.drawRect(rect, fill)
        // 5.5% 白底纹
        fill.color = Color.argb(if (dark) 14 else 0, 255, 255, 255)
        canvas.drawRect(rect, fill)
        val e = edges
        if (e != null) {
            shade.shader = e[0]
            canvas.drawRect(rect.left, rect.top, rect.left + 14f * density, rect.bottom, shade)
            shade.shader = e[1]
            canvas.drawRect(rect.right - 14f * density, rect.top, rect.right, rect.bottom, shade)
            shade.shader = e[2]
            canvas.drawRect(rect.left, rect.top, rect.right, rect.top + 14f * density, shade)
            shade.shader = e[3]
            canvas.drawRect(rect.left, rect.bottom - 14f * density, rect.right, rect.bottom, shade)
        }
        canvas.drawRect(rect, highlight)
        canvas.restore()
        canvas.drawPath(path, stroke)
    }

    override fun setAlpha(alpha: Int) {
        fill.alpha = alpha
        shade.alpha = alpha
        highlight.alpha = alpha
        stroke.alpha = alpha
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        fill.colorFilter = colorFilter
        shade.colorFilter = colorFilter
        highlight.colorFilter = colorFilter
        stroke.colorFilter = colorFilter
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}
