// SPDX-License-Identifier: GPL-3.0-only
package com.hongguotv.core

import org.json.JSONObject

/**
 * 可远程修复的播放协议参数。
 *
 * 线路和身份早就会自动轮换，但签名常量以前写死在编译期；上游一改签名，
 * 旧 Apk 只能等发版。这里只放“会变、且能安全校验”的少量数值/字符串，
 * 播放空响应时由 [UpstreamRouteSync] 从上游源码同步；取不到或格式不对就
 * 继续用内置 4.6.173 基线，绝不因为远程配置把播放改坏。
 */
object PlaybackWire {
    /** 已经确认会导致 200/0B 的旧值；远端或旧缓存命中时直接忽略。 */
    private val staleField21 = setOf(312)
    private val staleFlags = setOf("4480000000000000")

    data class Config(
        val field21: Int = 369,
        val flagsHex: String = "0000000000000000",
        val versionCode: String = "74732",
        val versionName: String = "7.4.7.32",
        val channel: String = "update_64",
        val deviceType: String = "25053RT47C",
        val deviceBrand: String = "Redmi",
        val osVersion: String = "16",
        val osApi: String = "36",
    )

    @Volatile
    private var config = Config()

    fun current(): Config = config

    fun flags(): ByteArray = hex(config.flagsHex)

    /** 给签名器补上远程画像；device_id / iid / cdid 等身份字段保持原样。 */
    fun device(values: Map<String, String>): Map<String, String> =
        values + mapOf(
            "version_code" to config.versionCode,
            "version_name" to config.versionName,
            "manifest_version_code" to config.versionCode,
            "update_version_code" to config.versionCode,
            "channel" to config.channel,
            "device_type" to config.deviceType,
            "device_brand" to config.deviceBrand,
            "os_version" to config.osVersion,
            "os_api" to config.osApi,
            "pv_player" to config.versionCode,
        )

    /**
     * 从上游源码片段解析。只接受明确、可校验的常量；字段缺失就保留旧值。
     * 返回是否至少应用了一项。
     */
    fun updateFromSources(sources: List<String>): Boolean {
        val text = sources.joinToString("\n")
        var changed = false
        var next = config

        Regex("""const\s+val\s+field21\s*=\s*(\d{1,4})""")
            .find(text)?.groupValues?.get(1)?.toIntOrNull()
            ?.takeIf { it in 200..500 && it !in staleField21 }
            ?.let { if (it != next.field21) { next = next.copy(field21 = it); changed = true } }

        Regex("""val\s+flags\s*=\s*(ByteArray\s*\(\s*8\s*\)|hex\s*\(\s*"([0-9a-fA-F]{16})"\s*\))""")
            .find(text)?.let { match ->
                val value = if (match.groupValues[1].startsWith("ByteArray")) "0000000000000000"
                else match.groupValues[2].lowercase()
                if (value !in staleFlags && value != next.flagsHex) {
                    next = next.copy(flagsHex = value); changed = true
                }
            }

        fun value(key: String): String? =
            Regex(""""$key"\s*to\s*"([^"]*)"""").find(text)?.groupValues?.get(1)

        // 只接受当前系列（7.4+）的画像；旧模块里的 7.1.x 不能覆盖现行协议。
        value("version_code")
            ?.takeIf { it.matches(Regex("[0-9]{5}")) && it.toInt() in 74000..79999 }
            ?.let {
                if (it != next.versionCode) { next = next.copy(versionCode = it); changed = true }
            }
        value("version_name")?.takeIf {
            it.matches(Regex("[0-9]+\\.[0-9]+\\.[0-9]+\\.[0-9]+")) &&
                runCatching {
                    val parts = it.split(".")
                    parts[0].toInt() == 7 && parts[1].toInt() >= 4
                }.getOrDefault(false)
        }?.let {
            if (it != next.versionName) { next = next.copy(versionName = it); changed = true }
        }
        value("channel")?.takeIf { it.matches(Regex("[A-Za-z0-9_\\-]{2,32}")) }?.let {
            if (it != next.channel) { next = next.copy(channel = it); changed = true }
        }
        value("device_type")?.takeIf { it.matches(Regex("[A-Za-z0-9_\\-]{3,32}")) }?.let {
            if (it != next.deviceType) { next = next.copy(deviceType = it); changed = true }
        }
        value("device_brand")?.takeIf { it.matches(Regex("[A-Za-z0-9_\\-]{2,24}")) }?.let {
            if (it != next.deviceBrand) { next = next.copy(deviceBrand = it); changed = true }
        }
        value("os_version")?.takeIf { it.matches(Regex("[0-9]{1,2}")) }?.let {
            if (it != next.osVersion) { next = next.copy(osVersion = it); changed = true }
        }
        value("os_api")?.takeIf { it.matches(Regex("[0-9]{2}")) }?.let {
            if (it != next.osApi) { next = next.copy(osApi = it); changed = true }
        }

        if (changed) config = next
        return changed
    }

    fun encode(): String = JSONObject()
        .put("field21", config.field21)
        .put("flagsHex", config.flagsHex)
        .put("versionCode", config.versionCode)
        .put("versionName", config.versionName)
        .put("channel", config.channel)
        .put("deviceType", config.deviceType)
        .put("deviceBrand", config.deviceBrand)
        .put("osVersion", config.osVersion)
        .put("osApi", config.osApi)
        .toString()

    fun restore(raw: String?): Boolean {
        if (raw.isNullOrBlank()) return false
        val json = runCatching { JSONObject(raw) }.getOrNull() ?: return false
        val rawField21 = json.optInt("field21", config.field21)
        val rawFlags = json.optString("flagsHex", config.flagsHex)
        val candidate = Config(
            field21 = if (rawField21 in staleField21) Config().field21 else rawField21,
            flagsHex = if (rawFlags.lowercase() in staleFlags) Config().flagsHex else rawFlags,
            versionCode = json.optString("versionCode", config.versionCode),
            versionName = json.optString("versionName", config.versionName),
            channel = json.optString("channel", config.channel),
            deviceType = json.optString("deviceType", config.deviceType),
            deviceBrand = json.optString("deviceBrand", config.deviceBrand),
            osVersion = json.optString("osVersion", config.osVersion),
            osApi = json.optString("osApi", config.osApi),
        )
        if (candidate.field21 !in 200..500) return false
        if (!candidate.flagsHex.matches(Regex("[0-9a-fA-F]{16}"))) return false
        if (!candidate.versionCode.matches(Regex("[0-9]{5}"))) return false
        if (candidate.versionCode.toInt() !in 74000..79999) return false
        if (!candidate.versionName.matches(Regex("[0-9]+\\.[0-9]+\\.[0-9]+\\.[0-9]+"))) return false
        val version = candidate.versionName.split(".")
        if (version[0].toInt() != 7 || version[1].toInt() < 4) return false
        config = candidate
        return true
    }

    fun restoreBuiltIn() {
        config = Config()
    }
}
