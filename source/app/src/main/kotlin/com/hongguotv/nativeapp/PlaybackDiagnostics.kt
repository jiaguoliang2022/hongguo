// SPDX-License-Identifier: GPL-3.0-only
package com.hongguotv.nativeapp

import android.util.Log
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime
import com.hongguotv.core.Rendition

internal data class ActiveVideoDecoder(val name: String, val hardwareAccelerated: Boolean, val softwareOnly: Boolean) {
    val typeLabel: String
        get() = when {
            softwareOnly -> "软解"
            hardwareAccelerated -> "硬解"
            else -> "类型未知"
        }
}

@androidx.media3.common.util.UnstableApi
internal fun playbackVideoInfo(
    quality: String,
    format: Format?,
    decoder: ActiveVideoDecoder?,
    tiers: List<Rendition> = emptyList(),
): String = buildString {
    if (quality.isNotBlank()) appendLine("播放档位 $quality")
    if (format != null) {
        if (format.width > 0 && format.height > 0) appendLine("片源尺寸 ${format.width} × ${format.height}")
        val codec = when (format.sampleMimeType) {
            MimeTypes.VIDEO_H265 -> "HEVC"
            MimeTypes.VIDEO_H264 -> "H.264"
            else -> format.sampleMimeType
        }
        val codecLabel = listOfNotNull(codec, format.codecs?.takeIf(String::isNotBlank)).joinToString(" · ")
        if (codecLabel.isNotEmpty()) appendLine("视频编码 $codecLabel")
        // 码率是最直观的“这条流到底清不清楚”指标，和别的客户端对比时看这个，不看眼睛。
        if (format.bitrate > 0) {
            val mbps = format.bitrate / 1_000_000.0
            appendLine(String.format(java.util.Locale.US, "实际码率 %.2f Mbps", mbps))
        }
        if (format.frameRate > 0f) appendLine(String.format(java.util.Locale.US, "帧率 %.0f fps", format.frameRate))
    }
    if (tiers.isNotEmpty()) {
        // 这集到底下发了几档、分别是什么编码：判断“假清晰度”就看这一行。
        val ladder = tiers.sortedBy { it.quality }.joinToString(" / ") { r ->
            val q = if (r.quality > 0) "${r.quality}P" else "自动"
            val size = if (r.width != null && r.height != null) " ${r.width}×${r.height}" else ""
            "$q${size}${if (r.codec.isNotBlank()) "·${r.codec}" else ""}"
        }
        appendLine("本集可用档位 $ladder")
    }
    append(if (decoder == null) "解码器 尚未初始化" else "解码器 ${decoder.typeLabel} · ${decoder.name}")
}

/** Event timestamps and media positions allow correlation with the periodic decoder counters. */
@androidx.media3.common.util.UnstableApi
internal class PlaybackDiagnostics(private val screen: String) : AnalyticsListener {
    @Volatile var videoDecoder: ActiveVideoDecoder? = null

    private fun record(event: EventTime, message: String) {
        val line = "$screen tMs=${event.realtimeMs} item=${event.currentWindowIndex} posMs=${event.currentPlaybackPositionMs} bufferedMs=${event.totalBufferedDurationMs} $message"
        Log.i("HGPlayback", line)
        DebugLog.add("播放", line)
    }

    override fun onDroppedVideoFrames(eventTime: EventTime, droppedFrames: Int, elapsedMs: Long) =
        record(eventTime, "dropped=$droppedFrames intervalMs=$elapsedMs")

    override fun onAudioUnderrun(eventTime: EventTime, bufferSize: Int, bufferSizeMs: Long, elapsedSinceLastFeedMs: Long) =
        record(eventTime, "audioUnderrun bufferBytes=$bufferSize audioBufferMs=$bufferSizeMs sinceFeedMs=$elapsedSinceLastFeedMs")

    override fun onAudioTrackInitialized(eventTime: EventTime, audioTrackConfig: AudioSink.AudioTrackConfig) =
        record(eventTime, "audioTrackBytes=${audioTrackConfig.bufferSize} rate=${audioTrackConfig.sampleRate} encoding=${audioTrackConfig.encoding}")

    override fun onPlaybackStateChanged(eventTime: EventTime, state: Int) =
        record(eventTime, "state=$state")

    override fun onAudioDecoderInitialized(eventTime: EventTime, decoderName: String, initializedTimestampMs: Long, initializationDurationMs: Long) =
        record(eventTime, "audioDecoder=$decoderName")

    override fun onVideoDecoderInitialized(eventTime: EventTime, decoderName: String, initializedTimestampMs: Long, initializationDurationMs: Long) =
        record(eventTime, "videoDecoder=$decoderName")
}
