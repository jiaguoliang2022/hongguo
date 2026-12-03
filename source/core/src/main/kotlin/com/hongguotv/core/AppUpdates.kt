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

/** 唐三果更新清单：只读 GitHub Releases；APK 下载支持 gh-proxy、ghfast、ghproxy 与 GitHub 直连。 */
data class AppUpdate(
    val versionCode: Long,
    val versionName: String,
    val minSdk: Int,
    val fileName: String,
    val size: Long,
    val sha256: String,
    val url: String,
    val mirrors: List<String> = emptyList(),
    val notes: String = "",
    val mandatory: Boolean = false,
    val rollout: Int = 100,
) {
    fun newerThan(installed: Long, sdk: Int): Boolean =
        versionCode > installed && minSdk <= sdk && rollout > 0

    val downloadUrl: String get() = url
    val downloadUrls: List<String> get() = (listOf(url) + mirrors).distinct()

    companion object {
        const val PACKAGE_NAME = "com.duanjuzhijia.shortplay"
        const val GITHUB_REPO = "jiaguoliang2022/hongguo"
        const val GITHUB_MANIFEST =
            "https://github.com/jiaguoliang2022/hongguo/releases/latest/download/update.json"
        val UPDATE_URL = "https://gh-proxy.com/$GITHUB_MANIFEST"
        val UPDATE_URLS = listOf(
            "https://gh-proxy.com/$GITHUB_MANIFEST",
            GITHUB_MANIFEST,
            "https://ghfast.top/$GITHUB_MANIFEST",
            "https://ghproxy.net/$GITHUB_MANIFEST",
        )
        val UPDATE_HOSTS = setOf(
            "github.com",
            "api.github.com",
            "objects.githubusercontent.com",
            "raw.githubusercontent.com",
            "ghfast.top",
            "gh-proxy.com",
            "ghproxy.net",
        )
        const val MAX_APK_BYTES = 80L * 1024 * 1024

        internal fun isAllowedHost(host: String?): Boolean =
            host != null && (host in UPDATE_HOSTS || host.endsWith(".githubusercontent.com"))

        private fun validateSource(value: String) {
            val uri = URI(value)
            require(uri.scheme == "https") { "更新地址必须使用 HTTPS" }
            require(isAllowedHost(uri.host)) { "更新地址不是可信来源" }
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
            val update = AppUpdate(
                versionCode = o.getLong("versionCode"),
                versionName = o.getString("versionName"),
                minSdk = o.getInt("minSdk"),
                fileName = apk.getString("name"),
                size = apk.getLong("size"),
                sha256 = apk.getString("sha256").lowercase(),
                url = url,
                mirrors = mirrors,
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
        } finally {
            partial.delete()
        }
    }
}

interface AppUpdateSource : java.io.Closeable {
    fun latest(): AppUpdate
    fun download(update: AppUpdate, file: File, progress: (Int) -> Unit)
    fun cancel()
}

/** 只允许访问 GitHub 与三个加速节点；下载仍以 SHA-256 与签名二次校验。 */
class AppUpdateRepository internal constructor(
    private val http: OkHttpClient,
    private val sdk: Int = 21,
) : AppUpdateSource {
    constructor(sdk: Int = 21) : this(
        OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .callTimeout(30, TimeUnit.MINUTES)
            .followRedirects(true)
            .followSslRedirects(true)
            .addNetworkInterceptor { chain ->
                val request = chain.request()
                val url = request.url
                if (url.scheme != "https" || !AppUpdate.isAllowedHost(url.host)) {
                    throw IOException("更新下载地址不受支持")
                }
                chain.proceed(request)
            }
            .build(),
        sdk,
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

    override fun latest(): AppUpdate {
        var last: Exception? = null
        for (base in AppUpdate.UPDATE_URLS) {
            try {
                return fetch(request(cacheBust(base)), 15, ::readManifest)
            } catch (e: Exception) {
                if (e.message?.contains("取消") == true || Thread.currentThread().isInterrupted) {
                    throw IOException("下载已取消")
                }
                last = e
            }
        }
        throw IOException("更新检查失败：${last?.message ?: "网络不可用"}")
    }

    override fun download(update: AppUpdate, file: File, progress: (Int) -> Unit) {
        if (UpdateFiles.verify(file, update)) return
        val partial = File(file.parentFile, file.name + ".part")
        if (partial.isFile && partial.length() == update.size && UpdateFiles.verify(partial, update)) {
            if (partial.renameTo(file)) return
        }
        var last: Exception? = null
        for (source in update.downloadUrls) {
            try {
                downloadFrom(source, update, file, partial, progress)
                return
            } catch (e: Exception) {
                if (e.message?.contains("取消") == true || Thread.currentThread().isInterrupted) {
                    throw IOException("下载已取消")
                }
                last = e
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
