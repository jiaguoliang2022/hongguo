// SPDX-License-Identifier: GPL-3.0-only
package com.hongguotv.nativeapp

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

/**
 * 崩溃自检页：进程被未捕获异常带走后，立刻拉起来把栈直接摊在屏幕上。
 *
 * 为什么要这一页：用户多半拿不到 logcat（盒子/手机没连电脑），"闪退"如果只能靠猜，
 * 修一次要发一次包。这里把错误原文 + 机型 + 版本显示出来，用户截图或点复制就能回传。
 * 页面只用系统控件，不依赖 TvStyle / 主题 / 网络，保证它自己不会再崩。
 */
class CrashActivity : Activity() {
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val trace = intent.getStringExtra(EXTRA_TRACE).orEmpty().ifBlank {
            CrashLog.latest(this).orEmpty()
        }
        val pad = (16 * resources.displayMetrics.density).toInt()
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
            setBackgroundColor(Color.rgb(0x12, 0x10, 0x0F))
        }
        column.addView(
            TextView(this).apply {
                text = "唐三果 · 启动出错"
                setTextColor(Color.rgb(0xF5, 0xF1, 0xEC))
                textSize = 20f
                setPadding(0, 0, 0, (6 * resources.displayMetrics.density).toInt())
            },
        )
        column.addView(
            TextView(this).apply {
                text = "把下面这段截图或复制发给开发者，就能定位。"
                setTextColor(Color.rgb(0xB8, 0xAF, 0xA6))
                textSize = 12.5f
            },
        )
        val body = TextView(this).apply {
            text = trace.ifBlank { "没有取到错误信息（可能是系统层或安装包问题）" }
            setTextColor(Color.rgb(0xD9, 0xD1, 0xC9))
            textSize = 11f
            setTextIsSelectable(true)
            typeface = android.graphics.Typeface.MONOSPACE
            setPadding(0, (10 * resources.displayMetrics.density).toInt(), 0, 0)
        }
        column.addView(ScrollView(this).apply { addView(body) }, LinearLayout.LayoutParams(-1, 0).apply { weight = 1f })

        val buttons = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        buttons.addView(
            Button(this).apply {
                text = "复制错误信息"
                setOnClickListener {
                    val board = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    board.setPrimaryClip(ClipData.newPlainText("crash", body.text))
                    Toast.makeText(this@CrashActivity, "已复制，粘贴给开发者即可", Toast.LENGTH_SHORT).show()
                }
            },
            LinearLayout.LayoutParams(0, -2).apply { weight = 1f },
        )
        buttons.addView(
            Button(this).apply {
                text = "重新打开"
                setOnClickListener { finish() }
            },
            LinearLayout.LayoutParams(0, -2).apply { weight = 1f },
        )
        column.addView(buttons)
        setContentView(column)
    }

    companion object {
        const val EXTRA_TRACE = "trace"
    }
}
