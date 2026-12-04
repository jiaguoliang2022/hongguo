// SPDX-License-Identifier: GPL-3.0-only
package com.hongguotv.nativeapp

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.util.Log
import io.github.jaredmdobson.concentus.OpusApplication
import io.github.jaredmdobson.concentus.OpusDecoder
import io.github.jaredmdobson.concentus.OpusEncoder

/**
 * 小智音频通道：16k 单声道、60ms 一帧。
 * 下行用纯 Java Opus 解码后直接写 AudioTrack；上行用 AudioRecord 采集 PCM，
 * 编码成 Opus 二进制帧交给 WebSocket。这样才是官方 ESP32 那套音频链路，
 * 而不是把语音识别结果当文字发。
 */
class XiaozhiAudio {
    private val playLock = Any()
    private var decoder: OpusDecoder? = null
    private var track: AudioTrack? = null
    private var draining: Thread? = null

    private val micLock = Any()
    private var encoder: OpusEncoder? = null
    private var record: AudioRecord? = null

    /** 0..1 的实时麦克风能量，供“按住说话”的声纹动画读取。 */
    @Volatile
    var micLevel: Float = 0f
        private set
    private var micThread: Thread? = null

    @Volatile private var micRunning = false

    fun startPlayback() {
        synchronized(playLock) {
            stopPlaybackLocked()
            val d =
                runCatching { OpusDecoder(SAMPLE_RATE, 1) }
                    .onFailure { Log.w(TAG, "Opus 解码器初始化失败：${it.message}") }
                    .getOrNull() ?: return
            val min = AudioTrack.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val buffer = maxOf(min * 2, FRAME_SAMPLES * 2 * 4)
            val t =
                runCatching {
                    AudioTrack(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build(),
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(SAMPLE_RATE)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .build(),
                        buffer,
                        AudioTrack.MODE_STREAM,
                        AudioManager.AUDIO_SESSION_ID_GENERATE,
                    )
                }.onFailure { Log.w(TAG, "AudioTrack 初始化失败：${it.message}") }.getOrNull() ?: return
            runCatching { t.play() }.onFailure {
                Log.w(TAG, "AudioTrack play 失败：${it.message}")
                t.release()
                return
            }
            decoder = d
            track = t
            Log.d(TAG, "播放器就绪，buffer=$buffer")
        }
    }

    fun feed(payload: ByteArray) {
        if (payload.isEmpty()) return
        synchronized(playLock) {
            val d = decoder ?: return
            val t = track ?: return
            val pcm = ShortArray(MAX_FRAME_SAMPLES)
            val samples =
                runCatching { d.decode(payload, 0, payload.size, pcm, 0, MAX_FRAME_SAMPLES, false) }
                    .onFailure { Log.w(TAG, "Opus 解码失败 ${payload.size}B：${it.message}") }
                    .getOrDefault(0)
            if (samples <= 0) return
            val written = t.write(pcm, 0, samples)
            if (written <= 0) Log.w(TAG, "AudioTrack write=$written")
        }
    }

    /** tts stop 后不要把尾巴切掉，等队列播完再释放。 */
    fun finishPlayback() {
        synchronized(playLock) {
            val t = track ?: return
            track = null
            decoder = null
            draining =
                Thread {
                    runCatching { Thread.sleep(320) }
                    runCatching { t.stop() }
                    runCatching { t.release() }
                }.also { it.isDaemon = true; it.start() }
        }
    }

    fun abortPlayback() {
        synchronized(playLock) { stopPlaybackLocked() }
    }

    private fun stopPlaybackLocked() {
        draining?.interrupt()
        draining = null
        val t = track
        track = null
        decoder = null
        if (t != null) {
            runCatching { t.pause() }
            runCatching { t.flush() }
            runCatching { t.stop() }
            runCatching { t.release() }
        }
    }

    /** 返回 false 表示设备不支持录音或没有权限。 */
    /** 最近一次开麦失败的原因，供界面直接提示。 */
    @Volatile
    var lastError: String? = null
        private set

