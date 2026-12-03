// SPDX-License-Identifier: GPL-3.0-only
package com.hongguotv.nativeapp

import android.content.Context
import android.content.Intent
import android.os.SystemClock
import com.hongguotv.core.ContentRepository
import com.hongguotv.core.Detail
import com.hongguotv.core.PlaybackDeviceSession
import com.hongguotv.core.RemoteVideo
import com.hongguotv.core.Series
import com.hongguotv.core.StreamLadder
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.Collections
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import org.json.JSONArray
import org.json.JSONObject

/**
 * 本地离线缓存：一部剧的每一集是一个独立任务，文件落在私有目录，卸载应用时一并删除。
 * 下载器直接复用播放链路的 V5 模型解析、清晰度选择和 MediaCrypto 解密，保存出来的是
 * 标准 MP4，播放器不需要再请求网络。
 */
object OfflineDownloads {
    const val ACTION_CHANGED = "com.hongguotv.nativeapp.OFFLINE_DOWNLOAD_CHANGED"

    const val STATE_QUEUED = "queued"
    const val STATE_DOWNLOADING = "downloading"
    const val STATE_PAUSED = "paused"
    const val STATE_COMPLETED = "completed"
    const val STATE_FAILED = "failed"

    private const val INDEX_FILE = "offline/index.json"
    private const val CHUNK = 1024 * 1024

    data class Task(
        val id: String,
        val seriesId: String,
        val title: String,
        val cover: String,
        val episodeId: String,
        val episodeNumber: Int,
        val episodeCount: Int,
        val seasonLabel: String,
        var requestedQuality: Int,
        var quality: Int = 0,
        var bytes: Long = 0,
        var totalBytes: Long = 0,
        var state: String = STATE_QUEUED,
        var error: String = "",
        var createdAt: Long = System.currentTimeMillis(),
        var updatedAt: Long = System.currentTimeMillis(),
    ) {
        val file: File get() = OfflineDownloads.fileFor(seriesId, episodeId)
        val label: String get() = "第 $episodeNumber 集"
        val progress: Float get() = if (totalBytes > 0) (bytes.toFloat() / totalBytes).coerceIn(0f, 1f) else 0f
        val qualityLabel: String get() = if (quality > 0) "${quality}P" else requestedQualityLabel(requestedQuality)
    }

    data class Group(
        val seriesId: String,
        val title: String,
        val cover: String,
        val seasonLabel: String,
        val tasks: List<Task>,
    ) {
        val completed get() = tasks.count { it.state == STATE_COMPLETED }
        val bytes get() = tasks.sumOf { if (it.state == STATE_COMPLETED) it.totalBytes else it.bytes }
        val totalBytes get() = tasks.sumOf { it.totalBytes }
        val active get() = tasks.count { it.state == STATE_DOWNLOADING || it.state == STATE_QUEUED }
    }

    private lateinit var appContext: Context
    private var initialized = false
    private val lock = Any()
    private val tasks = linkedMapOf<String, Task>()
    private val listeners = CopyOnWriteArrayList<() -> Unit>()
    private val running = Collections.synchronizedSet(mutableSetOf<String>())
    private val executor = Executors.newFixedThreadPool(6) { runnable ->
        Thread(runnable, "hongguotv-offline-download").apply { isDaemon = true }
    }
    @Volatile private var lastPersist = 0L
    private val repository by lazy { ContentRepository(playbackSession = PlaybackDeviceSession.shared) }

    fun init(context: Context) {
        if (initialized) return
        synchronized(lock) {
            if (initialized) return
            appContext = context.applicationContext
            load()
            initialized = true
        }
    }

    fun addListener(listener: () -> Unit) {
        listeners += listener
    }

    fun removeListener(listener: () -> Unit) {
        listeners -= listener
    }

    fun settingsQuality(): Int =
        appContext.getSharedPreferences("offline-download", Context.MODE_PRIVATE).getInt("quality", 0)

    fun setSettingsQuality(value: Int) {
        appContext.getSharedPreferences("offline-download", Context.MODE_PRIVATE).edit().putInt("quality", value).apply()
    }

