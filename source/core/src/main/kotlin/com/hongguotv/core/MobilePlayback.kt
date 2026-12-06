// SPDX-License-Identifier: GPL-3.0-only
package com.hongguotv.core

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPOutputStream
import okhttp3.CookieJar
import okhttp3.Dispatcher
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

/** Signing returns the final URL because v5 selects its digest branch through the request ticket. */
internal data class MobileSignedRequest(val url: String, val headers: Map<String, String>)

internal fun interface MobilePlaybackSigner {
    fun sign(url: String, body: ByteArray, device: Map<String, String>): MobileSignedRequest
    val currentAppProtocol: Boolean get() = false
}

internal object MobilePlayback {
    private const val PRIMARY_MODEL_HOST = "api5-normal-sinfonlinea.fqnovel.com"
    /** 仅探针/排障用：强制 device_level，默认按正式链路（4）。 */
    @Volatile var deviceLevelOverride: Int? = null
    /** 仅探针用：显式请求 definition / codec_type。 */
    @Volatile var definitionOverride: Int? = null
    @Volatile var codecTypeOverride: Int? = null
    private val v5Signer = Signer(mobileV5 = true)
    val signer = object : MobilePlaybackSigner {
        override val currentAppProtocol = true
        override fun sign(url: String, body: ByteArray, device: Map<String, String>): MobileSignedRequest {
            val parsed = url.toHttpUrl()
            val values = parsed.queryParameterNames.associateWith { parsed.queryParameter(it)!! }
            val now = values.getValue("_rticket").toLong()
            val request = v5Signer.signPlayback(parsed.newBuilder().query(null).build().toString(), values, body, now)
            return MobileSignedRequest(request.url, request.headers)
        }
    }

    private fun query(device: Map<String, String>, currentApp: Boolean = false): Map<String, String> =
        if (currentApp) {
            val wire = PlaybackWire.current()
            linkedMapOf(
                "aid" to "8662", "app_name" to "novelread",
                "version_code" to wire.versionCode,
                "version_name" to wire.versionName,
                "update_version_code" to wire.versionCode,
                "manifest_version_code" to wire.versionCode,
                "os" to "android", "ssmix" to "a",
                "channel" to wire.channel,
                "device_platform" to "android",
                "device_type" to wire.deviceType,
                "device_brand" to wire.deviceBrand,
                "os_version" to wire.osVersion,
                "os_api" to wire.osApi,
                "ac" to "wifi", "language" to "zh", "host_abi" to "arm64-v8a",
                "iid" to device.getValue("iid"),
                "cdid" to device.getValue("cdid"),
                "device_id" to device.getValue("device_id"),
            )
        } else
        linkedMapOf("aid" to "8662", "app_name" to "novelread",
            "version_code" to "74332", "version_name" to "7.4.3.32",
            "channel" to "vivo_8662_64", "device_platform" to "android",
            "device_type" to "PGT-AN10", "os_version" to "12", "update_version_code" to "74332",
            "iid" to device.getValue("iid"), "cdid" to device.getValue("cdid"),
            "device_id" to device.getValue("device_id"))

    /** The player GET also requires v5, including MD5(empty) rather than a zero body digest.
     * Wire profile verified against hongguo-drama 92df757 and hongguo-tv 9e7386f.
     */
    fun videoTabRequest(id: String, device: Map<String, String>, host: String, now: Long,
                        signing: MobilePlaybackSigner = signer): Request.Builder =
        videoTabRequest(id, device, host, PlaybackRouteConfig.VIDEO_TAB_PATH, now, signing)

