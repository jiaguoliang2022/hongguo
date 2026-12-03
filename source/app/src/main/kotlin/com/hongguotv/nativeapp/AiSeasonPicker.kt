package com.hongguotv.nativeapp

import com.hongguotv.core.Series

/**
 * “文盲修仙” → 出一批卡片 → 用户说“最新”或“第一季” → 从上一轮卡片里选一季。
 * 纯本地逻辑，不依赖服务端是否听懂“季”这个词。
 */
object AiSeasonPicker {
    data class Pick(val series: Series, val season: Int, val latest: Boolean)

    private val seasonRegex = Regex("第?\\s*([0-9一二三四五六七八九十百零两]{1,4})\\s*季")

    fun isLatest(request: String): Boolean =
        request.contains("最新") || request.contains("最新一季") || request.contains("最新季")

    fun requestedSeason(request: String): Int? {
        val match = seasonRegex.find(request) ?: return null
        return number(match.groupValues[1]).takeIf { it > 0 }
    }

    fun seasonOf(series: Series): Int {
        val text = "${series.title} ${series.badge} ${series.tags}"
        // 没有“第X季”的老剧就是第一季；否则“文盲修仙”这种
        // 只返回基础标题的结果永远选不中第一季。
        return seasonRegex.findAll(text).mapNotNull { number(it.groupValues[1]).takeIf { n -> n > 0 } }
            .maxOrNull() ?: 1
    }

    /** “谁让这个文盲修仙的第七季” → “谁让这个文盲修仙的”，用基础标题去补搜全季。 */
    fun baseTitle(title: String): String =
        title.replace(seasonRegex, "").replace(Regex("\\s+"), " ").trim()

    fun pick(rows: List<Series>, request: String): Pick? {
        if (rows.isEmpty()) return null
        if (isLatest(request)) {
            val withSeason = rows.filter { seasonOf(it) > 0 }
            val target = withSeason.maxByOrNull { seasonOf(it) } ?: rows.first()
            return Pick(target, seasonOf(target), latest = true)
        }
        val wanted = requestedSeason(request) ?: return null
        val exact = rows.firstOrNull { seasonOf(it) == wanted }
        // 上一轮卡片只有第七季时，不能把“第一季”硬当成第七季；
        // 交给 handleLocalSeason 用基础标题补搜全季。
        return exact?.let { Pick(it, wanted, latest = false) }
    }

    private fun number(raw: String): Int {
        if (raw.all { it.isDigit() }) return raw.toIntOrNull() ?: 0
        var total = 0
        var current = 0
        for (c in raw) {
            when (c) {
                '零' -> {}
                '一', '两' -> current = if (c == '两') 2 else 1
                '二' -> current = 2
                '三' -> current = 3
                '四' -> current = 4
                '五' -> current = 5
                '六' -> current = 6
                '七' -> current = 7
                '八' -> current = 8
                '九' -> current = 9
                '十' -> {
                    total += (if (current == 0) 1 else current) * 10
                    current = 0
                }
                '百' -> {
                    total += (if (current == 0) 1 else current) * 100
                    current = 0
                }
            }
        }
        return total + current
    }
}