    fun settingsConcurrency(): Int =
        appContext.getSharedPreferences("offline-download", Context.MODE_PRIVATE).getInt("concurrency", 2).coerceIn(1, 8)

    fun setSettingsConcurrency(value: Int) {
        appContext.getSharedPreferences("offline-download", Context.MODE_PRIVATE).edit()
            .putInt("concurrency", value.coerceIn(1, 8)).apply()
    }

    fun settingsWifiOnly(): Boolean =
        appContext.getSharedPreferences("offline-download", Context.MODE_PRIVATE).getBoolean("wifi_only", false)

    fun setSettingsWifiOnly(value: Boolean) {
        appContext.getSharedPreferences("offline-download", Context.MODE_PRIVATE).edit().putBoolean("wifi_only", value).apply()
    }

    fun snapshots(): List<Task> = synchronized(lock) { tasks.values.map { it.copy() }.sortedByDescending { it.createdAt } }

    fun task(id: String): Task? = synchronized(lock) { tasks[id]?.copy() }

    fun groups(): List<Group> = synchronized(lock) {
        tasks.values.map { it.copy() }.groupBy { it.seriesId }.values.map { rows ->
            val first = rows.first()
            Group(first.seriesId, first.title, first.cover, first.seasonLabel, rows.sortedBy { it.episodeNumber })
        }.sortedByDescending { group -> group.tasks.maxOf { it.createdAt } }
    }

    fun completedCount(): Int = synchronized(lock) { tasks.values.count { it.state == STATE_COMPLETED } }

    fun totalBytes(): Long = synchronized(lock) {
        tasks.values.sumOf { if (it.state == STATE_COMPLETED) it.totalBytes else it.bytes }
    }

    fun enqueue(
        series: Series,
        episodes: List<String>,
        episodeCount: Int,
        quality: Int,
        seasonLabel: String = "",
        selectedIndices: List<Int>? = null,
    ): Int {
        require(episodes.isNotEmpty())
        saveDetail(series, episodes)
        val indices = selectedIndices ?: episodes.indices.toList()
        var added = 0
        synchronized(lock) {
            indices.forEach { index ->
                val episodeId = episodes.getOrNull(index)?.takeIf { it.isNotBlank() } ?: return@forEach
                val id = "${series.id}:$episodeId"
                val old = tasks[id]
                if (old != null && old.state == STATE_COMPLETED && old.file.exists()) return@forEach
                if (old != null && old.requestedQuality != quality) {
                    deleteFile(File(old.file.path + ".part"))
                    old.state = STATE_QUEUED
                }
                val task = old ?: Task(
                    id = id,
                    seriesId = series.id,
                    title = series.title,
                    cover = series.cover,
                    episodeId = episodeId,
                    episodeNumber = index + 1,
                    episodeCount = episodeCount,
                    seasonLabel = seasonLabel,
                    requestedQuality = quality,
                    createdAt = System.currentTimeMillis(),
                )
                task.requestedQuality = quality
                task.state = STATE_QUEUED
                task.error = ""
                task.updatedAt = System.currentTimeMillis()
                tasks[id] = task
                added++
            }
            persist(force = true)
        }
        if (added > 0) {
            notifyChanged()
            OfflineDownloadService.start(appContext)
            startQueued()
        }
        return added
    }

    fun pause(id: String) {
        synchronized(lock) {
            val task = tasks[id] ?: return
            if (task.state == STATE_DOWNLOADING || task.state == STATE_QUEUED) {
                task.state = STATE_PAUSED
                task.updatedAt = System.currentTimeMillis()
            }
            persist(force = true)
        }
        notifyChanged()
    }

    fun resume(id: String) {
        synchronized(lock) {
            val task = tasks[id] ?: return
            if (task.state == STATE_PAUSED || task.state == STATE_FAILED) {
                task.state = STATE_QUEUED
                task.error = ""
                task.updatedAt = System.currentTimeMillis()
            }
            persist(force = true)
        }
        OfflineDownloadService.start(appContext)
        notifyChanged()
        startQueued()
    }

