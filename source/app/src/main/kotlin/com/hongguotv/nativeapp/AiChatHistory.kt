// SPDX-License-Identifier: GPL-3.0-only
package com.hongguotv.nativeapp

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * 小智面板里可见的聊天记录。
 *
 * 和 [AiConversationMemory] 分开：记忆只保留用于模型理解的最近几轮，
 * 这里保存面板里真正展示过的气泡，关闭面板或重启 App 后可原样恢复。
 */
class AiChatHistory(context: Context) {
    data class Line(val role: String, val text: String, val system: Boolean, val at: Long)

    private val prefs = context.getSharedPreferences("ai_chat_history", Context.MODE_PRIVATE)

    @Synchronized
    fun add(role: String, text: String, system: Boolean = false) {
        val clean = text.trim().removePrefix("小智：").trim()
        if (clean.isEmpty()) return
        val rows = read().toMutableList()
        val last = rows.lastOrNull()
        if (last != null && last.role == role && last.text == clean) return
        rows += Line(role, clean.take(MAX_CHARS), system, System.currentTimeMillis())
        prefs.edit().putString(KEY, encode(rows.takeLast(MAX_LINES))).apply()
    }

    @Synchronized
    fun lines(): List<Line> = read()

    @Synchronized
    fun clear() {
        prefs.edit().remove(KEY).apply()
    }

    private fun read(): List<Line> {
        val raw = prefs.getString(KEY, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            List(arr.length()) { index ->
                val o = arr.optJSONObject(index) ?: JSONObject()
                Line(
                    o.optString("r"),
                    o.optString("t"),
                    o.optBoolean("s", false),
                    o.optLong("at"),
                )
            }.filter { it.text.isNotBlank() }
        }.getOrDefault(emptyList())
    }

    private fun encode(rows: List<Line>): String =
        JSONArray().apply {
            rows.forEach {
                put(
                    JSONObject()
                        .put("r", it.role)
                        .put("t", it.text)
                        .put("s", it.system)
                        .put("at", it.at)
                )
            }
        }.toString()

    private companion object {
        const val KEY = "lines_v1"
        const val MAX_LINES = 80
        const val MAX_CHARS = 500
    }
}
