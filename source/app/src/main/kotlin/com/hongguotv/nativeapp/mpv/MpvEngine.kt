// SPDX-License-Identifier: LGPL-2.1-or-later
package com.hongguotv.nativeapp.mpv

import android.os.Handler
import android.os.Looper

/**
 * MPV 播放引擎的 Kotlin 壳。
 *
 * 事件来自原生事件线程，统一抛回主线程，Activity 只处理已经切线程的数据。
 */
internal class MpvEngine(
    private val onEvent: (name: String, value: String) -> Unit,
    private val onRender: () -> Unit,
) {
    private val main = Handler(Looper.getMainLooper())
    val handle: Long = MpvNative.nativeCreate()
    private var pendingSeekMs: Long = 0
    private var loaded = false
    private var released = false

    val isValid: Boolean get() = handle != 0L

    init {
        if (handle != 0L) {
            MpvNative.nativeStartEvents(handle, this)
        }
    }

    fun option(name: String, value: String) {
        if (handle != 0L && !released) MpvNative.nativeSetOption(handle, name, value)
    }

    fun command(vararg args: String): Int {
        if (handle == 0L || released) return -1
        return MpvNative.nativeCommand(handle, arrayOf(*args))
    }

    fun play(url: String, positionMs: Long = 0) {
        pendingSeekMs = positionMs.coerceAtLeast(0)
        loaded = false
        command("loadfile", url, "replace")
    }

    fun pause(paused: Boolean) {
        command("set", "pause", if (paused) "yes" else "no")
    }

    fun seek(ms: Long) {
        command("seek", (ms.coerceAtLeast(0) / 1000.0).toString(), "absolute", "exact")
    }

    fun speed(value: Float) {
        command("set", "speed", value.toString())
    }

    fun renderInit(): Int = if (handle == 0L) -1 else MpvNative.nativeRenderInit(handle)

    fun renderFrame(width: Int, height: Int) {
        if (handle != 0L && !released && width > 0 && height > 0) {
            MpvNative.nativeRenderFrame(handle, width, height)
        }
    }

    fun renderDestroy() {
        if (handle != 0L && !released) MpvNative.nativeRenderDestroy(handle)
    }

    fun release() {
        if (released) return
        released = true
        if (handle != 0L) MpvNative.nativeDestroy(handle)
    }

    // 下面两个方法由 JNI 直接回调，必须保持公开且签名一致。
    fun onMpvEvent(name: String, value: String) {
        if (name == "file-loaded") {
            loaded = true
            if (pendingSeekMs > 0) {
                seek(pendingSeekMs)
                pendingSeekMs = 0
            }
        }
        main.post { onEvent(name, value) }
    }

    fun onMpvRenderUpdate() {
        main.post { onRender() }
    }
}
