// SPDX-License-Identifier: GPL-3.0-only
package com.hongguotv.core

import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject

/** Reads public website previews only. Never forwards account credentials. */
class PublicComments(http: OkHttpClient) {
    private val transport =
        http
            .newBuilder()
            .followRedirects(false)
            .followSslRedirects(false)
            .callTimeout(20, TimeUnit.SECONDS)
            .build()
    private val details = linkedMapOf<String, Pair<Long, String>>()

    /**
     * 剧评是整季公开数据，只需要详情页。
     * 官网播放页现在使用 v1_xxx 视频标识，旧版本按数字分集拼 /player/… 会 404，
     * 所以这里不再请求播放页，避免“剧评一直加载失败”。
     */
    fun read(series: String, episode: String): JSONObject {
        require(series.matches(Regex("[0-9]{6,30}"))) { "剧集参数不合法" }
        val cached =
            synchronized(details) {
                details[series]?.takeIf { System.currentTimeMillis() - it.first < 30000 }?.second
            }
        val detail =
            cached
                ?: page("https://hongguoduanju.com/detail?series_id=$series").also {
                    synchronized(details) {
                        details[series] = System.currentTimeMillis() to it
                        while (details.size > 16) details.remove(details.keys.first())
                    }
                }
        return parseDetail(detail, series, episode)
    }

    private fun page(url: String): String {
        val request = Request.Builder().url(url).header("User-Agent", "Mozilla/5.0").build()
        val html =
            RequestScope.execute(transport.newCall(request)) { response ->
                if (!response.isSuccessful) throw IOException("公开评论读取失败（HTTP ${response.code}）")
                val input = response.body?.byteStream() ?: throw IOException("公开评论为空")
                val bytes = readCommentBytes(input, 8 * 1024 * 1024)
                if (bytes.size > 8 * 1024 * 1024) throw IOException("公开评论页面过大")
                String(bytes, Charsets.UTF_8)
            }
        return html
    }

    companion object {
        private fun seriesData(html: String, message: String): JSONObject {
            val loaders = ContentRepository.extractRouter(html).getJSONObject("loaderData")
            return loaders
                .keys()
                .asSequence()
                .mapNotNull { loaders.optJSONObject(it) }
                .firstOrNull { it.has("seriesDetail") && it.optBoolean("isSuccess", true) }
                ?: throw IOException(message)
        }

        private fun normalize(
            value: JSONObject?,
            kind: String,
            series: String,
            episode: String,
        ): JSONObject {
            val rows = value?.optJSONArray("reviews") ?: JSONArray()
            val items = JSONArray()
            val seen = mutableSetOf<String>()
            for (i in 0 until minOf(rows.length(), 100)) {
                val row = rows.optJSONObject(i) ?: continue
                val text = row.optString("content").trim().take(20000)
                if (text.isBlank()) continue
                val author = row.optString("user_name").take(200)
                val created = row.optLong("create_time", 0).coerceAtLeast(0)
                val key =
                    listOf(series, episode, kind, author, created.toString(), text)
                        .joinToString("\u0000")
                val id =
                    MessageDigest.getInstance("SHA-256").digest(key.toByteArray()).joinToString("") {
                        "%02x".format(it)
                    }
                if (!seen.add(id)) continue
                val avatar =
                    row.optString("user_avatar").take(4096).takeIf { it.startsWith("https://") }
                        ?: ""
                items.put(
                    JSONObject()
                        .put("id", id)
                        .put("author", author)
                        .put("avatar", avatar)
                        .put("content", text)
                        .put("created", created)
                        .put("likes", row.optLong("digg_count", 0).coerceAtLeast(0))
                        .put(
                            "rating",
                            row.optDouble("rating", 0.0).takeIf { it.isFinite() } ?: 0.0,
                        )
                )
                if (items.length() >= 50) break
            }
            return JSONObject()
                .put("total", value?.optLong("total_count", 0)?.coerceAtLeast(0) ?: 0)
                .put("items", items)
        }

        private fun buildPage(
            series: String,
            episode: String,
            social: JSONObject?,
            comments: JSONObject?,
        ): JSONObject =
            JSONObject()
                .put("seriesID", series)
                .put("episodeID", episode)
                .put("reviews", normalize(social?.optJSONObject("reviews"), "series", series, episode))
                .put("comments", normalize(comments?.optJSONObject("reviews"), "episode", series, episode))
                .put("rating", social?.optDouble("rating", 0.0)?.takeIf { it.isFinite() } ?: 0.0)
                .put("ratingCount", social?.optLong("rating_count", 0)?.coerceAtLeast(0) ?: 0)
                .put("sourceURL", "https://hongguoduanju.com/detail?series_id=$series")
                .put("limited", true)

        /** 只读整季公开剧评，不依赖播放页。 */
        fun parseDetail(html: String, series: String, episode: String): JSONObject {
            val data = seriesData(html, "公开剧评格式已变化")
            require(data.getJSONObject("seriesDetail").optString("series_id") == series) {
                "剧评剧集不匹配"
            }
            return buildPage(series, episode, data.optJSONObject("seriesSocialInfo"), null)
        }

        fun parse(
            html: String,
            series: String,
            episode: String,
            detailHTML: String? = null,
        ): JSONObject {
            val data = seriesData(html, "公开评论格式已变化")
            require(data.getJSONObject("seriesDetail").optString("series_id") == series) {
                "评论剧集不匹配"
            }
            require(data.optString("vid") == episode) { "评论分集不匹配" }
            val detailData =
                if (detailHTML == null) data else seriesData(detailHTML, "公开剧评格式已变化")
            require(detailData.getJSONObject("seriesDetail").optString("series_id") == series) {
                "剧评剧集不匹配"
            }
            return buildPage(
                series,
                episode,
                detailData.optJSONObject("seriesSocialInfo"),
                data.optJSONObject("episodeSocialInfo"),
            )
        }
    }
}
