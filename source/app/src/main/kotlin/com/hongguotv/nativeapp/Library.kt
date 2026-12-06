// SPDX-License-Identifier: GPL-3.0-only
package com.hongguotv.nativeapp

// Android 本机片库存储入口：加载收藏和观看记录，并协调持久化与首页缓存。

import android.content.Context
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.hongguotv.core.*
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

// The backup and native library use the same immutable progress shape.
typealias WatchProgress = BackupProgress

/** Memory-only UI access; disk reads, JSON serialization and commits run on workers. */
class Library(context: Context) {
    private companion object {
        // A replacement Activity must not load before its predecessor's final checkpoint commits.
        val retiredWrites = mutableListOf<LatestWriteQueue<String, () -> Any?>>()
    }

    private val app = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val loader =
        Executors.newSingleThreadExecutor { task -> Thread(task, "hongguotv-library-load") }
    private val prefs by lazy {
        app.getSharedPreferences("native-library-v1", Context.MODE_PRIVATE)
    }
    private val homePrefs by lazy {
        app.getSharedPreferences("native-home-cache-v1", Context.MODE_PRIVATE)
    }
    private val writes =
        LatestWriteQueue<String, () -> Any?>(
            "hongguotv-library-write",
            write = { batch -> commit(prefs, batch) },
            failed = {
                Log.w(
                    "HongguoTV",
                    "Local library commit failed; pending changes retained for retry",
                )
            },
        )
    private val homeWrites =
        LatestWriteQueue<String, () -> Any?>(
            "hongguotv-home-write",
            write = { batch -> commit(homePrefs, batch) },
            failed = { Log.w("HongguoTV", "Home cache commit failed") },
        )
    private var index: LibraryIndex? = null
    @Volatile private var viewing = ViewingPreferences()

    var startupPage: Int
        get() = viewing.startupPage
        set(value) {
            viewing = viewing.copy(startupPage = value.coerceIn(0, 8))
            put("startupTab", viewing.startupPage)
        }

