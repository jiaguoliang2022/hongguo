// SPDX-License-Identifier: GPL-3.0-only
package com.hongguotv.nativeapp

import android.content.Context
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale

/**
 * 运行日志：只在内存里留最近 400 条，不上传、不联网。
 *
 * 出问题时用户可以在 设置 → 系统高级 → 导出日志 生成一个 txt，自己发过来。
 * 行内只写档位、编码、域名代号、错误类别，不写剧名、播放地址和任何账号凭据。
 */
internal object DebugLog {
    private const val MAX_LINES = 400
    private val lines = ArrayDeque<String>(MAX_LINES)
    private val stamp = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)

    @Synchronized
    fun add(tag: String, message: String) {
        val line = "${stamp.format(Date())} [$tag] $message"
        lines.addLast(line.take(300))
        while (lines.size > MAX_LINES) lines.removeFirst()
    }

    @Synchronized
    fun clear() = lines.clear()

    @Synchronized
    fun dump(context: Context, extra: String? = null): String {
        val version = runCatching {
            val info = context.packageManager.getPackageInfo(context.packageName, 0)
            @Suppress("DEPRECATION")
            val code = if (android.os.Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()
            "${info.versionName}($code)"
        }.getOrDefault("?")
        return buildString {
            appendLine("唐三果运行日志")
            appendLine("版本 $version  ${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}  API ${android.os.Build.VERSION.SDK_INT}")
            appendLine("时间 ${SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())}  共 ${lines.size} 条")
            appendLine("————")
            lines.forEach { appendLine(it) }
            extra?.takeIf { it.isNotBlank() }?.let {
                appendLine("———— 崩溃记录 ————")
                appendLine(it)
            }
        }
    }
}
