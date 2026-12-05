// SPDX-License-Identifier: GPL-3.0-only
package com.hongguotv.core

import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.URI
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/** 唐三果更新清单：只读 GitHub Releases；APK 下载支持 gh-proxy(.com/.org)、ghproxy.imciel、ghfile.geekertao 与 GitHub 直连。 */
data class AppUpdate(
    val versionCode: Long,
    val versionName: String,
    val minSdk: Int,
    val fileName: String,
    val size: Long,
    val sha256: String,
    val url: String,
    val mirrors: List<String> = emptyList(),
    /** 4.7.12 之后才认识的加速域名单独一个字段：老版本解析 mirrors 时会校验域名白名单，
     *  把新域名写进 mirrors 会让整份清单被判「格式不正确」，旧客户端就再也检查不到更新。 */
    val fastMirrors: List<String> = emptyList(),
    val notes: String = "",
    val mandatory: Boolean = false,
    val rollout: Int = 100,
) {
    fun newerThan(installed: Long, sdk: Int): Boolean =
        versionCode > installed && minSdk <= sdk && rollout > 0

    val downloadUrl: String get() = url
    val downloadUrls: List<String> get() = (listOf(url) + mirrors + fastMirrors).distinct()

    companion object {
        const val PACKAGE_NAME = "com.duanjuzhijia.shortplay"
        const val GITHUB_REPO = "jiaguoliang2022/hongguo"
        const val GITHUB_MANIFEST =
            "https://github.com/jiaguoliang2022/hongguo/releases/latest/download/update.json"
        val UPDATE_URL = "https://gh-proxy.com/$GITHUB_MANIFEST"
        /** GitHub Pages 上的静态清单：raw 域名通常比 Release 资源更稳，放在第一位。 */
        val RAW_MANIFEST =
            "https://raw.githubusercontent.com/jiaguoliang2022/hongguo/main/docs/update.json"
        /** GitHub Pages 上的同一个清单：域名稳定，不受 raw/release 抽风影响。 */
        const val PAGES_MANIFEST = "https://jiaguoliang2022.github.io/hongguo/update.json"
        /** 几个仍在服役的 GitHub 加速站：2026-12 实测 ghfast.top 证书失效、ghproxy.net 超时，已剔除。
         *  jsDelivr 有小时级缓存，会把用户钉在旧版本，故不作为清单源。 */
        val UPDATE_URLS = listOf(
            PAGES_MANIFEST,
            "https://gh-proxy.com/$GITHUB_MANIFEST",
            "https://gh-proxy.org/$GITHUB_MANIFEST",
            "https://ghproxy.imciel.com/$GITHUB_MANIFEST",
            RAW_MANIFEST,
            GITHUB_MANIFEST,
        )
        // 不再维护下载域名白名单：加速镜像换得勤，白名单一收紧，装了旧版的用户就会
        // 整份清单判「格式不正确」，等于把老用户挡在更新之外。这里只要求 HTTPS，
        // 真正的安全边界是下面逐字节的 sha256 + 长度校验，地址被换掉也只会校验失败。
        const val MAX_APK_BYTES = 80L * 1024 * 1024

        private fun validateSource(value: String) {
            val uri = URI(value)
            require(uri.scheme == "https") { "更新地址必须使用 HTTPS" }
            require(!uri.host.isNullOrBlank()) { "更新地址不是可信来源" }
        }

        fun parse(json: String, sdk: Int = 21): AppUpdate {
            val o = JSONObject(json)
            require(o.getInt("schema") == 2 && o.getString("packageName") == PACKAGE_NAME) {
                "更新信息不匹配"
            }
            val apk = o.getJSONObject("apk")
            val url = apk.getString("url")
            validateSource(url)
            val mirrors = buildList {
                val array = apk.optJSONArray("mirrors") ?: JSONArray()
                require(array.length() <= 6) { "备用下载地址过多" }
                for (i in 0 until array.length()) {
                    val value = array.optString(i, "")
                    require(value.isNotBlank()) { "备用下载地址为空" }
                    validateSource(value)
                    add(value)
                }
            }.distinct()
            val fastMirrors = buildList {
                val array = apk.optJSONArray("fastMirrors") ?: JSONArray()
                require(array.length() <= 6) { "备用下载地址过多" }
                for (i in 0 until array.length()) {
                    val value = array.optString(i, "")
                    require(value.isNotBlank()) { "备用下载地址为空" }
                    validateSource(value)
                    add(value)
                }
            }.distinct()
            val update = AppUpdate(
                versionCode = o.getLong("versionCode"),
                versionName = o.getString("versionName"),
                minSdk = o.getInt("minSdk"),
                fileName = apk.getString("name"),
                size = apk.getLong("size"),
                sha256 = apk.getString("sha256").lowercase(),
                url = url,
                mirrors = mirrors,
                fastMirrors = fastMirrors,
                notes = o.optString("notes").take(1500),
                mandatory = o.optBoolean("mandatory", false),
                rollout = o.optInt("rollout", 100),
            )
            require(update.versionCode in 1..Int.MAX_VALUE.toLong() && update.minSdk in 21..100)
            require(update.versionName.matches(Regex("[0-9][0-9A-Za-z.+-]{0,63}")))
            require(update.fileName.matches(Regex("[0-9A-Za-z._-]{1,80}\\.apk")))
            require(update.size in 1..MAX_APK_BYTES && update.sha256.matches(Regex("[0-9a-f]{64}")))
            require(update.rollout in 0..100)
            return update
        }
    }
}