    fun videoTabRequest(
        id: String,
        device: Map<String, String>,
        host: String,
        path: String,
        now: Long,
        signing: MobilePlaybackSigner = signer,
    ): Request.Builder {
        require(id.matches(Regex("[0-9]{1,30}")))
        RequestScope.ensureActive()
        val values = query(device, signing.currentAppProtocol) + linkedMapOf(
            "video_id" to id, "video_id_type" to "0", "device_level" to "1",
            "need_all_video_definition" to "1", "need_mp4_align" to "0", "use_os_player" to "0",
            "video_platform" to "1024", "source" to "0", "from_video_id" to "", "_rticket" to now.toString(),
        )
        val url = "https://$host${if (path.startsWith("/")) path else "/$path"}"
            .toHttpUrl().newBuilder().apply { values.forEach { (k, v) -> addQueryParameter(k, v) } }.build()
        val signed = signing.sign(url.toString(), ByteArray(0), device)
        RequestScope.ensureActive()
        return Request.Builder().url(signed.url).get()
            .header("User-Agent", "com.phoenix.read/73732 (Linux; U; Android 16; zh_CN; 25053RT47C; Build/BP2A.250605.031.A3; Cronet/TTNetVersion:04657795 2026-01-23 QuicVersion:c67e9834 2025-09-08)")
            .header("Accept", "application/json; charset=utf-8")
            .header("Accept-Language", "zh-CN,zh;q=0.9")
            .apply {
                signed.headers.forEach { (k, v) -> header(k, v) }
                // Empty bytes are signing input only: the GET has no body or POST headers.
                removeHeader("x-ss-stub")
                removeHeader("Content-Type")
                removeHeader("Content-Encoding")
            }
    }

    fun ladder(
        id: String,
        device: Map<String, String>,
        http: OkHttpClient,
        signer: MobilePlaybackSigner,
        now: Long,
        host: String? = null,
        allowHd: Boolean = true,
    ): StreamLadder {
        require(id.matches(Regex("[0-9]{1,30}")))
        RequestScope.ensureActive()
        val origin = host ?: PRIMARY_MODEL_HOST
        if (!signer.currentAppProtocol) return legacyLadder(id, device, http, signer, now, origin)
        return currentAppLadder(id, device, http, signer, allowHd)
    }

    /**
     * VVC（bytevc2）锁定集的兜底：单集模型里的 video_list 全是本机解不了的编码时，
     * 换到模型自带的 fallback_api，用 codec_type 重新协商一套可解档（1=bytevc1/HEVC、3=更低档）。
     * HGTV 1.4.1.4 在同样的盒子上能播，差的就是这一步：它先按 codec_type 谈，而不是拿着
     * 字节vc2 的清单硬解。
     */
    fun compatibleLadder(
        id: String,
        device: Map<String, String>,
        http: OkHttpClient,
        signer: MobilePlaybackSigner,
        now: Long,
    ): StreamLadder {
        require(id.matches(Regex("[0-9]{1,30}")))
        RequestScope.ensureActive()
        val transport = http.newBuilder()
            .cookieJar(CookieJar.NO_COOKIES)
            .dispatcher(Dispatcher().apply { maxRequests = 4; maxRequestsPerHost = 4 })
            .build()
        var failure: Exception? = null
        for (host in currentModelHosts.take(3)) {
            RequestScope.ensureActive()
            val text = try {
                val request = singleModelRequest(id, device, host, now, signer)
                fetchModelText(transport.newCall(request.build()))
            } catch (problem: Exception) {
                failure = problem
                ""
            }
            if (text.isBlank()) continue
            try {
                val root = JSONObject(text)
                PlaybackModels.checkStatus(root)
                val data = root.optJSONObject("data") ?: continue
                val entries = data.optJSONObject("1004") ?: data
                val model = PlaybackModels.objectValue(entries.optJSONObject(id)?.opt("video_model"))
                    ?: PlaybackModels.objectValue(data.opt("video_model"))
                    ?: PlaybackModels.objectValue(data.optJSONObject("1004")?.optJSONObject(id)?.opt("video_model"))
                    ?: continue
                return compatibleLadder(model, transport)
            } catch (problem: IOException) {
                failure = problem
            }
        }
        throw (failure as? PlaybackSourceException)
            ?: PlaybackSourceException(PlaybackSourceException.Reason.NO_PLAYABLE_SOURCE)
    }

