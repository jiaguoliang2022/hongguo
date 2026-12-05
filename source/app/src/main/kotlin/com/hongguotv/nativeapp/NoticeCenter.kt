// SPDX-License-Identifier: GPL-3.0-only
package com.hongguotv.nativeapp

import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * 站内公告/推送：完全走 GitHub Pages 上的静态 notice.json，不需要自建服务器。
 *
 * 发一条推送 = 在仓库里改 docs/notice.json（GitHub 网页即可），客户端下次冷启动拉取后弹窗。
 * 每条按 id 只弹一次，可设置生效时间窗口与版本范围。
 */
internal class NoticeCenter(
    private val activity: MainActivity,
    http: OkHttpClient,
) {
    private val client = http.newBuilder()
        .callTimeout(12, TimeUnit.SECONDS)
        .build()
    private val main = Handler(Looper.getMainLooper())

    private val urls = listOf(
        "https://raw.githubusercontent.com/jiaguoliang2022/hongguo/main/docs/notice.json",
        "https://gh-proxy.com/https://raw.githubusercontent.com/jiaguoliang2022/hongguo/main/docs/notice.json",
        "https://gh-proxy.org/https://raw.githubusercontent.com/jiaguoliang2022/hongguo/main/docs/notice.json",
        "https://jiaguoliang2022.github.io/hongguo/notice.json",
    )

    fun start() {
        val prefs = activity.getSharedPreferences("notices", 0)
        val now = System.currentTimeMillis()
        if (now - prefs.getLong("last_check", 0) < 3 * 60 * 60 * 1000L) return
        prefs.edit().putLong("last_check", now).apply()
        Thread({
            val body = fetch() ?: return@Thread
            val notices = parse(body) ?: return@Thread
            val seen = prefs.getStringSet("seen", emptySet()).orEmpty().toMutableSet()
            val show = notices.filter { notice ->
                notice.id.isNotBlank() &&
                    notice.id !in seen &&
                    (notice.startAt <= 0 || now >= notice.startAt) &&
                    (notice.endAt <= 0 || now <= notice.endAt) &&
                    (notice.minVersionCode <= 0 || BuildConfig.VERSION_CODE.toLong() >= notice.minVersionCode) &&
                    (notice.maxVersionCode <= 0 || BuildConfig.VERSION_CODE.toLong() <= notice.maxVersionCode)
            }
            if (show.isEmpty()) return@Thread
            main.post {
                if (activity.isFinishing || activity.isDestroyed) return@post
                val notice = show.first()
                prefs.edit().putStringSet("seen", seen + notice.id).apply()
                val builder = android.app.AlertDialog.Builder(activity)
                    .setTitle(notice.title.ifBlank { "公告" })
                    .setMessage(notice.body)
                    .setNegativeButton("知道了", null)
                if (notice.url.startsWith("https://")) {
                    builder.setPositiveButton(notice.label.ifBlank { "查看" }) { _, _ ->
                        runCatching {
                            activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(notice.url)))
                        }
                    }
                }
                builder.show()
                if (show.size > 1) main.postDelayed({ start() }, 1200)
            }
        }, "notice-fetch").start()
    }

    private fun fetch(): String? {
        for (url in urls) {
            val text = runCatching {
                client.newCall(Request.Builder().url(url).header("Cache-Control", "no-cache").build())
                    .execute().use { response ->
                        if (!response.isSuccessful) return@use null
                        response.body?.string()
                    }
            }.getOrNull()
            if (!text.isNullOrBlank()) return text
        }
        return null
    }

    private fun parse(json: String): List<Notice>? = runCatching {
        val root = JSONObject(json)
        val array = root.optJSONArray("notices") ?: return emptyList()
        buildList {
            for (i in 0 until minOf(array.length(), 10)) {
                val o = array.optJSONObject(i) ?: continue
                add(
                    Notice(
                        id = o.optString("id"),
                        title = o.optString("title"),
                        body = o.optString("body"),
                        startAt = o.optLong("startAt", 0),
                        endAt = o.optLong("endAt", 0),
                        minVersionCode = o.optLong("minVersionCode", 0),
                        maxVersionCode = o.optLong("maxVersionCode", 0),
                        label = o.optString("label"),
                        url = o.optString("url"),
                    ),
                )
            }
        }
    }.getOrNull()

    private data class Notice(
        val id: String,
        val title: String,
        val body: String,
        val startAt: Long,
        val endAt: Long,
        val minVersionCode: Long,
        val maxVersionCode: Long,
        val label: String,
        val url: String,
    )
}
