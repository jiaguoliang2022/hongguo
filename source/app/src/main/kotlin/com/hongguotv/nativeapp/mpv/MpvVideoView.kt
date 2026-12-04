// SPDX-License-Identifier: LGPL-2.1-or-later
package com.hongguotv.nativeapp.mpv

import android.content.Context
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

/**
 * libmpv 的 GL 输出面。
 *
 * 画面由 mpv 直接渲染到当前 EGL 的默认帧缓冲，SurfaceView 只负责提供
 * 尺寸与刷新时机，不做二次纹理拷贝，所以 4K 片源也不会多一遍 GPU 复制。
 */
internal class MpvVideoView(
    context: Context,
    private val engineProvider: () -> MpvEngine?,
) : GLSurfaceView(context) {
    init {
        setEGLContextClientVersion(2)
        preserveEGLContextOnPause = true
        setRenderer(object : Renderer {
            override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
                engineProvider()?.renderInit()
            }

            override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
                GLES20.glViewport(0, 0, width, height)
            }

            override fun onDrawFrame(gl: GL10?) {
                GLES20.glClearColor(0f, 0f, 0f, 1f)
                GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
                engineProvider()?.renderFrame(width, height)
            }
        })
        renderMode = RENDERMODE_WHEN_DIRTY
    }
}
