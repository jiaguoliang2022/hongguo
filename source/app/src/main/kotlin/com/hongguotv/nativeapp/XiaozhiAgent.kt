// SPDX-License-Identifier: GPL-3.0-only
package com.hongguotv.nativeapp

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.hongguotv.core.Series
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * 小智智能体真会话：按 xiaozhi 官方 WebSocket 协议连上绑定设备所属智能体，
 * 并把本机剧库注册成 MCP 工具（search / recommend / trending / play），
 * 这样智能体不是“凭印象聊天”，而是能真的调用剧库返回卡片。
 *
 * 协议来源：78/xiaozhi-esp32 的 main/protocols/protocol.cc 与 main/mcp_server.cc。
 */
class XiaozhiAgent(
    context: Context,
    private val device: XiaozhiDevice,
    private val toolHost: ToolHost,
    private val listener: Listener,
) {
    data class ToolResult(
        val text: String,
        val series: List<Series> = emptyList(),
        val label: String = "",
        val openTitle: String = "",
        /** 播放器动作，由 MainActivity 在主线程执行：play/pause/next/previous/repeat/episode:N。 */
        val action: String = "",
    )

    interface ToolHost {
        /** 在后台线程执行；返回给智能体的话术与要展示的卡片。 */
        fun call(name: String, args: JSONObject): ToolResult
    }

    interface Listener {
        fun onStatus(text: String, connected: Boolean, error: Boolean)
        fun onTranscript(text: String)
        fun onAssistant(text: String, done: Boolean)
        fun onSpeaking(speaking: Boolean)
        fun onServerAudio(active: Boolean)
        fun onCards(rows: List<Series>, label: String)
        fun onOpen(title: String)
        /** 智能体要求控制播放器；action 已归一化为 play/pause/next/previous/repeat/episode:N。 */
        fun onPlayerAction(action: String) {}
    }

    private val main = Handler(Looper.getMainLooper())
    private val tools = Executors.newSingleThreadExecutor { r -> Thread(r, "xiaozhi-tools") }
    private var socket: WebSocket? = null
    private var client: OkHttpClient? = null
    private var sessionId = ""
    private var ready = false
    private var connecting = false
    private val pending = mutableListOf<String>()
    private var closed = false
    private var assistantOpen = false
    private var speaking = false
    private var audioStarted = false
    private var serverAudioAnnounced = false
    private var endpointCache: XiaozhiDevice.Endpoint? = null
    private var retryRound = 0
    private var reconnectPending = false
    private val audio = XiaozhiAudio()

    val isReady: Boolean
        get() = ready && !reconnectPending

    private val toolDefs: List<JSONObject>
        get() =
            listOf(
                tool(
                    "self.drama.search",
                    "在唐三果片库搜索短剧。用户说出题材、关键词、剧名时调用，返回可直接点击播放的短剧卡片。",
                    JSONObject()
                        .put("type", "object")
                        .put(
                            "properties",
                            JSONObject().put(
                                "keyword",
                                JSONObject().put("type", "string")
                                    .put("description", "剧名或题材关键词，例如 玄幻、逆袭、复仇"),
                            ),
                        )
                        .put("required", JSONArray().put("keyword")),
                ),
                tool(
                    "self.drama.recommend",
                    "根据用户在本机的观看记录、收藏和红果账号画像推荐短剧，返回可点击的卡片。用户说“猜我喜欢”“推荐几部”时调用。",
                    JSONObject().put("type", "object").put("properties", JSONObject()),
                ),
                tool(
                    "self.drama.trending",
                    "读取唐三果当前热播榜，返回排名靠前的短剧卡片。用户问最近什么火、热门榜时调用。",
                    JSONObject().put("type", "object").put("properties", JSONObject()),
                ),
                tool(
                    "self.drama.play",
                    "在唐三果直接打开并播放短剧。用户说“播放某某剧”时 title 传剧名；用户只说“播放”“播放吧”“继续看”时 title 留空，直接续播上次观看，不要反问剧名。",
                    JSONObject()
                        .put("type", "object")
                        .put(
                            "properties",
                            JSONObject().put(
                                "title",
                                JSONObject().put("type", "string").put("description", "要播放的短剧剧名；只说“播放”时留空"),
                            ),
                        ),
                ),
                tool(
                    "self.player.control",
                    "直接控制唐三果播放器。用户说“播放/继续播/暂停/下一集/上一集/重播/第N集”时调用，不要再问确认。action 取 play、pause、resume、next、previous、repeat、episode；episode 仅 action=episode 时传集数（从 1 开始）。",
                    JSONObject()
                        .put("type", "object")
                        .put(
                            "properties",
                            JSONObject()
                                .put(
                                    "action",
                                    JSONObject()
                                        .put("type", "string")
                                        .put(
                                            "enum",
                                            JSONArray()
                                                .put("play").put("pause").put("resume")
                                                .put("next").put("previous").put("repeat").put("episode"),
                                        ),
                                )
                                .put(
                                    "episode",
                                    JSONObject().put("type", "integer").put("description", "要播放的集数，从 1 开始"),
                                ),
                        )
                        .put("required", JSONArray().put("action")),
                ),
                tool(
                    "self.drama.continue_watching",
                    "读取用户的观看进度，列出上次没看完的短剧。用户说“继续观看”“上次没看完”“看到第几集”时调用。",
                    JSONObject().put("type", "object").put("properties", JSONObject()),
                ),
                tool(
                    "self.drama.reservations",
                    "读取用户在红果预约的新剧（我的追剧）。用户说“我的追剧”“我的预约”“预约了哪些新剧”时调用。",
                    JSONObject().put("type", "object").put("properties", JSONObject()),
                ),
            )

    private fun tool(name: String, description: String, schema: JSONObject) =
        JSONObject().put("name", name).put("description", description).put("inputSchema", schema)

    /** 官方文本通道只接受 16 字以内的短句，超出会被服务端判为非法 detect。 */
    fun compact(text: String): String {
        val clean = text.trim()
        if (clean.isEmpty()) return clean

        // 先把“不要霸总/不看虐恋”这类否定条件去掉，保留用户真正想要的正向条件。
        val positive =
            clean
                .replace(Regex("不要[^，。；、,;]*"), "")
                .replace(Regex("不看[^，。；、,;]*"), "")
                .replace(Regex("别[^，。；、,;]*"), "")
                .trim()

        // 去掉口头填充词，留下能直接搜索的关键短语。
        val keyword =
            positive
                .replace(
                    Regex(
                        "推荐|帮我|帮忙|给我|找|搜索|搜|想看|看看|一部|几部|短剧|电视剧|剧|的|了|吧|吗|呢|啊|。|，|、|！|？|\\s",
                    ),
                    "",
                )
                .trim()

        val negative =
            Regex("(不要|不看|别)[^，。；、,;]*").find(clean)?.value
                ?.replace(Regex("短剧|电视剧|剧|的|了|吧|吗|呢|啊|。|，|、|！|？|\\s"), "")
                ?.trim()
                .orEmpty()
        val constraints =
            listOf(
                "甜宠", "虐恋", "先婚后爱", "追妻", "双男主", "双女主", "女主搞事业",
                "大女主", "无CP", "爽剧", "萌宝", "闪婚", "离婚", "复仇", "逆袭",
                "重生", "穿越", "古装", "悬疑", "玄幻", "都市", "爱情", "年代", "宫斗", "修仙",
            )
        val hasConstraint = constraints.any { clean.contains(it) } || negative.isNotEmpty()
        val wireKeyword = keyword.trim('、', '，', ',', '；', ';', '：', ':')

        // 短句里只要带了具体题材，就别原样发“推荐”，把题材送出去让模型按题材搜。
        if (clean.length <= 16) {
            if (hasConstraint &&
                (clean.contains("推荐") || clean.contains("猜我喜欢") || clean.contains("类似"))
            ) {
                return (wireKeyword.ifEmpty { negative }).ifEmpty { clean }.take(16)
            }
            return clean
        }

        if (wireKeyword.isNotEmpty() && wireKeyword != "猜我喜欢" && wireKeyword != "热门榜单") {
            return wireKeyword.take(16)
        }

        // 只有否定条件、没有正向条件时，至少把否定条件送出去，别退回“猜我喜欢”。
        if (negative.isNotEmpty()) return negative.take(16)

        val genres =
            listOf(
                "玄幻", "逆袭", "复仇", "穿越", "古装", "都市", "爱情", "悬疑",
                "重生", "系统", "战神", "总裁", "萌宝", "年代", "宫斗", "修仙",
            )
        val found = genres.filter { clean.contains(it) }
        val short = when {
            clean.contains("预约") || clean.contains("追剧") -> "我的预约"
            clean.contains("热门") || clean.contains("榜单") || clean.contains("热播") ->
                "热门榜单"
            clean.contains("继续") || clean.contains("没看完") || clean.contains("上次") ->
                "继续观看"
            clean.contains("猜我喜欢") || clean.contains("喜欢") || clean.contains("推荐") ||
                clean.contains("类似") ->
                if (found.isEmpty()) "猜我喜欢" else "推荐" + found.take(2).joinToString("")
            clean.contains("搜索") || clean.contains("找") || clean.contains("想看") ->
                if (found.isEmpty()) "搜索短剧" else "搜索" + found.take(2).joinToString("")
            else -> clean
        }
        return short.take(16)
    }

    fun connect() {
        closed = false
        listener.onStatus("正在连接 xiaozhi 智能体…", false, false)
        val cached = device.endpoint()
        if (cached != null) {
            open(cached)
            return
        }
        device.refresh {
            val endpoint = device.endpoint()
            if (endpoint == null) {
                main.post { listener.onStatus("拿不到会话地址，请先在设置里刷新设备码", false, true) }
            } else {
                open(endpoint)
            }
        }
    }

    /** 用户点状态栏或绑定完成后手动重连，重置退避并重新 OTA。 */
    fun reconnectNow(force: Boolean = false) {
        if (closed) return
        // 绑定完成后旧连接可能还停在 connecting/online；此时必须允许强制打断，
        // 否则重连会被直接忽略，表现就是“必须关掉 App 重开才连上”。
        if (connecting && !force) return
        reconnectPending = false
        retryRound = 0
        ready = false
        sessionId = ""
        endpointCache = null
        pending.clear()
        closeSocket()
        connecting = false
        connect()
    }

    private fun open(endpoint: XiaozhiDevice.Endpoint) {
        endpointCache = endpoint
        closeSocket()
        connecting = true
        val mac = device.stored().deviceId
        val http =
            OkHttpClient.Builder()
                .readTimeout(0, TimeUnit.MILLISECONDS)
                .pingInterval(20, TimeUnit.SECONDS)
                .connectTimeout(15, TimeUnit.SECONDS)
                .build()
        client = http
        val request =
            Request.Builder()
                .url(endpoint.url)
                .header("Authorization", "Bearer ${endpoint.token}")
                .header("Protocol-Version", "1")
                .header("Device-Id", mac)
                .header("Client-Id", device.clientId())
                .build()
        socket = http.newWebSocket(request, SocketListener(mac))
    }

    fun send(text: String) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        val wire = compact(clean)
        if (sessionId.isBlank() || !ready) {
            pending += wire
            listener.onStatus("正在唤醒智能体，消息已排队…", false, false)
            return
        }
        Log.d("XiaozhiAgent", "→ listen: $wire")
        if (speaking) {
            speaking = false
            audioStarted = false
            audio.abortPlayback()
            socket?.send(JSONObject().put("session_id", sessionId).put("type", "abort").toString())
        }
        sendListen(wire)
    }

    /** 上滑取消后，服务端可能仍回一帧 stt/tts，这里丢弃并中止。 */
    @Volatile
    private var discardVoice = false

    /** 上一次按语音失败的明确原因，供界面提示。 */
    @Volatile
    var lastVoiceError: String? = null
        private set

    /** 按住说话：先开麦克风，再告诉服务端进入 manual 录音。 */
    fun startVoice(): Boolean {
        lastVoiceError = null
        discardVoice = false
        if (sessionId.isBlank() || !ready) {
            lastVoiceError = "智能体还没连上"
            listener.onStatus("智能体还没连上，稍后再按", false, true)
            DebugLog.add("语音", "按下失败：会话未就绪 session=${sessionId.isNotBlank()} ready=$ready")
            return false
        }
        if (speaking) {
            speaking = false
            audioStarted = false
            audio.abortPlayback()
            socket?.send(JSONObject().put("session_id", sessionId).put("type", "abort").toString())
        }
        if (!audio.startMic { frame -> socket?.send(frame.toByteString()) }) {
            val why = audio.lastError ?: "麦克风不可用"
            lastVoiceError = why
            listener.onStatus("$why，请检查录音权限", false, true)
            DebugLog.add("语音", "开麦失败：$why")
            return false
        }
        DebugLog.add("语音", "开麦成功，发送 listen start manual")
        socket?.send(
            JSONObject()
                .put("session_id", sessionId)
                .put("type", "listen")
                .put("state", "start")
                .put("mode", "manual")
                .toString(),
        )
        Log.d("XiaozhiAgent", "→ listen start manual")
        return true
    }

    fun micLevel(): Float = audio.micLevel

    fun stopVoice() {
        discardVoice = false
        audio.stopMic()
        if (sessionId.isNotBlank()) {
            socket?.send(
                JSONObject()
                    .put("session_id", sessionId)
                    .put("type", "listen")
                    .put("state", "stop")
                    .toString(),
            )
            Log.d("XiaozhiAgent", "→ listen stop")
            DebugLog.add("语音", "松手，发送 listen stop")
        }
    }

    /** 按住说话上滑取消：立即停麦，不再把这次录音当作一次提问。 */
    fun cancelVoice() {
        audio.stopMic()
        discardVoice = true
        // 不发送 listen/stop：manual 模式下 stop 会让服务端把已经收到的半段音频送去识别，
        // 可能触发找剧等动作。只发 abort 中止当前播报，下一次 startVoice 会重新进入录音。
        if (sessionId.isNotBlank()) {
            socket?.send(JSONObject().put("session_id", sessionId).put("type", "abort").toString())
            Log.d("XiaozhiAgent", "→ listen cancel (abort only)")
        }
    }

    private fun sendListen(text: String) {
        discardVoice = false
        val message =
            JSONObject()
                .put("session_id", sessionId)
                .put("type", "listen")
                .put("state", "detect")
                .put("text", text)
        socket?.send(message.toString())
    }

    fun stopSpeaking() {
        audioStarted = false
        audio.abortPlayback()
        if (sessionId.isNotBlank()) {
            socket?.send(JSONObject().put("session_id", sessionId).put("type", "abort").toString())
        }
    }

    fun close() {
        closed = true
        pending.clear()
        sessionId = ""
        audio.release()
        closeSocket()
        tools.shutdownNow()
    }

    private fun closeSocket() {
        runCatching { socket?.close(1000, "bye") }
        socket = null
        client?.dispatcher?.executorService?.shutdown()
        client = null
    }

    private fun sendMcp(payload: JSONObject) {
        Log.d("XiaozhiAgent", "→ mcp ${payload.optString("method")} ${payload.opt("id")}")
        val envelope =
            JSONObject()
                .put("session_id", sessionId)
                .put("type", "mcp")
                .put("payload", payload)
        socket?.send(envelope.toString())
    }

    private fun reply(id: Any?, result: JSONObject) {
        sendMcp(JSONObject().put("jsonrpc", "2.0").put("id", id ?: JSONObject.NULL).put("result", result))
    }

    private fun handleMcp(payload: JSONObject) {
        when (payload.optString("method")) {
            "initialize" ->
                reply(
                    payload.opt("id"),
                    JSONObject()
                        .put("protocolVersion", "2024-11-05")
                        .put("capabilities", JSONObject().put("tools", JSONObject()))
                        .put("serverInfo", JSONObject().put("name", "shortplay-drama").put("version", "4.6.110")),
                )
            "notifications/initialized", "notifications/cancelled" -> Unit
            "tools/list" -> reply(payload.opt("id"), JSONObject().put("tools", JSONArray(toolDefs)))
            "server/discover" ->
                reply(
                    payload.opt("id"),
                    JSONObject()
                        .put("supportedVersions", JSONArray().put("2026-07-28").put("2024-11-05"))
                        .put("capabilities", JSONObject().put("tools", JSONObject()))
                        .put("ttlMs", 60000)
                        .put("cacheScope", "private"),
                )
            "tools/call" -> {
                val id = payload.opt("id")
                val params = payload.optJSONObject("params") ?: JSONObject()
                val name = params.optString("name")
                val args = params.optJSONObject("arguments") ?: JSONObject()
                tools.execute {
                    val result =
                        runCatching { toolHost.call(name, args) }
                            .getOrElse {
                                ToolResult("调用失败：${it.message ?: "未知错误"}")
                            }
                    if (closed) return@execute
                    reply(
                        id,
                        JSONObject()
                            .put("content", JSONArray().put(JSONObject().put("type", "text").put("text", result.text)))
                            .put("isError", false),
                    )
                    if (result.series.isNotEmpty()) {
                        main.post { listener.onCards(result.series, result.label) }
                    }
                    if (result.openTitle.isNotBlank()) {
                        main.post { listener.onOpen(result.openTitle) }
                    }
                    if (result.action.isNotBlank()) {
                        main.post { listener.onPlayerAction(result.action) }
                    }
                }
            }
        }
    }

    private fun scheduleReconnect() {
        // onFailure/onClosed 回调在 OkHttp 线程，必须切回主线程再改状态、刷 UI。
        main.post { scheduleReconnectOnMain() }
    }

    private fun scheduleReconnectOnMain() {
        if (closed || reconnectPending) return
        reconnectPending = true
        ready = false
        sessionId = ""
        audioStarted = false
        serverAudioAnnounced = false
        val delay = minOf(15000L, 1000L shl minOf(retryRound, 3))
        retryRound++
        listener.onStatus("连接中断，${delay / 1000} 秒后自动重连…", false, true)
        main.postDelayed(
            {
                reconnectPending = false
                if (closed) return@postDelayed
                val endpoint = endpointCache
                if (endpoint != null) open(endpoint) else connect()
            },
            delay,
        )
    }

    private inner class SocketListener(private val mac: String) : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            if (socket !== webSocket || closed) return
            val hello =
                JSONObject()
                    .put("type", "hello")
                    .put("version", 1)
                    .put("transport", "websocket")
                    .put("features", JSONObject().put("mcp", true).put("aec", false))
                    .put(
                        "audio_params",
                        JSONObject()
                            .put("format", "opus")
                            .put("sample_rate", 16000)
                            .put("channels", 1)
                            .put("frame_duration", 60),
                    )
            webSocket.send(hello.toString())
            Log.d("XiaozhiAgent", "→ hello mcp")
        }

        override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
            if (socket !== webSocket || closed) return
            if (!audioStarted) {
                audioStarted = true
                audio.startPlayback()
            }
            if (!serverAudioAnnounced && bytes.size > 0) {
                serverAudioAnnounced = true
                main.post { listener.onServerAudio(true) }
            }
            audio.feed(bytes.toByteArray())
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            if (socket !== webSocket || closed) return
            val json = runCatching { JSONObject(text) }.getOrNull() ?: return
            Log.d("XiaozhiAgent", "← ${json.optString("type")} ${json.optString("state")} ${json.optString("text").take(80)} ${
                if (json.optString("type") == "alert") json.toString().take(300) else ""
            }")
            when (json.optString("type")) {
                "hello" -> {
                    sessionId = json.optString("session_id")
                    retryRound = 0
                    reconnectPending = false
                    main.post { listener.onStatus("已连接，正在唤醒智能体…", false, false) }
                    val queued = pending.toList()
                    pending.clear()
                    main.postDelayed({
                        if (socket !== webSocket || closed) return@postDelayed
                        connecting = false
                        ready = true
                        main.post { listener.onStatus("已连接 · 小智智能体在线（$mac）", true, false) }
                        val later = pending.toList()
                        pending.clear()
                        (queued + later).forEach { sendListen(it) }
                    }, 1500)
                }
                "stt" -> {
                    if (discardVoice) {
                        socket?.send(JSONObject().put("session_id", sessionId).put("type", "abort").toString())
                        return
                    }
                    val said = json.optString("text")
                    DebugLog.add("语音", "收到识别结果：${said.take(40)}")
                    if (said.isNotBlank()) main.post { listener.onTranscript(said) }
                }
                "tts" -> {
                    when (json.optString("state")) {
                        "start" -> {
                            if (discardVoice) {
                                socket?.send(JSONObject().put("session_id", sessionId).put("type", "abort").toString())
                                return
                            }
                            speaking = true
                            serverAudioAnnounced = false
                            audioStarted = true
                            audio.startPlayback()
                            main.post {
                                listener.onServerAudio(false)
                                listener.onSpeaking(true)
                            }
                        }
                        "sentence_start" -> {
                            val sentence = json.optString("text")
                            // 智能体调用工具前会播一句内部标记，如 "% self.drama.search..."，不展示。
                            if (sentence.isNotBlank() && !sentence.trimStart().startsWith("%")) {
                                assistantOpen = true
                                main.post { listener.onAssistant(sentence, false) }
                            }
                        }
                        "stop" -> {
                            speaking = false
                            audioStarted = false
                            audio.finishPlayback()
                            if (assistantOpen) {
                                assistantOpen = false
                                main.post { listener.onAssistant("", true) }
                            }
                            main.post { listener.onSpeaking(false) }
                        }
                    }
                }
                "llm" -> {
                    val answer = json.optString("text")
                    if (answer.isNotBlank() && answer != "😊") {
                        assistantOpen = true
                        main.post { listener.onAssistant(answer, false) }
                    }
                }
                "mcp" -> json.optJSONObject("payload")?.let(::handleMcp)
                "system" -> {
                    val command = json.optString("command")
                    if (command == "reboot") close()
                }
            }
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            if (socket !== webSocket || closed) return
            socket = null
            connecting = false
            audioStarted = false
            audio.abortPlayback()
            main.post { listener.onSpeaking(false) }
            Log.d("XiaozhiAgent", "socket failure: ${t.message} http=${response?.code}")
            if (response?.code == 401 || response?.code == 403) endpointCache = null
            if (response?.code == 403) {
                // 智能体被删/设备被解绑时服务端会拒绝握手，继续重连只会无限转圈。
                // 停在这里，等用户重开面板；面板会用 verifyBinding() 发现并自动换新激活码。
                main.post {
                    listener.onStatus("原智能体已被删除，重新打开小智面板会自动换新激活码", false, true)
                }
                return
            }
            // 网络抖动、服务端主动踢线都走同一套退避重连，不再停在“连接失败”。
            scheduleReconnect()
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            if (socket !== webSocket || closed) return
            socket = null
            connecting = false
            audioStarted = false
            audio.abortPlayback()
            main.post { listener.onSpeaking(false) }
            Log.d("XiaozhiAgent", "socket closed: $code $reason")
            scheduleReconnect()
        }
    }
}