    fun startMic(onFrame: (ByteArray) -> Unit): Boolean {
        synchronized(micLock) {
            // 上次录音线程已经死了但标记还留着：先复位，否则会“成功”但一帧都收不到。
            if (micRunning && micThread?.isAlive != true) {
                micRunning = false
                runCatching { record?.release() }
                record = null
                encoder = null
            }
            if (micRunning) return true
            lastError = null
            val min =
                AudioRecord.getMinBufferSize(
                    SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                )
            val buffer = maxOf(min * 2, FRAME_SAMPLES * 2 * 4)
            val r =
                runCatching {
                    AudioRecord(
                        MediaRecorder.AudioSource.VOICE_RECOGNITION,
                        SAMPLE_RATE,
                        AudioFormat.CHANNEL_IN_MONO,
                        AudioFormat.ENCODING_PCM_16BIT,
                        buffer,
                    )
                }.onFailure {
                    Log.w(TAG, "AudioRecord 初始化失败：${it.message}")
                    lastError = "麦克风打不开：${it.message ?: "未知原因"}"
                }.getOrNull() ?: return false
            if (r.state != AudioRecord.STATE_INITIALIZED) {
                runCatching { r.release() }
                Log.w(TAG, "AudioRecord 未初始化，state=${r.state}")
                lastError = "麦克风初始化失败（state=${r.state}）"
                return false
            }
            val e =
                runCatching { OpusEncoder(SAMPLE_RATE, 1, OpusApplication.OPUS_APPLICATION_VOIP) }
                    .onFailure { Log.w(TAG, "Opus 编码器初始化失败：${it.message}") }
                    .getOrNull()
            if (e == null) {
                runCatching { r.release() }
                lastError = "音频编码器初始化失败"
                return false
            }
            runCatching { e.setBitrate(24000); e.setComplexity(5); e.setUseInbandFEC(true) }
            runCatching { r.startRecording() }.onFailure {
                Log.w(TAG, "AudioRecord start 失败：${it.message}")
                lastError = "麦克风启动失败：${it.message ?: "被其它应用占用"}"
                runCatching { r.release() }
                return false
            }
            encoder = e
            record = r
            micLevel = 0f
            micRunning = true
            micThread =
                Thread {
                    val pcm = ShortArray(FRAME_SAMPLES)
                    val out = ByteArray(2048)
                    var fill = 0
                    while (micRunning) {
                        val read =
                            runCatching { r.read(pcm, fill, FRAME_SAMPLES - fill) }
                                .getOrDefault(AudioRecord.ERROR_INVALID_OPERATION)
                        if (read <= 0) {
                            if (!micRunning) break
                            runCatching { Thread.sleep(20) }
                            continue
                        }
                        fill += read
                        if (fill >= FRAME_SAMPLES) {
                            fill = 0
                            var energy = 0.0
                            for (i in 0 until FRAME_SAMPLES) {
                                val sample = pcm[i].toDouble()
                                energy += sample * sample
                            }
                            val rms = kotlin.math.sqrt(energy / FRAME_SAMPLES) / 32768.0
                            val target = (rms * 5.0).toFloat().coerceIn(0f, 1f)
                            micLevel = micLevel * 0.55f + target * 0.45f
                            val n =
                                runCatching { e.encode(pcm, 0, FRAME_SAMPLES, out, 0, out.size) }
                                    .onFailure { Log.w(TAG, "Opus 编码失败：${it.message}") }
                                    .getOrDefault(0)
                            if (n > 0) {
                                runCatching { onFrame(out.copyOf(n)) }
                                    .onFailure { Log.w(TAG, "发送音频失败：${it.message}") }
                            }
                        }
                    }
                }.also { it.isDaemon = true; it.start() }
            Log.d(TAG, "麦克风开始，buffer=$buffer")
            return true
        }
    }

    fun stopMic() {
        synchronized(micLock) {
            if (!micRunning) return
            micRunning = false
            micLevel = 0f
            runCatching { record?.stop() }
            micThread?.interrupt()
            micThread = null
            val r = record
            record = null
            encoder = null
            runCatching { r?.release() }
            Log.d(TAG, "麦克风停止")
        }
    }

    fun release() {
        abortPlayback()
        stopMic()
    }

    private companion object {
        const val TAG = "XiaozhiAudio"
        const val SAMPLE_RATE = 16000
        const val FRAME_SAMPLES = 960
        const val MAX_FRAME_SAMPLES = 1920
    }
}
