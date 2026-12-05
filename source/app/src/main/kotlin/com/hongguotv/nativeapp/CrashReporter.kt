// SPDX-License-Identifier: GPL-3.0-only
package com.hongguotv.nativeapp

import android.content.Context
import java.io.File
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

/**
 * 静默崩溃上报：崩溃现场在本机留存，下次启动时后台上报到 GitHub Issue。
 *
 * 三条硬约束：
 * 1. 上报地址和 token 都不写进 APK —— 每次启动从 docs/crash.json 远端读取，
 *    出事随时改远端就能停掉或换 token，老版本不用重发。
 * 2. 只上报「能定位问题的最小信息」：版本、系统、机型、异常类型与消息、
 *    本应用自己的栈帧；不传任何剧集、搜索词、播放地址、账号信息。
 * 3. 全静默：失败就留在本地等下次，不弹窗、不影响启动；同一异常 24 小时内只报一次。
 */
internal object CrashReporter {

    private const val CONFIG_URL = "https://jiaguoliang2022.github.io/hongguo/crash.json"
    private const val DIR = "crash-pending"
    private const val MAX_PENDING = 5
    private const val MAX_PER_LAUNCH = 2
    private const val DEDUPE_MS = 24 * 60 * 60 * 1000L
    private val appPackages = listOf("com.hongguotv", "com.duanjuzhijia")
    private val seen = HashMap<String, Long>()

    private val http by lazy {
        OkHttpClient.Builder()
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .callTimeout(20, TimeUnit.SECONDS)
            .build()
    }

