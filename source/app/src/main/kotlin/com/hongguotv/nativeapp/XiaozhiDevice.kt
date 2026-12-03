// SPDX-License-Identifier: GPL-3.0-only
package com.hongguotv.nativeapp

import android.content.Context
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * 小智设备身份：每台设备一个 MAC，用它向 xiaozhi 官方 OTA 换取 6 位验证码。
 * 同时缓存 OTA 下发的 websocket 地址与 token，供 [XiaozhiAgent] 建立真实会话。
 */
class XiaozhiDevice(context: Context) {
    data class State(
        val deviceId: String,
        val code: String = "",
        val message: String = "",
        val bound: Boolean = false,
        val loading: Boolean = false,
        val error: String = "",
    )

    data class Endpoint(val url: String, val token: String)

    private val prefs = context.getSharedPreferences("xiaozhi_device", Context.MODE_PRIVATE)
    private val io = Executors.newSingleThreadExecutor { task -> Thread(task, "xiaozhi-ota") }
    private val http =
        OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .build()

    var state: State = stored()
        private set

    fun stored(): State {
        val mac = ensureMac()
        return State(
            deviceId = mac,
            code = prefs.getString("code", "").orEmpty(),
            message = prefs.getString("message", "").orEmpty(),
            bound = prefs.getBoolean("bound", false),
        )
    }

    /** OTA 下发的会话入口；没有缓存时返回 null，需要先 refresh。 */
    fun endpoint(): Endpoint? {
        val url = prefs.getString("ws_url", "").orEmpty()
        if (url.isBlank()) return null
        return Endpoint(url, prefs.getString("ws_token", "test-token").orEmpty().ifBlank { "test-token" })
    }

    fun clientId(): String =
        prefs.getString("uuid", null) ?: UUID.randomUUID().toString().also {
            prefs.edit().putString("uuid", it).apply()
        }

    /** 账号绑定接口成功后立刻落本地，避免 OTA 缓存还没更新时面板一直显示“未绑定”。 */
    fun markBound() {
        prefs.edit()
            .putBoolean("bound", true)
            .putLong("bound_at", System.currentTimeMillis())
            .putString("code", "")
            .putString("message", "已绑定到小智账号")
            .apply()
        state = stored()
    }

    /**
     * 控制台把智能体删掉、服务端明确说“设备未绑定”时用。
     *
     * 不换 MAC：只把本地“已绑定”标记清掉，保留服务端刚下发的 6 位码；
     * 用户点一次“自动绑定本机”就能重新绑回账号，不用重新登录。
     */
    fun markUnbound(code: String = "") {
        prefs.edit()
            .putBoolean("bound", false)
            .remove("bound_at")
            .putString("code", code)
            .putString("message", if (code.isBlank()) "原智能体已删除，请重新激活" else "原智能体已删除，请用新验证码重新激活")
            .apply()
        state = stored()
    }

    fun refresh(onDone: (State) -> Unit) {
        val mac = ensureMac()
        val clientId = clientId()
        val locallyBound = prefs.getBoolean("bound", false)
        val boundAt = prefs.getLong("bound_at", 0L)
        val justBound = boundAt > 0L && System.currentTimeMillis() - boundAt in 0..BOUND_GRACE_MS
        state = stored().copy(loading = true, error = "")
        io.execute {
            var ws: Endpoint? = null
            val next =
                runCatching { post(mac, clientId) }
                    .map { json ->
                        val activation = json.optJSONObject("activation")
                        val code = activation?.optString("code").orEmpty()
                        val message = activation?.optString("message").orEmpty()
                        json.optJSONObject("websocket")?.let { socket ->
                            val url = socket.optString("url").orEmpty()
                            if (url.isNotBlank()) {
                                ws = Endpoint(url, socket.optString("token").orEmpty())
                            }
                        }
                        // 有 activation 段就是明确未绑定；没有 activation 时才沿用本地绑定标记。
                        // 但账号接口刚返回成功后的几十秒内，OTA 可能仍带着旧 activation，
                        // 这段时间必须相信“刚绑成功”，否则绑定一完成又被刷回未绑定。
                        val bound =
                            when {
                                activation != null && !justBound -> false
                                else -> locallyBound || justBound
                            }
                        State(mac, code, message, bound = bound, loading = false)
                    }
                    .getOrElse {
                        State(
                            mac,
                            prefs.getString("code", "").orEmpty(),
                            prefs.getString("message", "").orEmpty(),
                            bound = locallyBound,
                            loading = false,
                            error = it.message ?: "读取设备码失败",
                        )
                    }
            state = next
            prefs.edit()
                .putString("code", next.code)
                .putString("message", next.message)
                .putBoolean("bound", next.bound)
                .apply {
                    ws?.let {
                        putString("ws_url", it.url)
                        putString("ws_token", it.token)
                    }
                }
                .apply()
            onDone(next)
        }
    }

    /** 删除当前设备身份并重新生成一套 MAC / 验证码；旧绑定随之作废。 */
    fun reset(onDone: (State) -> Unit) {
        val mac = randomMac()
        prefs.edit()
            .putString("mac", mac)
            .putString("uuid", UUID.randomUUID().toString())
            .remove("code")
            .remove("message")
            .remove("bound_at")
            .putBoolean("bound", false)
            .apply()
        state = State(mac)
        refresh(onDone)
    }

    private fun ensureMac(): String {
        prefs.getString("mac", null)?.let { return it }
        val mac = randomMac()
        prefs.edit().putString("mac", mac).putString("uuid", UUID.randomUUID().toString()).apply()
        return mac
    }

    private fun post(mac: String, clientId: String): JSONObject {
        val body =
            JSONObject()
                .put("version", 2)
                .put("uuid", clientId)
                .put("chip_model_name", "esp32s3")
                .put(
                    "application",
                    JSONObject().put("name", "xiaozhi").put("version", "1.7.0").put("id", ""),
                )
                .put(
                    "board",
                    JSONObject().put("type", "bread-compact-wifi").put("name", "唐三果").put("mac", mac),
                )
                .put("flash", JSONObject().put("size", 8 * 1024 * 1024).put("speed", 40_000_000).put("mode", "dio"))
                .put("partition_table", JSONArray())
                .toString()
        val request =
            Request.Builder()
                .url("https://api.tenclass.net/xiaozhi/ota/")
                .header("Device-Id", mac)
                .header("Client-Id", clientId)
                .header("User-Agent", "xiaozhi-esp32/1.7.0")
                .post(body.toRequestBody("application/json".toMediaType()))
                .build()
        return http.newCall(request).execute().use { response ->
            val text = response.body?.string().orEmpty()
            if (!response.isSuccessful) error("HTTP ${response.code}")
            JSONObject(text)
        }
    }

    companion object {
        /** 绑定接口刚成功后的保护期，避免 OTA 旧 activation 把“已绑定”刷回去。 */
        private const val BOUND_GRACE_MS = 45_000L

        /** 本地管理位地址（首字节 0x02），不会与真实路由器 MAC 冲突。 */
        fun randomMac(): String {
            val bytes = ByteArray(6) { (0..255).random().toByte() }
            bytes[0] = ((bytes[0].toInt() and 0xFC) or 0x02).toByte()
            return bytes.joinToString(":") { "%02x".format(it) }
        }
    }
}
