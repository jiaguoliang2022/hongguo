// SPDX-License-Identifier: GPL-3.0-only
package com.hongguotv.nativeapp

import android.content.Context
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * 小智控制台账号：只做“登录后把本机设备码绑到账号”这一件事。
 *
 * 登录本身放在 App 内嵌的官方登录页完成（手机号 + 图形码 + 短信验证码都由官方页面处理），
 * 页面登录成功后把 localStorage 里的 token 交给这里，随后直接调用控制台的设备绑定接口，
 * 用户不用再跳浏览器、也不用自己找“添加设备”。
 */
class XiaozhiAccount(context: Context) {
    data class BindResult(val ok: Boolean, val message: String, val agentName: String = "")

    private val prefs = context.getSharedPreferences("xiaozhi_account", Context.MODE_PRIVATE)
    private val http =
        OkHttpClient.Builder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(18, TimeUnit.SECONDS)
            .build()
    private var promptChecked = false
    private var boundAgentId: Int
        get() = prefs.getInt("bound_agent_id", 0)
        set(value) {
            prefs.edit().putInt("bound_agent_id", value).apply()
        }

    fun token(): String = prefs.getString("token", "").orEmpty()

    fun signedIn(): Boolean = token().isNotBlank()

    /**
     * 校验“本地记着的那个智能体”还在不在。
     *
     * 返回：正常 / 没有智能体 / 绑定已失效 / 未登录 / 检查失败： причина。
     * 只在明确“没了”时才让面板自动换码重建；网络或 token 问题不误判。
     */
    fun verifyBinding(): String {
        val token = token()
        if (token.isBlank()) return "未登录"
        val list =
            runCatching { agents(token) }
                .getOrElse { return "检查失败：${it.message ?: "读取智能体失败"}" }
        if (list.isEmpty()) return "没有智能体"
        val remembered = boundAgentId
        if (remembered != 0 && list.none { it.first == remembered }) return "绑定已失效"
        return "正常"
    }

    /** 清掉“绑到哪个智能体”的本地标记；用于换设备码后重新绑定。 */
    fun forgetBoundAgent() {
        boundAgentId = 0
        promptChecked = false
    }

    /**
     * 真正核对“这台设备有没有绑在当前账号的智能体上”。
     *
     * `/agents` 只能证明账号里有智能体，不能证明设备绑上了；之前的“刷新/查绑定”
     * 只刷 OTA，会拿本地 bound 标记骗自己。这里逐个读控制台设备列表并匹配 MAC。
     * 返回：正常 / 设备未绑定 / 没有智能体 / 未登录 / 检查失败。
     */
    fun verifyDeviceBinding(mac: String): String {
        val token = token()
        if (token.isBlank()) return "未登录"
        val list =
            runCatching { agents(token) }
                .getOrElse { return "检查失败：${it.message ?: "读取智能体失败"}" }
        if (list.isEmpty()) return "没有智能体"

        val target = normalizeMac(mac)
        var failed = 0
        var lastError = ""
        val checked = list.take(6)
        for ((id, _) in checked) {
            var body: JSONObject? = null
            try {
                body = get("/agents/$id/devices", token)
            } catch (e: Exception) {
                failed++
                lastError = e.message ?: "读取设备列表失败"
            }
            if (body != null && containsMac(body, target)) {
                boundAgentId = id
                return "正常"
            }
        }
        if (checked.isNotEmpty() && failed == checked.size) {
            return "检查失败：$lastError"
        }
        return "设备未绑定"
    }

    private fun containsMac(value: Any?, target: String): Boolean =
        when (value) {
            is JSONObject -> {
                var found = false
                val keys = value.keys()
                while (keys.hasNext() && !found) {
                    found = containsMac(value.opt(keys.next()), target)
                }
                found
            }
            is JSONArray -> {
                var found = false
                for (i in 0 until value.length()) {
                    if (containsMac(value.opt(i), target)) {
                        found = true
                        break
                    }
                }
                found
            }
            is String -> normalizeMac(value) == target
            else -> false
        }

    private fun normalizeMac(value: String): String =
        value.trim().lowercase().replace(":", "").replace("-", "")

    fun saveToken(value: String) {
        val clean = value.trim().removeSurrounding("\"").removePrefix("Bearer ").trim()
        prefs.edit().putString("token", clean).apply()
    }

    fun clear() {
        prefs.edit().remove("token").apply()
    }

    /**
     * 把 6 位设备码绑定到当前账号。
     *
     * 控制台给普通用户保留了 `POST /agents/devices` 的默认绑定口；有多个智能体时优先用
     * `POST /agents/{id}/devices`，保证绑到列表里的第一个智能体。没有智能体则先建一个。
     */
    fun bindDevice(verificationCode: String): BindResult {
        val token = token()
        if (token.isBlank()) return BindResult(false, "还没有登录小智账号")
        val code = verificationCode.trim()
        if (code.length != 6) return BindResult(false, "设备激活码还没准备好，请点“立即检测一次”")

        return runCatching {
            val agents = agents(token)
            if (agents.isEmpty()) {
                createAgent(token, "唐三果小智")
                val created = agents(token)
                if (created.isEmpty()) error("账号里还没有智能体，自动创建后仍未读到")
                val result = bindToAgent(token, created.first().first, created.first().second, code)
                runCatching { ensureAgentPrompt() }
                result
            } else {
                val result = bindToAgent(token, agents.first().first, agents.first().second, code)
                runCatching { ensureAgentPrompt() }
                result
            }
        }.getOrElse { BindResult(false, friendly(it.message ?: "绑定失败")) }
    }

