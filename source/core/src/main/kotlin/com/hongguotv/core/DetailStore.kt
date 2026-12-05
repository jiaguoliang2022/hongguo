// SPDX-License-Identifier: GPL-3.0-only
package com.hongguotv.core

import java.io.File
import org.json.JSONArray
import org.json.JSONObject

/**
 * 详情页的落盘缓存：冷启动后再点最近看过的剧，不用再等一次网络往返。
 *
 * 只存"能给界面用"的最小集合（卡片字段 + 有序分集 id），单个文件几 KB；
 * 过期（默认 6 小时）或文件损坏一律当作未命中，回落到网络请求，不会把脏数据带上屏。
 */
internal class DetailStore(
    private val dir: File,
    private val ttl: Long = 6 * 60 * 60 * 1000L,
    private val limit: Int = 30,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private fun fileOf(id: String) = File(dir, "$id.json")

    fun read(id: String): Detail? {
        if (!id.matches(Regex("[0-9]{1,30}"))) return null
        val file = fileOf(id)
        if (!file.isFile) return null
        return try {
            val o = JSONObject(file.readText())
            if (clock() - o.optLong("at", 0) !in 0 until ttl) {
                file.delete()
                return null
            }
            val episodes = o.optJSONArray("episodes") ?: return null
            val list = ArrayList<String>(episodes.length())
            for (i in 0 until episodes.length()) list += episodes.optString(i)
            val series = Series.fromJson(o.optJSONObject("series") ?: return null)
            if (series.id.isBlank() || list.isEmpty()) return null
            Detail(series.copy(id = id), list)
        } catch (_: Exception) {
            runCatching { file.delete() }
            null
        }
    }

    fun write(id: String, detail: Detail) {
        if (!id.matches(Regex("[0-9]{1,30}"))) return
        try {
            dir.mkdirs()
            val o = JSONObject()
                .put("at", clock())
                .put("series", detail.series.toJson())
                .put("episodes", JSONArray(detail.episodes))
            val target = fileOf(id)
            val temp = File(dir, "$id.tmp")
            temp.writeText(o.toString())
            if (!temp.renameTo(target)) {
                target.delete()
                temp.renameTo(target)
            }
            trim()
        } catch (_: Exception) {
            // 缓存写失败不影响主流程，下次照样走网络。
        }
    }

    /** 只按最近修改时间保留 [limit] 部，避免缓存目录无限长大。 */
    private fun trim() {
        val files = dir.listFiles { f -> f.isFile && f.name.endsWith(".json") } ?: return
        if (files.size <= limit) return
        files.sortedBy { it.lastModified() }.take(files.size - limit).forEach { it.delete() }
    }
}

/** 进程内的详情缓存：返回再进、来回对比同一部都不再走网络，10 分钟后自然过期。 */
internal class DetailMemo(
    private val limit: Int = 8,
    private val ttl: Long = 10 * 60 * 1000L,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val entries = object : LinkedHashMap<String, Pair<Long, Detail>>(16, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Pair<Long, Detail>>) =
            size > limit
    }

    @Synchronized fun get(id: String): Detail? {
        val hit = entries[id] ?: return null
        if (clock() - hit.first !in 0 until ttl) {
            entries.remove(id)
            return null
        }
        return hit.second
    }

    @Synchronized fun put(id: String, detail: Detail) {
        entries[id] = clock() to detail
    }
}
