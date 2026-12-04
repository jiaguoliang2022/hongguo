// SPDX-License-Identifier: GPL-3.0-only
package com.hongguotv.nativeapp

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.LayerDrawable

/**
 * 真·毛玻璃底：把弹窗打开前的页面缩略图抓下来做高斯近似模糊，铺在弹窗底下。
 *
 * 低版本电视盒子拿不到 RenderEffect，所以不用系统模糊；为了不在低配盒子上卡顿，
 * 只抓 1/5 尺寸再模糊，画面本身是虚化的，放大后看不出区别。
 */
internal object TvGlass {

    fun backdrop(activity: Activity, dim: Int = 0x8A000000.toInt()): Drawable? =
        runCatching { capture(activity, dim) }.getOrNull()

    private fun capture(activity: Activity, dim: Int): Drawable? {
        val root = activity.window?.decorView ?: return null
        // TextureView / SurfaceView 是硬件图层，画进软件画布会直接抛异常把 App 带走；
        // 播放页一律退回渐变玻璃，不做抓屏。
        if ((activity as? MainActivity)?.playerUiActive() == true) return null
        if (hasHardwareLayer(root)) return null
        val width = root.width
        val height = root.height
        if (width <= 0 || height <= 0) return null
        val scale = 0.2f
        val w = (width * scale).toInt().coerceIn(8, 640)
        val h = (height * scale).toInt().coerceIn(8, 360)
        val bitmap =
            runCatching {
                val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(bmp)
                canvas.scale(w / width.toFloat(), h / height.toFloat())
                drawSoft(root, canvas)
                blur(bmp, 10)
                bmp
            }.getOrNull() ?: return null
        val frost = BitmapDrawable(activity.resources, bitmap).apply { isFilterBitmap = true }
        // 模糊图 + 一层半透明深色，保证白色文字在任何画面（包括亮场景）上都读得清。
        val scrim = ColorDrawable(Color.argb(24, 0, 0, 0))
        val layers = LayerDrawable(arrayOf<Drawable>(frost, scrim))
        if (dim > 0) {
            return LayerDrawable(arrayOf<Drawable>(layers, ColorDrawable(Color.argb((dim ushr 24), 0, 0, 0))))
        }
        return layers
    }


    /**
     * 逐个子 View 画进软件画布：某个子 View 带硬件位图或特殊图层时只跳过它，
     * 不再让整次抓屏失败（更早的版本是整体 draw，一处异常就整块玻璃没了）。
     */
    private fun drawSoft(view: android.view.View, canvas: Canvas) {
        if (view.visibility != android.view.View.VISIBLE) return
        runCatching {
            canvas.save()
            canvas.translate(view.left.toFloat(), view.top.toFloat())
            if (view is android.view.ViewGroup) {
                view.background?.let {
                    runCatching {
                        it.setBounds(0, 0, view.width, view.height)
                        it.draw(canvas)
                    }
                }
                for (i in 0 until view.childCount) drawSoft(view.getChildAt(i), canvas)
            } else if (view !is android.view.TextureView && view !is android.view.SurfaceView) {
                runCatching { view.draw(canvas) }
            }
            canvas.restore()
        }
    }

    /** 没有抓屏能力时的渐变玻璃：深色半透明 + 顶部高光 + 细描边。 */
    fun frost(context: android.content.Context, radius: Int = 18): Drawable {
        val d = context.resources.displayMetrics.density
        return android.graphics.drawable.GradientDrawable(
            android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(Color.argb(232, 38, 40, 46), Color.argb(232, 22, 24, 28)),
        ).apply {
            cornerRadius = radius * d
            setStroke((1 * d).toInt(), Color.argb(48, 255, 255, 255))
        }
    }

    private fun hasHardwareLayer(view: android.view.View): Boolean {
        if (view is android.view.TextureView || view is android.view.SurfaceView) return true
        if (view is android.view.ViewGroup) {
            for (i in 0 until view.childCount) {
                if (hasHardwareLayer(view.getChildAt(i))) return true
            }
        }
        return false
    }

    /** 三次方框模糊近似高斯，半径按缩略图尺寸取，够用且快。 */
    private fun blur(bitmap: Bitmap, radius: Int) {
        val r = radius.coerceIn(1, 30)
        val w = bitmap.width
        val h = bitmap.height
        val pixels = IntArray(w * h)
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
        val temp = IntArray(w * h)
        repeat(3) {
            blurPass(pixels, temp, w, h, r, true)
            blurPass(temp, pixels, w, h, r, false)
        }
        bitmap.setPixels(pixels, 0, w, 0, 0, w, h)
    }

    private fun blurPass(src: IntArray, dst: IntArray, w: Int, h: Int, radius: Int, horizontal: Boolean) {
        val span = radius * 2 + 1
        if (horizontal) {
            for (y in 0 until h) {
                var a = 0; var r = 0; var g = 0; var b = 0
                val row = y * w
                for (i in -radius..radius) {
                    val p = src[row + i.coerceIn(0, w - 1)]
                    a += p ushr 24 and 0xFF; r += p ushr 16 and 0xFF
                    g += p ushr 8 and 0xFF; b += p and 0xFF
                }
                for (x in 0 until w) {
                    dst[row + x] = ((a / span) shl 24) or ((r / span) shl 16) or ((g / span) shl 8) or (b / span)
                    val out = src[row + (x - radius).coerceIn(0, w - 1)]
                    val into = src[row + (x + radius + 1).coerceIn(0, w - 1)]
                    a += (into ushr 24 and 0xFF) - (out ushr 24 and 0xFF)
                    r += (into ushr 16 and 0xFF) - (out ushr 16 and 0xFF)
                    g += (into ushr 8 and 0xFF) - (out ushr 8 and 0xFF)
                    b += (into and 0xFF) - (out and 0xFF)
                }
            }
        } else {
            for (x in 0 until w) {
                var a = 0; var r = 0; var g = 0; var b = 0
                for (i in -radius..radius) {
                    val p = src[i.coerceIn(0, h - 1) * w + x]
                    a += p ushr 24 and 0xFF; r += p ushr 16 and 0xFF
                    g += p ushr 8 and 0xFF; b += p and 0xFF
                }
                for (y in 0 until h) {
                    dst[y * w + x] = ((a / span) shl 24) or ((r / span) shl 16) or ((g / span) shl 8) or (b / span)
                    val out = src[(y - radius).coerceIn(0, h - 1) * w + x]
                    val into = src[(y + radius + 1).coerceIn(0, h - 1) * w + x]
                    a += (into ushr 24 and 0xFF) - (out ushr 24 and 0xFF)
                    r += (into ushr 16 and 0xFF) - (out ushr 16 and 0xFF)
                    g += (into ushr 8 and 0xFF) - (out ushr 8 and 0xFF)
                    b += (into and 0xFF) - (out and 0xFF)
                }
            }
        }
    }
}
