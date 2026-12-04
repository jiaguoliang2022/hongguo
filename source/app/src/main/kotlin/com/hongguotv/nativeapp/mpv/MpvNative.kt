// SPDX-License-Identifier: LGPL-2.1-or-later
package com.hongguotv.nativeapp.mpv

/**
 * libmpv 的最小 JNI 桥。
 *
 * 只暴露播放与渲染必需的方法，播放内核全部在原生层跑，Kotlin 侧只负责
 * 生命周期、事件回传和画面刷新，避免在 Java 层再包一层解码逻辑。
 */
internal object MpvNative {
    init {
        System.loadLibrary("mpv")
        System.loadLibrary("mpv_jni")
    }

    external fun nativeCreate(): Long
    external fun nativeDestroy(handle: Long)
    external fun nativeCommand(handle: Long, args: Array<String>): Int
    external fun nativeSetOption(handle: Long, name: String, value: String)
    external fun nativeGetString(handle: Long, name: String): String?
    external fun nativeStartEvents(handle: Long, listener: Any)
    external fun nativeRenderInit(handle: Long): Int
    external fun nativeRenderFrame(handle: Long, width: Int, height: Int)
    external fun nativeRenderDestroy(handle: Long)
}
