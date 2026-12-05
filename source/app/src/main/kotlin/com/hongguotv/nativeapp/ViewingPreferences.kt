// SPDX-License-Identifier: GPL-3.0-only
package com.hongguotv.nativeapp

internal enum class VideoDecoderMode(val label: String) {
    AUTOMATIC("硬解优先（自动回退）"),
    COMPATIBLE_HARDWARE("尝试兼容硬解（HEVC）"),
    SOFTWARE_ONLY("强制软件解码"),
}

/** 手机 / 电视自适应：自动识别，或在设置里手动锁定。 */
/** 播放中退出应用（按 Home / 切到后台）时怎么继续。 */
internal enum class BackgroundPlaybackMode(val label: String) {
    /** 缩成系统画中画小窗，画面继续，能边看边用别的应用。 */
    PICTURE_IN_PICTURE("画中画"),
    /** 只留声音（听书），不占屏幕，适合锁屏/后台听剧。 */
    AUDIO_ONLY("听书"),
}

internal enum class DisplayMode(val label: String) {
    AUTO("自动识别"),
    TV("电视模式"),
    PHONE("手机模式"),
}

/** Local viewing preferences; unknown persisted values fall back to safe defaults. */
internal data class ViewingPreferences(
    val startupPage: Int = 0,
    val homeAutoplay: Boolean = true,
    val clockMode: Int = 1,
    val seasonAutoplay: Boolean = true,
    val videoDecoderMode: VideoDecoderMode = VideoDecoderMode.AUTOMATIC,
    val displayMode: DisplayMode = DisplayMode.AUTO,
    /** 提前加载下一集片头；关闭后不预取。 */
    val preloadNext: Boolean = true,
    /** 手机模式播放默认竖屏；关闭后才默认横屏全屏。 */
    val alwaysPortrait: Boolean = true,
    /** 电视模式按确定直接进入全屏播放，跳过详情页；长按仍可看详情。 */
    val defaultFullscreen: Boolean = true,
    /** 全屏播放控制条收起后，仍留在画面左上角的四项信息。 */
    val showPlayerTitle: Boolean = false,
    val showPlayerEpisode: Boolean = false,
    val showPlayerSpeed: Boolean = false,
    val showPlayerClock: Boolean = false,
    /** 控制条无操作后自动收起的秒数。 */
    val playerAutoHideSeconds: Int = 5,
    /** 无缝连播：自动换集/跨季时不弹控制条、不播提示。 */
    val seamlessPlayback: Boolean = true,
    /** 遥控器无操作 5 秒后自动收起控制条。 */
    val autoHideControls: Boolean = true,
    /** 画质增强档位；默认“清晰增强”，可在播放设置里关掉。 */
    val videoEnhance: VideoEnhanceMode = VideoEnhanceMode.CLEAR,
    /** 退出前台时继续播放的方式：画中画小窗 或 仅音频（听书）。 */
    val backgroundPlayback: BackgroundPlaybackMode = BackgroundPlaybackMode.PICTURE_IN_PICTURE,
) {
    fun initialTab(): Int = startupPage
    companion object {
        fun decode(values: Map<String, *>): ViewingPreferences {
            fun number(key: String, range: IntRange, fallback: Int) =
                (values[key] as? Int)?.takeIf { it in range } ?: fallback
            val oldDecoderMode = if (values["forceSoftwareDecoding"] == true) VideoDecoderMode.SOFTWARE_ONLY
                else VideoDecoderMode.AUTOMATIC
            val decoderMode = VideoDecoderMode.entries.firstOrNull { it.name == values["videoDecoderMode"] }
            val displayMode = DisplayMode.entries.firstOrNull { it.name == values["displayMode"] }
            return ViewingPreferences(
                number("startupTab", 0..8, if (values["startupPage"] == 1) 4 else 0),
                values["homeAutoplay"] as? Boolean ?: true, number("clockMode", 0..2, 1),
                values["seasonAutoplay"] as? Boolean ?: true,
                decoderMode ?: oldDecoderMode,
                displayMode ?: DisplayMode.AUTO,
                values["preloadNext"] as? Boolean ?: true,
                values["alwaysPortrait"] as? Boolean ?: true,
                values["defaultFullscreen"] as? Boolean ?: true,
                values["showPlayerTitle"] as? Boolean ?: false,
                values["showPlayerEpisode"] as? Boolean ?: false,
                values["showPlayerSpeed"] as? Boolean ?: false,
                values["showPlayerClock"] as? Boolean ?: false,
                number("playerAutoHideSeconds", 2..20, 5),
                values["seamlessPlayback"] as? Boolean ?: true,
                values["autoHideControls"] as? Boolean ?: true,
                VideoEnhanceMode.fromPreference(values["videoEnhance"] as? String),
                BackgroundPlaybackMode.entries
                    .firstOrNull { it.name == values["backgroundPlayback"] }
                    ?: BackgroundPlaybackMode.PICTURE_IN_PICTURE,
            )
        }
    }
}