    /** 界面模式：自动识别 / 电视模式 / 手机模式。 */
    internal var displayMode: DisplayMode
        get() = viewing.displayMode
        set(value) {
            if (value == viewing.displayMode) return
            viewing = viewing.copy(displayMode = value)
            put("displayMode", value.name)
        }
    var seasonAutoplay: Boolean
        // 不再给用户选择：只要还在继续播放，播完就自动进入下一季；
        // 暂停/退出由播放器状态拦住，不会在用户不看时偷偷连播。
        get() = true
        set(value) {
            // 已移除开关，保留 setter 兼容旧备份/旧调用。
        }
    /** 下一集预加载：提前拿下一集片头，切集更快；关闭后完全不预取，省流量。 */
    var preloadNext: Boolean
        get() = viewing.preloadNext
        set(value) {
            viewing = viewing.copy(preloadNext = value)
            put("preloadNext", value)
        }
    /** 无缝连播：自动换集和跨季时不弹控制条、不显示提示条。 */
    var seamlessPlayback: Boolean
        get() = viewing.seamlessPlayback
        set(value) {
            viewing = viewing.copy(seamlessPlayback = value)
            put("seamlessPlayback", value)
        }
    /** 遥控器/触屏无操作 5 秒后自动收起播放控制条。 */
    var autoHideControls: Boolean
        get() = viewing.autoHideControls
        set(value) {
            viewing = viewing.copy(autoHideControls = value)
            put("autoHideControls", value)
        }
    /** 手机模式播放默认竖屏；关闭后恢复默认横屏全屏。 */
    var alwaysPortrait: Boolean
        get() = viewing.alwaysPortrait
        set(value) {
            viewing = viewing.copy(alwaysPortrait = value)
            put("alwaysPortrait", value)
        }
    /** 电视模式按确定直接全屏播放；关闭后回到先看详情再播。 */
    var defaultFullscreen: Boolean
        get() = viewing.defaultFullscreen
        set(value) {
            viewing = viewing.copy(defaultFullscreen = value)
            put("defaultFullscreen", value)
        }
    /** 退出前台后的播放方式：画中画小窗 / 听书（仅音频）。 */
    internal var backgroundPlayback: BackgroundPlaybackMode
        get() = viewing.backgroundPlayback
        set(value) {
            if (value == viewing.backgroundPlayback) return
            viewing = viewing.copy(backgroundPlayback = value)
            put("backgroundPlayback", value.name)
        }
    internal var videoDecoderMode: VideoDecoderMode
        get() = viewing.videoDecoderMode
        set(value) {
            viewing = viewing.copy(videoDecoderMode = value)
            put("videoDecoderMode", value.name)
        }
    var homeAutoplay: Boolean
        get() = viewing.homeAutoplay
        set(value) {
            viewing = viewing.copy(homeAutoplay = value)
            put("homeAutoplay", value)
        }
    var clockMode: Int
        get() = viewing.clockMode
        set(value) {
            viewing = viewing.copy(clockMode = value.coerceIn(0, 2))
            put("clockMode", viewing.clockMode)
        }
    /** 全屏播放：控制条收起后仍保留的播放信息。 */
    var showPlayerTitle: Boolean
        get() = viewing.showPlayerTitle
        set(value) {
            if (value == showPlayerTitle) return
            viewing = viewing.copy(showPlayerTitle = value)
            put("showPlayerTitle", value)
        }
    var showPlayerEpisode: Boolean
        get() = viewing.showPlayerEpisode
        set(value) {
            if (value == showPlayerEpisode) return
            viewing = viewing.copy(showPlayerEpisode = value)
            put("showPlayerEpisode", value)
        }
    var showPlayerSpeed: Boolean
        get() = viewing.showPlayerSpeed
        set(value) {
            if (value == showPlayerSpeed) return
            viewing = viewing.copy(showPlayerSpeed = value)
            put("showPlayerSpeed", value)
        }
    var showPlayerClock: Boolean
        get() = viewing.showPlayerClock
        set(value) {
            if (value == showPlayerClock) return
            viewing = viewing.copy(showPlayerClock = value)
            put("showPlayerClock", value)
        }
    var playerAutoHideSeconds: Int
        get() = viewing.playerAutoHideSeconds
        set(value) {
            val next = value.coerceIn(2, 20)
            if (next == playerAutoHideSeconds) return
            viewing = viewing.copy(playerAutoHideSeconds = next)
            put("playerAutoHideSeconds", next)
        }
    fun initialTab() = viewing.initialTab()

    /** 遥控器菜单键在播放页的动作：0 剧集面板（默认） · 1 弹幕开关 · 2 不响应。 */
    var menuKeyAction: Int
        get() = prefs.getInt("menuKeyAction", 0).coerceIn(0, 2)
        set(value) {
            val next = value.coerceIn(0, 2)
            if (next == menuKeyAction) return
            put("menuKeyAction", next)
        }

    /** 长按返回键直接退出（只在电视根页面生效），默认关闭，避免误触。 */
    var longBackExit: Boolean
        get() = prefs.getBoolean("longBackExit", false)
        set(value) {
            if (value == longBackExit) return
            put("longBackExit", value)
        }

    private val homes = mutableMapOf<ContentType, CatalogPage>()
    private val homeSavedAt = mutableMapOf<ContentType, Long>()
    private var loading = false
    private var closed = false
    private val readyCallbacks = mutableListOf<() -> Unit>()
    private val errorCallbacks = mutableListOf<(Throwable) -> Unit>()
    val isLoaded
        get() = index != null

