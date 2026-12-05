// SPDX-License-Identifier: GPL-3.0-only
package com.hongguotv.nativeapp

import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.Brightness
import androidx.media3.effect.Contrast
import androidx.media3.effect.ConvolutionFunction1D
import androidx.media3.effect.HslAdjustment
import androidx.media3.effect.Presentation
import androidx.media3.effect.RgbAdjustment
import androidx.media3.effect.SeparableConvolution
import androidx.media3.common.Effect
import com.hongguotv.core.VideoFrameMode
import androidx.media3.exoplayer.ExoPlayer
import kotlin.math.abs

/**
 * 画质增强档位。真正跑在 GPU 上的是“轻锐化 + 对比度 + 饱和度 + 白平衡”这一条链路，
 * 不是原版 mpv 的 Anime4K/RAVU（那套是 mpv hook，ExoPlayer 用不了）。
 */
internal enum class VideoEnhanceMode(
    val label: String,
    val sharpen: Float,
    val contrast: Float,
    val brightness: Float,
    val saturation: Float,
    val lightness: Float,
    val warmth: Float,
) {
    OFF("关闭", 0f, 0f, 0f, 0f, 0f, 0f),
    NATURAL("自然增强", .10f, .03f, .005f, 4f, 1f, .01f),
    CLEAR("清晰增强", .20f, .06f, .008f, 8f, 1.5f, .015f),
    STRONG("强力增强", .32f, .09f, .010f, 12f, 2f, .02f);

    companion object {
        fun fromPreference(value: String?): VideoEnhanceMode =
            entries.firstOrNull { it.name == value } ?: CLEAR
    }
}

@UnstableApi
private class SharpenKernel(private val strength: Float) : ConvolutionFunction1D {
    override fun domainStart(): Float = -1f

    override fun domainEnd(): Float = 1f

    override fun value(x: Float): Float =
        when {
            abs(x) < .5f -> 1f + 2f * strength
            abs(x) < 1.5f -> -strength
            else -> 0f
        }
}

/** 3×3 可分离反锐化核；比直接上 720p→1080p 超分轻得多，低端盒子也能跑。 */
@UnstableApi
private class SharpenEffect(strength: Float) : SeparableConvolution() {
    private val kernel = SharpenKernel(strength)

    override fun getConvolution(timeUs: Long): ConvolutionFunction1D = kernel
}

/**
 * 画面铺满：交给渲染链自己按“输出画面的宽高比”重新排版。
 *
 * 之前几版都在跟播放器控件较劲（改 resizeMode、放大播放器、给视频表面做 scale），
 * 但只要开了画质增强，画面是走 GL 特效链输出的，跟 View 的尺寸/变换不是一回事，
 * 所以选了铺满也没反应。Presentation 是特效链里的一步，改的是"输出帧本身"：
 * 等比铺满 = 撑满后裁掉多余，拉伸铺满 = 直接拉变形。任何渲染表面都成立。
 */
@UnstableApi
internal object FrameFitEffect {
    fun of(mode: VideoFrameMode, aspect: Float): Effect? {
        if (aspect <= 0f || mode == VideoFrameMode.FIT) return null
        val layout =
            if (mode == VideoFrameMode.ZOOM) Presentation.LAYOUT_SCALE_TO_FIT_WITH_CROP
            else Presentation.LAYOUT_STRETCH_TO_FIT
        return Presentation.createForAspectRatio(aspect, layout)
    }
}

@UnstableApi
internal object VideoEnhanceEffect {
    /** 额外挂在特效链末尾的一步（例如画面铺满）。 */
    var fitEffect: Effect? = null

    /** 返回是否真正启用了特效，供设置页显示“已生效/设备不支持”。 */
    fun apply(player: ExoPlayer?, mode: VideoEnhanceMode): Boolean {
        if (player == null) return false
        if (mode == VideoEnhanceMode.OFF) {
            val extra = fitEffect
            player.setVideoEffects(if (extra == null) emptyList() else listOf(extra))
            return true
        }
        val effects =
            mutableListOf<Effect>().apply {
                add(SharpenEffect(mode.sharpen))
                add(
                    HslAdjustment.Builder()
                        .adjustSaturation(mode.saturation)
                        .adjustLightness(mode.lightness)
                        .build(),
                )
                add(Contrast(mode.contrast))
                add(Brightness(mode.brightness))
                if (mode.warmth != 0f) {
                    add(
                        RgbAdjustment.Builder()
                            .setRedScale(1f + mode.warmth)
                            .setGreenScale(1f)
                            .setBlueScale(1f - mode.warmth)
                            .build(),
                    )
                }
            }
        fitEffect?.let { effects.add(it) }
        return try {
            player.setVideoEffects(effects)
            true
        } catch (_: Throwable) {
            // 个别老设备/隧道输出不支持 GL 视频特效，退回原画，不影响播放。
            player.setVideoEffects(emptyList())
            false
        }
    }
}
