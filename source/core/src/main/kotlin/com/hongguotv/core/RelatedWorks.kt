// SPDX-License-Identifier: GPL-3.0-only
package com.hongguotv.core

import java.io.IOException
import org.json.JSONObject

data class RelatedWork(val series: Series, val season: String, val upcoming: Boolean, val seasonIndex: Int = 0) {
    val label
        get() =
            listOf(season, if (upcoming) "待上线 · 预约" else "已上线")
                .filter { it.isNotBlank() }
                .joinToString(" · ")
}

/**
 * Reading plan's related-work cell, verified with public season metadata. Only short-drama types
 * are actionable; novels/audio are intentionally excluded.
 */
object RelatedWorks {
    private val seasonSuffix = Regex("第?([0-9零〇一二两三四五六七八九十百]+)季$")
    // A final season may end in 「完结篇」: 「…第三季完结篇」 is season 3 of 「…」. Only that edition:
    // 「第X季」 elsewhere in a title can be part of the name itself (「爱在第三季的我们」).
    private val seasonWithEdition = Regex("第([0-9零〇一二两三四五六七八九十百]+)季\\s*(?:完结篇|完結篇)$")

    private fun seasonNumber(value: String): Int? {
        value.toIntOrNull()?.let { return it.takeIf { n -> n > 0 } }
        val digits = "零一二三四五六七八九"
        var total = 0
        var digit = 0
        for (c in value) when (c) {
            '十', '百' -> { total += maxOf(1, digit) * if (c == '十') 10 else 100; digit = 0 }
            '两' -> digit = 2
            '〇' -> digit = 0
            else -> { digit = digits.indexOf(c); if (digit < 0) return null }
        }
        return (total + digit).takeIf { it > 0 }
    }

    /** The season marker in [title]: the title before it and its number (null if unreadable). */
    private fun marker(title: String): Pair<String, Int?>? {
        val trimmed = title.trim()
        val match = seasonSuffix.find(trimmed) ?: seasonWithEdition.find(trimmed) ?: return null
        return trimmed.substring(0, match.range.first) to seasonNumber(match.groupValues[1])
    }

    private fun stem(title: String) = (marker(title)?.first ?: title.trim())
        .replace(Regex("[\\p{P}\\p{Z}\\s]"), "")

    /** 供界面判断“同一部剧的不同季”，避免季末把第一季当成相似新剧推荐。 */
    fun seriesStem(title: String): String = stem(title)

    fun ordered(current: Series, rows: List<RelatedWork>): List<RelatedWork> = rows.sortedWith(
        compareBy<RelatedWork> { if (stem(it.series.title) == stem(current.title)) 0 else 1 }
            .thenBy { stem(it.series.title) }
            .thenBy { it.seasonIndex.takeIf { n -> n > 0 } ?: marker(it.series.title)?.second ?: 1 }
    )

    /** Conservative: identical title stem, consecutive season, unique playable candidate. */
    fun nextSeason(current: Series, rows: List<RelatedWork>): RelatedWork? {
        val title = current.title.trim()
        val own = marker(title)
        val number = if (own == null) 1 else own.second ?: return null
        val currentStem = stem(title)
        if (currentStem.isBlank()) return null
        val candidates = rows.filter { row ->
            val candidateTitle = row.series.title.trim()
            val fromTitle = marker(candidateTitle)?.second
            val fromLabel = marker(row.season.trim())?.second
            // 官方“查全季”卡片显示“第3季 / 第4季”；season_index 在不同接口里可能是 0 起始，
            // 不能直接拿它和标题季号比较。标题和标签一致时以它们为准，season_index 只兜底。
            val index = fromTitle ?: fromLabel ?: row.seasonIndex.takeIf { it > 0 }
            val consistent = fromTitle == null || fromLabel == null || fromTitle == fromLabel
            !row.upcoming && row.series.id != current.id && consistent && index == number + 1 &&
                (stem(candidateTitle) == currentStem || subtitleOf(title, candidateTitle))
        }
        // “查全季”里正片下一季和同 IP 副标题可能同时标成第 2 季：
        // 优先选正名完全一致的「…第二季」，不要因为副标题候选存在就放弃自动续播。
        val exact = candidates.filter { stem(it.series.title.trim()) == currentStem }
        if (exact.size == 1) return exact.single()
        if (exact.size > 1) return null
        return candidates.singleOrNull()
    }

    /**
     * 「万妖图录传第一季」→「万妖图录传：月落镇魔第二季」这种同 IP 副标题。
     * 只接受“基础剧名 + 分隔符 + 副标题”的形式，避免把「…外传」误当正片续季。
     */
    private fun subtitleOf(currentTitle: String, candidateTitle: String): Boolean {
        val currentBase = marker(currentTitle)?.first?.trim() ?: currentTitle.trim()
        val candidateBase = marker(candidateTitle)?.first?.trim() ?: candidateTitle.trim()
        if (candidateBase.length <= currentBase.length || !candidateBase.startsWith(currentBase)) return false
        val extra = candidateBase.removePrefix(currentBase)
        val first = extra.firstOrNull() ?: return false
        return first in "：:·-—之（(【[ "
    }