    /** Call before showing the first page. Successful/error callbacks run on the main thread. */
    fun loadAsync(
        onFailure: (Throwable) -> Unit = { Log.e("HongguoTV", "Local library failed to load", it) },
        onReady: () -> Unit,
    ) {
        check(!closed)
        if (isLoaded) {
            onReady()
            return
        }
        readyCallbacks += onReady
        errorCallbacks += onFailure
        if (loading) return
        loading = true
        loader.execute {
            val result = runCatching {
                val retired = synchronized(retiredWrites) { retiredWrites.toList() }
                retired.forEach {
                    check(it.awaitClosed(30, TimeUnit.SECONDS)) { "上次观看记录仍在保存，请稍后重试" }
                }
                synchronized(retiredWrites) { retiredWrites.removeAll(retired.toSet()) }
                var values = prefs.all
                if (!prefs.getBoolean("portraitDefaultMigrated", false)) {
                    // 4.6.126 起手机模式默认竖屏；老版本默认横屏写入的 false 在这里一次性纠正。
                    // 迁移只做一次，之后用户主动关闭“始终竖屏播放”不会被再次覆盖。
                    prefs.edit()
                        .putBoolean("portraitDefaultMigrated", true)
                        .putBoolean("alwaysPortrait", true)
                        .commit()
                    values = prefs.all
                }
                var loaded = LibraryDisk.decode(values)
                if (!prefs.getBoolean("historyGateMigrated", false)) {
                    // 只清掉旧版本留下的“点开就走 / 首页自动预览”记录；看到第 2 集以后、
                    // 单集看完或至少看到 90% 的记录保留，避免误删真实追剧进度。
                    val snapshot = loaded.snapshot()
                    val kept =
                        snapshot.history.filter {
                            it.completed || it.episodeIndex > 0 ||
                                (it.duration > 0 && it.position * 10 >= it.duration * 9)
                        }
                    loaded = LibraryIndex(snapshot.copy(history = kept), loaded.updates())
                    prefs.edit()
                        .putBoolean("historyGateMigrated", true)
                        .putString("progress", LibraryDisk.history(kept))
                        .commit()
                }
                val now = System.currentTimeMillis()
                val cached = mutableMapOf<ContentType, CatalogPage>()
                val stamps = mutableMapOf<ContentType, Long>()
                val migration = homePrefs.edit()
                val oldKeys = mutableListOf<String>()
                ContentType.entries.forEach { type ->
                    val key = "home-${type.storedValue}"
                    val legacy = values[key] as? String
                    val raw = homePrefs.getString(key, null) ?: legacy.orEmpty()
                    CatalogSnapshot.decode(raw, now)?.let { page ->
                        cached[type] = page
                        stamps[type] = org.json.JSONObject(raw).getLong("savedAt")
                        if (!homePrefs.contains(key)) migration.putString(key, raw)
                    }
                    if (legacy != null) oldKeys += key
                }
                // Only remove legacy cache after the separate cache has been committed.
                if (oldKeys.isNotEmpty() && migration.commit()) {
                    prefs.edit().also { edit -> oldKeys.forEach(edit::remove) }.commit()
                }
                Triple(loaded to ViewingPreferences.decode(values), cached, stamps)
            }
            main.post {
                loading = false
                if (closed) {
                    readyCallbacks.clear()
                    errorCallbacks.clear()
                    return@post
                }
                val ready = readyCallbacks.toList()
                readyCallbacks.clear()
                val errors = errorCallbacks.toList()
                errorCallbacks.clear()
                result
                    .onSuccess { (loaded, cached, stamps) ->
                        index = loaded.first
                        viewing = loaded.second
                        homes.putAll(cached)
                        homeSavedAt.putAll(stamps)
                        ready.forEach { it() }
                    }
                    .onFailure { failure -> errors.forEach { it(failure) } }
            }
        }
    }

    private fun state(): LibraryIndex =
        checkNotNull(index) { "Load the local library before accessing it" }

    private fun put(key: String, value: Any?) {
        writes.submit(mapOf(key to { value }))
    }

    private fun persist(vararg keys: String) {
        val state = state()
        val batch = linkedMapOf<String, () -> Any?>()
        keys.forEach { key ->
            // Each lambda captures an immutable snapshot; JSON is built by the serial writer.
            batch[key] =
                when (key) {
                    "favorites" -> state.favorites().let { rows -> { LibraryDisk.series(rows) } }
                    "later" -> state.later().let { rows -> { LibraryDisk.series(rows) } }
                    "progress" -> state.history().let { rows -> { LibraryDisk.history(rows) } }
                    "favoriteUpdates" ->
                        state.updates().let { rows -> { LibraryDisk.updates(rows) } }
                    "searches" -> state.searches().let { rows -> { SearchHistory.encode(rows) } }
                    "watched" -> state.watched().let { ids -> { ids } }
                    "hidden" -> state.hidden().let { ids -> { ids } }
                    else -> error("Unknown library partition")
                }
        }
        writes.submit(batch)
    }

    fun favorites() = state().favorites()

    fun favorite(id: String) = state().favorite(id)

    fun later() = state().later()

    fun queued(id: String) = state().queued(id)

