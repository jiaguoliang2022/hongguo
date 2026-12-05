// SPDX-License-Identifier: GPL-3.0-only
package com.hongguotv.nativeapp

import android.content.Context
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 崩溃留痕：把未捕获异常和几家「点了就闪退」的界面异常写到私有目录。
 *
 * 电视盒子没有 adb，用户也拿不到 logcat；没有这个文件，闪退就只能靠猜。
 * 只留最近三次，避免无限增长；文件不带任何账号/地址信息。
 */
internal object CrashLog {

    private const val DIR = "crash"
    private var installed = false

    fun install(context: Context) {
        if (installed) return
        installed = true
        val app = context.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            val report = runCatching { write(app, "crash", error) }.getOrNull()
            // 没连电脑就没有 logcat：直接把栈拉到一个纯系统控件页面上，让用户能截图/复制回传。
            runCatching {
                val intent =
                    android.content.Intent(app, CrashActivity::class.java)
                        .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_CLEAR_TASK)
                        .putExtra(CrashActivity.EXTRA_TRACE, report.orEmpty())
                app.startActivity(intent)
                Thread.sleep(600)
            }
            previous?.uncaughtException(thread, error)
        }
    }

    /** 界面里被捕获的异常：不杀进程，但同样留一份现场。 */
    fun record(context: Context, tag: String, error: Throwable) {
        runCatching { write(context.applicationContext, tag, error) }
    }

    fun latest(context: Context): String? =
        runCatching {
            val dir = File(context.filesDir, DIR)
            dir.listFiles()?.filter { it.isFile && it.name.endsWith(".txt") }
                ?.maxByOrNull { it.lastModified() }
                ?.readText()
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
        }.getOrNull()

    fun clear(context: Context) {
        runCatching { File(context.filesDir, DIR).listFiles()?.forEach { it.delete() } }
    }

    private fun write(context: Context, tag: String, error: Throwable): String {
        val dir = File(context.filesDir, DIR).apply { mkdirs() }
        val stamp = SimpleDateFormat("MM-dd HH:mm:ss", Locale.US).format(Date())
        val trace = StringWriter().also { error.printStackTrace(PrintWriter(it)) }.toString()
        val version = runCatching {
            val info = context.packageManager.getPackageInfo(context.packageName, 0)
            @Suppress("DEPRECATION")
            val code = if (android.os.Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()
            "${info.versionName}($code)"
        }.getOrDefault("?")
        val body = buildString {
            appendLine("$stamp  $tag  v$version")
            appendLine("${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}  API ${android.os.Build.VERSION.SDK_INT}")
            appendLine(trace.take(6000))
        }
        File(dir, "last-$tag.txt").writeText(body)
        // 只保留最近 3 份。
        dir.listFiles()?.filter { it.isFile }?.sortedByDescending { it.lastModified() }
            ?.drop(3)?.forEach { it.delete() }
        return body
    }
}