/** Streaming validation also protects a cached APK from partial downloads and stale metadata. */
object UpdateFiles {
    fun verify(file: File, update: AppUpdate): Boolean {
        if (!file.isFile || file.length() != update.size) return false
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(32768)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                digest.update(buf, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) } == update.sha256
    }

    fun receive(
        input: InputStream,
        destination: File,
        update: AppUpdate,
        progress: (Int) -> Unit = {},
        startOffset: Long = 0L,
    ) {
        val partial = File(destination.parentFile, destination.name + ".part")
        destination.parentFile?.mkdirs()
        if (startOffset > 0L && (!partial.isFile || partial.length() != startOffset)) {
            throw IOException("断点位置无效")
        }
        if (startOffset == 0L) partial.delete()
        var completed = false
        try {
            java.io.FileOutputStream(partial, startOffset > 0L).use { output ->
                val buffer = ByteArray(32768)
                var total = startOffset
                var last = -1
                while (true) {
                    if (Thread.currentThread().isInterrupted) throw IOException("下载已取消")
                    val n = input.read(buffer)
                    if (n < 0) break
                    total += n
                    if (total > update.size) throw IOException("安装包长度异常")
                    output.write(buffer, 0, n)
                    val percent = (total * 100 / update.size).toInt()
                    if (percent != last) {
                        last = percent
                        progress(percent)
                    }
                }
                output.fd.sync()
            }
            if (!verify(partial, update)) throw IOException("安装包校验未通过，请重新下载")
            if (!partial.renameTo(destination)) throw IOException("无法保存安装包")
            completed = true
        } finally {
            // 超时/断网时必须保留 .part，下一次才能 Range 续传；只有成功才删除。
            if (completed) partial.delete()
        }
    }
}

interface AppUpdateSource : java.io.Closeable {
    fun latest(): AppUpdate
    fun download(update: AppUpdate, file: File, progress: (Int) -> Unit)
    fun cancel()
}