    fun history(): List<WatchProgress> = state().history()

    fun progress(id: String): WatchProgress? = state().progress(id)

    fun searches() = state().searches()

    fun watched(id: String) = state().watched(id)

    fun hidden() = state().hidden()

    fun favoriteUpdate(id: String) = state().favoriteUpdate(id)

    fun updatedFavorites() = state().updatedFavorites()

    fun favoriteLabel(id: String): String =
        favoriteUpdate(id)?.let {
            if (it.added > 0) "新增 ${it.added} 集 · 更新至 ${it.total} 集" else "更新至 ${it.total} 集"
        } ?: "尚未检查更新"

    fun toggle(series: Series) =
        state().toggle(series).also { persist("favorites", "favoriteUpdates") }

    fun toggleLater(series: Series) = state().toggleLater(series).also { persist("later") }

    fun save(progress: WatchProgress) {
        // 最近观看只收录“完整看完至少一集”的作品：首次记录必须是已播完的状态，
        // 之后的集数续播才可以继续更新。避免首页刷一刷、点开就走留下垃圾历史。
        val previous = state().progress(progress.series.id)
        if (progress.completed || previous != null) {
            // Keep the last completed episode while the next episode is already playing,
            // so recent history can say “第 N 集已看完 · 接着看第 N+1 集”.
            val normalized =
                progress.copy(
                    completedEpisode =
                        maxOf(
                            progress.completedEpisode,
                            previous?.completedEpisode ?: -1,
                            if (progress.completed) progress.episodeIndex else -1,
                        )
                )
            if (state().save(normalized)) persist("progress")
        }
    }

    fun setWatched(id: String, value: Boolean) {
        if (state().setWatched(id, value)) persist("watched")
    }

    fun hide(id: String) {
        state().hide(id)
        persist("hidden")
    }

    fun unhideAll() {
        state().unhideAll()
        persist("hidden")
    }

    fun rememberSearch(query: String, type: ContentType) {
        state().rememberSearch(query, type)
        persist("searches")
    }

    fun clearSearches() {
        state().clearSearches()
        persist("searches")
    }

    fun removeHistory(id: String) {
        state().removeHistory(id)
        persist("progress", "watched")
    }

    fun clearHistory() {
        state().clearHistory()
        persist("progress", "watched")
    }

    fun observeFavorite(id: String, count: Int, now: Long, acknowledge: Boolean = false) {
        if (state().observeFavorite(id, count, now, acknowledge)) persist("favoriteUpdates")
    }

    fun cachedHome(type: ContentType): CatalogPage? {
        state()
        val age = System.currentTimeMillis() - (homeSavedAt[type] ?: return null)
        return homes[type].takeIf { age in 0..7 * 24 * 60 * 60 * 1000L }
    }

    fun cacheHome(type: ContentType, items: List<Series>, hasMore: Boolean) {
        state()
        if (items.isEmpty()) return
        val now = System.currentTimeMillis()
        val retained = items.take(30).map { it.copy(description = it.description.take(1500)) }
        homes[type] = CatalogPage(retained, hasMore)
        homeSavedAt[type] = now
        homeWrites.submit(
            mapOf("home-${type.storedValue}" to { CatalogSnapshot.encode(retained, hasMore, now) })
        )
    }

    var maxQuality: Int
        get() = state().settings.quality
        set(value) {
            val next = PlaybackQuality.normalize(value)
            if (next != maxQuality) {
                state().settings = state().settings.copy(quality = next)
                put("quality", next)
            }
        }

    var autoNext: Boolean
        // 不再给用户选择：连续播放时自动下一集；暂停时播放器不会触发连播。
        get() = true
        set(value) {
            // 已移除开关，保留 setter 兼容旧备份/旧调用。
        }

    var contentType: ContentType
        get() = state().settings.type
        set(value) {
            if (value != contentType) {
                state().settings = state().settings.copy(type = value)
                put("contentType", value.storedValue)
            }
        }

    var playbackSpeed: Float
        get() = state().settings.speed
        set(value) {
            val next = PlaybackSpeed.normalize(value)
            if (next != playbackSpeed) {
                state().settings = state().settings.copy(speed = next)
                put("playbackSpeed", next)
            }
        }