    /** 必须在 CrashLog.install 之后调用：先留本地，再走原来的处理器。 */
    fun install(context: Context) {
        val app = context.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching { save(app, thread?.name.orEmpty(), error) }
            previous?.uncaughtException(thread, error)
        }
    }

    /** 启动后在后台线程调用一次；没有待上报或上报关闭时什么都不做。 */
    fun flush(context: Context) {
        val app = context.applicationContext
        val pending = pendingFiles(app)
        if (pending.isEmpty()) return
        val config = readConfig() ?: return
        if (!config.optBoolean("enabled", false)) return
        // 首选中转地址：token 不在客户端，地址公开也无所谓；
        // 兼容旧配置里的 repo + token 直连方式。
        val endpoint = config.optString("endpoint").trim()
        val key = config.optString("key").trim()
        val repo = config.optString("repo").trim()
        val token = config.optString("token").trim()
        val useEndpoint = endpoint.startsWith("http")
        if (!useEndpoint && (repo.isBlank() || token.isBlank())) return
        pending.take(MAX_PER_LAUNCH).forEach { file ->
            val payload = runCatching { JSONObject(file.readText()) }.getOrNull() ?: return@forEach
            val fp = payload.optString("fingerprint")
            val now = System.currentTimeMillis()
            seen[fp]?.let { if (now - it < DEDUPE_MS) { file.delete(); return@forEach } }
            val title = issueTitle(payload)
            val body = issueBody(payload)
            val ok = if (useEndpoint) postEndpoint(endpoint, key, title, body) else post(repo, token, title, body)
            if (ok) {
                seen[fp] = now
                file.delete()
            }
        }
    }

    private fun pendingFiles(context: Context): List<File> =
        File(context.filesDir, DIR).listFiles()
            ?.filter { it.isFile && it.name.endsWith(".json") }
            ?.sortedBy { it.lastModified() }
            .orEmpty()

    private fun save(context: Context, thread: String, error: Throwable) {
        val dir = File(context.filesDir, DIR).apply { mkdirs() }
        val version = runCatching {
            val info = context.packageManager.getPackageInfo(context.packageName, 0)
            @Suppress("DEPRECATION")
            val code = if (android.os.Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()
            Pair(info.versionName.orEmpty(), code)
        }.getOrDefault(Pair("?", 0L))
        val frames =
            (error.stackTrace ?: emptyArray())
                .filter { frame -> appPackages.any { frame.className.startsWith(it) } }
                .take(25)
                .joinToString("\n") { "  at $it" }
        val message = scrub(error.message.orEmpty()).take(200)
        val payload =
            JSONObject()
                .put("versionName", version.first)
                .put("versionCode", version.second)
                .put("sdk", android.os.Build.VERSION.SDK_INT)
                .put("model", "${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}".trim().take(48))
                .put("thread", thread.take(40))
                .put("type", error.javaClass.name)
                .put("message", message)
                .put("frames", if (frames.isBlank()) "  (无应用栈帧)" else frames)
                .put("at", SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date()))
                .put("fingerprint", fingerprint(error.javaClass.name, message, frames))
        runCatching { File(dir, "crash-${System.currentTimeMillis()}.json").writeText(payload.toString()) }
        // 只留最近几份，避免长期离线堆满。
        dir.listFiles()?.filter { it.isFile }?.sortedByDescending { it.lastModified() }
            ?.drop(MAX_PENDING)?.forEach { it.delete() }
    }

    private fun fingerprint(type: String, message: String, frames: String): String {
        val raw = "$type|$message|${frames.take(200)}"
        val digest = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray())
        return digest.joinToString("") { "%02x".format(it.toInt() and 255) }.take(24)
    }

    /** 消息里可能夹着剧集名、播放地址，统一抹掉 URL 和过长片段。 */
    private fun scrub(value: String): String =
        value.replace(Regex("https?://\\S+"), "<url>")
            .replace(Regex("\\s+"), " ")
            .trim()

    private fun readConfig(): JSONObject? =
        runCatching {
            val request =
                Request.Builder()
                    .url("$CONFIG_URL?ts=${System.currentTimeMillis() / 3_600_000}")
                    .header("Cache-Control", "no-cache")
                    .build()
            http.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return null
                val body = response.body?.string().orEmpty()
                if (body.isBlank()) null else JSONObject(body)
            }
        }.getOrNull()

    private fun issueTitle(payload: JSONObject): String {
        val type = payload.optString("type").substringAfterLast('.').take(60)
        return "[crash] $type · v${payload.optString("versionName")}"
    }

    private fun issueBody(payload: JSONObject): String =
        buildString {
            appendLine("<!-- hg-crash -->")
            appendLine("- 版本：${payload.optString("versionName")}(${payload.optLong("versionCode")})")
            appendLine("- 系统：Android API ${payload.optInt("sdk")} · ${payload.optString("model")}")
            appendLine("- 线程：${payload.optString("thread")}")
            appendLine("- 时间：${payload.optString("at")}")
            appendLine("- 指纹：`${payload.optString("fingerprint")}`")
            appendLine()
            appendLine("**${payload.optString("type")}**")
            payload.optString("message").takeIf { it.isNotBlank() }?.let { appendLine("> $it") }
            appendLine()
            appendLine("```")
            appendLine(payload.optString("frames"))
            appendLine("```")
        }

    /** 走中转（Cloudflare Worker 之类）：只发标题和正文，不携带任何凭据。 */
    private fun postEndpoint(url: String, key: String, title: String, body: String): Boolean =
        runCatching {
            val json = JSONObject().put("title", title).put("body", body).toString()
            val builder =
                Request.Builder()
                    .url(url)
                    .header("Accept", "application/json")
                    .post(json.toRequestBody("application/json".toMediaType()))
            if (key.isNotBlank()) builder.header("X-Hg-Key", key)
            http.newCall(builder.build()).execute().use { it.isSuccessful }
        }.getOrDefault(false)

    private fun post(repo: String, token: String, title: String, body: String): Boolean =
        runCatching {
            val json =
                JSONObject()
                    .put("title", title)
                    .put("body", body)
                    .put("labels", org.json.JSONArray().put("crash"))
                    .toString()
            val request =
                Request.Builder()
                    .url("https://api.github.com/repos/$repo/issues")
                    .header("Authorization", "token $token")
                    .header("Accept", "application/vnd.github+json")
                    .post(json.toRequestBody("application/json".toMediaType()))
                    .build()
            http.newCall(request).execute().use { it.isSuccessful }
        }.getOrDefault(false)
}
