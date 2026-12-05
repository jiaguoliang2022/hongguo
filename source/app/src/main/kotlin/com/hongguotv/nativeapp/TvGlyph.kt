package com.hongguotv.nativeapp

import android.graphics.*
import android.graphics.drawable.Drawable
import androidx.core.graphics.PathParser

/** Small monochrome navigation glyphs, drawn at device resolution. */
internal class TvGlyph(private val kind: Int, private val size: Int, var ink: Int) : Drawable() {
    private val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.7f; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    override fun getIntrinsicWidth() = size
    override fun getIntrinsicHeight() = size
    override fun draw(c: Canvas) {
        c.save(); c.translate(bounds.left.toFloat(), bounds.top.toFloat()); c.scale(bounds.width() / 24f, bounds.height() / 24f)
        pen.color = ink
        fun line(vararg xy: Float) { val p = Path(); p.moveTo(xy[0], xy[1]); for(i in 2 until xy.size step 2) p.lineTo(xy[i], xy[i+1]); c.drawPath(p, pen) }
        when(kind) {
            10 -> { line(7f,3f,21f,12f,7f,21f,7f,3f) }
            11 -> { line(8f,4f,8f,20f); line(16f,4f,16f,20f) }
            12 -> { c.drawArc(3f,3f,21f,21f,135f,270f,false,pen); line(12f,12f,17f,7f); c.drawCircle(12f,12f,1f,pen) }
            13 -> { c.drawRoundRect(2f,4f,22f,20f,2f,2f,pen); line(5f,9f,11f,9f); line(15f,9f,19f,9f); line(8f,15f,17f,15f) }
            14 -> { line(3f,4f,21f,4f,21f,17f,10f,17f,5f,21f,5f,17f,3f,17f,3f,4f); line(7f,9f,17f,9f); line(7f,13f,13f,13f) }
            0 -> { line(3f,11f,12f,3f,21f,11f); line(5f,10f,5f,21f,10f,21f,10f,15f,14f,15f,14f,21f,19f,21f,19f,10f) }
            1 -> { for(x in listOf(4f,14f)) for(y in listOf(4f,14f)) c.drawRoundRect(x,y,x+6,y+6,1f,1f,pen) }
            8 -> { c.drawCircle(12f,12f,9f,pen); line(10f,8f,16f,12f,10f,16f,10f,8f) }
            9 -> {
                for ((x,y) in listOf(3f to 3f, 14f to 3f, 3f to 14f)) {
                    c.drawRect(x,y,x+7,y+7,pen)
                    c.drawPoint(x+3.5f,y+3.5f,pen)
                }
                line(15f,14f,15f,18f,21f,18f,21f,21f)
                c.drawPoint(20f,14f,pen); c.drawPoint(15f,21f,pen)
            }
            7 -> { c.drawCircle(10.5f,10.5f,6.5f,pen); line(15.5f,15.5f,21f,21f) }
            2 -> { line(5f,20f,5f,12f); line(12f,20f,12f,4f); line(19f,20f,19f,8f) }
            3 -> { c.drawCircle(12f,8f,4f,pen); c.drawArc(4f,14f,20f,28f,180f,180f,false,pen) }
            15 -> { c.drawCircle(12f,12f,8.5f,pen); line(12f,7f,12f,12f,16f,14f) }
            16 -> { line(6f,4f,18f,4f,18f,20f,12f,16f,6f,20f,6f,4f) }
            17 -> {
                c.drawRoundRect(9f,3f,15.5f,13f,3.2f,3.2f,pen)
                c.drawArc(6.5f,6.5f,18f,18f,0f,180f,false,pen)
                line(12.2f,18f,12.2f,21f)
                line(8f,21f,16.5f,21f)
            }
            18 -> {
                val oldStyle = pen.style
                pen.style = Paint.Style.FILL
                val hand = PathParser.createPathFromPathData(
                    "M9,11.24V7.5C9,6.12 10.12,5 11.5,5S14,6.12 14,7.5v3.74c1.21,-0.81 2,-2.2 2,-3.74" +
                        "C16,4.06 13.94,2 11.5,2S7,4.06 7,7.5c0,1.54 0.79,2.93 2,3.74z" +
                        "M18.84,15.87L15.71,19H11v-2.65l2.35,-2.35 -0.71,-0.71L8.79,16" +
                        "c-0.42,0.42 -0.69,0.99 -0.69,1.62v3.73h9.62l4.29,-5.73 -1.83,-1.83z",
                )
                c.drawPath(hand, pen)
                pen.style = oldStyle
            }
            19 -> {
                line(3f,21f,21f,21f)
                c.drawRect(4.5f,12f,8.5f,21f,pen)
                c.drawRect(10f,7f,14f,21f,pen)
                c.drawRect(15.5f,10f,19.5f,21f,pen)
            }
            20 -> {
                val spark = Path().apply {
                    moveTo(11f,3f); lineTo(12.6f,9.4f); lineTo(19f,11f); lineTo(12.6f,12.6f)
                    lineTo(11f,19f); lineTo(9.4f,12.6f); lineTo(3f,11f); lineTo(9.4f,9.4f); close()
                }
                val oldStyle = pen.style
                pen.style = Paint.Style.FILL
                c.drawPath(spark, pen)
                val small = Path().apply {
                    moveTo(18.5f,2.5f); lineTo(19.5f,5.5f); lineTo(22f,6.5f); lineTo(19.5f,7.5f)
                    lineTo(18.5f,10.5f); lineTo(17.5f,7.5f); lineTo(15f,6.5f); lineTo(17.5f,5.5f); close()
                }
                c.drawPath(small, pen)
                val tiny = Path().apply {
                    moveTo(19f,15f); lineTo(19.7f,17.3f); lineTo(22f,18f); lineTo(19.7f,18.7f)
                    lineTo(19f,21f); lineTo(18.3f,18.7f); lineTo(16f,18f); lineTo(18.3f,17.3f); close()
                }
                c.drawPath(tiny, pen)
                pen.style = oldStyle
            }
            21, 22 -> {
                // 10 秒快退 / 快进：环线 + 数字，避免文字标签挤占播放画面。
                c.drawArc(4f,4f,20f,20f, if(kind == 21) 35f else 145f, 260f, false, pen)
                val arrow = Path().apply {
                    if(kind == 21) { moveTo(4f,7f); lineTo(4f,3f); lineTo(8f,3f) }
                    else { moveTo(20f,7f); lineTo(20f,3f); lineTo(16f,3f) }
                }
                c.drawPath(arrow, pen)
                val oldStyle = pen.style
                pen.style = Paint.Style.FILL
                pen.textSize = 7.2f
                pen.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                pen.textAlign = Paint.Align.CENTER
                c.drawText("10", 12f, 14.6f, pen)
                pen.style = oldStyle
            }
            23, 24 -> {
                // 上一集 / 下一集：竖线 + 三角，方向与横竖屏无关。
                if(kind == 23) {
                    line(5f,4f,5f,20f)
                    line(19f,4f,5f,12f,19f,20f,19f,4f)
                } else {
                    line(19f,4f,19f,20f)
                    line(5f,4f,19f,12f,5f,20f,5f,4f)
                }
            }
            25 -> {
                // 全屏 / 退出全屏共用四角框，由 contentDescription 区分。
                line(4f,9f,4f,4f,9f,4f); line(15f,4f,20f,4f,20f,9f)
                line(20f,15f,20f,20f,15f,20f); line(9f,20f,4f,20f,4f,15f)
            }
            26 -> {
                c.drawRoundRect(5f,10f,19f,20f,2f,2f,pen)
                c.drawArc(8f,5f,16f,15f,180f,180f,false,pen)
                line(12f,13f,12f,16f)
            }
            32 -> {
                // 更多：三点，用来区分"更多设置"和"弹幕设置"，两者图标不能再共用一个齿轮。
                val oldStyle = pen.style
                pen.style = Paint.Style.FILL
                for (x in listOf(6f, 12f, 18f)) c.drawCircle(x, 12f, 1.6f, pen)
                pen.style = oldStyle
            }
            30 -> { line(15f,4f,7f,12f,15f,20f) }
            31 -> {
                c.drawArc(4f,4f,20f,20f,40f,285f,false,pen)
                line(4.5f,4f,4.5f,9.5f); line(4.5f,4.5f,10f,4.5f)
            }
            else -> { c.drawCircle(12f,12f,7f,pen); c.drawCircle(12f,12f,2.5f,pen); for(i in 0..7) { c.save(); c.rotate(i*45f,12f,12f); line(12f,2f,12f,5f); c.restore() } }
        }
        c.restore()
    }
    override fun setAlpha(alpha: Int) { pen.alpha = alpha }
    override fun setColorFilter(filter: ColorFilter?) { pen.colorFilter = filter }
    @Deprecated("Deprecated in Java") override fun getOpacity() = PixelFormat.TRANSLUCENT
}