    /** 2026-11-10 起站方关闭了 multi_video_model 这一族，旧客户端统一回 200 + 0 字节。 */
    private fun legacyLadder(
        id: String,
        device: Map<String, String>,
        http: OkHttpClient,
        signer: MobilePlaybackSigner,
        now: Long,
        origin: String,
    ): StreamLadder {
        val query = query(device, false) + ("_rticket" to now.toString())
        val url = "https://$origin/novel/player/multi_video_model/player/v1"
            .toHttpUrl().newBuilder().apply { query.forEach { (k, v) -> addQueryParameter(k, v) } }.build()
        val payload = JSONObject("""{"biz_param":{"detail_page_version":0,"device_level":1,"disable_digg_stat":false,"disable_video_relate_book":false,"need_all_video_definition":true,"need_mp4_align":false,"use_os_player":false,"use_server_dns":false,"video_platform":1024},"mixed_video_id_map":{"1004":["$id"]},"dr_scene":"player"}""")
        val bytes = gzip(payload)
        val request = Request.Builder().url(url)
            .header("User-Agent", "com.phoenix.read/73932 (Linux; U; Android 12; zh_CN_#Hans; PGT-AN10; Build/V417IR;tt-ok/3.12.13.20)")
            .header("Accept", "application/json").header("Content-Encoding", "gzip")
            .header("x-ss-stub", MessageDigest.getInstance("MD5").digest(bytes).joinToString("") { "%02X".format(it) })
        val signed = signer.sign(url.toString(), bytes, device)
        request.url(signed.url)
        signed.headers.forEach { (k, v) -> request.header(k, v) }
        device["cookie"]?.takeIf { it.isNotBlank() }?.let { request.header("Cookie", it) }
        RequestScope.ensureActive()
        request.post(bytes.toRequestBody("application/json; charset=utf-8".toMediaType()))
        val transport = http.newBuilder().cookieJar(CookieJar.NO_COOKIES).build()
        return RequestScope.execute(transport.newCall(request.build())) { response ->
            if (!response.isSuccessful) throw PlaybackSourceException(PlaybackSourceException.Reason.HTTP_REJECTED, response.code)
            val text = readModelBody(response) ?: throw EmptyPlaybackResponseException("stage=mobile-model")
            val root = JSONObject(text)
            PlaybackModels.checkStatus(root)
            val data = root.optJSONObject("data")
                ?: throw PlaybackSourceException(PlaybackSourceException.Reason.INVALID_RESPONSE)
            val entries = data.optJSONObject("1004") ?: data
            val model = PlaybackModels.objectValue(entries.optJSONObject(id)?.opt("video_model"))
                ?: throw PlaybackSourceException(PlaybackSourceException.Reason.NO_PLAYABLE_SOURCE)
            val rows = PlaybackModels.renditions(model)
            if (rows.isEmpty()) throw PlaybackSourceException(PlaybackSourceException.Reason.NO_PLAYABLE_SOURCE)
            StreamLadder(rows)
        }
    }

    private val currentModelHosts = listOf(
        "reading.snssdk.com",
        "api5-normal-sinfonlinea.fqnovel.com",
        "api5-normal-sinfonlineb.fqnovel.com",
        "api5-normal-hl.fqnovel.com",
        "api5-normal-lf.fqnovel.com",
    )