    fun resumeAll() {
        synchronized(lock) {
            tasks.values.filter { it.state == STATE_PAUSED }.forEach {
                it.state = STATE_QUEUED
                it.error = ""
            }
            persist(force = true)
        }
        OfflineDownloadService.start(appContext)
        notifyChanged()
        startQueued()
    }

    fun pauseAll() {
        synchronized(lock) {
            tasks.values.filter { it.state == STATE_DOWNLOADING || it.state == STATE_QUEUED }.forEach {
                it.state = STATE_PAUSED
            }
            persist(force = true)
        }
        notifyChanged()
    }

    fun remove(id: String) {
        synchronized(lock) {
            val task = tasks.remove(id) ?: return
            deleteFile(task.file)
            deleteFile(File(task.file.path + ".part"))
            persist(force = true)
        }
        notifyChanged()
    }

    fun removeGroup(seriesId: String) {
        synchronized(lock) {
            val rows = tasks.values.filter { it.seriesId == seriesId }
            rows.forEach {
                tasks.remove(it.id)
                deleteFile(it.file)
                deleteFile(File(it.file.path + ".part"))
            }
            persist(force = true)
        }
        notifyChanged()
    }

    fun completedFile(seriesId: String, episodeId: String): File? = synchronized(lock) {
        tasks["$seriesId:$episodeId"]?.takeIf { it.state == STATE_COMPLETED }?.file?.takeIf { it.exists() && it.length() > 0 }
    }

    fun completedFileFor(episodeId: String): File? = synchronized(lock) {
        tasks.values.firstOrNull { it.episodeId == episodeId && it.state == STATE_COMPLETED }
            ?.file?.takeIf { it.exists() && it.length() > 0 }
    }

    fun hasActive(): Boolean = synchronized(lock) {
        tasks.values.any { it.state == STATE_DOWNLOADING || it.state == STATE_QUEUED }
    }

    fun activeTask(): Task? = synchronized(lock) {
        tasks.values.firstOrNull { it.state == STATE_DOWNLOADING || it.state == STATE_QUEUED }?.copy()
    }

    fun startQueued() {
        val concurrency = settingsConcurrency()
        val queued = synchronized(lock) {
            val active = tasks.values.count { it.state == STATE_DOWNLOADING }
            val room = (concurrency - active).coerceAtLeast(0)
            tasks.values.filter { it.state == STATE_QUEUED && it.id !in running }
                .take(room).map { it.copy() }.also { rows -> rows.forEach { running += it.id } }
        }
        if (queued.isEmpty()) return
        queued.forEach { task ->
            executor.execute {
                try {
                    download(task.id)
                } finally {
                    running -= task.id
                    startQueued()
                }
            }
        }
    }