    private fun agents(token: String): List<Pair<Int, String>> {
        val body = get("/agents?page=1&pageSize=24&summary=true", token)
        val data = body.optJSONArray("data") ?: JSONArray()
        val rows = ArrayList<Pair<Int, String>>()
        for (i in 0 until data.length()) {
            val item = data.optJSONObject(i) ?: continue
            val id = item.optInt("id", 0)
            if (id <= 0) continue
            rows += id to item.optString("name").ifBlank { item.optString("agent_name").ifBlank { "小智智能体" } }
        }
        return rows
    }

    private fun bindToAgent(token: String, agentId: Int, agentName: String, code: String): BindResult {
        val body = JSONObject().put("verificationCode", code).toString()
        val response = post("/agents/$agentId/devices", token, body)
        val ok = response.optBoolean("success", true)
        if (!ok) error(response.optString("message").ifBlank { "控制台没有接受这个激活码" })
        // 记住真正绑定成功的智能体，后续同步人设不要写到账号里的另一个智能体。
        boundAgentId = agentId
        return BindResult(true, "已绑定到「$agentName」", agentName)
    }

    /**
     * 把找剧助手的提示词和长期记忆同步到当前账号的第一个智能体。
     *
     * 这一步只改 character 和 memory_type，其余语音、模型、MCP 配置原样带回去，
     * 避免为了加提示词把用户已经调好的音色/模型重置。返回一句可展示的结果；
     * 失败不抛异常，绑定流程仍然成功，下次打开面板还会再试。
     */
    fun ensureAgentPrompt(): String {
        val token = token()
        if (token.isBlank()) return "还没登录小智账号"
        if (promptChecked) return "提示词已同步"
        val list = runCatching { agents(token) }.getOrNull().orEmpty()
        if (list.isEmpty()) return "账号里还没有智能体"
        val remembered = boundAgentId
        val id = list.firstOrNull { it.first == remembered }?.first ?: list.first().first
        val result = runCatching { syncPrompt(token, id) }
        if (result.isSuccess) promptChecked = true
        return result.getOrElse { "提示词同步失败：${it.message ?: "未知错误"}" }
    }

    private fun syncPrompt(token: String, agentId: Int): String {
        val detail = get("/agents/$agentId", token)
        val agent = detail.optJSONObject("data")?.optJSONObject("agent") ?: JSONObject()
        val current = agent.optString("character").trim()
        val currentMemory = agent.optString("memory_type").trim()
        val already =
            current.contains(XiaozhiPersona.VERSION) &&
                (currentMemory == "LONG_TERM" || currentMemory == "SHORT_TERM")
        if (already) return "提示词已是最新"

        val payload = configPayload(agent)
        payload.put("character", XiaozhiPersona.PROMPT)
        // 平台自带长期记忆：跨天也能记得用户口味和追剧进度，和 App 本机会话记忆互补。
        payload.put("memory_type", "LONG_TERM")
        val response = post("/agents/$agentId/config", token, payload.toString())
        if (!response.optBoolean("success", true)) {
            error(response.optString("message").ifBlank { "控制台拒绝保存提示词" })
        }
        return "提示词已同步"
    }

    /**
     * 只带控制台现有配置，避免 POST /config 把没传的字段恢复成默认值。
     * 字段名与 xiaozhi.me 控制台网页保存时使用的完全一致。
     */
    private fun configPayload(agent: JSONObject): JSONObject {
        val payload = JSONObject()
        listOf(
            "language",
            "tts_voice",
            "asr_speed",
            "tts_speech_speed",
            "tts_pitch",
            "llm_model",
            "teen_mode",
            "mcp_endpoints",
            "knowledge_base_ids",
        ).forEach { key ->
            val value = agent.opt(key)
            if (value != null && value != JSONObject.NULL) payload.put(key, value)
        }
        return payload
    }

    private fun createAgent(token: String, name: String) {
        val response = post("/agents", token, JSONObject().put("agent_name", name).toString())
        if (!response.optBoolean("success", true)) {
            error(response.optString("message").ifBlank { "创建智能体失败" })
        }
    }

    private fun get(path: String, token: String): JSONObject =
        execute(Request.Builder().url(BASE + path).header("Authorization", "Bearer $token").get().build())

    private fun post(path: String, token: String, body: String): JSONObject =
        execute(
            Request.Builder()
                .url(BASE + path)
                .header("Authorization", "Bearer $token")
                .post(body.toRequestBody(JSON))
                .build()
        )

    private fun execute(request: Request): JSONObject =
        http.newCall(request).execute().use { response ->
            val text = response.body?.string().orEmpty()
            val json = runCatching { JSONObject(text) }.getOrElse { JSONObject() }
            if (!response.isSuccessful) {
                error(json.optString("message").ifBlank { "HTTP ${response.code}" })
            }
            if (!json.optBoolean("success", true)) {
                error(json.optString("message").ifBlank { "请求未成功" })
            }
            json
        }

    private fun friendly(message: String): String {
        val expired = message.contains("unauthorized", true) || message.contains("401")
        if (expired) clear()
        return when {
            message.contains("verification", true) && message.contains("code", true) ->
                "激活码不正确或已过期，点“立即检测一次”拿新码再试"
            expired -> "登录已过期，请重新用手机号登录"
            else -> message
        }
    }

    companion object {
        private const val BASE = "https://xiaozhi.me/api"
        private val JSON = "application/json; charset=utf-8".toMediaType()
    }
}