    /**
     * 2026-12-03 现行客户端协议：POST /novel/player/video_model/v1/，单集扁平
     * gzip JSON（74732 / 7.4.7.32），v5 签名同时覆盖 query 与正文。旧的
     * video_tab GET 在部分新注册匿名身份上只回 200/0B，作为兼容路径保留。
     */
    private fun currentAppLadder(
        id: String,
        device: Map<String, String>,
        http: OkHttpClient,
        signer: MobilePlaybackSigner,
        allowHd: Boolean = true,
    ): StreamLadder {
        val transport = http.newBuilder()
            .cookieJar(CookieJar.NO_COOKIES)
            .dispatcher(Dispatcher().apply { maxRequests = 5; maxRequestsPerHost = 5 })
            .build()
        val owner = RequestScope.owner()
        val tasks = currentModelHosts.mapIndexed { index, host ->
            transport.dispatcher.executorService.submit(Callable {
                val reuseIdentity = index % 2 == 0
                val attempt = if (reuseIdentity) device else freshDevice(device)
                try {
                    RequestScope.ensureActive()
                    val request = singleModelRequest(id, attempt, host, System.currentTimeMillis(), signer)
                    val call = transport.newCall(request.build())
                    if (owner == null) fetchModelText(call) else owner.run { fetchModelText(call) }
                } catch (_: Exception) {
                    ""
                }
            })
        }
        val deadline = System.currentTimeMillis() + 4_500L
        var failure: Exception? = null
        for (task in tasks) {
            val remain = deadline - System.currentTimeMillis()
            val text = try {
                if (remain <= 0) "" else task.get(remain, TimeUnit.MILLISECONDS)
            } catch (_: Exception) {
                task.cancel(true)
                ""
            }
            if (text.isBlank()) continue
            try {
                return parseCurrentModel(text, id, transport, allowHd)
            } catch (error: Exception) {
                failure = error
            }
        }
        // 本地签名连续空响应后，同一条单集 POST 改走服务器 openhongguo-signer。
        // 正常播放不会走这里；远程不可用时仍保留原来的空响应异常。
        val remoteText = remoteModelText(id, device, transport, owner)
        if (remoteText.isNotBlank()) {
            try {
                return parseCurrentModel(remoteText, id, transport, allowHd)
            } catch (error: Exception) {
                failure?.addSuppressed(error)
            }
        }
        throw failure ?: EmptyPlaybackResponseException("stage=mobile-model")
    }

    /** 只给空响应兜底：两个域名并行，总预算 3 秒，避免把正常首帧拖慢。 */
    private fun remoteModelText(
        id: String,
        device: Map<String, String>,
        transport: OkHttpClient,
        owner: RequestScope?,
    ): String {
        if (!RemoteSigner.enabled) return ""
        val tasks = currentModelHosts.take(2).mapIndexed { index, host ->
            transport.dispatcher.executorService.submit(Callable {
                val attempt = if (index == 0) device else freshDevice(device)
                try {
                    RequestScope.ensureActive()
                    val request = singleModelRequest(
                        id, attempt, host, System.currentTimeMillis(), RemotePlaybackSigner,
                    )
                    val call = transport.newCall(request.build())
                    if (owner == null) fetchModelText(call) else owner.run { fetchModelText(call) }
                } catch (_: Exception) {
                    ""
                }
            })
        }
        val deadline = System.currentTimeMillis() + 3_000L
        for (task in tasks) {
            val remain = deadline - System.currentTimeMillis()
            val text = try {
                if (remain <= 0) "" else task.get(remain, TimeUnit.MILLISECONDS)
            } catch (_: Exception) {
                task.cancel(true)
                ""
            }
            if (text.isNotBlank()) return text
        }
        return ""
    }

    /** POST 单集模型：签名输入是 gzip 正文，不是空字节。 */
    private fun singleModelRequest(
        id: String,
        device: Map<String, String>,
        host: String,
        now: Long,
        signing: MobilePlaybackSigner,
    ): Request.Builder {
        require(id.matches(Regex("[0-9]{1,30}")))
        RequestScope.ensureActive()
        val level = deviceLevelOverride ?: 4
        val values = query(device, true) + linkedMapOf(
            "video_id" to id, "video_id_type" to "0", "device_level" to level.toString(),
            "need_all_video_definition" to "1", "need_mp4_align" to "0", "use_os_player" to "0",
            "video_platform" to "1024", "source" to "4", "from_video_id" to "",
            "_rticket" to now.toString(),
        )
        val url = "https://$host${PlaybackRouteConfig.SINGLE_MODEL_PATH}"
            .toHttpUrl().newBuilder().apply {
                values.forEach { (k, v) -> addQueryParameter(k, v) }
                definitionOverride?.let { addQueryParameter("definition", it.toString()) }
                codecTypeOverride?.let { addQueryParameter("codec_type", it.toString()) }
            }.build()
        val payload = JSONObject()
            .put("video_id", id).put("video_id_type", 0).put("device_level", level)
            .put("need_all_video_definition", true).put("need_mp4_align", false)
            .put("use_os_player", false).put("video_platform", 1024)
            .put("source", 4).put("from_video_id", "")
        val bytes = gzip(payload)
        val request = Request.Builder().url(url)
            .header("User-Agent", "com.phoenix.read/73932 (Linux; U; Android 16; zh_CN; 25053RT47C; Build/BP2A.250605.031.A3; Cronet/TTNetVersion:04657795 2026-01-23 QuicVersion:c67e9834 2025-09-08)")
            .header("Accept", "application/json")
            .header("Content-Encoding", "gzip")
            .header("x-ss-stub", MessageDigest.getInstance("MD5").digest(bytes).joinToString("") { "%02X".format(it) })
        val signed = signing.sign(url.toString(), bytes, device)
        request.url(signed.url)
        signed.headers.forEach { (k, v) -> request.header(k, v) }
        request.post(bytes.toRequestBody("application/json; charset=utf-8".toMediaType()))
        return request
    }