    private fun download(id: String) {
        val task = synchronized(lock) {
            val current = tasks[id] ?: return
            if (current.state != STATE_QUEUED) return
            current.state = STATE_DOWNLOADING
            current.updatedAt = System.currentTimeMillis()
            current.copy()
        }
        notifyChanged()
        val part = File(task.file.path + ".part")
        task.file.parentFile?.mkdirs()
        var video: RemoteVideo? = null
        try {
            val ladder: StreamLadder = repository.streamLadderWithCompatibility(task.episodeId)
            val max = if (task.requestedQuality > 0) task.requestedQuality else 1080
            val rendition = ladder.select(max, CodecCapabilities::supports)
                ?: throw IOException("没有本机可播放的清晰度")
            video = RemoteVideo(repository.http, rendition.toStreamInfo())
            video.prepare(256 * 1024)
            val total = video.total
            if (total <= 0) throw IOException("视频资源为空")
            synchronized(lock) {
                tasks[id]?.let {
                    it.quality = rendition.quality
                    it.totalBytes = total
                    it.updatedAt = System.currentTimeMillis()
                }
            }
            var offset = if (part.length() in 0..total) part.length() else 0L
            if (offset == total) {
                part.renameTo(task.file)
                complete(id, total)
                return
            }
            if (offset == 0L && part.exists()) deleteFile(part)
            val out = FileOutputStream(part, true).buffered(64 * 1024)
            out.use {
                while (offset < total) {
                    if (stateOf(id) != STATE_DOWNLOADING) return
                    val length = minOf(CHUNK.toLong(), total - offset).toInt()
                    var read = 0
                    video.openRead(offset, length).use { input ->
                        val buffer = ByteArray(64 * 1024)
                        while (read < length) {
                            if (stateOf(id) != STATE_DOWNLOADING) return
                            val n = input.read(buffer, 0, minOf(buffer.size, length - read))
                            if (n < 0) throw IOException("视频分段提前结束")
                            it.write(buffer, 0, n)
                            read += n
                            if (read % (256 * 1024) == 0) updateProgress(id, offset + read, total, false)
                        }
                    }
                    offset += read
                    updateProgress(id, offset, total, false)
                    if (stateOf(id) != STATE_DOWNLOADING) return
                }
            }
            if (part.length() != total) throw IOException("下载文件长度不完整")
            if (!part.renameTo(task.file)) {
                part.copyTo(task.file, overwrite = true)
                deleteFile(part)
            }
            complete(id, total)
        } catch (problem: Exception) {
            val paused = stateOf(id) == STATE_PAUSED
            synchronized(lock) {
                tasks[id]?.let {
                    if (!paused) {
                        it.state = STATE_FAILED
                        it.error = offlineError(problem)
                    }
                    it.updatedAt = System.currentTimeMillis()
                }
                persist(force = true)
            }
            notifyChanged()
            if (!paused) android.util.Log.i("HongguoTV", "Offline download failed ${id}: ${problem.javaClass.simpleName} ${problem.message}")
        } finally {
            try {
                video?.close()
            } catch (_: Exception) {
            }
        }
    }

    private fun complete(id: String, total: Long) {
        synchronized(lock) {
            tasks[id]?.let {
                it.state = STATE_COMPLETED
                it.bytes = total
                it.totalBytes = total
                it.error = ""
                it.updatedAt = System.currentTimeMillis()
            }
            persist(force = true)
        }
        notifyChanged()
        OfflineDownloadService.refresh(appContext)
    }

    private fun updateProgress(id: String, bytes: Long, total: Long, force: Boolean) {
        synchronized(lock) {
            tasks[id]?.let {
                it.bytes = bytes
                it.totalBytes = total
                it.updatedAt = System.currentTimeMillis()
            }
            persist(force)
        }
        notifyChanged()
        OfflineDownloadService.refresh(appContext)
    }

    private fun stateOf(id: String): String? = synchronized(lock) { tasks[id]?.state }

    private fun offlineError(problem: Throwable): String {
        val message = generateSequence(problem) { it.cause }.mapNotNull { it.message }.firstOrNull().orEmpty()
        return message.takeIf { it.isNotBlank() }?.take(100) ?: "下载失败，可重试"
    }

    private fun persist(force: Boolean = false) {
        if (!initialized) return
        val now = SystemClock.elapsedRealtime()
        if (!force && now - lastPersist < 1200) return
        lastPersist = now
        try {
            val rows = JSONArray()
            synchronized(lock) {
                tasks.values.forEach { task ->
                    rows.put(JSONObject().apply {
                        put("id", task.id)
                        put("seriesId", task.seriesId)
                        put("title", task.title)
                        put("cover", task.cover)
                        put("episodeId", task.episodeId)
                        put("episodeNumber", task.episodeNumber)
                        put("episodeCount", task.episodeCount)
                        put("seasonLabel", task.seasonLabel)
                        put("requestedQuality", task.requestedQuality)
                        put("quality", task.quality)
                        put("bytes", task.bytes)
                        put("totalBytes", task.totalBytes)
                        put("state", task.state)
                        put("error", task.error)
                        put("createdAt", task.createdAt)
                        put("updatedAt", task.updatedAt)
                    })
                }
            }
            val file = File(appContext.filesDir, INDEX_FILE)
            file.parentFile?.mkdirs()
            file.writeText(JSONObject().put("tasks", rows).toString())
        } catch (_: Exception) {
        }
    }