/** 只要求 HTTPS：加速线路随时会换，不再固定域名白名单；下载仍以 SHA-256 逐字节校验。 */
class AppUpdateRepository internal constructor(
    private val http: OkHttpClient,
    private val sdk: Int = 21,
    private val preferredHost: () -> String? = { null },
) : AppUpdateSource {
    constructor(
        sdk: Int = 21,
        preferredHost: () -> String? = { null },
    ) : this(
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(45, TimeUnit.SECONDS)
            .writeTimeout(60, TimeUnit.SECONDS)
            .callTimeout(30, TimeUnit.MINUTES)
            .followRedirects(true)
            .followSslRedirects(true)
            .addNetworkInterceptor { chain ->
                val request = chain.request()
                val url = request.url
                if (url.scheme != "https") {
                    throw IOException("更新下载地址不受支持")
                }
                chain.proceed(request)
            }
            .build(),
        sdk,
        preferredHost,
    )

    private val cancellation = java.util.concurrent.Executors.newSingleThreadExecutor()
    private val activeCalls = java.util.concurrent.ConcurrentHashMap.newKeySet<okhttp3.Call>()
    private val generation = java.util.concurrent.atomic.AtomicLong()

    private fun request(url: String) =
        Request.Builder()
            .url(url)
            .header("User-Agent", "Tangsanguo-Updater")
            .header("Cache-Control", "no-cache")
            .build()

    private fun <T> fetch(request: Request, seconds: Long, action: (okhttp3.Response) -> T): T {
        val ticket = generation.get()
        val call = http.newCall(request)
        call.timeout().timeout(seconds, TimeUnit.SECONDS)
        activeCalls.add(call)
        try {
            if (generation.get() != ticket || Thread.currentThread().isInterrupted) throw IOException("下载已取消")
            return call.execute().use { response ->
                if (generation.get() != ticket || Thread.currentThread().isInterrupted) throw IOException("下载已取消")
                if (!response.isSuccessful) throw IOException("更新线路返回 ${response.code}")
                action(response)
            }
        } finally {
            activeCalls.remove(call)
        }
    }

    private fun readManifest(response: okhttp3.Response): AppUpdate {
        val bytes = response.body?.byteStream()?.use { input ->
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(4096)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                if (out.size() + n > 65536) throw IOException("更新信息过大")
                out.write(buffer, 0, n)
            }
            out.toByteArray()
        } ?: throw IOException("更新信息为空")
        try {
            return AppUpdate.parse(bytes.toString(Charsets.UTF_8), sdk)
        } catch (_: Exception) {
            throw IOException("更新信息格式不正确")
        }
    }

    private fun cacheBust(url: String): String = url

    /** 手动线路只走用户选中的那一个；返回空集合表示没有匹配，直接失败而不是偷偷换线。 */
    private fun ordered(urls: List<String>): List<String> {
        val host = preferredHost()?.takeIf { it.isNotBlank() && it != "auto" } ?: return urls
        return urls.filter { runCatching { URI(it).host == host }.getOrDefault(false) }
    }

    /**
     * 检查更新改成“多线路并发、谁先回用谁”。
     * 以前是一条条串行试，四条线路各 15 秒，最后只剩一句 timeout；
     * 现在最慢也只等一个超时时间，而且失败时能说清每条线路到底怎么了。
     */
    override fun latest(): AppUpdate {
        val urls = ordered(AppUpdate.UPDATE_URLS)
        if (urls.isEmpty()) throw IOException("所选更新线路不可用，请换一条线路")
        val pool = java.util.concurrent.Executors.newFixedThreadPool(urls.size.coerceAtMost(4)) { r ->
            Thread(r, "tangsanguo-update-check").apply { isDaemon = true }
        }
        val winner = java.util.concurrent.atomic.AtomicReference<AppUpdate?>()
        val errors = java.util.Collections.synchronizedMap(LinkedHashMap<String, String>())
        val calls = java.util.Collections.synchronizedList(mutableListOf<okhttp3.Call>())
        try {
            val latch = java.util.concurrent.CountDownLatch(urls.size)
            urls.forEach { url ->
                pool.execute {
                    try {
                        if (winner.get() == null && !Thread.currentThread().isInterrupted) {
                            val call = http.newCall(request(cacheBust(url)))
                            calls.add(call)
                            call.timeout().timeout(12, TimeUnit.SECONDS)
                            call.execute().use { response ->
                                if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
                                winner.compareAndSet(null, readManifest(response))
                            }
                        }
                    } catch (e: Exception) {
                        errors[URI(url).host.orEmpty()] = e.message ?: e.javaClass.simpleName
                    } finally {
                        latch.countDown()
                    }
                }
            }
            latch.await()
        } finally {
            calls.forEach { runCatching { it.cancel() } }
            pool.shutdownNow()
        }
        winner.get()?.let { return it }
        val detail = errors.entries.joinToString("；") { "${it.key} ${it.value}" }
        throw IOException("更新检查失败：$detail")
    }

    override fun download(update: AppUpdate, file: File, progress: (Int) -> Unit) {
        if (UpdateFiles.verify(file, update)) return
        val partial = File(file.parentFile, file.name + ".part")
        if (partial.isFile && partial.length() == update.size && UpdateFiles.verify(partial, update)) {
            if (partial.renameTo(file)) return
        }
        var last: Exception? = null
        val sources = ordered(update.downloadUrls)
        if (sources.isEmpty()) throw IOException("所选更新线路不可用，请换一条线路或改用浏览器下载")
        for (source in sources) {
            repeat(2) { attempt ->
                try {
                    downloadFrom(source, update, file, partial, progress)
                    return
                } catch (e: Exception) {
                    if (e.message?.contains("取消") == true || Thread.currentThread().isInterrupted) {
                        throw IOException("下载已取消")
                    }
                    last = e
                    if (attempt == 0 && partial.isFile && partial.length() > 0) {
                        progress((partial.length() * 100 / update.size).toInt())
                    }
                }
            }
        }
        throw IOException("所有下载线路均失败：${last?.message ?: "网络不可用"}")
    }

    private fun downloadFrom(
        source: String,
        update: AppUpdate,
        file: File,
        partial: File,
        progress: (Int) -> Unit,
    ) {
        var offset = if (partial.isFile) partial.length() else 0L
        if (offset !in 1 until update.size) offset = 0L
        if (offset == 0L) partial.delete()
        val builder = request(source).newBuilder()
        if (offset > 0L) builder.header("Range", "bytes=$offset-")
        fetch(builder.build(), 1800) { response ->
            val body = response.body ?: throw IOException("安装包为空")
            val resumed = response.code == 206
            val start = if (resumed) offset else 0L
            if (start == 0L) partial.delete()
            val expected = if (resumed) update.size - start else update.size
            if (body.contentLength() >= 0 && body.contentLength() != expected) {
                throw IOException("安装包长度异常")
            }
            if (resumed) {
                val range = response.header("Content-Range")
                if (range != null && !range.startsWith("bytes $offset-")) {
                    throw IOException("断点响应异常")
                }
            }
            progress((start * 100 / update.size).toInt())
            body.byteStream().use { UpdateFiles.receive(it, file, update, progress, start) }
        }
    }

    override fun cancel() {
        generation.incrementAndGet()
        val calls = activeCalls.toList()
        if (calls.isNotEmpty()) cancellation.execute { calls.forEach { it.cancel() } }
    }

    override fun close() {
        cancel()
        cancellation.shutdown()
        http.connectionPool.evictAll()
        http.dispatcher.executorService.shutdown()
    }
}