    /** 排障用：原样取回单集模型文本，供探针统计每个档位为什么被丢弃。 */
    internal fun debugModelText(
        id: String,
        device: Map<String, String>,
        http: OkHttpClient,
        now: () -> Long,
    ): String {
        val request = singleModelRequest(id, device, PRIMARY_MODEL_HOST, now(), signer)
        return http.newCall(request.build()).execute().use { response ->
            if (!response.isSuccessful) "HTTP ${response.code}" else response.body?.string().orEmpty()
        }
    }

    private fun fetchModelText(call: okhttp3.Call): String =
        RequestScope.execute(call) { response ->
            if (!response.isSuccessful) "" else readModelBody(response).orEmpty()
        }

    private fun readModelBody(response: okhttp3.Response): String? {
        val body = response.body ?: return null
        val limit = 2 * 1024 * 1024L
        if (body.contentLength() > limit) throw IOException("播放信息过大")
        val source = body.source()
        source.request(limit + 1)
        if (source.buffer.size > limit) throw IOException("播放信息过大")
        return source.readUtf8().takeIf { it.isNotBlank() }
    }

    private fun parseCurrentModel(text: String, id: String, transport: OkHttpClient, allowHd: Boolean = true): StreamLadder {
        val root = try { JSONObject(text) } catch (_: Exception) {
            throw PlaybackSourceException(PlaybackSourceException.Reason.INVALID_RESPONSE)
        }
        PlaybackModels.checkStatus(root)
        val data = root.optJSONObject("data")
            ?: throw PlaybackSourceException(PlaybackSourceException.Reason.INVALID_RESPONSE)
        // 单集接口把模型放在 data.video_model_data[id].video_model；旧批量结构是
        // data["1004"][id] 或 data.video_model，三种都兼容。
        val box = data.optJSONObject("video_model_data") ?: data
        val model = PlaybackModels.objectValue(box.optJSONObject(id)?.opt("video_model"))
            ?: PlaybackModels.objectValue(data.opt("video_model"))
            ?: PlaybackModels.objectValue(data.optJSONObject("1004")?.optJSONObject(id)?.opt("video_model"))
            ?: throw PlaybackSourceException(PlaybackSourceException.Reason.NO_PLAYABLE_SOURCE)
        val rows = PlaybackModels.renditions(model)
        if (rows.isEmpty()) return compatibleLadder(model, transport)
        // 单集模型默认只按 device_level 下发 720P；同一集在 fallback_api 里显式要
        // definition=4 就能拿到 1920×1080（官方/FongMi 同机同源都是这个 1080）。
        val top = rows.maxOf { it.quality }
        if (!allowHd || top >= 1080) return StreamLadder(rows)
        val attempt = hdFallbackRows(model, transport, top)
        val hd = attempt.rows
        return StreamLadder(
            if (hd.isEmpty()) rows else (hd + rows).distinctBy { it.quality },
            hdNote = if (hd.isEmpty()) (if (attempt.failed) "FETCH_FAILED" else "SOURCE_MAX") else null,
        )
    }