    private fun load() {
        val file = File(appContext.filesDir, INDEX_FILE)
        if (!file.exists()) return
        try {
            val rows = JSONObject(file.readText()).optJSONArray("tasks") ?: return
            for (i in 0 until rows.length()) {
                val o = rows.optJSONObject(i) ?: continue
                val task = Task(
                    id = o.optString("id"),
                    seriesId = o.optString("seriesId"),
                    title = o.optString("title"),
                    cover = o.optString("cover"),
                    episodeId = o.optString("episodeId"),
                    episodeNumber = o.optInt("episodeNumber", 1),
                    episodeCount = o.optInt("episodeCount", 0),
                    seasonLabel = o.optString("seasonLabel"),
                    requestedQuality = o.optInt("requestedQuality", 0),
                    quality = o.optInt("quality", 0),
                    bytes = o.optLong("bytes", 0),
                    totalBytes = o.optLong("totalBytes", 0),
                    state = o.optString("state", STATE_QUEUED),
                    error = o.optString("error"),
                    createdAt = o.optLong("createdAt", System.currentTimeMillis()),
                    updatedAt = o.optLong("updatedAt", System.currentTimeMillis()),
                )
                if (task.id.isBlank() || task.seriesId.isBlank() || task.episodeId.isBlank()) continue
                if (task.state == STATE_DOWNLOADING) task.state = STATE_QUEUED
                if (task.state == STATE_COMPLETED && !task.file.exists()) {
                    task.state = STATE_FAILED
                    task.error = "本地文件已丢失，可重新下载"
                }
                tasks[task.id] = task
            }
        } catch (_: Exception) {
        }
    }

    private fun notifyChanged() {
        try {
            appContext.sendBroadcast(Intent(ACTION_CHANGED).setPackage(appContext.packageName))
        } catch (_: Exception) {
        }
        listeners.forEach { runCatching { it() } }
    }

    fun saveDetail(series: Series, episodes: List<String>) {
        try {
            val file = File(appContext.filesDir, "offline/details/${series.id}.json")
            file.parentFile?.mkdirs()
            val rows = JSONArray().apply { episodes.forEach { put(it) } }
            file.writeText(
                JSONObject()
                    .put("id", series.id)
                    .put("title", series.title)
                    .put("cover", series.cover)
                    .put("description", series.description)
                    .put("badge", series.badge)
                    .put("tags", series.tags)
                    .put("episodes", rows)
                    .toString()
            )
        } catch (_: Exception) {
        }
    }

    fun localDetail(seriesId: String): Detail? {
        return try {
            val file = File(appContext.filesDir, "offline/details/$seriesId.json")
            if (!file.exists()) return null
            val o = JSONObject(file.readText())
            val episodes = o.optJSONArray("episodes") ?: return null
            if (episodes.length() == 0) return null
            val rows = (0 until episodes.length()).mapNotNull { i -> episodes.optString(i).takeIf { it.isNotBlank() } }
            if (rows.isEmpty()) return null
            Detail(
                Series(
                    o.optString("id", seriesId),
                    o.optString("title"),
                    o.optString("cover"),
                    o.optString("description"),
                    o.optString("badge"),
                    o.optString("tags"),
                ),
                rows,
            )
        } catch (_: Exception) {
            null
        }
    }

    fun fileFor(seriesId: String, episodeId: String): File =
        File(File(appContext.filesDir, "offline/media/$seriesId"), "$episodeId.mp4")

    private fun deleteFile(file: File) {
        runCatching { if (file.exists()) file.delete() }
    }

    fun qualityLabel(quality: Int): String = when (quality) {
        1080 -> "1080P"
        720 -> "720P"
        480 -> "480P"
        else -> "自动 · 优先高清"
    }

    fun requestedQualityLabel(quality: Int): String = when {
        quality in 1..480 -> "480P"
        quality in 481..720 -> "720P"
        quality > 720 -> "1080P"
        else -> "自动"
    }

    fun formatBytes(bytes: Long): String {
        if (bytes <= 0) return "0 MB"
        val mb = bytes / 1024.0 / 1024.0
        return if (mb < 1024) String.format(java.util.Locale.CHINA, "%.1f MB", mb)
        else String.format(java.util.Locale.CHINA, "%.2f GB", mb / 1024.0)
    }
}