    var frameMode: VideoFrameMode
        get() = state().settings.frame
        set(value) {
            if (value != frameMode) {
                state().settings = state().settings.copy(frame = value)
                put("frameMode", value.name)
            }
        }

    var videoRotation: Int
        get() = state().settings.rotation
        set(value) { val next = VideoRotation.normalize(value); if (next != videoRotation) { state().settings = state().settings.copy(rotation = next); put("videoRotation", next) } }
    internal var videoEnhance: VideoEnhanceMode
        get() = viewing.videoEnhance
        set(value) {
            if (value != videoEnhance) {
                viewing = viewing.copy(videoEnhance = value)
                put("videoEnhance", value.name)
            }
        }
    var alwaysShowProgress: Boolean
        get() = state().settings.alwaysShowProgress
        set(value) { if (value != alwaysShowProgress) { state().settings = state().settings.copy(alwaysShowProgress = value); put("alwaysShowProgress", value) } }
    /** 播放页左上角常驻分辨率角标：手机模式下快速确认“现在到底播的几 P”。 */
    var showResolution: Boolean
        get() = state().settings.showResolution
        set(value) {
            if (value != showResolution) {
                state().settings = state().settings.copy(showResolution = value)
                put("showResolution", value)
            }
        }
    fun snapshot() = state().snapshot()

    fun restore(incoming: BackupData, restoreSettings: Boolean) {
        val merged = LibraryBackup.merge(snapshot(), incoming, restoreSettings)
        index = LibraryIndex(merged, state().updates())
        persist(
            "favorites",
            "later",
            "progress",
            "watched",
            "hidden",
            "searches",
            "favoriteUpdates",
        )
        writes.submit(
            mapOf(
                "quality" to { merged.settings.quality },
                "playbackSpeed" to { merged.settings.speed },
                "autoNext" to { merged.settings.autoNext },
                "contentType" to { merged.settings.type.storedValue },
                "frameMode" to { merged.settings.frame.name },
                "videoRotation" to { merged.settings.rotation },
                "alwaysShowProgress" to { merged.settings.alwaysShowProgress },
                "showResolution" to { merged.settings.showResolution },
            )
        )
        flush()
    }

    /** 覆盖式恢复：用于“同步方式=覆盖”，不保留本机原有追剧/历史。 */
    fun replace(incoming: BackupData, restoreSettings: Boolean) {
        val data = if (restoreSettings) incoming else incoming.copy(settings = state().settings)
        index = LibraryIndex(data)
        persist(
            "favorites",
            "later",
            "progress",
            "watched",
            "hidden",
            "searches",
            "favoriteUpdates",
        )
        writes.submit(
            mapOf(
                "quality" to { data.settings.quality },
                "playbackSpeed" to { data.settings.speed },
                "autoNext" to { data.settings.autoNext },
                "contentType" to { data.settings.type.storedValue },
                "frameMode" to { data.settings.frame.name },
                "videoRotation" to { data.settings.rotation },
                "alwaysShowProgress" to { data.settings.alwaysShowProgress },
                "showResolution" to { data.settings.showResolution },
            )
        )
        flush()
    }

    /** Requests prompt background commit, without lifecycle-thread disk waits. */
    fun flush() {
        writes.flush()
        homeWrites.flush()
    }

    /**
     * Drain pending commits after Activity destruction; abrupt process death is still a boundary.
     */
    fun close() {
        if (closed) return
        closed = true
        readyCallbacks.clear()
        errorCallbacks.clear()
        loader.shutdown()
        synchronized(retiredWrites) {
            writes.close()
            homeWrites.close()
            retiredWrites += writes
            retiredWrites += homeWrites
        }
    }

    private fun commit(target: SharedPreferences, values: Map<String, () -> Any?>): Boolean {
        val edit = target.edit()
        values.forEach { (key, encode) ->
            when (val value = encode()) {
                null -> edit.remove(key)
                is String -> edit.putString(key, value)
                is Int -> edit.putInt(key, value)
                is Float -> edit.putFloat(key, value)
                is Boolean -> edit.putBoolean(key, value)
                is Set<*> -> edit.putStringSet(key, value.filterIsInstance<String>().toSet())
                else -> error("Unsupported library value")
            }
        }
        return edit.commit()
    }
}
