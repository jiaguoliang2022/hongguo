// SPDX-License-Identifier: GPL-3.0-only
package com.hongguotv.nativeapp

import android.content.Context
import android.util.Log
import com.hongguotv.core.PlaybackRouteConfig
import com.hongguotv.core.PlaybackWire
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import okhttp3.Credentials
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject

/**
 * 从多个上游源同步单集取源端点，顺序可由用户在设置里调整。
 *
 * 只同步“域名 + 路径”这类每天会变的部分，签名算法、设备画像和响应解析仍走
 * 内置代码。同步结果写入 SharedPreferences；失败、断网、内容不合法都保留当前
 * 线路，不影响启动和播放。
 *
 * 内置 A/B 线路在启动时立即生效，作为常驻底座；用户仍可把“内置线路”当成
 * 一个源排在任意位置。所有启用的源都会尝试，按顺序合并，前面的优先。
 */
object UpstreamRouteSync {
    private const val TAG = "HongguoTV"
    private const val PREFS = "upstream-playback-routes"
    private const val KEY_ROUTES = "routes"
    private const val KEY_UPDATED = "updated_at"
    private const val KEY_CUSTOM_URL = "custom_url"
    private const val KEY_DAV_URL = "dav_url"
    private const val KEY_DAV_ACCOUNT = "dav_account"
    private const val KEY_DAV_PASSWORD = "dav_password"
    private const val KEY_DAV_PATH = "dav_path"
    private const val KEY_SOURCES = "sources_v2"
    private const val KEY_AUTO_FASTEST = "auto_fastest"
    private const val KEY_LAST_FAILURE_REFRESH = "last_failure_refresh"
    private const val KEY_LAST_FIRST_FRAME = "last_first_frame_ms"
    private const val KEY_PROTOCOL = "playback_wire"
    private const val KEY_LAST_PROTOCOL = "last_protocol_refresh"
    private const val KEY_LAST_CHECK = "last_check"
    private const val KEY_LAST_RESULT = "last_result"
    private const val KEY_PROTOCOL_REMOTE = "protocol_remote"
    private const val KEY_PROTOCOL_CHECKED = "protocol_checked"
    private const val KEY_PROTOCOL_UPDATED = "protocol_updated"
    private const val KEY_PROTOCOL_RESULT = "protocol_result"
    const val DEFAULT_URL = "http://193.123.86.190:14888/TV/ck/routes.json"
    private const val MAX_BODY = 1024 * 1024

    data class DavConfig(
        val url: String = "",
        val account: String = "",
        val password: String = "",
        val path: String = "routes.json",
    )

    /**
     * 一条线路源。type 取值：
     * github_direct / github_proxy / builtin / webdav / http。
     */
    data class SourceConfig(
        val id: String,
        val type: String,
        val name: String,
        val url: String = "",
        val account: String = "",
        val password: String = "",
        val path: String = "routes.json",
        val enabled: Boolean = true,
    )

    data class SourceHealth(val ok: Boolean, val text: String, val elapsedMs: Long = -1)

    @Volatile
    private var latestHealth: Map<String, SourceHealth> = emptyMap()

    fun sourceHealth(): Map<String, SourceHealth> = latestHealth

    fun autoFastest(context: Context): Boolean = prefs(context).getBoolean(KEY_AUTO_FASTEST, true)

