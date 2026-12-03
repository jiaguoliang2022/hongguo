// SPDX-License-Identifier: GPL-3.0-only
package com.hongguotv.core

import java.io.IOException
import java.util.concurrent.TimeUnit
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

/**
 * 远程签名兜底：本机签名连续空响应时，把同一条 URL/正文交给服务器上的
 * openhongguo-signer（unidbg + 官方 libmetasec_ml.so）生成 X-Khronos/X-Helios/X-Medusa。
 *
 * 只返回播放链路实际需要的三个头；服务不可用、超时、token 错、结构不符一律
 * 返回 null，由本地链路继续失败，不抛到 UI。
 */
internal object RemoteSigner {
    private const val ENDPOINT = "http://193.123.86.190:14888/signer/feature-hash"
    private const val TOKEN = "a204008012037a5f7193256d013d21e390f630f58a9c20b9cc861cb98b90a37e"
    private val json = "application/json; charset=utf-8".toMediaType()
    private val client = OkHttpClient.Builder()
        .connectTimeout(3, TimeUnit.SECONDS)
        .readTimeout(4, TimeUnit.SECONDS)
        .callTimeout(5, TimeUnit.SECONDS)
        .build()

    val enabled: Boolean get() = ENDPOINT.isNotBlank() && TOKEN.isNotBlank()

    fun sign(url: String, body: ByteArray?): MobileSignedRequest? {
        if (!enabled) return null
        return try {
            val payload = JSONObject().put("url", url)
            if (body != null && body.isNotEmpty()) payload.put("body_hex", hex(body))
            val request = Request.Builder()
                .url(ENDPOINT)
                .header("X-Signer-Token", TOKEN)
                .header("Content-Type", "application/json")
                .post(payload.toString().toRequestBody(json))
                .build()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return null
                val text = response.body?.string().orEmpty()
                val headers = JSONObject(text).optJSONObject("headers") ?: return null
                val signed = linkedMapOf<String, String>()
                for (key in listOf("X-Khronos", "X-Helios", "X-Medusa")) {
                    val value = headers.optString(key, "")
                    if (value.isNotBlank()) signed[key.lowercase()] = value
                }
                if (signed.size != 3) null else MobileSignedRequest(url, signed)
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun hex(bytes: ByteArray): String = buildString(bytes.size * 2) {
        for (byte in bytes) append("%02x".format(byte.toInt() and 0xff))
    }
}

/** 远程签名器适配成 MobilePlaybackSigner；失败抛 IOException，由调用方按空响应处理。 */
internal object RemotePlaybackSigner : MobilePlaybackSigner {
    override val currentAppProtocol: Boolean = true

    override fun sign(url: String, body: ByteArray, device: Map<String, String>): MobileSignedRequest =
        RemoteSigner.sign(url, body) ?: throw IOException("remote signer unavailable")
}
