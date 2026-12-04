// SPDX-License-Identifier: GPL-3.0-only
package com.hongguotv.nativeapp

import android.content.Context
import com.hongguotv.core.Series
import org.json.JSONArray
import org.json.JSONObject

/**
 * 本机预约账本：不依赖任何自有服务器，条目就存在手机/电视本地。
 * 同一部剧按 updatedAt 取最新一次操作（预约或取消），多台设备合并时不会互相打架。
 */
internal data class WatchReservation(
    val id: String,
    val title: String,
    val cover: String = "",
    val note: String = "",
    val expected: String = "",
    val createdAt: Long = 0,
    val updatedAt: Long = 0,
    val cancelled: Boolean = false,
    val notified: Boolean = false,
) {
    fun toJson() =
        JSONObject()
            .put("id", id).put("title", title).put("cover", cover).put("note", note)
            .put("expected", expected).put("createdAt", createdAt).put("updatedAt", updatedAt)
            .put("cancelled", cancelled).put("notified", notified)

    companion object {
        fun from(o: JSONObject) =
            WatchReservation(
                id = o.optString("id"),
                title = o.optString("title"),
                cover = o.optString("cover"),
                note = o.optString("note"),
                expected = o.optString("expected"),
                createdAt = o.optLong("createdAt"),
                updatedAt = o.optLong("updatedAt"),
                cancelled = o.optBoolean("cancelled"),
                notified = o.optBoolean("notified"),
            )
    }
}

internal class ReservationBook(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("reservations", Context.MODE_PRIVATE)

    fun all(): List<WatchReservation> {
        val raw = prefs.getString(KEY, null) ?: return emptyList()
        return runCatching {
            val array = JSONObject(raw).optJSONArray("items") ?: JSONArray()
            (0 until array.length()).mapNotNull { i ->
                array.optJSONObject(i)?.let { WatchReservation.from(it) }?.takeIf { it.id.isNotBlank() }
            }
        }.getOrDefault(emptyList())
    }

    fun active(): List<WatchReservation> = all().filter { !it.cancelled }.sortedByDescending { it.updatedAt }

    fun find(id: String): WatchReservation? = all().firstOrNull { it.id == id }

    fun isReserved(id: String): Boolean = find(id)?.cancelled == false

    /** 预约；已经预约过就只刷新封面标题，不动取消状态的时间戳。 */
    fun reserve(series: Series, note: String = "", expected: String = ""): Boolean {
        val now = System.currentTimeMillis()
        val existing = find(series.id)
        val next =
            WatchReservation(
                id = series.id,
                title = series.title,
                cover = series.cover,
                note = note.ifBlank { existing?.note.orEmpty() },
                expected = expected.ifBlank { existing?.expected.orEmpty() },
                createdAt = existing?.createdAt?.takeIf { it > 0 } ?: now,
                updatedAt = now,
                cancelled = false,
                notified = false,
            )
        save(all().filter { it.id != series.id } + next)
        return true
    }

    fun cancel(id: String) {
        val now = System.currentTimeMillis()
        val existing = find(id) ?: return
        save(all().filter { it.id != id } + existing.copy(updatedAt = now, cancelled = true))
    }

    fun markNotified(id: String) {
        val existing = find(id) ?: return
        save(all().map { if (it.id == id) it.copy(notified = true) else it })
    }

    fun export(): String =
        JSONObject().put("v", 1).put("exportedAt", System.currentTimeMillis())
            .put("items", JSONArray(all().map { it.toJson() })).toString(2)

    /** 合并另一份账本：同一条目取 updatedAt 更新的一方，返回合并后仍在预约中的数量。 */
    fun merge(raw: String): Int {
        val incoming = runCatching {
            val array = JSONObject(raw).optJSONArray("items") ?: JSONArray()
            (0 until array.length()).mapNotNull { i -> array.optJSONObject(i)?.let { WatchReservation.from(it) } }
        }.getOrDefault(emptyList())
        if (incoming.isEmpty()) return active().size
        val map = all().associateBy { it.id }.toMutableMap()
        incoming.forEach { other ->
            val mine = map[other.id]
            if (mine == null || other.updatedAt > mine.updatedAt) {
                // 合并别人的记录时不把 notified 带过来，提醒按本机是否已经提醒过算。
                map[other.id] = other.copy(notified = mine?.notified == true && !other.cancelled)
            }
        }
        save(map.values.toList())
        return active().size
    }

    private fun save(items: List<WatchReservation>) {
        val array = JSONArray(items.map { it.toJson() })
        prefs.edit().putString(KEY, JSONObject().put("v", 1).put("items", array).toString()).apply()
    }

    private companion object {
        const val KEY = "book"
    }
}
