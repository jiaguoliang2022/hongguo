// SPDX-License-Identifier: GPL-3.0-only
package com.hongguotv.nativeapp

import android.content.SharedPreferences
import com.hongguotv.core.BackupData
import com.hongguotv.core.LibraryBackup
import java.io.IOException
import java.util.concurrent.TimeUnit
import okhttp3.Credentials
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * Minimal read/write WebDAV client for a single JSON snapshot.
 *
 * The app never uploads video or account cookies; only the same sanitized BackupData that the
 * local export uses. URL is treated as a directory unless it already ends with .json.
 */
class WebDavSync(
    private val prefs: SharedPreferences,
    private val http: OkHttpClient =
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .writeTimeout(25, TimeUnit.SECONDS)
            .followRedirects(true)
            .build(),
) {
    data class Config(
        val url: String,
        val account: String,
        val password: String,
        val folder: String,
        val enabled: Boolean,
        val intervalMinutes: Int,
    )

    fun config() =
        Config(
            prefs.getString("url", "").orEmpty().trim(),
            prefs.getString("account", "").orEmpty(),
            prefs.getString("password", "").orEmpty(),
            prefs.getString("folder", "default").orEmpty().ifBlank { "default" },
            prefs.getBoolean("enabled", false),
            prefs.getInt("interval", 15).coerceIn(1, 1440),
        )

    fun save(config: Config) {
        prefs.edit()
            .putString("url", config.url.trim())
            .putString("account", config.account)
            .putString("password", config.password)
            .putString("folder", config.folder.ifBlank { "default" })
            .putBoolean("enabled", config.enabled)
            .putInt("interval", config.intervalMinutes.coerceIn(1, 1440))
            .apply()
    }

    fun lastResult(): String = prefs.getString("lastResult", "").orEmpty()
    fun lastAt(): Long = prefs.getLong("lastAt", 0)

    fun status(): String {
        val at = lastAt()
        val result = lastResult()
        if (at <= 0 || result.isBlank()) return "尚未同步"
        val time =
            java.text.SimpleDateFormat("M/d HH:mm", java.util.Locale.getDefault())
                .format(java.util.Date(at))
        return "$time · $result"
    }

    private fun requestUrl(config: Config): String {
        val base = config.url.trim().trimEnd('/')
        if (base.isBlank() || !base.startsWith("http://") && !base.startsWith("https://"))
            throw IOException("请填写以 http:// 或 https:// 开头的 WebDAV 目录地址")
        if (base.endsWith(".json", ignoreCase = true)) return base
        val folder = config.folder.trim().trim('/').ifBlank { "default" }
        return "$base/$folder/shortplay-backup.json"
    }

    private fun request(config: Config, method: String, body: String? = null): Request {
        val builder = Request.Builder().url(requestUrl(config))
        if (config.account.isNotBlank() || config.password.isNotBlank()) {
            builder.header("Authorization", Credentials.basic(config.account, config.password))
        }
        when (method) {
            "GET" -> builder.get()
            "PUT" -> {
                val json = body ?: throw IOException("备份内容为空")
                builder.put(json.toRequestBody("application/json; charset=utf-8".toMediaType()))
            }
            "PROPFIND" -> {
                builder.method("PROPFIND", "".toRequestBody("application/xml".toMediaType()))
                builder.header("Depth", "0")
            }
            else -> throw IOException("不支持的请求")
        }
        return builder.build()
    }

    /** Lightweight permission/path check; 207 and 200 are both valid WebDAV replies. */
    fun test(config: Config): String {
        val response = http.newCall(request(config, "PROPFIND")).execute()
        response.use {
            return when (it.code) {
                200, 204, 207 -> "连接正常"
                401, 403 -> "账号或密码被拒绝（HTTP ${it.code}）"
                404 -> "目录不存在，请检查地址和同步空间"
                else -> "WebDAV 返回 HTTP ${it.code}"
            }
        }
    }

    fun download(config: Config): BackupData? {
        val response = http.newCall(request(config, "GET")).execute()
        response.use {
            if (it.code == 404) return null
            if (!it.isSuccessful) throw IOException("读取云端备份失败（HTTP ${it.code}）")
            val text = it.body?.string() ?: throw IOException("云端备份为空")
            if (text.length > LibraryBackup.MAX_BYTES * 2) throw IOException("云端备份过大")
            return LibraryBackup.decode(text)
        }
    }

    fun upload(config: Config, data: BackupData) {
        val json = LibraryBackup.encode(data)
        val response = http.newCall(request(config, "PUT", json)).execute()
        response.use {
            if (!it.isSuccessful) throw IOException("上传云端备份失败（HTTP ${it.code}）")
        }
    }

    fun mark(result: String) {
        prefs.edit()
            .putLong("lastAt", System.currentTimeMillis())
            .putString("lastResult", result.take(160))
            .apply()
    }
}