    /** 查全季/续播使用的唯一季号：标题优先，其次卡片标签，最后才用接口索引。 */
    fun seasonNumber(work: RelatedWork): Int? =
        marker(work.series.title.trim())?.second
            ?: marker(work.season.trim())?.second
            ?: work.seasonIndex.takeIf { it > 0 }

    /** 只保留同一部剧（同一剧名主 stem）的正式分季，按季号排序，剔除同 IP 外传和无关剧。 */
    fun seasons(current: Series, rows: List<RelatedWork>): List<RelatedWork> {
        val currentStem = stem(current.title)
        if (currentStem.isBlank()) return emptyList()
        return rows
            .filter { it.series.id != current.id && stem(it.series.title.trim()) == currentStem }
            .sortedWith(compareBy<RelatedWork> { seasonNumber(it) ?: Int.MAX_VALUE }.thenBy { it.upcoming })
            .distinctBy { seasonNumber(it) }
    }

    /** 详情页「查全季」：把当前季也放进正式分季列表，保证 1～15 季完整。 */
    fun allSeasons(current: Series, rows: List<RelatedWork>): List<RelatedWork> {
        val number = marker(current.title.trim())?.second ?: 1
        val own = RelatedWork(current, "第${number}季", false, number)
        return (listOf(own) + seasons(current, rows))
            .distinctBy { seasonNumber(it) ?: Int.MAX_VALUE }
            .sortedWith(compareBy<RelatedWork> { seasonNumber(it) ?: Int.MAX_VALUE }.thenBy { it.upcoming })
    }

    /** 当前季之后的正式分季，含待上线的下一季，用于季末续播/预约。 */
    fun seasonsAfter(current: Series, rows: List<RelatedWork>): List<RelatedWork> {
        val number = marker(current.title.trim())?.second ?: 1
        return seasons(current, rows).filter { (seasonNumber(it) ?: 0) > number }
    }

    /**
     * “相关作品”只留同 IP 的其他短剧（不同作者/外传/番外），并排除正式分季。
     * 以当前剧名去掉季号后的主名为前缀，避免把「镇魔少女」这类无关剧塞进来。
     */
    fun sameIp(current: Series, rows: List<RelatedWork>): List<RelatedWork> {
        val base = marker(current.title.trim())?.first?.trim() ?: current.title.trim()
        if (base.isBlank()) return emptyList()
        val seasonIds = seasons(current, rows).map { it.series.id }.toSet()
        return rows
            .filter { row ->
                if (row.series.id == current.id || row.series.id in seasonIds) return@filter false
                val title = row.series.title.trim()
                val candidateBase = marker(title)?.first?.trim() ?: title
                candidateBase.startsWith(base)
            }
            .sortedWith(compareBy<RelatedWork> { marker(it.series.title.trim())?.second ?: 0 }.thenBy { it.series.title })
    }

    fun parse(raw: String, currentId: String): List<RelatedWork> {
        val root = JSONObject(raw)
        if (root.optInt("code", -1) != 0) throw IOException("相关作品接口暂不可用")
        val cells = root.optJSONArray("data") ?: throw IOException("相关作品数据格式已变化")
        return cells
            .objects()
            .filter { it.optInt("show_type") == 547 || it.str("cell_name") == "相关作品" }
            .flatMap { cell -> cell.optJSONArray("video_data")?.objects().orEmpty() }
            .mapNotNull { row ->
                val id = row.str("series_id")
                val title = row.str("title")
                val type = row.optInt("content_type")
                if (
                    id == currentId ||
                        !id.matches(Regex("[0-9]{1,30}")) ||
                        title.isBlank() ||
                        type !in listOf(1004, 1007)
                )
                    return@mapNotNull null
                val upcoming = type == 1007
                if (!upcoming && (row.optBoolean("disable_play") || row.optInt("episode_cnt") <= 0))
                    return@mapNotNull null
                val season =
                    row.optJSONObject("tag_info")?.str("text").orEmpty().ifBlank {
                        row.optInt("season_index").takeIf { it > 0 }?.let { "第${it}季" }.orEmpty()
                    }
                RelatedWork(
                    Series(
                        id,
                        title,
                        cleanUrl(row.str("cover")),
                        row.str("video_desc"),
                        if (upcoming) "待上线" else "全 ${row.optInt("episode_cnt")} 集",
                    ),
                    season,
                    upcoming,
                    row.optInt("season_index").coerceAtLeast(0),
                )
            }
            .distinctBy { it.series.id }
            .sortedWith(compareBy<RelatedWork> { it.seasonIndex.takeIf { n -> n > 0 } ?: Int.MAX_VALUE })
    }
}