    private fun freshDevice(device: Map<String, String>): MutableMap<String, String> {
        fun identity(): String = buildString {
            append((1..9).random())
            repeat(15) { append((0..9).random()) }
        }
        return device.toMutableMap().apply {
            remove("cookie")
            remove("device_token")
            put("iid", identity())
            put("device_id", identity())
            put("cdid", UUID.randomUUID().toString())
        }
    }

    private fun gzip(payload: JSONObject): ByteArray {
        val output = ByteArrayOutputStream()
        GZIPOutputStream(output).use { it.write(payload.toString().toByteArray(Charsets.UTF_8)) }
        return output.toByteArray()
    }

    /** App-provided VOD codec negotiation; no website or account headers. */
    private fun compatibleLadder(model: JSONObject, transport: OkHttpClient): StreamLadder {
        val rows = fetchFallbackRows(model, transport, listOf("1" to "4", "3" to "4", "1" to "7", "1" to "3", "3" to "3"))
        if (rows.isEmpty()) throw PlaybackSourceException(PlaybackSourceException.Reason.NO_PLAYABLE_SOURCE)
        return StreamLadder(rows)
    }

    /** 已取到的高清档缓存：同一集 30 分钟内不重复打 fallback_api。 */
    private val hdFallbackCache = java.util.concurrent.ConcurrentHashMap<String, Pair<Long, List<Rendition>>>()

    private class HdAttempt(val rows: List<Rendition>, val failed: Boolean)

    private fun hdFallbackRows(model: JSONObject, transport: OkHttpClient, current: Int): HdAttempt {
        if (current >= 1080) return HdAttempt(emptyList(), false)
        val key = model.optString("video_id").ifEmpty { return HdAttempt(emptyList(), false) }
        val now = System.currentTimeMillis()
        // 只缓存“成功拿到更高档”，失败不缓存：电视网络抖一下不该让整集锁死 720。
        hdFallbackCache[key]?.let { (at, rows) -> if (now - at < 30 * 60_000L && rows.isNotEmpty()) return HdAttempt(rows, false) }
        var failed = false
        val rows = runCatching {
            fetchFallbackRows(model, transport, listOf("1" to "4", "3" to "4", "1" to "7"))
        }.getOrElse {
            failed = true
            emptyList()
        }.filter { it.quality > current }
        if (rows.isNotEmpty()) {
            if (hdFallbackCache.size > 300) hdFallbackCache.clear()
            hdFallbackCache[key] = now to rows
        }
        return HdAttempt(rows, failed)
    }

    /**
     * fallback_api 是模型自带的直取接口，auth 只签名 stream_type/force_fids，
     * definition/codec_type 可以自由协商：definition=4 + codec_type=1 => 1080P H.265。
     */
    private fun fetchFallbackRows(
        model: JSONObject,
        transport: OkHttpClient,
        attempts: List<Pair<String, String>>,
    ): List<Rendition> {
        val endpoint = PlaybackModels.fallback(model) ?: return emptyList()
        // 电视端网络慢，3 秒会把高清这一枪打死，留 6 秒。
        val client = transport.newBuilder().callTimeout(6, TimeUnit.SECONDS).build()
        for ((codec, definition) in attempts) {
            RequestScope.ensureActive()
            val url = endpoint.toHttpUrl().newBuilder()
                .setQueryParameter("codec_type", codec)
                .setQueryParameter("definition", definition)
                .build()
            val request = Request.Builder().url(url).header("Accept", "application/json").get().build()
            val rows = runCatching {
                RequestScope.execute(client.newCall(request)) { response ->
                    if (!response.isSuccessful) emptyList() else {
                        val source = response.body?.source()
                        if (source == null) emptyList() else {
                            source.request(2 * 1024 * 1024L + 1)
                            if (source.buffer.size > 2 * 1024 * 1024L) emptyList() else {
                                val root = try { JSONObject(source.readUtf8()) } catch (_: Exception) { null }
                                val data = root?.optJSONObject("video_info")?.optJSONObject("data")
                                if (data == null) emptyList() else PlaybackModels.renditions(data)
                            }
                        }
                    }
                }
            }.getOrDefault(emptyList())
            if (rows.isNotEmpty()) return rows
        }
        return emptyList()
    }
}
