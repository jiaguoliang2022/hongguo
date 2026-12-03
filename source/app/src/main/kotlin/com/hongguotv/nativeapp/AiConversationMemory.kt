package com.hongguotv.nativeapp

import android.content.Context
import com.hongguotv.core.Series
import org.json.JSONArray
import org.json.JSONObject

/**
 * 小智找剧助手的本机会话记忆。
 *
 * 不依赖服务端是否记得上一轮：最近 8 轮原话、上一轮推过的剧、正在看的剧和集数
 * 都存在本机 SharedPreferences 里，面板关闭、进程重启都不丢。
 *
 * 每次 MCP 工具返回前，把一段紧凑上下文拼进工具结果文字。工具结果不受语音播报
 * 16 字限制，模型能靠它理解“换一部”“刚才那部”“继续看”这些指代。
 */
class AiConversationMemory(context: Context) {
    private val prefs = context.getSharedPreferences("ai_conversation_memory", Context.MODE_PRIVATE)

    data class Turn(val role: String, val text: String, val at: Long)
    data class Current(val series: Series, val episode: Int)

    @Synchronized
    fun addTurn(role: String, text: String) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        val turns = readTurns()
        if (turns.lastOrNull()?.let { it.role == role && it.text == clean.take(240) } == true) return
        turns.add(Turn(role, clean.take(240), System.currentTimeMillis()))
        val trimmed = turns.takeLast(MAX_TURNS)
        prefs.edit().putString(KEY_TURNS, turnsToJson(trimmed).toString()).apply()
    }

    @Synchronized
    fun rememberPushed(rows: List<Series>) {
        if (rows.isEmpty()) return
        val merged = LinkedHashMap<String, Series>()
        rows.forEach { if (it.id.isNotBlank()) merged[it.id] = it }
        readPushed().forEach { if (it.id !in merged) merged[it.id] = it }
        val kept = merged.values.take(MAX_PUSHED)
        prefs.edit().putString(KEY_PUSHED, pushedToJson(kept).toString()).apply()
        // 新一批结果默认锚定第一部；“换一部”从第二部开始，点过卡片后锚点会跟着走。
        if (kept.isNotEmpty()) prefs.edit().putString(KEY_ANCHOR, kept.first().id).apply()
    }

    @Synchronized
    fun rememberQuery(keyword: String) {
        val clean = keyword.trim()
        if (clean.isNotEmpty()) prefs.edit().putString(KEY_QUERY, clean.take(80)).apply()
    }

    @Synchronized
    fun rememberOpened(series: Series) {
        val old = current()
        val episode = if (old?.series?.id == series.id) old.episode else 1
        prefs.edit()
            .putString(KEY_CURRENT, currentToJson(Current(series, episode)).toString())
            .putString(KEY_ANCHOR, series.id)
            .apply()
    }

    @Synchronized
    fun rememberViewing(series: Series, episode: Int) {
        prefs.edit()
            .putString(KEY_CURRENT, currentToJson(Current(series, episode.coerceAtLeast(1))).toString())
            .putString(KEY_ANCHOR, series.id)
            .apply()
    }

    @Synchronized
    fun noteToolCall(name: String, args: JSONObject, result: XiaozhiAgent.ToolResult) {
        when (name) {
            "self.drama.search" -> {
                rememberQuery(args.optString("keyword"))
                rememberPushed(result.series)
            }
            "self.drama.recommend",
            "self.drama.trending",
            "self.drama.continue_watching",
            "self.drama.reservations" -> rememberPushed(result.series)
            "self.drama.play" -> result.series.firstOrNull()?.let { rememberOpened(it) }
            "self.player.control" -> {
                val action = result.action
                val now = current() ?: return
                val episode = when {
                    action.startsWith("episode:") -> action.removePrefix("episode:").toIntOrNull() ?: now.episode
                    action == "next" -> now.episode + 1
                    action == "previous" -> (now.episode - 1).coerceAtLeast(1)
                    else -> now.episode
                }
                rememberViewing(now.series, episode)
            }
        }
    }

    @Synchronized
    fun current(): Current? {
        val raw = prefs.getString(KEY_CURRENT, null) ?: return null
        return runCatching {
            val o = JSONObject(raw)
            Current(Series.fromJson(o.getJSONObject("series")), o.optInt("episode", 1).coerceAtLeast(1))
        }.getOrNull()
    }

    @Synchronized
    fun pushed(): List<Series> = readPushed()

    /** “换一部”：优先在上一批推荐里找还没看的一部，避免总是回到第一张卡。 */
    @Synchronized
    fun nextPushed(): Series? {
        val list = readPushed().ifEmpty { return null }
        if (list.size == 1) return list.first()
        val anchor = prefs.getString(KEY_ANCHOR, "").orEmpty()
        val currentId = current()?.series?.id.orEmpty()
        val anchorIndex = list.indexOfFirst { it.id == anchor }
        val ordered =
            if (anchorIndex >= 0) list.drop(anchorIndex + 1) + list.take(anchorIndex + 1)
            else list
        return ordered.firstOrNull { it.id != currentId } ?: ordered.first()
    }

    /** “刚才那部”：优先最近一次卡片/打开的那部，再退回当前正在看的。 */
    @Synchronized
    fun lastDiscussed(): Series? {
        val list = readPushed()
        val anchor = prefs.getString(KEY_ANCHOR, "").orEmpty()
        return list.firstOrNull { it.id == anchor } ?: current()?.series ?: list.firstOrNull()
    }

    /** 清空本轮聊天上下文；设备绑定和正在观看的进度保留。 */
    @Synchronized
    fun clearChat() {
        prefs.edit()
            .remove(KEY_TURNS)
            .remove(KEY_PUSHED)
            .remove(KEY_QUERY)
            .remove(KEY_ANCHOR)
            .apply()
    }

    /** 工具结果前缀，控制在 200 字内，避免每条工具结果都太长。 */
    @Synchronized
    fun contextLine(): String {
        val lastUser = readTurns().lastOrNull { it.role == "user" }?.text?.take(48).orEmpty()
        val query = prefs.getString(KEY_QUERY, "").orEmpty().take(24)
        val names = readPushed().take(4).joinToString("、") { "《${it.title.take(16)}》" }
        val watching = current()?.let { "《${it.series.title.take(20)}》第${it.episode}集" }.orEmpty()
        val parts = mutableListOf<String>()
        if (lastUser.isNotBlank()) parts += "用户上次说：$lastUser"
        if (query.isNotBlank()) parts += "上次搜的是：$query"
        if (names.isNotBlank()) parts += "上次推过：$names"
        if (watching.isNotBlank()) parts += "正在看：$watching"
        if (parts.isEmpty()) return ""
        return "【本机会话记忆】${parts.joinToString("；")}。" +
            "用户说“换一部/刚才那部/继续看”时按这份记忆理解，不要当成第一次对话。"
    }

    @Synchronized
    fun withContext(context: String, text: String): String =
        if (context.isBlank()) text else "$context\n$text"

    private fun readTurns(): MutableList<Turn> {
        val raw = prefs.getString(KEY_TURNS, null) ?: return mutableListOf()
        return runCatching {
            val arr = JSONArray(raw)
            MutableList(arr.length()) { i ->
                val o = arr.optJSONObject(i) ?: JSONObject()
                Turn(o.optString("r"), o.optString("t"), o.optLong("at"))
            }
        }.getOrDefault(mutableListOf())
    }

    private fun readPushed(): List<Series> {
        val raw = prefs.getString(KEY_PUSHED, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            List(arr.length()) { i -> Series.fromJson(arr.getJSONObject(i)) }
        }.getOrDefault(emptyList())
    }

    private fun turnsToJson(turns: List<Turn>) =
        JSONArray().apply {
            turns.forEach { put(JSONObject().put("r", it.role).put("t", it.text).put("at", it.at)) }
        }

    private fun pushedToJson(rows: List<Series>) =
        JSONArray().apply { rows.forEach { put(it.toJson()) } }

    private fun currentToJson(value: Current) =
        JSONObject().put("series", value.series.toJson()).put("episode", value.episode)

    private companion object {
        const val KEY_TURNS = "turns_v1"
        const val KEY_PUSHED = "pushed_v1"
        const val KEY_QUERY = "last_query_v1"
        const val KEY_ANCHOR = "anchor_v1"
        const val KEY_CURRENT = "current_v1"
        const val MAX_TURNS = 16
        const val MAX_PUSHED = 12
    }
}