    fun setAutoFastest(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_AUTO_FASTEST, enabled).apply()
    }

    private data class Upstream(val repo: String, val path: String)

    private val upstreams = listOf(
        Upstream("Amor5207/lvguo-core", "core/src/config.rs"),
        Upstream("OOIUa/hongguo-android", "app/src/main/java/com/hongguo/api/playback/MobilePlayerV5.kt"),
        Upstream("N3urda/hongguoTV", "kotlin-tv/core/src/main/kotlin/com/hongguotv/core/MobilePlayback.kt"),
    )

    private val endpoint = Regex("""https://([A-Za-z0-9.\-]+)/(reading/bookapi/video_tab/video_model[^"'\s]*)""")
    private val client by lazy {
        OkHttpClient.Builder()
            .connectTimeout(3, TimeUnit.SECONDS)
            .readTimeout(3, TimeUnit.SECONDS)
            .callTimeout(6, TimeUnit.SECONDS)
            .build()
    }
    private val executor = Executors.newCachedThreadPool { runnable ->
        Thread(runnable, "upstream-route-sync").apply { isDaemon = true }
    }
    private val refreshing = AtomicBoolean(false)

    fun installCached(context: Context) {
        Log.i(TAG, "installCached")
        PlaybackWire.restore(prefs(context).getString(KEY_PROTOCOL, null))
        val routes = readCache(context)
        if (routes.isNotEmpty() && PlaybackRouteConfig.replaceSingleRoutes(routes)) {
            Log.i(TAG, "upstream routes loaded: ${routes.joinToString { it.host }}")
        }
    }

    fun refreshIfStale(context: Context) {
        // 懒人模式：正常播放不联网。只有本机还没有任何缓存时，才在启动阶段补一次。
        if (readCache(context).isEmpty()) refresh(context)
    }

    /**
     * 播放失败时才允许自动拉取，10 分钟内最多一次，避免连续点重试把上游打爆。
     * 拉到合法的新配置会替换缓存；远端仍然坏或返回空时保留上一份可用配置。
     */
    fun onPlaybackFailure(context: Context) {
        val now = System.currentTimeMillis()
        val last = prefs(context).getLong(KEY_LAST_FAILURE_REFRESH, 0L)
        if (now - last < 10 * 60 * 1000L) {
            Log.i(TAG, "playback failure refresh skipped: throttled")
            return
        }
        prefs(context).edit().putLong(KEY_LAST_FAILURE_REFRESH, now).apply()
        Log.i(TAG, "playback failure triggers route refresh")
        refresh(context)
    }

    /** 记录真实出画耗时，设置页只展示，不参与线路排序。 */
    fun recordFirstFrame(context: Context, elapsedMs: Long) {
        if (elapsedMs <= 0) return
        prefs(context).edit().putLong(KEY_LAST_FIRST_FRAME, elapsedMs).apply()
    }

    fun customUrl(context: Context): String =
        prefs(context).getString(KEY_CUSTOM_URL, DEFAULT_URL).orEmpty()

    fun setCustomUrl(context: Context, url: String) {
        prefs(context).edit().putString(KEY_CUSTOM_URL, url.trim()).apply()
        refresh(context)
    }

    fun davConfig(context: Context) =
        DavConfig(
            prefs(context).getString(KEY_DAV_URL, "").orEmpty().trim(),
            prefs(context).getString(KEY_DAV_ACCOUNT, "").orEmpty(),
            prefs(context).getString(KEY_DAV_PASSWORD, "").orEmpty(),
            prefs(context).getString(KEY_DAV_PATH, "routes.json").orEmpty().ifBlank { "routes.json" },
        )

    fun saveDav(context: Context, config: DavConfig) {
        prefs(context).edit()
            .putString(KEY_DAV_URL, config.url.trim())
            .putString(KEY_DAV_ACCOUNT, config.account)
            .putString(KEY_DAV_PASSWORD, config.password)
            .putString(KEY_DAV_PATH, config.path.trim().ifBlank { "routes.json" })
            .apply()
        refresh(context)
    }

    /**
     * 当前线路源列表。首次启动时把旧的“自建服务器 / WebDAV”配置迁进来，
     * 默认顺序：GitHub直连 → GitHub加速 → 内置 → WebDAV → 自建服务器。
     */
    fun routeSources(context: Context): List<SourceConfig> {
        val raw = prefs(context).getString(KEY_SOURCES, null)
        if (raw.isNullOrBlank()) {
            val defaults = defaultSources(context)
            persistSources(context, defaults)
            return defaults
        }
        val parsed = runCatching {
            val array = JSONArray(raw)
            (0 until array.length()).mapNotNull { index ->
                val item = array.optJSONObject(index) ?: return@mapNotNull null
                val type = item.optString("type")
                if (type.isBlank()) return@mapNotNull null
                SourceConfig(
                    id = item.optString("id").ifBlank { newSourceId(type) },
                    type = type,
                    name = item.optString("name").ifBlank { typeLabel(type) },
                    url = item.optString("url"),
                    account = item.optString("account"),
                    password = item.optString("password"),
                    path = item.optString("path").ifBlank { "routes.json" },
                    enabled = item.optBoolean("enabled", true),
                )
            }
        }.getOrDefault(emptyList())
        val migrated =
            if (parsed.any { it.id == "github-proxy" && it.type == "github_proxy" && it.url.isBlank() }) {
                parsed.flatMap { source ->
                    if (source.id == "github-proxy" && source.type == "github_proxy" && source.url.isBlank()) {
                        listOf(
                            source.copy(id = "github-proxy-1", name = "GitHub 加速1", url = "https://gh-proxy.com/"),
                            source.copy(id = "github-proxy-2", name = "GitHub 加速2", url = "https://gh-proxy.org/"),
                        )
                    } else listOf(source)
                }
            } else parsed
        // 懒人模式：只保留自动维护的四类源，历史版本里的 WebDAV / 自建服务器 /
        // 自定义 HTTP 在这里一次性清掉，避免用户再看到和误操作。
        // 旧版允许手动停用，升级后可能带着“全部已停用”的状态；新版没有开关，
        // 这里强制恢复启用，否则自动维护永远拉不到远程配置。
        val managed = migrated
            .filter { it.type != "webdav" && it.type != "http" }
            .map { it.copy(enabled = true) }
        if (managed.isNotEmpty()) {
            if (managed.size != parsed.size || migrated.any { !it.enabled }) {
                persistSources(context, managed)
            }
            return managed
        }
        val defaults = defaultSources(context)
        persistSources(context, defaults)
        return defaults
    }

    fun saveSources(context: Context, sources: List<SourceConfig>) {
        persistSources(context, sources)
        refresh(context)
    }

    fun newSourceId(type: String): String =
        System.currentTimeMillis().toString(36) + "-" + type

    fun typeLabel(type: String): String = when (type) {
        "github_direct" -> "GitHub 直连"
        "github_proxy" -> "GitHub 加速"
        "builtin" -> "内置线路"
        "webdav" -> "WebDAV"
        "http" -> "自定义 HTTP"
        else -> type
    }

    fun status(context: Context): String {
        val list = routeSources(context)
        val enabled = list.count { it.enabled }
        val order = list.joinToString(" → ") { source ->
            source.name + if (source.enabled) "" else "（停用）"
        }
        val count = readCache(context).size
        val updated = prefs(context).getLong(KEY_UPDATED, 0L)
        val time = if (updated == 0L) "尚未同步" else
            java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.CHINA)
                .format(java.util.Date(updated))
        val checked = list.filter { it.enabled }.mapNotNull { latestHealth[it.id] }
        val healthy = checked.count { it.ok }
        val healthLine =
            if (checked.isEmpty()) "连通：尚未检测（正常播放时不会主动拉取）"
            else "连通：$healthy/${list.count { it.enabled }} 正常"
        val firstFrame = prefs(context).getLong(KEY_LAST_FIRST_FRAME, 0L)
        val lastCheck = prefs(context).getLong(KEY_LAST_CHECK, 0L)
        val lastResult = prefs(context).getString(KEY_LAST_RESULT, "").orEmpty()
        val checkTime =
            if (lastCheck == 0L) "尚未检查" else
                java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.CHINA)
                    .format(java.util.Date(lastCheck))
        return "线路：自动维护 · $enabled/${list.size} 个源\n$order\n$healthLine\n" +
            "缓存线路：$count 条 · 上次更新：$time\n" +
            "上次检查：$checkTime" + if (lastResult.isNotBlank()) " · $lastResult" else "" +
            if (firstFrame > 0) "\n上次首帧：${firstFrame} ms" else ""
    }

    /** 用一句话说明“远程缓存和内置到底一样不一样”，避免用户只能猜。 */
    fun remoteSummary(context: Context): String {
        val cached = readCache(context)
        if (cached.isEmpty()) return "远程配置：尚未拉到，当前只用内置 A/B"
        val builtin = PlaybackRouteConfig.builtInSingleGetRoutes
        val extra =
            cached.filterNot { route ->
                builtin.any { it.host == route.host && it.path == route.path }
            }
        val updated = prefs(context).getLong(KEY_UPDATED, 0L)
        val stamp =
            if (updated == 0L) "尚未记录更新时间"
            else "更新于 " + java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.CHINA)
                .format(java.util.Date(updated))
        return if (extra.isEmpty()) {
            "远程与内置：一致（A/B 两条） · $stamp"
        } else {
            "远程与内置：不同 · 远程 ${cached.size} 条，内置 ${builtin.size} 条；额外：" +
                extra.joinToString("、") { it.host } + " · $stamp"
        }
    }

    /**
     * 给设置页看的协议快照：field21、信封 flags、版本画像，以及来源。
     * 这里只读内存里的 PlaybackWire，不发起网络请求。
     */
    fun protocolSummary(context: Context): String {
        val wire = PlaybackWire.current()
        val remote = prefs(context).getBoolean(KEY_PROTOCOL_REMOTE, false)
        val checked = prefs(context).getBoolean(KEY_PROTOCOL_CHECKED, false)
        val updated = prefs(context).getLong(KEY_PROTOCOL_UPDATED, 0L)
        val result = prefs(context).getString(KEY_PROTOCOL_RESULT, "").orEmpty()
        val source =
            when {
                remote -> "N3urda 远程"
                checked -> "内置基线（已与 N3urda 校验）"
                else -> "内置基线（尚未校验）"
            }
        val stamp =
            if (updated == 0L) "尚未校验"
            else java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.CHINA)
                .format(java.util.Date(updated))
        return buildString {
            append("协议参数：field21=${wire.field21} · flags=${wire.flagsHex}")
            append("\n版本画像：${wire.versionName} / ${wire.versionCode} · ${wire.deviceType}")
            append("\n来源：$source · 上次校验：$stamp")
            if (result.isNotBlank()) append("\n结果：$result")
        }
    }

    fun testSource(context: Context, source: SourceConfig): String {
        if (source.type == "webdav") {
            val started = System.nanoTime()
            val message = testDav(context, DavConfig(source.url, source.account, source.password, source.path))
            val elapsed = (System.nanoTime() - started) / 1_000_000
            rememberHealth(source, "$message · $elapsed ms", message.startsWith("连接正常"), elapsed)
            return "$message · $elapsed ms"
        }
        if (source.type == "builtin") {
            val count = PlaybackRouteConfig.builtInSingleGetRoutes.size
            rememberHealth(source, "内置 $count 条", true, -1)
            return "内置 $count 条线路"
        }
        if (source.type == "http" && source.url.isBlank()) return "地址为空"
        val started = System.nanoTime()
        return runCatching {
            val routes = fetchSource(context, source)
            val elapsed = (System.nanoTime() - started) / 1_000_000
            if (routes.isEmpty()) {
                rememberHealth(source, "未读到线路 · $elapsed ms", false, elapsed)
                "没有读到合法线路 · $elapsed ms"
            } else {
                rememberHealth(source, "连接正常 · ${routes.size} 条 · $elapsed ms", true, elapsed)
                "读到 ${routes.size} 条线路 · $elapsed ms"
            }
        }.getOrElse {
            val reason = it.message ?: it.javaClass.simpleName
            val elapsed = (System.nanoTime() - started) / 1_000_000
            rememberHealth(source, "连接失败：$reason · $elapsed ms", false, elapsed)
            "连接失败：$reason · $elapsed ms"
        }
    }

    fun refresh(context: Context, onDone: (() -> Unit)? = null) {
        if (!refreshing.compareAndSet(false, true)) {
            onDone?.invoke()
            return
        }
        Log.i(TAG, "refresh start")
        val app = context.applicationContext
        executor.execute {
            var outcome = "未读到有效线路，保留当前缓存"
            try {
                val fetched = fetchAll(app)
                Log.i(TAG, "fetch done: ${fetched.size}")
                if (fetched.isEmpty()) {
                    Log.i(TAG, "upstream routes unchanged: no valid endpoint found")
                    refreshProtocolSync(app)
                    return@execute
                }
                if (!PlaybackRouteConfig.replaceSingleRoutes(fetched)) {
                    outcome = "远程与当前一致"
                    return@execute
                }
                writeCache(app, fetched)
                outcome = "已更新 ${fetched.size} 条线路"
                Log.i(TAG, "upstream routes updated: ${fetched.joinToString { it.host + it.path }}")
                refreshProtocolSync(app)
            } catch (failure: Exception) {
                outcome = "刷新异常：${failure.message ?: failure.javaClass.simpleName}"
                Log.i(TAG, "refresh failed: ${failure.message}")
            } finally {
                prefs(app).edit()
                    .putLong(KEY_LAST_CHECK, System.currentTimeMillis())
                    .putString(KEY_LAST_RESULT, outcome)
                    .apply()
                refreshing.set(false)
                onDone?.invoke()
            }
        }
    }

    private fun defaultSources(context: Context): List<SourceConfig> =
        listOf(
            SourceConfig("github-proxy-1", "github_proxy", "GitHub 加速1", url = "https://gh-proxy.com/"),
            SourceConfig("github-proxy-2", "github_proxy", "GitHub 加速2", url = "https://gh-proxy.org/"),
            SourceConfig("github-direct", "github_direct", "GitHub 直连"),
            SourceConfig("builtin", "builtin", "内置线路"),
        )

    private fun persistSources(context: Context, sources: List<SourceConfig>) {
        val array = JSONArray()
        sources.forEach { source ->
            array.put(
                JSONObject()
                    .put("id", source.id)
                    .put("type", source.type)
                    .put("name", source.name)
                    .put("url", source.url)
                    .put("account", source.account)
                    .put("password", source.password)
                    .put("path", source.path)
                    .put("enabled", source.enabled),
            )
        }
        prefs(context).edit().putString(KEY_SOURCES, array.toString()).apply()
    }

    private data class FetchResult(
        val routes: List<PlaybackRouteConfig.SingleGetRoute>,
        val error: String? = null,
        val elapsedMs: Long = -1,
    )

    /**
     * 所有启用的源并发拉取，再按用户排序合并；前面的源优先，后面的作为补充。
     * 同时记录每条源这次的真实结果，设置页可以直接看到“正常几条 / 失败原因”。
     */
    private fun fetchAll(context: Context): List<PlaybackRouteConfig.SingleGetRoute> {
        val enabled = routeSources(context).filter { it.enabled }
        if (enabled.isEmpty()) {
            latestHealth = emptyMap()
            return emptyList()
        }
        val tasks = enabled.map { source ->
            executor.submit<FetchResult> {
                val started = System.nanoTime()
                runCatching { fetchSource(context, source) }
                    .fold(
                        { routes ->
                            FetchResult(
                                routes,
                                null,
                                if (source.type == "builtin") -1
                                else (System.nanoTime() - started) / 1_000_000,
                            )
                        },
                        { error ->
                            Log.i(TAG, "route source ${source.name} failed: ${error.message}")
                            FetchResult(
                                emptyList(),
                                error.message ?: error.javaClass.simpleName,
                                (System.nanoTime() - started) / 1_000_000,
                            )
                        },
                    )
            }
        }
        val health = LinkedHashMap<String, SourceHealth>()
        val merged = mutableListOf<PlaybackRouteConfig.SingleGetRoute>()
        tasks.forEachIndexed { index, task ->
            val result = runCatching { task.get(15, TimeUnit.SECONDS) }
                .getOrElse { FetchResult(emptyList(), "超时", 15000) }
            val suffix = if (result.elapsedMs >= 0) " · ${result.elapsedMs} ms" else ""
            Log.i(TAG, "route source ${enabled[index].name}: ${result.routes.size} ${result.error.orEmpty()}$suffix")
            health[enabled[index].id] =
                if (result.routes.isNotEmpty()) SourceHealth(true, "连接正常 · ${result.routes.size} 条$suffix", result.elapsedMs)
                else SourceHealth(false, "未读到线路" + result.error?.let { "：$it" }.orEmpty() + suffix, result.elapsedMs)
            merged += result.routes
        }
        latestHealth = health
        if (autoFastest(context)) {
            val fastest =
                enabled.filter { it.type != "builtin" }
                    .mapNotNull { source ->
                        health[source.id]?.takeIf { it.ok && it.elapsedMs >= 0 }?.let { source to it.elapsedMs }
                    }
                    .minByOrNull { it.second }
            if (fastest != null) {
                val current = routeSources(context)
                if (current.firstOrNull()?.id != fastest.first.id) {
                    persistSources(context, listOf(fastest.first) + current.filter { it.id != fastest.first.id })
                }
            }
        }
        return merged
            .distinctBy { it.host + it.path }
            .take(8)
    }

    private fun fetchSource(context: Context, source: SourceConfig): List<PlaybackRouteConfig.SingleGetRoute> =
        when (source.type) {
            "github_direct" -> fetchUrls(githubDirectUrls())
            "github_proxy" -> {
                val prefixes =
                    when {
                        source.url.startsWith("https://gh-proxy.com/") -> listOf("https://gh-proxy.com/")
                        source.url.startsWith("https://gh-proxy.org/") -> listOf("https://gh-proxy.org/")
                        else -> listOf("https://gh-proxy.com/", "https://gh-proxy.org/")
                    }
                fetchUrls(githubProxyUrls(prefixes))
            }
            "builtin" -> PlaybackRouteConfig.builtInSingleGetRoutes
            "webdav" -> fetchDav(source)
            "http" -> if (source.url.startsWith("http://") || source.url.startsWith("https://"))
                fetchUrls(listOf(source.url)) else emptyList()
            else -> emptyList()
        }

    private val protocolPaths = listOf(
        "kotlin-tv/core/src/main/kotlin/com/hongguotv/core/V5Constants.kt",
        "kotlin-tv/core/src/main/kotlin/com/hongguotv/core/VendorConstants.kt",
        "kotlin-tv/core/src/main/kotlin/com/hongguotv/core/Signer.kt",
    )

    private val protocolPrefixes = listOf(
        "https://gh-proxy.com/",
        "https://gh-proxy.org/",
        "",
    )

    private fun protocolUrls(): List<String> =
        protocolPrefixes.flatMap { prefix ->
            protocolPaths.map { path ->
                prefix + "https://raw.githubusercontent.com/N3urda/hongguoTV/main/$path"
            }
        }

    /**
     * 空响应时的签名参数自修复：只同步 field21 / 信封 flags / 版本画像，
     * 全部做白名单校验；失败继续用内置基线，不影响正常播放。
     */
    private fun refreshProtocolSync(context: Context) {
        val now = System.currentTimeMillis()
        val last = prefs(context).getLong(KEY_LAST_PROTOCOL, 0L)
        if (now - last < 10 * 60 * 1000L) {
            Log.i(TAG, "protocol refresh skipped: throttled")
            return
        }
        prefs(context).edit().putLong(KEY_LAST_PROTOCOL, now).apply()
        val urls = protocolUrls()
        val tasks = urls.map { url -> executor.submit<String> { fetchText(url).orEmpty() } }
        val texts = tasks.mapNotNull { task ->
            runCatching { task.get(8, TimeUnit.SECONDS) }.getOrNull()?.takeIf { it.isNotBlank() }
        }
        if (texts.isEmpty()) {
            prefs(context).edit()
                .putLong(KEY_PROTOCOL_UPDATED, now)
                .putString(KEY_PROTOCOL_RESULT, "未拉到 N3urda 源码，继续用当前参数")
                .apply()
            Log.i(TAG, "protocol refresh: no upstream source")
            return
        }
        val changed = PlaybackWire.updateFromSources(texts)
        prefs(context).edit()
            .putBoolean(KEY_PROTOCOL_CHECKED, true)
            .putLong(KEY_PROTOCOL_UPDATED, now)
            .putString(
                KEY_PROTOCOL_RESULT,
                if (changed) "已应用远程参数" else "远程与当前一致",
            )
            .apply()
        if (changed) {
            prefs(context).edit()
                .putBoolean(KEY_PROTOCOL_REMOTE, true)
                .putString(KEY_PROTOCOL, PlaybackWire.encode())
                .apply()
            Log.i(TAG, "protocol updated: ${PlaybackWire.encode()}")
        } else {
            Log.i(TAG, "protocol unchanged")
        }
    }

    private fun fetchText(url: String): String? {
        val request = Request.Builder().url(url)
            .header("User-Agent", "duanjuzhijia-route-sync/1.0")
            .get()
            .build()
        return runCatching {
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) null else response.body?.string()?.take(MAX_BODY)
            }
        }.getOrNull()
    }

    private fun githubDirectUrls(): List<String> =
        upstreams.map { source ->
            "https://raw.githubusercontent.com/${source.repo}/main/${source.path}"
        }

    private fun githubProxyUrls(
        prefixes: List<String> = listOf("https://gh-proxy.com/", "https://gh-proxy.org/"),
    ): List<String> =
        upstreams.flatMap { source ->
            prefixes.map { prefix -> prefix + "https://raw.githubusercontent.com/${source.repo}/main/${source.path}" }
        }

    private fun fetchDav(source: SourceConfig): List<PlaybackRouteConfig.SingleGetRoute> {
        if (source.url.isBlank()) return emptyList()
        val config = DavConfig(source.url, source.account, source.password, source.path)
        return runCatching {
            val response = client.newCall(davRequest(config)).execute()
            response.use { it ->
                if (!it.isSuccessful) {
                    Log.i(TAG, "webdav route source HTTP ${it.code}")
                    return@use emptyList()
                }
                val body = it.body?.string()?.take(MAX_BODY).orEmpty()
                parseRoutes(body)
            }
        }.getOrElse {
            Log.i(TAG, "webdav route source failed: ${it.message}")
            emptyList()
        }
    }

    fun testDav(context: Context, config: DavConfig = davConfig(context)): String {
        if (config.url.isBlank()) return "未配置 WebDAV 地址"
        return runCatching {
            val response = client.newCall(davRequest(config)).execute()
            response.use { it ->
                when {
                    it.code == 401 || it.code == 403 -> "账号或密码被拒绝（HTTP ${it.code}）"
                    it.code == 404 -> "文件不存在（HTTP 404），请检查目录和文件名"
                    !it.isSuccessful -> "WebDAV 返回 HTTP ${it.code}"
                    else -> {
                        val body = it.body?.string()?.take(MAX_BODY).orEmpty()
                        val routes = parseRoutes(body)
                        if (routes.isEmpty()) "已连接，但文件里没有合法线路" else "连接正常，读到 ${routes.size} 条线路"
                    }
                }
            }
        }.getOrElse { "连接失败：${it.message ?: it.javaClass.simpleName}" }
    }

    private fun davRequest(config: DavConfig): Request {
        val base = config.url.trim().trimEnd('/')
        val path = config.path.trim().trimStart('/').ifBlank { "routes.json" }
        val url =
            if (base.endsWith(".json", ignoreCase = true)) base
            else "$base/$path"
        val builder = Request.Builder().url(url)
            .header("User-Agent", "duanjuzhijia-route-sync/1.0")
            .get()
        if (config.account.isNotBlank() || config.password.isNotBlank()) {
            builder.header("Authorization", Credentials.basic(config.account, config.password))
        }
        return builder.build()
    }

    private fun fetchUrls(urls: List<String>): List<PlaybackRouteConfig.SingleGetRoute> {
        val tasks = urls.map { url ->
            executor.submit<List<PlaybackRouteConfig.SingleGetRoute>> {
                runCatching { fetch(url) }.getOrDefault(emptyList())
            }
        }
        return tasks
            .mapNotNull { task -> runCatching { task.get(8, TimeUnit.SECONDS) }.getOrNull() }
            .flatten()
            .distinctBy { it.host + it.path }
            .take(8)
    }

    private fun fetch(url: String): List<PlaybackRouteConfig.SingleGetRoute> {
        val request = Request.Builder().url(url)
            .header("User-Agent", "duanjuzhijia-route-sync/1.0")
            .get()
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return emptyList()
            val body = response.body?.string()?.take(MAX_BODY) ?: return emptyList()
            return parseRoutes(body)
        }
    }

    private fun parseRoutes(body: String): List<PlaybackRouteConfig.SingleGetRoute> {
        val fromJson = runCatching {
            val root = JSONObject(body)
            val array = root.optJSONArray("routes")
                ?: root.optJSONObject("data")?.optJSONArray("routes")
                ?: return@runCatching emptyList()
            (0 until array.length()).mapNotNull { index ->
                val item = array.optJSONObject(index) ?: return@mapNotNull null
                route(item.optString("host"), item.optString("path"))
            }
        }.getOrDefault(emptyList())
        if (fromJson.isNotEmpty()) return fromJson
        val fromArray = runCatching {
            val array = JSONArray(body)
            (0 until array.length()).mapNotNull { index ->
                val item = array.optJSONObject(index) ?: return@mapNotNull null
                route(item.optString("host"), item.optString("path"))
            }
        }.getOrDefault(emptyList())
        if (fromArray.isNotEmpty()) return fromArray
        return endpoint.findAll(body).mapNotNull { match ->
            val host = match.groupValues[1]
            val path = "/" + match.groupValues[2].substringBefore('"').substringBefore('?')
            route(host, path)
        }.toList()
    }

    private fun route(host: String, path: String): PlaybackRouteConfig.SingleGetRoute? {
        if (host.isBlank() || path.isBlank()) return null
        if (!host.endsWith(".fqnovel.com")) return null
        if (!path.contains("video_tab/video_model")) return null
        return PlaybackRouteConfig.SingleGetRoute(
            id = if (host.contains("sinfonlinea")) "a" else "upstream",
            host = host,
            path = if (path.startsWith("/")) path else "/$path",
        )
    }

    private fun rememberHealth(source: SourceConfig, text: String, ok: Boolean, elapsedMs: Long = -1) {
        latestHealth = latestHealth + (source.id to SourceHealth(ok, text, elapsedMs))
    }

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun readCache(context: Context): List<PlaybackRouteConfig.SingleGetRoute> {
        val raw = prefs(context).getString(KEY_ROUTES, null) ?: return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            (0 until array.length()).mapNotNull { index ->
                val item = array.optJSONObject(index) ?: return@mapNotNull null
                val host = item.optString("host")
                val path = item.optString("path")
                if (host.isBlank() || path.isBlank()) null
                else PlaybackRouteConfig.SingleGetRoute(item.optString("id", "upstream"), host, path)
            }
        }.getOrDefault(emptyList())
    }

    private fun writeCache(context: Context, routes: List<PlaybackRouteConfig.SingleGetRoute>) {
        val array = JSONArray()
        routes.forEach { route ->
            array.put(JSONObject().put("id", route.id).put("host", route.host).put("path", route.path))
        }
        prefs(context).edit()
            .putString(KEY_ROUTES, array.toString())
            .putLong(KEY_UPDATED, System.currentTimeMillis())
            .apply()
    }
}
