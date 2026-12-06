// SPDX-License-Identifier: GPL-3.0-only
package com.hongguotv.nativeapp

// TV 主页面入口：协调栏目切换、详情和正式播放；具体界面组件及数据请求由协作对象负责。

import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.content.Context
import android.content.Intent
import android.speech.RecognizerIntent
import android.speech.tts.TextToSpeech
import android.graphics.drawable.ColorDrawable
import android.content.pm.ActivityInfo
import android.graphics.Color
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.ConnectivityManager
import android.net.Uri
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.view.*
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.*
import androidx.core.view.WindowCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.*
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.upstream.DefaultBandwidthMeter
import androidx.media3.ui.PlayerView
import com.hongguotv.core.*
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import org.json.JSONObject
import kotlin.math.roundToInt

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
/** 软件性质与免责声明：测试版工具，不提供内容，版权归原权利人。 */
private val DISCLAIMER_TEXT = """
唐三果 · 测试版软件免责声明

一、软件性质
本软件为个人开发的非官方测试版工具，仅供技术学习、接口研究与个人测试使用，不构成任何商业产品或服务，也未在任何应用商店上架销售。

二、与官方无关
本软件与红果短剧、抖音、字节跳动及其关联公司不存在任何隶属、合作、授权、代理或背书关系，不代表官方立场，亦非官方版本。

三、内容来源与版权
本软件不存储、不制作、不转码、不分发任何音视频内容。所展示、播放的内容均来自第三方公开接口或网络地址，版权归原权利人所有。本软件不保证相关内容的合法性、准确性、完整性与可用性，也不对内容承担任何责任。

四、使用限制
请于下载或体验后 24 小时内自行删除本软件。不得将本软件用于商业用途、二次分发、付费传播或任何违法违规用途。因下载、安装、使用本软件产生的一切后果与法律责任，由使用者自行承担。

五、权利通知
如权利人认为本软件或其功能侵犯了您的合法权益，请通过项目仓库 Issues（https://github.com/jiaguoliang2022/hongguo）联系，我们将在核实后及时处理，包括但不限于移除相关功能或停止分发。

六、无担保
本软件按“现状”提供，不对可用性、稳定性、无错误、无中断作任何明示或默示担保。因使用或无法使用本软件造成的任何直接或间接损失，开发者不承担责任。

七、条款变更
本声明可能随版本更新调整，更新后随新版本一并生效。

继续使用本软件，即表示你已阅读、理解并同意上述全部条款。
""".trimIndent()

class MainActivity : Activity() {
    private val bg get() = TvStyle.background
    private val surface get() = TvStyle.surface
    private val accent get() = TvStyle.accent
    private val white get() = TvStyle.text
    private val muted get() = TvStyle.muted
    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newFixedThreadPool(3)
    private val repository = ContentRepository(playbackSession = PlaybackDeviceSession.shared)
    private val noticeCenter by lazy { NoticeCenter(this, repository.http) }
    private val phoneCatalog by lazy {
        PhoneControlCatalog(library, cloudAccount) { series, progress ->
            // Save while the old detail still identifies the playing episode.
            saveProgress()
            library.flush()
            releasePlayer()
            tvTools.close()
            openDetail(series, resume = true, cloudProgress = progress, fromPhone = true)
        }
    }
    private val phoneConsole by lazy {
        PhoneConsole(this, tvTools, phoneCatalog, ::phoneControl) { keyword, requestedPage, result ->
            saveProgress()
            releasePlayer()
            library.rememberSearch(keyword, ContentType.SHORT)
            searchDraft = keyword
            query = keyword
            submittedSearch = keyword
            collection = null
            tab = 7
            page = requestedPage
            catalog = result.items
            hasMore = result.hasMore
            catalogFocus = ""
            showCatalog(false)
        }
    }

    private fun preferenceJson(name: String): JSONObject {
        val out = JSONObject()
        getSharedPreferences(name, 0).all.forEach { (key, value) ->
            when (value) {
                is Boolean, is Int, is Long, is Float, is String -> out.put(key, value)
            }
        }
        return out
    }

    private fun applyPreferenceJson(name: String, source: JSONObject) {
        val edit = getSharedPreferences(name, 0).edit()
        val keys = source.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            when (val value = source.opt(key)) {
                is Boolean -> edit.putBoolean(key, value)
                is Int -> edit.putInt(key, value)
                is Long -> edit.putLong(key, value)
                is Double -> edit.putFloat(key, value.toFloat())
                is String -> edit.putString(key, value)
            }
        }
        edit.apply()
    }

    private var pendingReservationSeriesId: String? = null
    /** 解析失败后按容器嗅探重试过一次的剧集 ID，避免死循环。 */
    private var sniffEpisodeId: String? = null
    private var pendingReservationExport: String? = null
    private val reservationExportRequest = 9111
    private val reservationImportRequest = 9112
    private val reservations by lazy { ReservationBook(this) }
    private var remoteBadge: TextView? = null
    private val remoteBadgeHide = Runnable { remoteBadge?.visibility = View.GONE }

    /** 手机遥控／手机小智连上时在画面右上角露一个角标，让电视前的人知道现在是谁在操作。 */
    private fun flashRemoteBadge(label: String) {
        if (screen != "player" && screen != "detail" && screen != "catalog") return
        val badge =
            remoteBadge
                ?: TextView(this).apply {
                    textSize = UiType.snap(12f)
                    setTextColor(Color.WHITE)
                    gravity = Gravity.CENTER
                    setPadding(dp(12), dp(6), dp(12), dp(6))
                    background = TvStyle.shape(this@MainActivity, Color.argb(210, 20, 24, 30), Color.argb(60, 255, 255, 255), radius = TvStyle.RADIUS_FULL)
                    visibility = View.GONE
                }.also { view ->
                    root.addView(
                        view,
                        FrameLayout.LayoutParams(-2, -2).apply {
                            gravity = Gravity.TOP or Gravity.END
                            topMargin = dp(14)
                            rightMargin = dp(16)
                        },
                    )
                    remoteBadge = view
                }
        badge.text = label
        badge.visibility = View.VISIBLE
        badge.bringToFront()
        main.removeCallbacks(remoteBadgeHide)
        main.postDelayed(remoteBadgeHide, 4000L)
    }

    /** 预约状态面板：电视端没有文件选择器，导出备份提示去手机做；两端可局域网合并。 */
    private fun showReservationStatus() {
        val list = reservations.active()
        val body = column()
        body.addView(text("本机预约 ${list.size} 部", 15f, TvStyle.text).apply { typeface = TvType.strong })
        body.addView(
            text(
                if (list.isEmpty()) "还没有预约。进任意剧的详情页点「云预约」即可，无需登录红果账号。"
                else "上线后会在这台设备上弹通知；和手机同步一次（手机端「追剧同步」）就能两端一致。",
                13f, muted,
            ).apply { setPadding(0, dp(8), 0, dp(6)) },
        )
        list.take(10).forEach { body.addView(text("· ${it.title}", 13f, TvStyle.text)) }
        val scroll = android.widget.ScrollView(this).apply { addView(body) }
        android.app.AlertDialog.Builder(this)
            .setTitle("预约提醒")
            .setView(scroll)
            .setPositiveButton("立即检查") { _, _ ->
                Toast.makeText(this, "正在检查…", Toast.LENGTH_SHORT).show()
                io.execute {
                    runCatching { ReservationCenter.check(this) }
                    main.post { Toast.makeText(this, "检查完成", Toast.LENGTH_SHORT).show() }
                }
            }
            .setNegativeButton("关闭", null)
            .show()
    }

    /** 电视端“手机遥控”状态面板：有没有连上、地址是多少、服务是否在跑。 */
    private fun showPhoneLinkStatus() {
        val body = column()
        val running = phoneConsole.linkRunning
        val url = phoneConsole.linkUrl
        body.addView(
            text(if (running) "手机遥控服务已开启" else "手机遥控服务未开启", 15f, TvStyle.text).apply {
                typeface = TvType.strong
            },
        )
        body.addView(
            text(
                if (running) "地址：${url.orEmpty()}\n同一 Wi-Fi 下，手机打开「设置 → 手机遥控电视」会自动发现这台电视。"
                else "打开一次手机控制台即可开启；电视保持前台时服务会自己维持。",
                13f, muted,
            ).apply { setPadding(0, dp(8), 0, dp(6)) },
        )
        body.addView(
            text("最近连接：手机每次操作，电视右上角会露 4 秒提示。", 12f, muted),
        )
        val box = android.widget.ScrollView(this).apply { addView(body) }
        android.app.AlertDialog.Builder(this)
            .setTitle("手机遥控")
            .setView(box)
            .setPositiveButton("显示连接地址") { _, _ -> phoneConsole.show(null) }
            .setNegativeButton("关闭", null)
            .show()
    }

    private fun phoneControl(body: JSONObject): JSONObject {
        val action = body.getString("action")
        runOnUiThread {
            flashRemoteBadge(
                when (action) {
                    "search", "voice" -> "手机语音正在控制电视"
                    else -> "手机遥控中"
                }
            )
        }
        val active = screen == "player" && detail != null
        if (action == "status") return JSONObject()
            .put("active", active).put("title", if (active) detail?.series?.title.orEmpty() else "")
            .put("episode", if (active) episodeIndex + 1 else 0)
            .put("episodes", if (active) detail?.episodes?.size ?: 0 else 0)
            .put("episodeList", org.json.JSONArray(if (active) (1..(detail?.episodes?.size ?: 0)).toList() else emptyList<Int>()))
            .put("position", if (active) currentPosition() else 0)
            .put("duration", if (active) player?.duration?.coerceAtLeast(0) ?: 0 else 0)
            .put("playing", active && player?.isPlaying == true)
            .put("speed", library.playbackSpeed).put("quality", library.maxQuality)
            .put("scope", cloudAccount.historyScope).put("account", cloudAccount.accountLabel)
            .put("signedIn", cloudAccount.signedIn).put("accountStatus", cloudAccount.status)
            .put("message", phoneCatalog.message).put("reservation", phoneCatalog.reservationStatus())
            .put("catalogRevision", phoneCatalog.revision).put("favorite", phoneCatalog.favoriteStatus())
        if (action == "account") {
            tvTools.close()
            cloudAccount.show()
            return JSONObject().put("message", "请在电视完成账户操作")
        }
        if (action == "search" || action == "voice") {
            // 手机把语音转成文字或直接打字发过来，电视端直接进小智找剧，不再要求电视上有麦克风。
            val query = body.optString("value").trim()
            if (query.isBlank()) return JSONObject().put("error", "没听清，再说一次")
            runOnUiThread {
                if (aiFinderDialog?.isShowing == true && aiSendText != null) aiSendText?.invoke(query)
                else showAiFinder(query)
            }
            return JSONObject().put("message", "已在电视上搜索：$query")
        }
        if (action == "volume") {
            val audio = getSystemService(Context.AUDIO_SERVICE) as android.media.AudioManager
            audio.adjustStreamVolume(
                android.media.AudioManager.STREAM_MUSIC,
                if (body.optInt("value") >= 0) android.media.AudioManager.ADJUST_RAISE
                else android.media.AudioManager.ADJUST_LOWER,
                0,
            )
            return JSONObject().put("message", "已调整音量")
        }
        if (action == "key") {
            val key = when (body.getString("value")) {
                "up" -> KeyEvent.KEYCODE_DPAD_UP
                "down" -> KeyEvent.KEYCODE_DPAD_DOWN
                "left" -> KeyEvent.KEYCODE_DPAD_LEFT
                "right" -> KeyEvent.KEYCODE_DPAD_RIGHT
                "ok" -> KeyEvent.KEYCODE_DPAD_CENTER
                "back" -> KeyEvent.KEYCODE_BACK
                "menu" -> KeyEvent.KEYCODE_MENU
                "home" -> KeyEvent.KEYCODE_HOME
                else -> throw IllegalArgumentException("Unknown key")
            }
            for (event in listOf(KeyEvent(KeyEvent.ACTION_DOWN, key), KeyEvent(KeyEvent.ACTION_UP, key))) {
                if (!tvTools.dispatchPhoneKey(event) && !cloudAccount.dispatchPhoneKey(event)) dispatchKeyEvent(event)
            }
            return JSONObject().put("message", "已发送遥控指令")
        }
        if (action == "syncExport") {
            val payload =
                JSONObject()
                    .put("data", LibraryBackup.encode(library.snapshot()))
                    .put("danmaku", preferenceJson("social"))
                    .put("appearance", preferenceJson("appearance"))
                    .put("deviceName", DeviceLink.deviceName())
                    .put("exportedAt", System.currentTimeMillis())
            if (payload.toString().toByteArray(Charsets.UTF_8).size > 900 * 1024)
                return JSONObject().put("error", "本机记录过大，请先清理搜索历史后再同步")
            return payload
        }
        if (action == "reservations") {
            // 手机与电视的预约账本在局域网内直接合并，不经过任何服务器。
            val count = runCatching { reservations.merge(body.optString("data")) }
                .getOrDefault(reservations.active().size)
            runOnUiThread { flashRemoteBadge("已同步预约") }
            return JSONObject().put("data", reservations.export()).put("count", count)
        }
        if (action == "syncImport") {
            val incoming = LibraryBackup.decode(body.getString("data"))
            if (body.optBoolean("overwrite", false)) library.replace(incoming, true)
            else library.restore(incoming, true)
            body.optJSONObject("danmaku")?.let { applyPreferenceJson("social", it) }
            body.optJSONObject("appearance")?.let { applyPreferenceJson("appearance", it) }
            return JSONObject().put("message", "已同步到电视")
        }
        if (!active) return JSONObject().put("error", "请先选择剧目并在电视播放；首页可使用方向遥控")
        when (action) {
            "pause" -> requestPlayback(false)
            "resume" -> requestPlayback(true)
            "previous" -> skipEpisode(-1)
            "next" -> skipEpisode(1)
            "seek" -> {
                if (!playbackReady) return JSONObject().put("error", "播放器尚未准备完成")
                seekTo(body.getLong("value").coerceIn(0, player?.duration?.coerceAtLeast(0) ?: 0))
            }
            "backward", "forward" -> {
                if (!playbackReady) return JSONObject().put("error", "播放器尚未准备完成")
                seekTo(currentPosition() + if (action == "forward") 15000 else -15000)
            }
            "episode" -> {
                val index = body.getInt("value") - 1
                require(index in detail!!.episodes.indices)
                playEpisode(index)
            }
            "speed" -> {
                val speed = body.getDouble("value").toFloat()
                require(speed in PlaybackSpeed.options)
                library.playbackSpeed = speed
                player?.setPlaybackSpeed(speed)
            }
            "quality" -> {
                val quality = body.getInt("value")
                require(quality in PlaybackQuality.options)
                if (library.maxQuality != quality || softwareQualityLimitedSeries != null) {
                    softwareQualityLimitedSeries = null
                    qualityPinnedByUser = true
                    library.maxQuality = quality
                    playEpisode(episodeIndex, currentPosition(), player?.playWhenReady ?: requestedAutoplay)
                }
            }
            else -> throw IllegalArgumentException("Unknown command")
        }
        return JSONObject().put("message", "已执行")
    }

    // 榜单专用并行加载通道：最多四榜各自在途、互不取消，与全局单飞 work() 隔离。
    private val rankWorker = Executors.newFixedThreadPool(3)
    private val networkCleanup = Executors.newSingleThreadExecutor()
    private val prefetchWorker = Executors.newSingleThreadExecutor()
    private var prefetchHttp: okhttp3.OkHttpClient? = null
    private var playbackHttp: okhttp3.OkHttpClient? = null

    // 伴机兜底（bytevc2 锁定集）：会话与尝试标记随每次 playEpisode 重置。
    private var relayAttempted = false
    // VVC（H.266）锁定集：电视/盒子没有任何解码器，重试和软解都没意义，只能往后跳。
    private var vvcSkipFrom: Int? = null
    private var vvcSkipCount = 0
    private var relaySessionId: String? = null
    private var relaySlowCount = 0
    private var relaySlowHintShown = false
    private var relaySpeedWatch: Runnable? = null
    private val relayStore by lazy { RelayStore(this) }
    private val relayHttp: okhttp3.OkHttpClient by lazy {
        okhttp3.OkHttpClient.Builder()
            .connectTimeout(2, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            .callTimeout(8, TimeUnit.SECONDS)
            .build()
    }
    private val preparedNext =
        PreparedSlot<OpenedStream>({ android.os.SystemClock.elapsedRealtime() })
    private val recentPlaybackSources = PlaybackSourceCache()
    private var prefetchJob: java.util.concurrent.Future<*>? = null
    private var prefetchScope: RequestScope? = null

    private data class PendingEpisodePreparation(
        val key: String,
        val ticket: Long,
        val job: java.util.concurrent.Future<*>,
        val scope: RequestScope,
        val http: okhttp3.OkHttpClient,
    )

    private var promotedPreparation: PendingEpisodePreparation? = null
    private var lastPlaybackFailure = ""
    private var lastPlaybackDetail: String? = null
    private var autoRecoveredPlay = false
    private var queuedNext: OpenedStream? = null
    private var queuedHttp: okhttp3.OkHttpClient? = null
    private var queuedEpisode = -1
    private var episodeDuration = 0L
    private var prefetchedFor = ""
    private var readySince = 0L
    private lateinit var artwork: ArtworkLoader
    private var gradualPreloader: GradualPreloader? = null

    private fun startGradualPreloading() {
        if (gradualPreloader != null) return
        val warmer = GradualPreloader(allowed = {
            foreground && library.isLoaded && workJob?.isDone != false &&
                screen == "catalog" && !rankBrowser.isRefreshing(rankBrowser.board) &&
                (homeFeed?.canWarmCatalog() ?: true)
        })
        gradualPreloader = warmer
        fun extra(rows: List<Series>) {
            main.post {
                rows.take(6).forEach { item -> warmer.enqueue("cover:${item.id}") { artwork.warm(item.cover) } }
                rows.take(2).forEach { item -> warmer.enqueue("detail:${item.id}") { repository.warmDetail(item.id) } }
            }
        }
        warmer.enqueue("rank:ALL:1") { extra(repository.warmRankPage(RankBoard.ALL, 1).items) }
        warmer.enqueue("discovery") { extra(repository.warmDiscovery().items) }
        for (page in 2..5) warmer.enqueue("rank:ALL:$page") { repository.warmRankPage(RankBoard.ALL, page) }
        RankBoard.entries.filter { it != RankBoard.ALL }.forEach { board ->
            warmer.enqueue("rank:$board:1") { extra(repository.warmRankPage(board, 1).items) }
        }
        // One page per slot instead of fetching five pages and all covers in a startup burst.
        for (page in 2..5) RankBoard.entries.filter { it != RankBoard.ALL }.forEach { board ->
            warmer.enqueue("rank:$board:$page") { repository.warmRankPage(board, page) }
        }
        warmer.resume()
    }


    private data class DeferredUi(val apply: () -> Unit, val discard: () -> Unit = {})

    private var deferredWork: DeferredUi? = null
    private var initialCatalogPending = true
    private var restoreStoppedPage = false
    // 数据还没加载完就按返回：先记下来，等加载完只做「回到发现」，绝不直接退到桌面。
    private var backWhileLoading = false
    // 冷启动/重建时，系统会先把上一张任务快照（可能是详情页）盖在屏幕上，
    // 这时按返回打到的是还没画出来的新实例，直接退后台就等于「从详情页一路退到桌面」。
    // 首帧真正画出来之前，返回键先吞掉。
    private var startupVeilPending = true
    // 冷启动（新进程/新实例）后的第一次返回只负责「落回发现」，不退后台：
    // 杀进程重进时系统会先盖着上一张详情页快照，这时一按返回就退桌面，看起来像详情页的返回失效。
    private var coldStartFirstBack = false
    // 手机在「发现」页再按返回：第一次只提示「再按一次返回退出」，2 秒内第二次直接退出进程，
    // 不再 moveTaskToBack 缩到后台（用户反馈缩后台等于「退不干净」）。
    private var exitBackAt = 0L
    private val exitBackWindowMs = 2000L
    private var pendingDetail: Series? = null
    // 仅在当前详情中保留云端续播信息，并按账号会话隔离，不预先导入本机历史。
    private var detailCloudProgress: CloudProgress? = null
    private var detailCloudScope = -1
    private var pendingOfflineSeriesId: String? = null
    private var pendingOfflineEpisodeId: String? = null

    companion object {
        const val EXTRA_OFFLINE_SERIES_ID = "offline_series_id"
        const val EXTRA_OFFLINE_EPISODE_ID = "offline_episode_id"

        /** 宽度对不上时只补一次 recreate，避免任何情况下反复重建。 */
        private val layoutWidthResynced = java.util.concurrent.atomic.AtomicBoolean(false)
    }

    private var seasonGeneration = 0
    private var seasonBanner: TextView? = null
    private var nextSeasonWork: RelatedWork? = null
    private var seasonSuppressed = false
    private var seasonPending = false
    private var detailAutoplay = true
    private var libraryLoadError: Throwable? = null
    private var workScope: RequestScope? = null
    private var workJob: java.util.concurrent.Future<*>? = null
    private var playerListener: Player.Listener? = null
    private lateinit var playbackTitle: TextView
    private lateinit var playbackMeta: TextView
    /** 手机播放器顶部「返回 + 集数 + 小窗 + 选集」整行；PiP 里要整行收起。 */
    private var phoneHeader: View? = null
    private var speedChip: TextView? = null
    private var homePlayback = false
    private var directPlayback = false
    private var phonePlayback = false
    private var collection: String? = null
    private var hotContentType = ContentType.COMIC
    private var collectionReturn: CatalogState? = null
    private var collectionFocus = ""
    private var collectionBack: View? = null
    private val pageSize = 20
    private var continuousCatalog: ContinuousCatalogView? = null
    private val continuousPositions = linkedMapOf<String, ContinuousCatalogView.Position>()
    private var continuousKey = ""
    private var catalogScroll: ScrollView? = null
    private var catalogBody: LinearLayout? = null
    private var homePosition: HomeScreen.Position? = null
    private var catalogPageKey = ""
    private val scrollPositions = mutableMapOf<String, Int>()
    private var pendingCatalogScrollY: Int? = null
    private var catalogInfiniteLoading = false
    private var homeMoreLoading = false
    private val catalogCards = linkedMapOf<String, View>()
    private val cardImages = linkedMapOf<String, Pair<ImageView, String>>()
    private var prefetchAttemptAt = 0L
    private var prefetchAttempts = 0
    @Volatile private var sourceUpdateRunning = false
    @Volatile private var sourceCheckRunning = false
    private val homeFeedState = DramaFeedState()
    private var homeFeed: HomeFeedScreen? = null
    private var directFeedOverlay: View? = null
    private var directFeedSuppressed = false
    private var catalogShell: CatalogShell? = null
    private var homeFeedIdentity = ""
    private var homeScreen: HomeScreen? = null
    private var selectionPreview: SeriesPreview? = null
    private var homeFromCache = false
    private var homeUpdateCount = 0
    private var launchStarted = android.os.SystemClock.elapsedRealtime()
    private val activityStarted = launchStarted
    private var homeContentLogged = false
    private lateinit var library: Library
    private lateinit var deviceConsole: DeviceConsole
    private lateinit var contentHost: FrameLayout
    private var syncEntryChip: TextView? = null
    private var searchDraft: String? = null
    private var searchSuggestions: SearchSuggestionsView? = null
    private var searchEditState: TvSearchPanel.EditState? = null
    private var tvSearchPanel: TvSearchPanel? = null
    private var submittedSearch: String? = null
    private val discoveryBrowser = DiscoveryBrowserState()
    private var discoveryScreen: DiscoveryScreen? = null
    private var rankingScreen: RankingScreen? = null
    private lateinit var tvTools: TvTools
    private lateinit var updater: AppUpdater

    private data class DetailVisit(
        val detail: Detail,
        val episode: Int,
        val group: Int,
        val cloudProgress: CloudProgress?,
        val cloudScope: Int,
    )

    private val detailTrail = java.util.ArrayDeque<DetailVisit>()
    private var relatedSection: RelatedWorksView? = null
    private var producerDialog: ProducerWorksDialog? = null
    private var accountFavoriteButton: TextView? = null
    private var reservationOnline = true
    private var notificationPermissionAsked = false
    private val reservationFilters = mutableListOf<View>()
    private var accountHistoryScope = 0
    private lateinit var cloudAccount: AccountController
    private lateinit var mediaSession: TvMediaSession
    private val sleepTimer = SleepTimer { android.os.SystemClock.elapsedRealtime() }
    private var sleepStopped = false
    private var playerView: PlayerView? = null
    private var touchController: PlayerTouchController? = null
    /** API 33+ 手势返回回调，持有强引用以便 onDestroy 注销。 */
    private var backInvokedCallback: Any? = null
    private var gestureHud: TextView? = null
    private var savedScreenBrightness = -1f
    private var panelAutoHide: Runnable? = null
    private val bufferingIndicator = PlaybackBufferingIndicator(main) { visible ->
        playerView?.setShowBuffering(if (visible) PlayerView.SHOW_BUFFERING_ALWAYS else PlayerView.SHOW_BUFFERING_NEVER)
    }
    private val social by lazy {
        TvSocial(
            this,
            { player },
            {
                if (screen == "player" || screen == "detail")
                    detail?.let { data ->
                        data.episodes.getOrNull(episodeIndex)?.let { data.series.id to it }
                    }
                else null
            },
        ).also { it.onAreaChanged = { main.post { syncDanmakuBand() } } }
    }
    private lateinit var favoriteMonitor: FavoriteMonitor
    private val favoriteBadges = mutableMapOf<String, TextView>()
    private var favoriteStatus: TextView? = null
    private var favoriteCheck: TextView? = null
    private var homeUpdates: TextView? = null
    private val resumeCards = mutableListOf<View>()
    private var episodePanel: EpisodePanel? = null
    /** 选集面板打开时临时收起的 HUD 元素（标题/进度/提示/按钮行），关闭时恢复。 */
    private val panelHiddenViews = mutableListOf<View>()
    // 播放失败后的自动恢复预算：1s / 2.5s / 5s 快段，之后进入 15s 起的慢段。
    private val recovery = RecoveryBudget()
    private var retryPending = false
    private var autoRecovery = false
    private var recoveryScheduledAt = 0L
    private var recoveryDelayMillis = 0L

    /**
     * 恢复等待期的逐秒倒计时（issue #41 后续）：慢段单次等待最长 105 秒，静态文案看起来像死机。
     * 只按剩余毫秒刷新文本，调度权仍在 scheduleRecovery/retryRunnable；remaining 归零即停，
     * 由 retryRunnable 接管。
     */
    private val recoveryCountdown =
        object : Runnable {
            override fun run() {
                if (!retryPending) return
                val remaining =
                    recoveryScheduledAt + recoveryDelayMillis - android.os.SystemClock.uptimeMillis()
                if (remaining <= 0) return
                showRecoveryStatus(remaining)
                main.postDelayed(this, 1000)
            }
        }
    private var startPosition = 0L
    private var retryPosition = 0L
    private var requestedAutoplay = true
    private var waitingForFirstFrame = false
    private var hideAutoplayOverlay = false
    /** 自动换集/无缝连播时，首帧后不要主动弹控制条。 */
    private var suppressControlsUntilFirstFrame = false
    private var recoveryDisplayActive = false
    private var allowSlowRecovery = false
    private var waitForEmptyPlaybackModels = false
    private val slowRecoveryAllowed get() = allowSlowRecovery || waitForEmptyPlaybackModels
    private var playbackPreparationUntil = 0L
    private var recoveryAction: TextView? = null
    private var retryAutoplay = true
    private var foreground = false
    private lateinit var connectivity: ConnectivityManager
    private var networkRegistered = false
    private val networkCallback =
        object : ConnectivityManager.NetworkCallback() {
            private fun changed() {
                main.post {
                    phoneConsole.networkChanged()
                    if (networkAvailable() && aiFinderDialog?.isShowing == true &&
                        aiAgent?.isReady != true
                    ) {
                        aiAgent?.reconnectNow()
                    }
                    if (connectivity.isActiveNetworkMetered || !networkAvailable()) cancelPrefetch()
                    if (foreground && screen == "player" && playError && autoRecovery)
                        scheduleRecovery()
                }
            }

            override fun onAvailable(network: Network) {
                changed()
            }

            override fun onLost(network: Network) {
                changed()
            }

            override fun onCapabilitiesChanged(
                network: Network,
                capabilities: NetworkCapabilities,
            ) {
                changed()
            }

            override fun onBlockedStatusChanged(network: Network, blocked: Boolean) {
                changed()
            }
        }
    private val retryRunnable = Runnable {
        retryPending = false
        if (foreground && screen == "player" && playError && autoRecovery) {
            if (!networkAvailable()) scheduleRecovery()
            else if (!slowRecoveryAllowed && android.os.SystemClock.elapsedRealtime() >= playbackPreparationUntil) scheduleRecovery()
            else if (recovery.consume()) {
                android.util.Log.i(
                    "HongguoTV",
                    "Automatic playback recovery ${recovery.attempts}/${recovery.total} at ${retryPosition}ms",
                )
                autoRecoveredPlay = true
                playEpisode(episodeIndex, retryPosition, retryAutoplay, recovering = true)
            }
        }
    }
    private lateinit var root: FrameLayout
    private var rebuildVeil: ImageView? = null
    private var rebuildVeilBitmap: Bitmap? = null
    private var modeRescueChip: TextView? = null
    private var modeRescueShown = false
    private var generation = 0
    private var screen = "catalog"
    private var tab = 0
    private var exitConfirmDialog: Dialog? = null
    /** 长按返回键退出的延时任务，松手即取消。 */
    private val longBackExitRunnable = Runnable {
        if (!library.longBackExit || phoneUi() || screen != "catalog" || tab != 0) return@Runnable
        exitApp()
    }
    /** 电视首页「小智 AI」胶囊：连上智能体后变绿。 */
    private var aiEntryChip: View? = null
    private var xiaozhiOnline = false
    private var startupApplied = false
    private var settingsAccountStatus: TextView? = null
    private var settingsGroup = 0
    private var phoneSettingsDetail: Int? = null
    private val settingsPositions = IntArray(6)
    private var settingsSidebar = emptyList<View>()
    private var settingsRows = emptyList<View>()
    private val webDav by lazy { WebDavSync(getSharedPreferences("webdav-v1", 0)) }
    private var pendingBackupExport: String? = null
    private var pendingLogExport: String? = null
    private var lastAutoSyncAt = 0L
    private val backupExportRequest = 9101
    private val backupImportRequest = 9102
    private val logExportRequest = 9103
    private var page = 1
    private var query = ""
    private var catalog = emptyList<Series>()
    private var hasMore = false
    private var catalogFocus = ""

    /** 点开剧集时，先把被点卡片上已经显示的海报当成详情页首屏，避免中间几百毫秒只有黑底。 */
    private var tapPoster: android.graphics.drawable.Drawable? = null

    private data class CatalogState(
        val page: Int,
        val items: List<Series>,
        val hasMore: Boolean,
        val ranking: ComicRanking?,
    )

    private val rankBrowser = RankBrowserState()
    private var ranking: ComicRanking? = null
    private var rankRefresh: View? = null
    private var rankSubtitle: TextView? = null
    private val tabState = mutableMapOf<Int, CatalogState>()
    private val tabFocus = mutableMapOf<Int, String>()
    private val nav = mutableListOf<View>()
    private val typeButtons = mutableMapOf<ContentType, View>()
    private var searchInput: View? = null
    private var searchButton: View? = null
    private val searchActions = mutableListOf<View>()
    private var historyManage: View? = null
    private var detail: Detail? = null
    private var episodeIndex = 0
    private var group = 0
    private var synopsisExpanded = false
    private var player: ExoPlayer? = null
    private var playerDiagnostics: PlaybackDiagnostics? = null
    private var video: RemoteVideo? = null
    private var playbackReady = false
    private var pausedForLifecycle = false
    /** 画中画小窗可见时，播放器、媒体会话和弹幕都不应该跟着 Activity 的 onPause 停掉。 */
    private var pipActive = false
    /** 已请求进入画中画：部分机型先回调 onPause 再回调 onPictureInPictureModeChanged。 */
    private var pipRequested = false
    /** onPause 前是否真的在播；用于修正“先 onPause 后 PiP 回调”的机型。 */
    private var wasPlayingBeforeLifecyclePause = false
    private var playIntentBeforePip = false
    private lateinit var hud: LinearLayout
    private lateinit var debugHud: TextView
    private var seekHint: TextView? = null
    private var persistentBar: ProgressBar? = null
    private lateinit var playbackText: TextView
    private lateinit var progressBar: SeekBar
    private var userSeeking = false
    private lateinit var controls: LinearLayout
    private var panel = false
    // Consume the entire shortcut press, even when ACTION_DOWN opens a focusable panel.
    private val playerShortcutKeys = mutableSetOf<Int>()
    private var playerBackDownTime: Long? = null
    private var playerFullscreenChip: TextView? = null
    // 播放页当前是否处于横屏全屏。不能只看 resources.configuration：系统转屏是异步的，
    // 连点时 configuration 还没翻，按钮就会一直「请求横屏」，横屏后再点也退不回来。
    private var playbackLandscape = false
    private var pendingEpisodeTarget: Int? = null
    private var pendingEpisodeSwitch: Runnable? = null
    private var automaticEpisodeFrom = -1
    private var automaticEpisodeAt = -1L

    private fun cancelEpisodeSwitch() {
        pendingEpisodeSwitch?.let(main::removeCallbacks)
        pendingEpisodeSwitch = null
        pendingEpisodeTarget = null
    }

    private fun playerModalOpen() =
        tvTools.showing || relayDialog != null || social.showing

    private fun playerControlsOpen() =
        panel || playError || recoveryDisplayActive ||
            (controls.visibility == View.VISIBLE && controls.childCount > 0)

    private var playbackClock: TextClock? = null
    // 控制条收起后仍保留在左上角的播放信息（剧名 / 集数 / 网速 / 时间）。
    private var playbackInfo: LinearLayout? = null
    private var infoTitle: TextView? = null
    private var infoEpisode: TextView? = null
    private var infoSpeed: TextView? = null
    private var infoClock: TextView? = null
    private var bandwidthMeter: DefaultBandwidthMeter? = null
    private val infoClockFormat = SimpleDateFormat("HH:mm", Locale.getDefault())
    private var transportPlay: TextView? = null
    private var playerFavoriteChip: TextView? = null
    private var sleepButton: TextView? = null
    private var relayDialog: AlertDialog? = null
    private var pendingSeek: Long? = null
    private var playError = false
    private var lastSaved = 0L
    private var quality = ""
    private var attemptedQuality = 0
    private var currentTrack: VideoTracks.Track? = null
    private var currentRendition: Rendition? = null
    /** 最近一次打开的片源直链：ExoPlayer 解不了时交给 MPV 内核兜底。 */
    private var lastOpenedMpvUrl: String? = null
    private var currentTiers: List<Rendition> = emptyList()
    private var autoDowngrades = 0
    /** 控制条上的清晰度胶囊：永远显示“实际在播”的档位，不是设置里的目标值。 */
    private var playerQualityChip: TextView? = null
    /** 左上角常驻分辨率角标，设置里可关。 */
    private var playerResolutionBadge: TextView? = null
    /** 手机竖屏的横竖切换按钮：挪到右上角，底部胶囊在竖屏够不到。 */
    private var phoneFullscreenChip: TextView? = null
    /**
     * 因为"解码跟不上"临时降过清晰度的剧集。
     *
     * 以前按单集记：第一集 1080P 掉帧降到 720P，第二集又从头 1080P 再掉帧再降，
     * 用户看到的就是"第一集 1080、第二集 720"来回跳。现在按整部剧记，一降到底、本剧内保持一致。
     */
    private var softwareQualityLimitedSeries: String? = null

    /** 用户手动选过清晰度：之后只按他选的播，不再自动降级。 */
    private var qualityPinnedByUser = false

    /** "本机最高可播 xxP"这类提示，每部剧只说一次。 */
    private var qualityNoticeSeries: String? = null
    /** 本集高清没拿到的原因（片源最高 / 取流失败），用于如实解释清晰度。 */
    private var currentHdNote: String? = null
    private val stallGuard = PlaybackStallGuard()
    private var lastPlaybackDiagnosticAt = 0L
    private val tick =
        object : Runnable {
            override fun run() {
                if (!foreground || isDestroyed) return
                if (screen == "player") {
                    if (sleepTimer.poll()) stopForSleep()
                    updateClock()
                    updatePlaybackInfo()
                    updateDebugHud()
                    if (hud.visibility == View.VISIBLE || library.alwaysShowProgress) updatePlaybackText()
                    maybePrefetch()
                    maybePrepareSeason()
                    updateSeasonBanner()
                    val now = android.os.SystemClock.elapsedRealtime()
                    if (android.util.Log.isLoggable("HGPlayback", android.util.Log.DEBUG) && now - lastPlaybackDiagnosticAt >= 1000) {
                        player?.let { p ->
                            val video = p.videoDecoderCounters?.also { it.ensureUpdated() }
                            val audio = p.audioDecoderCounters?.also { it.ensureUpdated() }
                            android.util.Log.d("HGPlayback",
                                "tMs=$now dropped=${video?.droppedBufferCount} skipped=${video?.skippedOutputBufferCount}" +
                                    " size=${p.videoSize.width}x${p.videoSize.height} state=${p.playbackState} playing=${p.isPlaying}" +
                                    " suppressed=${p.playbackSuppressionReason} position=${p.currentPosition} buffered=${p.totalBufferedDuration}" +
                                    " audio=${audio?.renderedOutputBufferCount} audioQueued=${audio?.queuedInputBufferCount}" +
                                    " audioMime=${p.audioFormat?.sampleMimeType} audioRate=${p.audioFormat?.sampleRate}" +
                                    " audioChannels=${p.audioFormat?.channelCount} video=${video?.renderedOutputBufferCount}")
                        }
                        lastPlaybackDiagnosticAt = now
                    }
                    player?.let { p ->
                        val frames = p.videoDecoderCounters?.renderedOutputBufferCount
                        if (stallGuard.offer(
                            episodeId = detail?.episodes?.getOrNull(episodeIndex).orEmpty(),
                            now = now,
                            frames = frames,
                            eligible = playbackReady && !waitingForFirstFrame && !playError &&
                                pendingSeek == null && p.isPlaying && root.hasWindowFocus() &&
                                p.playbackState == Player.STATE_READY && p.totalBufferedDuration >= 5000,
                        )) {
                            playerFailure(PlaybackException(
                                "视频解码停滞，正在尝试兼容恢复", null,
                                PlaybackException.ERROR_CODE_DECODING_FAILED,
                            ))
                        }
                    }
                    if (player?.isPlaying == true && now - lastSaved > 5000) {
                        saveProgress()
                        lastSaved = now
                    }
                    // 小窗的系统播放/暂停与全屏键依赖最新的媒体会话状态。
                    if (inPip()) syncMediaSession()
                }
                if (screen != "player") stallGuard.suspendObservation()
                main.postDelayed(this, 1000)
            }
        }
    // 播放页控制层看门狗：不管是暂停/播放、快进、切倍速、关掉选择器还是遥控器乱按，
    // 只要 5 秒内没有任何操作，就统一收层。之前靠每条路径各自 postDelayed，
    // 漏排一次菜单就永久挂着。
    private var playerUiTouchAt = 0L

    private fun markPlayerUiInteraction() {
        playerUiTouchAt = SystemClock.elapsedRealtime()
    }

    private var playerUiWatchdogRunning = false

    private val playerUiWatchdog =
        object : Runnable {
            override fun run() {
                if (screen != "player") {
                    playerUiWatchdogRunning = false
                    return
                }
                playerUiWatchdogRunning = true
                val idle = SystemClock.elapsedRealtime() - playerUiTouchAt
                if (library.autoHideControls && idle >= library.playerAutoHideSeconds * 1000L &&
                    !playerModalOpen() && episodePanel == null && !playError &&
                    !waitingForFirstFrame && !recoveryDisplayActive
                ) {
                    // 超时无条件收：播放/暂停、手机/电视都一致，不再被残留的自动连播标记挡住。
                    if (panel) hidePanel()
                    if (hud.visibility == View.VISIBLE) hidePlaybackOverlay()
                }
                main.postDelayed(this, 600L)
            }
        }

    private fun ensurePlayerUiWatchdog() {
        if (!playerUiWatchdogRunning) main.postDelayed(playerUiWatchdog, 600L)
    }

    private val hideHud = Runnable {
        // 暂停后重新播放也必须按计时收层：只认“控制层是否被占用”，不再要求正在播放。
        if (screen == "player" && !playerModalOpen() && episodePanel == null && !waitingForFirstFrame &&
            !playError && !recoveryDisplayActive
        ) hidePlaybackOverlay()
    }
    private val seekRunnable = Runnable {
        pendingSeek?.let { player?.seekTo(it) }
        pendingSeek = null
    }

    private fun dp(value: Number) = (value.toFloat() * resources.displayMetrics.density).toInt()

    private fun statusBarInset(): Int {
        val id = resources.getIdentifier("status_bar_height", "dimen", "android")
        return if (id > 0) resources.getDimensionPixelSize(id) else dp(24)
    }

    /** 全屏弹层铺到状态栏后面时，内容自己要空出的顶部高度（状态栏 + 挖孔取大者）。 */
    private fun overlayTopInset(): Int {
        val windowTop =
            ViewCompat.getRootWindowInsets(root)
                ?.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
                ?.top ?: 0
        return maxOf(statusBarInset(), windowTop)
    }

    /** 页面重建前先把当前画面盖住，避免清空列表到新海报解码之间露出一帧纯黑。 */
    private fun holdFrameForRebuild() {
        if (screen != "catalog" || root.width <= 0 || root.height <= 0) return
        rebuildVeil?.let { old ->
            (old.parent as? ViewGroup)?.removeView(old)
            old.setImageDrawable(null)
        }
        rebuildVeilBitmap?.takeIf { !it.isRecycled }?.recycle()
        rebuildVeilBitmap = null
        val snapshot =
            runCatching {
                Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888).also { bitmap ->
                    root.draw(Canvas(bitmap))
                }
            }.getOrNull() ?: return
        val veil =
            ImageView(this).apply {
                setImageBitmap(snapshot)
                scaleType = ImageView.ScaleType.FIT_XY
                isClickable = true
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
        rebuildVeil = veil
        rebuildVeilBitmap = snapshot
        root.addView(veil, FrameLayout.LayoutParams(-1, -1))
        veil.postDelayed(
            {
                if (rebuildVeil === veil) {
                    (veil.parent as? ViewGroup)?.removeView(veil)
                    veil.setImageDrawable(null)
                    if (rebuildVeilBitmap === snapshot) rebuildVeilBitmap = null
                    if (!snapshot.isRecycled) snapshot.recycle()
                    rebuildVeil = null
                }
            },
            320,
        )
    }

    /** 手机全屏下分类页顶栏的避让高度：同时避让状态栏与居中摄像头挖孔。 */
    private fun phoneTopSafeInset(): Int {
        val windowTop =
            ViewCompat.getRootWindowInsets(root)
                ?.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
                ?.top ?: 0
        return maxOf(statusBarInset(), windowTop, dp(40))
    }

    private fun widthDp() = resources.displayMetrics.widthPixels / resources.displayMetrics.density

    private fun lp(
        w: Int = LinearLayout.LayoutParams.MATCH_PARENT,
        h: Int = LinearLayout.LayoutParams.WRAP_CONTENT,
    ) = LinearLayout.LayoutParams(w, h)

    private fun rounded(color: Int, border: Int = Color.TRANSPARENT) =
        TvStyle.shape(this, color, border)

    private fun text(value: String, size: Float = 16f, color: Int = white) =
        TvTextView(this).apply {
            val resolved = UiType.snap(size)
            text = value
            textSize = resolved
            setTextColor(color)
            includeFontPadding = false
            setLineSpacing(0f, if (resolved >= UiType.HEADING) 1.2f else 1.32f)
            if (resolved >= UiType.TITLE) {
                letterSpacing = -0.035f
                typeface = TvType.display
            }
        }

    private fun column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

    private fun row() =
        LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

    private fun focusStyle(view: View, selected: Boolean = false) {
        view.id = View.generateViewId()
        view.isSelected = selected
        // 触摸界面下按钮不再抢焦点：否则鼠标/触屏第一下只会点亮焦点，第二下才生效。
        val touch = phoneUi()
        view.isFocusable = !touch
        view.isFocusableInTouchMode = false
        fun paint(focused: Boolean) {
            view.background = TvStyle.card(this, focused, selected)
        }
        paint(false)
        view.setOnFocusChangeListener { _, focused -> paint(focused) }
    }

    // 统一创建可点击的文字按钮；将界面样式、焦点效果与业务回调连接起来。
    // 无障碍：把「▶ 继续第 13 集」里的装饰符号从朗读内容中剥离，避免读成“黑色向右三角”。
    private fun accessibleLabel(raw: String): String {
        val symbols = "▶◀⏸⏹⏮⏭▷◁●○✓✔＋+↓↑→←›‹⤓"
        return raw.dropWhile { it in symbols || it.isWhitespace() }.trim()
    }

    private fun button(label: String, selected: Boolean = false, onClick: () -> Unit): TextView =
        text(label, UiType.LABEL).apply {
            val spoken = accessibleLabel(label)
            if (spoken.isNotBlank() && spoken != label) contentDescription = spoken
            gravity = Gravity.CENTER
            setPadding(dp(16), dp(10), dp(16), dp(10))
            minHeight = dp(UiSize.CONTROL)
            if (selected) setTextColor(accent)
            focusStyle(this, selected)
            setOnClickListener { onClick() }
        }

    private fun addButton(
        parent: LinearLayout,
        label: String,
        selected: Boolean = false,
        onClick: () -> Unit,
    ): TextView {
        val view = button(label, selected, onClick)
        parent.addView(
            view,
            lp().apply {
                width = LinearLayout.LayoutParams.WRAP_CONTENT
                rightMargin = dp(8)
            },
        )
        return view
    }

    // 启动入口：创建根容器，初始化账户、更新和媒体控制，再异步读取本机记录。
    private fun applySystemBars() {
        if (DisplayModeSupport.isPhone(this, library.displayMode)) {
            WindowCompat.setDecorFitsSystemWindows(window, true)
            window.decorView.systemUiVisibility =
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                    (if (TvStyle.isLight)
                        View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
                    else 0)
            WindowInsetsControllerCompat(window, window.decorView).apply {
                isAppearanceLightStatusBars = TvStyle.isLight
                isAppearanceLightNavigationBars = TvStyle.isLight
            }
        } else {
            WindowCompat.setDecorFitsSystemWindows(window, false)
            WindowInsetsControllerCompat(window, window.decorView).apply {
                systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                hide(WindowInsetsCompat.Type.systemBars())
            }
            window.decorView.systemUiVisibility =
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                    View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                    View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or
                    View.SYSTEM_UI_FLAG_FULLSCREEN or
                    View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                    View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
        }
    }

    // 弹窗统一沿用当前界面模式：手机保留浅色状态栏图标，电视强制全屏沉浸。
    internal fun applyDialogWindow(dialog: Dialog?) {
        val window = dialog?.window ?: return
        if (isTouchUi()) {
            WindowInsetsControllerCompat(window, window.decorView).apply {
                isAppearanceLightStatusBars = TvStyle.isLight
                isAppearanceLightNavigationBars = TvStyle.isLight
            }
        } else {
            window.decorView.systemUiVisibility =
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                    View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                    View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or
                    View.SYSTEM_UI_FLAG_FULLSCREEN or
                    View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                    View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
        }
    }

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(UiScale.wrap(newBase))
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        coldStartFirstBack = state == null
        CrashLog.install(this)
        CrashReporter.install(this)
        io.execute {
            runCatching { Thread.sleep(5_000) }
            runCatching { CrashReporter.flush(this) }
        }
        readOfflineIntent(intent)
        pendingReservationSeriesId = ReservationCenter.openSeriesId(intent)
        ReservationCenter.ensureChannel(this)
        ReservationCenter.schedule(this)
        UpstreamRouteSync.installCached(this)
        UpstreamRouteSync.refreshIfStale(this)
        TvStyle.load(this)
        OfflineDownloads.init(applicationContext)
        // 详情页选集不再每次等一次网络：最近 8 部进内存，最近 30 部落盘（6 小时）。
        // 必须放在 onCreate 之后：Activity 的字段初始化早于 attachBaseContext，
        // 那时候 cacheDir 拿不到 mBase，直接 NPE——4.7.30 的闪退就是这么来的。
        runCatching { repository.installDetailCache(cacheDir) }
        ContentRepository.deviceStore = PreferencesPlayerDeviceStore(
            getSharedPreferences("native-player-device", MODE_PRIVATE)
        )
        library = Library(this)
        applySystemBars()
        artwork = ArtworkLoader(this)
        tvTools = TvTools(this)
        deviceConsole = DeviceConsole(this, library, tvTools)
        root = FrameLayout(this).apply { background = TvVisual.backdrop(this@MainActivity) }
        // 系统窗口底色默认写死深色，浅色主题下每次换页都会闪一帧黑；改成跟当前主题一致。
        window.setBackgroundDrawable(TvVisual.backdrop(this))
        contentHost = FrameLayout(this)
        contentHost.setBackgroundColor(TvStyle.background)
        contentHost.addView(root, FrameLayout.LayoutParams(-1, -1))
        setContentView(contentHost)
        installSplash()
        // 切换界面模式（电视模式 ↔ 自动识别）会 recreate。个别机型重建后的第一轮里
        // resources.displayMetrics 还留着上一屏（横屏电视）的宽度，用它算出来的海报会
        // 被放大一倍、横向被裁。这里等真实布局出来对一次宽度，不一致就整页重建一次。
        contentHost.viewTreeObserver.addOnGlobalLayoutListener(
            object : android.view.ViewTreeObserver.OnGlobalLayoutListener {
                override fun onGlobalLayout() {
                    val real = contentHost.width
                    if (real <= 0) return
                    contentHost.viewTreeObserver.removeOnGlobalLayoutListener(this)
                    val reported = resources.displayMetrics.widthPixels
                    if (real != reported && layoutWidthResynced.compareAndSet(false, true)) {
                        recreate()
                    }
                }
            },
        )
        contentHost.viewTreeObserver.addOnPreDrawListener(
            object : android.view.ViewTreeObserver.OnPreDrawListener {
                override fun onPreDraw(): Boolean {
                    startupVeilPending = false
                    runCatching {
                        contentHost.viewTreeObserver.removeOnPreDrawListener(this)
                    }
                    return true
                }
            },
        )
        // Android 15 起 targetSdk 35+ 会强制 edge-to-edge，decorFits 不再生效。
        // 这里按真实导航栏 inset 给内容留出底部安全区，避免底栏和系统三键/手势条重叠。
        ViewCompat.setOnApplyWindowInsetsListener(contentHost) { view, insets ->
            val navigation = insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom
            if (view.paddingBottom != navigation)
                view.setPadding(view.paddingLeft, view.paddingTop, view.paddingRight, navigation)
            insets
        }
        ViewCompat.requestApplyInsets(contentHost)
        if (Build.VERSION.SDK_INT >= 33) {
            val callback = android.window.OnBackInvokedCallback { handleBackRequest() }
            onBackInvokedDispatcher.registerOnBackInvokedCallback(
                android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT,
                callback,
            )
            backInvokedCallback = callback
        }
        modeRescueChip =
            text("↩ 切回适配界面", 13f, Color.WHITE).apply {
                gravity = Gravity.CENTER
                setPadding(dp(14), dp(8), dp(14), dp(8))
                background =
                    TvStyle.shape(
                        this@MainActivity,
                        Color.parseColor("#7C2D12"),
                        Color.parseColor("#FDBA74"),
                        16,
                    )
                isFocusable = true
                isFocusableInTouchMode = true
                visibility = View.GONE
                contentDescription = "当前界面模式与设备不匹配，点这里切回"
                setOnClickListener { rescueDisplayMode() }
            }.also { chip ->
                contentHost.addView(
                    chip,
                    FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.END).apply {
                        topMargin = statusBarInset() + dp(8)
                        rightMargin = dp(12)
                    },
                )
            }
        root.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> updateModeRescueChip() }
        updateModeRescueChip()
        main.postDelayed(syncChipTicker, 1500)
        CodecCapabilities.init(this)
        CodecCapabilities.logDeviceCapabilities()
        cloudAccount =
            AccountController(this) { remote ->
                openDetail(remote.series, true, cloudProgress = remote)
            }
        cloudAccount.onHistoryChanged = {
            settingsAccountStatus?.text = accountSettingsLabel()
            if (homeFeedIdentity != cloudAccount.recommendationIdentity) {
                homeFeedState.refresh(resetRecommendations = true)
                homeFeedIdentity = cloudAccount.recommendationIdentity
                if (homeFeed != null || (screen == "catalog" && tab == 8 && library.isLoaded)) showCatalog()
            }
            homeFeed?.refreshAccountLabel()
            relatedSection?.refreshLabels()
            detail?.series?.let {
                refreshDetailFollow(it.id)
            }
            if (
                screen == "detail" &&
                    relatedSection != null &&
                    cloudAccount.signedIn &&
                    cloudAccount.reservationState(false).message == "尚未读取预约记录"
            )
                cloudAccount.refreshReservations()
            if (accountHistoryScope != cloudAccount.historyScope) {
                accountHistoryScope = cloudAccount.historyScope
                listOf(3, 4, 5).forEach {
                    tabState.remove(it)
                    tabFocus.remove(it)
                }
                if (accountCatalog()) {
                    page = 1
                    catalogFocus = ""
                }
            }
            if (screen == "catalog" && accountCatalog() && library.isLoaded) {
                val focusNav = nav.any { it.hasFocus() }
                val focusManage = historyManage?.hasFocus() == true
                showCatalog(focusNav = focusNav)
                if (focusManage) historyManage?.requestFocus()
                if (cloudAccount.signedIn) {
                    if (
                        tab == 5 &&
                            cloudAccount.reservationState(reservationOnline).message == "尚未读取预约记录"
                    )
                        cloudAccount.refreshReservations()
                    if (isFavorites() && cloudAccount.favoriteState().message == "尚未读取账户追剧")
                        cloudAccount.refreshFavorites()
                }
            }
        }
        updater =
            AppUpdater(this) {
                foreground &&
                    library.isLoaded &&
                    screen == "catalog" &&
                    homeFeed == null &&
                    !tvTools.showing &&
                    !cloudAccount.showing
            }
        connectivity = NetworkCompat.manager(this)
        runCatching {
            if (android.os.Build.VERSION.SDK_INT >= 24)
                connectivity.registerDefaultNetworkCallback(networkCallback)
            else
                connectivity.registerNetworkCallback(
                    android.net.NetworkRequest.Builder()
                        .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                        .build(),
                    networkCallback,
                )
            networkRegistered = true
        }
        favoriteMonitor = FavoriteMonitor(library, repository) { refreshFavoriteLabels() }
        mediaSession =
            TvMediaSession(
                this,
                { if ((foreground || inPip()) && screen == "player") requestPlayback(true) },
                { if ((foreground || inPip()) && screen == "player") requestPlayback(false) },
                { position -> if ((foreground || inPip()) && screen == "player") seekTo(position) },
                { direction -> skipEpisode(direction) },
                { if ((foreground || inPip()) && screen == "player") returnToDetail() },
            )
        PlaybackControlBus.onPlay = { main.post { if (screen == "player") requestPlayback(true) } }
        PlaybackControlBus.onPause = { main.post { if (screen == "player") requestPlayback(false) } }
        PlaybackControlBus.onToggle = { main.post { if (screen == "player") togglePlayback() } }
        PlaybackControlBus.onNext = { main.post { skipEpisode(1, allowBackground = true) } }
        PlaybackControlBus.onPrevious = { main.post { skipEpisode(-1, allowBackground = true) } }
        PlaybackControlBus.onStop = { main.post { if (screen == "player") returnToDetail() } }
        message(base(), "正在读取本机记录…")
        loadLibrary()
    }

    private fun readOfflineIntent(source: Intent?) {
        val seriesId = source?.getStringExtra(EXTRA_OFFLINE_SERIES_ID)?.trim().orEmpty()
        val episodeId = source?.getStringExtra(EXTRA_OFFLINE_EPISODE_ID)?.trim().orEmpty()
        if (seriesId.isNotBlank()) {
            pendingOfflineSeriesId = seriesId
            pendingOfflineEpisodeId = episodeId.ifBlank { null }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        ReservationCenter.openSeriesId(intent)?.let { pendingReservationSeriesId = it }
        readOfflineIntent(intent)
        if (library.isLoaded) consumeOfflineIntent() else loadLibrary()
    }

    private fun consumeOfflineIntent() {
        val seriesId = pendingOfflineSeriesId ?: return
        val episodeId = pendingOfflineEpisodeId
        pendingOfflineSeriesId = null
        pendingOfflineEpisodeId = null
        val local = OfflineDownloads.localDetail(seriesId)
        if (local != null) {
            val index = episodeId?.let { id -> local.episodes.indexOf(id).takeIf { it >= 0 } } ?: 0
            pendingDetail = local.series
            detail = local
            phonePlayback = phoneUi()
            homePlayback = false
            directPlayback = true
            detailAutoplay = true
            relatedSection = null
            episodeIndex = index
            group = index / 20
            // 从下载管理点「播放」是明确播放意图；不能让它落进 onResume 的“从后台恢复”分支被强制暂停。
            restoreStoppedPage = false
            pausedForLifecycle = false
            requestedAutoplay = true
            episodePanel?.dismiss()
            episodePanel = null
            invalidatePage()
            screen = "detail"
            playEpisode(index, 0, autoplay = true)
            return
        }
        main.post {
            openDetail(
                Series(seriesId, ""),
                resume = true,
                autoplay = true,
                offlineEpisodeId = episodeId,
            )
        }
    }

    private fun showLibraryError(problem: Throwable) {
        val body = base()
        error(body, problem) {
            message(base(), "正在读取本机记录…")
            loadLibrary()
        }
    }

    // 本机记录加载成功后才展示内容；失败时保留错误并在前台提供重试入口。
    private fun loadLibrary() {
        libraryLoadError = null
        backWhileLoading = false
        library.loadAsync(
            onFailure = { problem ->
                backWhileLoading = false
                if (!isDestroyed) {
                    libraryLoadError = problem
                    if (foreground) showLibraryError(problem)
                }
            }
        ) {
            if (!isDestroyed && !startupApplied) {
                tab = library.initialTab()
                startupApplied = true
            }
            if (!isDestroyed && foreground) {
                showCatalog(load = true)
                consumeOfflineIntent()
                refreshAccountSection()
                maybeAutoSync()
                favoriteMonitor.check()
                // 加载期间按过返回：只处理「详情/选集 → 发现」这一层，不在发现页再退一次。
                if (backWhileLoading) {
                    backWhileLoading = false
                    if (screen == "detail" || collection != null) goBack()
                }
            }
        }
    }

    /**
     * 换页遮罩：先盖一层跟主题同色的不透明底，等新页面首帧画出来再淡出。
     * 作用是"原子换页"——中间无论重建几帧、旧页有没有残影，用户都看不到别的页面。
     */
    /** 从被点中的卡片/banner 里取出已经画出来的海报，作为详情页的瞬时首屏。 */
    private fun posterSeedOf(view: android.view.View?): android.graphics.drawable.Drawable? {
        if (view == null) return null
        if (view is ImageView && view.drawable != null) return view.drawable
        if (view is android.view.ViewGroup) {
            for (i in 0 until view.childCount) {
                val found = posterSeedOf(view.getChildAt(i))
                if (found != null) return found
            }
        }
        return null
    }

    private fun curtain(host: android.view.ViewGroup) {
        val veil =
            View(this).apply {
                setBackgroundColor(TvStyle.background)
                isClickable = false
                isFocusable = false
            }
        host.addView(veil, android.widget.FrameLayout.LayoutParams(-1, -1))
        veil.post {
            if (veil.parent !== host) return@post
            veil
                .animate()
                .alpha(0f)
                .setDuration(150)
                .withEndAction { host.removeView(veil) }
                .start()
        }
    }

    /** 详情页剧集还没回来时的占位：标题条 + 集数方块，和真选集区同一套尺寸，回来原地替换。 */
    private fun phoneEpisodeSkeleton(episodes: Int = 0): View {
        // 卡片上写着"全 N 集"就先铺够格子，数据回来时选集区不再从 2 行长到 4 行。
        val cells = when {
            episodes <= 0 -> 10
            episodes >= 20 -> 20
            else -> ((episodes + 4) / 5) * 5
        }
        val strips = cells / 5
        val wrap = column().apply { setPadding(0, dp(20), 0, dp(6)) }
        wrap.addView(
            View(this).apply {
                background = TvStyle.shape(this@MainActivity, TvStyle.raised, radius = 5)
                alpha = .7f
                breathe(this)
            },
            lp(dp(96), dp(14)),
        )
        repeat(strips) { line ->
            val strip = row().apply { setPadding(0, 0, 0, 0) }
            repeat(5) { index ->
                val cell =
                    View(this).apply {
                        background = TvStyle.shape(this@MainActivity, TvStyle.raised, radius = 10)
                        breathe(this)
                    }
                strip.addView(
                    cell,
                    lp(0, dp(44)).apply {
                        weight = 1f
                        if (index > 0) leftMargin = dp(8)
                    },
                )
            }
            wrap.addView(
                strip,
                lp(-1, -2).apply { topMargin = if (line == 0) dp(12) else dp(8) },
            )
        }
        wrap.addView(View(this), lp(-1, dp(4)))
        return wrap
    }

    /**
     * 启动那一下的"门面"：图标放大落位 + 名字淡入，随后整块淡出交给首页。
     * 总时长压到 ~0.9 秒，不挡首屏渲染（首屏在它下面照常加载）。
     */
    private fun installSplash() {
        // 开场：玄黑一整块铺满 → 朱红「唐」按下来 → 一道红线向两侧拉开 → 名称与副标浮起 → 整块淡出。
        // 全程不出现第二次转场，用户看到的是一次"落印"，而不是"加载页跳到首页"。
        val veil = FrameLayout(this).apply {
            setBackgroundColor(TvStyle.background)
            isClickable = true
            isFocusable = true
            elevation = dp(24).toFloat()
        }
        val stack = column().apply {
            gravity = Gravity.CENTER
            setPadding(0, statusBarInset(), 0, 0)
        }
        val logo =
            ImageView(this).apply {
                setImageResource(R.mipmap.ic_launcher)
                scaleType = ImageView.ScaleType.FIT_CENTER
                alpha = 0f
                scaleX = 1.22f
                scaleY = 1.22f
            }
        stack.addView(logo, lp(dp(84), dp(84)))
        // 印章落下后从中间往两边拉开的红线，长度 64dp，1.5dp 粗。
        val rule =
            View(this).apply {
                setBackgroundColor(TvStyle.accent)
                alpha = 0f
            }
        stack.addView(rule, lp(0, dp(2)).apply { topMargin = dp(18) })
        val name =
            text("唐三果", 27f, TvStyle.text).apply {
                typeface = TvType.strong
                gravity = Gravity.CENTER
                letterSpacing = .18f
                alpha = 0f
                translationY = dp(12).toFloat()
            }
        stack.addView(name, lp(-1, -2).apply { topMargin = dp(18) })
        val slogan =
            text("短剧 · 一口气刷完", 11.5f, TvStyle.muted).apply {
                gravity = Gravity.CENTER
                letterSpacing = .14f
                alpha = 0f
            }
        stack.addView(slogan, lp(-1, -2).apply { topMargin = dp(8) })
        veil.addView(stack, FrameLayout.LayoutParams(-1, -1).apply { gravity = Gravity.CENTER })
        contentHost.addView(veil, FrameLayout.LayoutParams(-1, -1))

        // 落印：从略大缩到原尺寸，260ms，收得干脆不带弹跳（弹跳会显得廉价）。
        logo
            .animate()
            .alpha(1f)
            .scaleX(1f)
            .scaleY(1f)
            .setDuration(260)
            .setInterpolator(android.view.animation.DecelerateInterpolator(2.2f))
            .start()
        rule.post {
            val full = dp(64)
            rule.layoutParams = (rule.layoutParams as LinearLayout.LayoutParams).apply { width = full }
            rule.alpha = 0f
            rule.scaleX = 0f
            rule.animate()
                .alpha(1f)
                .scaleX(1f)
                .setStartDelay(190)
                .setDuration(360)
                .setInterpolator(android.view.animation.DecelerateInterpolator(1.8f))
                .start()
        }
        name.animate().alpha(1f).translationY(0f).setStartDelay(300).setDuration(340).start()
        slogan.animate().alpha(1f).setStartDelay(430).setDuration(300).start()
        veil.postDelayed(
            {
                if (isDestroyed || veil.parent == null) return@postDelayed
                veil
                    .animate()
                    .alpha(0f)
                    .setDuration(300)
                    .withEndAction { contentHost.removeView(veil) }
                    .start()
            },
            1150,
        )
    }

    // 创建页面公共容器；清除旧视图后设置边距，可按需添加标题和返回按钮。
    private fun base(title: String? = null): LinearLayout {
        catalogShell = null
        root.removeAllViews()
        root.background = TvVisual.backdrop(this)
        val container = column()
        val horizontal = dp(widthDp() * .05f)
        val vertical = (resources.displayMetrics.heightPixels * .05f).toInt()
        container.setPadding(horizontal, vertical, horizontal, vertical)
        root.addView(container, FrameLayout.LayoutParams(-1, -1))
        curtain(root)
        if (title != null) {
            val heading = row()
            addButton(heading, "‹ 返回") { goBack() }
            heading.addView(
                text(title, 22f).apply { typeface = TvType.strong },
                lp(0, dp(44)).apply { weight = 1f },
            )
            container.addView(heading)
        }
        return container
    }

    private fun loadCover(view: ImageView, url: String) {
        var ancestor: View? = view
        var focused = false
        while (ancestor != null && ancestor !== root) {
            if (ancestor.isFocused) {
                focused = true
                break
            }
            ancestor = ancestor.parent as? View
        }
        artwork.load(
            view,
            url,
            if (focused) ArtworkLoader.PRIORITY_FOCUSED else ArtworkLoader.PRIORITY_VISIBLE,
        )
    }

    private fun cancelWork() {
        deferredWork?.discard?.invoke()
        deferredWork = null
        workScope?.cancel()
        workScope = null
        workJob?.cancel(true)
        workJob = null
        cancelPromotedPreparation()
        (io as? java.util.concurrent.ThreadPoolExecutor)?.purge()
    }

    private fun invalidatePage() {
        cancelEpisodeSwitch()
        cancelNextSeason()
        playerBackDownTime = null
        generation++
        cancelWork()
        artwork.cancelPage()
    }

    private fun releaseCatalogViews() {
        producerDialog?.close()
        producerDialog = null
        settingsAccountStatus = null
        settingsSidebar = emptyList()
        settingsRows = emptyList()
        searchSuggestions?.close()
        searchSuggestions = null
        tvSearchPanel = null
        discoveryScreen?.close()
        discoveryScreen = null
        rankingScreen?.close()
        rankingScreen = null
        continuousCatalog?.let { view ->
            view.capture()?.let { continuousPositions[continuousKey] = it }
            view.close()
        }
        continuousCatalog = null
        while (continuousPositions.size > 20) continuousPositions.remove(
            continuousPositions.keys.first()
        )
        val closingFeed = homeFeed
        homeFeed = null
        closingFeed?.close()
        relatedSection = null
        accountFavoriteButton = null
        homeScreen?.let {
            homePosition = it.capturePosition()
        }
        catalogScroll?.let { scrollPositions[catalogPageKey] = it.scrollY }
        catalogBody = null
        homeScreen = null
        selectionPreview = null
        catalogScroll = null
        nav.clear()
        typeButtons.clear()
        searchInput = null
        searchButton = null
        searchActions.clear()
        historyManage = null
        rankRefresh = null
        rankSubtitle = null
        collectionBack = null
        favoriteBadges.clear()
        favoriteStatus = null
        favoriteCheck = null
        homeUpdates = null
        resumeCards.clear()
        catalogCards.clear()
        cardImages.clear()
    }

    // 后台执行耗时任务；回到主线程前校验页面代次，避免旧请求覆盖新页面。
    private fun <T> work(action: () -> T, done: (T) -> Unit, failed: (Throwable) -> Unit) {
        cancelWork()
        val ticket = generation
        val scope = RequestScope()
        workScope = scope
        workJob =
            io.submit {
                try {
                    val result = scope.run(action)
                    main.post {
                        val discard = {
                            if (result is java.io.Closeable) result.close()
                            Unit
                        }
                        if (isDestroyed || generation != ticket) discard()
                        else if (foreground) done(result)
                        else {
                            deferredWork?.discard?.invoke()
                            deferredWork = DeferredUi({ done(result) }, discard)
                        }
                    }
                } catch (e: Exception) {
                    main.post {
                        if (!isDestroyed && generation == ticket) {
                            if (foreground) failed(e) else deferredWork = DeferredUi({ failed(e) })
                        }
                    }
                }
            }
    }

    private fun message(parent: LinearLayout, label: String) {
        parent.addView(text(label, 17f, muted).apply { setPadding(0, dp(28), 0, dp(18)) })
    }

    private fun error(parent: LinearLayout, problem: Throwable, retry: () -> Unit) {
        message(parent, "暂时无法加载，请检查网络后重试。")
        val detail =
            if (problem is java.net.UnknownHostException) "无法连接内容网站"
            else if (problem is java.net.SocketTimeoutException) "连接超时"
            else problem.message.orEmpty().replace(Regex("https?://\\S+"), "[地址]").take(160)
        parent.addView(text(detail, 13f, muted))
        addButton(parent, "重试", onClick = retry).requestFocus()
    }

    // 导航按钮的点击入口：记录当前栏目状态，再切换到目标栏目。
    private fun switchTab(next: Int) {
        // 页面一换，「再按一次返回退出」的计时就作废，避免隔了很久的一次返回直接退出。
        exitBackAt = 0L
        if (next == 8 && !phoneUi() && library.defaultFullscreen && !directFeedSuppressed) {
            openFeedFullscreenDirect()
            return
        }
        directFeedOverlay?.let { host ->
            root.removeView(host)
            val attached = homeFeed
            if (attached?.parent === host) {
                attached.close()
                homeFeed = null
            }
            directFeedOverlay = null
        }
        val keepNavigationFocus = nav.any { it.hasFocus() }
        if (tab == 7) {
            saveSearchDraft()
            continuousCatalog?.capture()?.let { catalogFocus = it.id }
        }
        leaveCollection()
        tabState[tab] = CatalogState(page, catalog, hasMore, ranking)
        tabFocus[tab] = catalogFocus
        if (next == 6) { settingsGroup = 0; settingsPositions[0] = 0; phoneSettingsDetail = null }
        tab = next
        if (next == 1) phoneGenreTitle = null
        main.post { updateSyncEntryChip() }
        val saved = tabState[next]
        page = saved?.page ?: 1
        catalog = saved?.items ?: emptyList()
        hasMore = saved?.hasMore ?: false
        ranking = saved?.ranking
        catalogFocus = tabFocus[next].orEmpty()
        showCatalog(load = ((next <= 2 || next == 7 && query.isNotBlank()) && catalog.isEmpty()), focusNav = keepNavigationFocus && next != 7 && next != 6)
        if (next == 7) tvSearchPanel?.entry()?.requestFocus()
        refreshAccountSection()
    }

    /**
     * 电视默认全屏：点「刷一刷」不进入刷一刷页面，直接加载当前推荐并打开播放器。
     * 加载期间用全屏黑色遮罩盖住原页面；推荐失败或超时才回退到普通刷一刷。
     */
    private fun openFeedFullscreenDirect() {
        if (directFeedOverlay != null) return
        homeFeedState.current?.let { series ->
            openSeries(series)
            return
        }
        if (cloudAccount.recommendationLoading) {
            directFeedSuppressed = true
            switchTab(8)
            directFeedSuppressed = false
            return
        }
        val host = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        val hint = text("正在打开全屏播放…", 22f, Color.WHITE).apply { gravity = Gravity.CENTER }
        host.addView(hint, FrameLayout.LayoutParams(-2, -2).apply { gravity = Gravity.CENTER })
        val feed = createHomeFeed(emptyList()).apply { visibility = View.INVISIBLE }
        host.addView(feed, FrameLayout.LayoutParams(-1, -1))
        root.addView(host, FrameLayout.LayoutParams(-1, -1))
        directFeedOverlay = host
        homeFeed = feed
        feed.start(true, false)
        var opened = false
        feed.openDefaultFullscreenWhenReady {
            opened = true
            directFeedOverlay = null
            root.removeView(host)
            feed.close()
            if (homeFeed === feed) homeFeed = null
        }
        main.postDelayed({
            if (!opened) {
                root.removeView(host)
                feed.close()
                if (homeFeed === feed) homeFeed = null
                directFeedOverlay = null
                showDirectFeedFailure()
            }
        }, 8_000L)
    }

    /** 直达全屏时推荐迟迟不返回：不自动跳回刷一刷页面，留在全屏黑底让用户重试或返回。 */
    private fun showDirectFeedFailure() {
        val host = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        val panel = column().apply { gravity = Gravity.CENTER }
        panel.addView(
            text("暂时无法打开全屏播放", 24f, Color.WHITE).apply {
                gravity = Gravity.CENTER
            },
        )
        panel.addView(
            text("推荐数据没有返回，可重试或按返回键退出", 14f, TvStyle.muted).apply {
                gravity = Gravity.CENTER
                setPadding(0, dp(10), 0, dp(18))
            },
        )
        val retry = android.widget.Button(this).apply {
            text = "重新加载"
            isFocusable = true
            setOnClickListener {
                root.removeView(host)
                directFeedOverlay = null
                openFeedFullscreenDirect()
            }
        }
        panel.addView(retry, LinearLayout.LayoutParams(dp(160), dp(46)).apply { gravity = Gravity.CENTER })
        host.addView(panel, FrameLayout.LayoutParams(-2, -2).apply { gravity = Gravity.CENTER })
        root.addView(host, FrameLayout.LayoutParams(-1, -1))
        directFeedOverlay = host
        retry.requestFocus()
    }

    private fun createHomeFeed(navLinks: List<View>) =
        HomeFeedScreen(
            this,
            homeFeedState,
            navLinks,
            { openSeries(it) },
            { series, anchor ->
                if (cloudAccount.signedIn) accountFavoriteAction(series, anchor)
                else {
                    library.toggle(series)
                    homeFeed?.refreshAccountLabel()
                    Toast.makeText(this, if (library.favorite(series.id)) "已加入本机收藏" else "已取消本机收藏", Toast.LENGTH_SHORT).show()
                }
            },
            { id -> if (cloudAccount.signedIn) cloudAccount.favoriteActionLabel(id)
                else if (library.favorite(id)) "已收藏 · 本机" else "加入本机收藏" },
            PublicFeedBackend(
                library.maxQuality,
                account = cloudAccount.recommendationCredentials(),
                startupCache = cloudAccount.recommendationStartupCache(),
                recentSources = recentPlaybackSources,
            ),
            Media3TrialPlayback(this, library.playbackSpeed, library.frameMode) { library.videoDecoderMode },
            autoPreview = library.homeAutoplay,
            backgroundBusy = { gradualPreloader?.busy == true },
            loadCover = ::loadCover,
            related = ::showHomeRelated,
            autoNext = library.autoNext,
            restoreProgress = library::progress,
            saveProgress = { progress, _, _ ->
                library.save(progress)
            },
            openFullOnTap = !phoneUi() && library.defaultFullscreen,
            detail = { openDetail(it, resume = true, fromHome = true) },
            exit = { if (screen == "catalog" && tab == 8) switchTab(0) },
        )

    private fun switchContentType(type: ContentType) {
        if (hotContentType == type) return
        hotContentType = type
        collection = "hotMore"
        page = 1
        catalog = emptyList()
        hasMore = false
        ranking = null
        catalogFocus = ""
        pendingCatalogScrollY = 0
        showCatalog(load = true, focusType = true)
    }

    private fun leaveCollection() {
        if (collection == null) return
        collection = null
        collectionReturn?.let {
            page = it.page
            catalog = it.items
            hasMore = it.hasMore
            ranking = it.ranking
        }
        catalogFocus = collectionFocus
        collectionReturn = null
    }

    private fun showMoreHot() {
        if (collectionReturn == null) {
            collectionReturn = CatalogState(page, catalog, hasMore, ranking)
            collectionFocus = homeScreen?.capturePosition()?.focus ?: catalogFocus
        }
        collection = "hotMore"
        hotContentType = ContentType.COMIC
        pendingCatalogScrollY = 0
        page = 2
        catalogFocus = ""
        showCatalog(true)
    }

    private fun showCollection(kind: String) {
        collectionReturn = CatalogState(page, catalog, hasMore, ranking)
        collectionFocus = homeScreen?.capturePosition()?.focus ?: catalogFocus
        collection = kind
        if (kind == "hot") hotContentType = ContentType.COMIC
        page = 1
        catalogFocus = ""
        showCatalog()
    }



    private fun isHistory() = tab == 4

    private fun isFavorites() = tab == 3

    // 手机追剧页的「本机 / 红果」来源；null 表示默认跟随登录状态。
    private var personalCloudScope: Boolean? = null
    private var personalSearch = ""
    private var personalFilter = "全部"
    private var personalCountLabel: TextView? = null
    private var phonePersonalItemsHost: LinearLayout? = null

    private fun personalCloudSelected(): Boolean = personalCloudScope ?: cloudAccount.signedIn

    private fun personalRowsAll(tab: Int): List<Series> =
        when {
            tab == 3 && personalCloudSelected() ->
                cloudAccount.favoriteState().rows.map { it.series }.distinctBy { it.id }
            tab == 3 -> library.favorites()
            tab == 4 && personalCloudSelected() ->
                cloudAccount.historyRows()
                    .sortedByDescending { it.updatedAt }
                    .map { it.series }
                    .distinctBy { it.id }
            tab == 4 -> library.history().sortedByDescending { it.updatedAt }.map { it.series }
            else -> emptyList()
        }

    /** 手机追剧页顶部的「全部 / 想看 / 在看 / 有更新」只过滤追剧，不改原始收藏。 */
    private fun personalRows(tab: Int): List<Series> {
        val rows = personalRowsAll(tab)
        if (tab != 3 || personalFilter == "全部") return rows
        return when (personalFilter) {
            "想看" -> {
                val later = library.later().map { it.id }.toSet()
                rows.filter { it.id in later }
            }
            "在看" -> rows.filter { row ->
                val progress = library.progress(row.id)
                progress != null && !progress.completed
            }
            "有更新" -> rows.filter { row -> (library.favoriteUpdate(row.id)?.added ?: 0) > 0 }
            else -> rows
        }
    }

    private data class PersonalHistory(
        val series: Series,
        val episodeIndex: Int,
        val position: Long,
        val duration: Long,
        val updatedAt: Long,
        val episodeCount: Int,
        val completed: Boolean = false,
        val completedEpisode: Int = -1,
    )

    private fun personalHistoryRows(): List<PersonalHistory> =
        if (personalCloudSelected()) {
            cloudAccount.historyRows()
                .sortedByDescending { it.updatedAt }
                .map {
                    PersonalHistory(
                        it.series,
                        it.episodeIndex,
                        it.position,
                        it.duration,
                        it.updatedAt,
                        maxOf(it.episodeCount, EpisodeSummary.total(it.series.badge)),
                    )
                }
                .distinctBy { it.series.id }
        } else {
            library.history()
                .sortedByDescending { it.updatedAt }
                .map {
                    PersonalHistory(
                        it.series,
                        it.episodeIndex,
                        it.position,
                        it.duration,
                        it.updatedAt,
                        EpisodeSummary.total(it.series.badge),
                        it.completed,
                        it.completedEpisode,
                    )
                }
                .distinctBy { it.series.id }
        }

    /** “已看完第 N 集 / 接着看第 N+1 集”比单纯“看到第 N 集”更容易判断追剧位置。 */
    private fun personalHistoryLabel(entry: PersonalHistory): String {
        val total = entry.episodeCount
        val lastCompleted =
            if (entry.completed && entry.completedEpisode < entry.episodeIndex)
                entry.episodeIndex
            else entry.completedEpisode
        if (total > 0 && lastCompleted >= total - 1) return "全 $total 集已看完"
        val current = entry.episodeIndex + 1
        if (entry.completed) {
            return if (total > 0 && current < total)
                "第 $current 集已看完 · 接着看第 ${current + 1} 集"
            else "第 $current 集已看完"
        }
        if (lastCompleted >= 0 && lastCompleted == entry.episodeIndex - 1)
            return "第 ${lastCompleted + 1} 集已看完 · 接着看第 $current 集"
        return if (total > 0) "看到第 $current 集 / 共 $total 集" else "看到第 $current 集"
    }

    private fun personalRemaining(position: Long, duration: Long): String {
        if (duration <= 0) return ""
        val seconds = ((duration - position).coerceAtLeast(0)) / 1000
        if (seconds <= 0) return "已看完"
        return when {
            seconds >= 60 && seconds % 60 == 0L -> "还剩 ${seconds / 60} 分钟"
            seconds >= 60 -> "还剩 ${seconds / 60} 分 ${seconds % 60} 秒"
            else -> "还剩 $seconds 秒"
        }
    }

    private fun personalWatchedAt(stamp: Long): String {
        if (stamp <= 0) return ""
        val now = java.util.Calendar.getInstance()
        val then = java.util.Calendar.getInstance().apply { timeInMillis = stamp }
        val today = java.util.Calendar.getInstance().apply {
            set(now.get(java.util.Calendar.YEAR), now.get(java.util.Calendar.MONTH), now.get(java.util.Calendar.DAY_OF_MONTH), 0, 0, 0)
            set(java.util.Calendar.MILLISECOND, 0)
        }
        val thatDay = java.util.Calendar.getInstance().apply {
            set(then.get(java.util.Calendar.YEAR), then.get(java.util.Calendar.MONTH), then.get(java.util.Calendar.DAY_OF_MONTH), 0, 0, 0)
            set(java.util.Calendar.MILLISECOND, 0)
        }
        val dayDiff = ((today.timeInMillis - thatDay.timeInMillis) / (24 * 60 * 60 * 1000L))
        val hm = java.text.SimpleDateFormat("HH:mm", java.util.Locale.CHINA).format(java.util.Date(stamp))
        return when (dayDiff) {
            0L -> "今天 $hm 看过"
            1L -> "昨天 $hm 看过"
            else -> java.text.SimpleDateFormat("M月d日 HH:mm", java.util.Locale.CHINA).format(java.util.Date(stamp)) + " 看过"
        }
    }

    private fun personalTitle(tab: Int, count: Int) =
        if (tab == 4) "最近观看 · $count" else "追剧 · $count"

    private fun accountCatalog() = isHistory() || isFavorites() || tab == 5

    private fun refreshAccountSection() {
        if (!cloudAccount.signedIn) return
        if (isHistory()) cloudAccount.refreshHistory()
        if (isFavorites()) {
            cloudAccount.refreshFavorites()
            cloudAccount.refreshHistory()
        }
        if (tab == 5) {
            cloudAccount.refreshReservations()
            cloudAccount.refreshHistory()
        }
    }

    private fun mergedCloudProgress(id: String): CloudProgress? {
        val cloud = cloudAccount.progress(id) ?: return null
        val local = library.progress(id)
        return cloud.takeIf { local == null || it.updatedAt > local.updatedAt }
    }

    // 合并片单的卡片、预览与续播统一使用较新的观看进度。
    private fun collectionEpisodeTotal(series: Series): Int {
        val remote = isFavorites() || isHistory() || tab == 5
        val cloud = if (tab == 5) cloudAccount.progress(series.id) else if (remote) mergedCloudProgress(series.id) else null
        val local = if (tab != 5) library.progress(series.id) else null
        val update = if (tab != 5) library.favoriteUpdate(series.id) else null
        return maxOf(
                EpisodeSummary.total(series.badge),
                EpisodeSummary.total(cloud?.series?.badge.orEmpty()),
                EpisodeSummary.total(local?.series?.badge.orEmpty()),
                cloud?.episodeCount ?: 0,
                update?.total ?: 0,
            )
    }

    private fun collectionPreviewSeries(series: Series): Series {
        if (tab !in 3..5 || (tab == 5 && !reservationOnline)) return series
        val total = collectionEpisodeTotal(series)
        return if (total > 0) series.copy(badge = "共 $total 集") else series
    }

    private fun collectionEpisodeLabel(series: Series): String {
        val remote = isFavorites() || isHistory() || tab == 5
        val cloud = if (tab == 5) cloudAccount.progress(series.id) else if (remote) mergedCloudProgress(series.id) else null
        val local = if (tab != 5) library.progress(series.id) else null
        val update = if (tab != 5) library.favoriteUpdate(series.id) else null
        return EpisodeSummary.label(
            collectionEpisodeTotal(series),
            cloud?.episodeIndex ?: local?.episodeIndex,
            account = cloud != null,
            ready = cloudAccount.historyReady,
            loading = cloudAccount.historyLoading,
            markedWatched = cloud == null && library.watched(series.id),
            pending = tab == 5 && !reservationOnline,
            added = update?.added ?: 0,
        )
    }

    private fun localCatalog() = tab in 3..5 || (collection != null && collection != "hotMore")

    private fun localItems(): List<Series> =
        when (collection) {
            "hot" -> collectionReturn?.items.orEmpty().filterNot { it.id in library.hidden() }
            "later" -> library.later()
            "updates" ->
                library.favorites().filter { (library.favoriteUpdate(it.id)?.added ?: 0) > 0 }
            "resume" ->
                library.history().filterNot { library.watched(it.series.id) }.map { it.series }
            else ->
                when {
                isFavorites() ->
                    if (phoneUi()) personalRows(3)
                    else (library.favorites() + cloudAccount.favoriteState().rows.map { it.series }).distinctBy { it.id }
                isHistory() ->
                    if (phoneUi()) personalRows(4)
                    else (library.history().map { it.series to it.updatedAt } +
                        cloudAccount.historyRows().map { it.series to it.updatedAt })
                        .sortedByDescending { it.second }.distinctBy { it.first.id }.map { it.first }
                    tab == 5 ->
                        cloudAccount.reservationState(reservationOnline).rows.map { it.series }
                    else -> library.history().map { it.series }
                }
        }

    /** 浏览页方向：电视固定横屏，手机竖屏，平板跟随重力。 */
    private fun applyBrowseOrientation() {
        requestedOrientation =
            when {
                !phoneUi() -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                tabletUi() -> ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                else -> ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            }
        if (phoneUi()) {
            if (screen == "player") {
                // 播放页默认横屏；方向由 showPanel 里的「竖屏/横屏」按钮切换。
                applyPlayerImmersive()
                return
            }
            // 沉浸式：Banner 顶到状态栏后面，状态栏透明。
            WindowCompat.setDecorFitsSystemWindows(window, true)
            window.statusBarColor = Color.TRANSPARENT
            window.decorView.systemUiVisibility =
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                    View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                    (if (TvStyle.isLight)
                        View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
                    else 0)
            WindowInsetsControllerCompat(window, window.decorView).apply {
                isAppearanceLightStatusBars = TvStyle.isLight
                isAppearanceLightNavigationBars = TvStyle.isLight
                show(WindowInsetsCompat.Type.systemBars())
            }
        } else {
            WindowCompat.setDecorFitsSystemWindows(window, true)
            window.statusBarColor = TvStyle.background
            window.decorView.systemUiVisibility =
                View.SYSTEM_UI_FLAG_FULLSCREEN or
                    View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                    View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
        }
    }

    /** 手机刷一刷页：视频铺满整屏，仅保留可上滑唤出的系统手势区。 */
    private fun applyFeedImmersive() {
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        window.decorView.systemUiVisibility =
            View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or
                View.SYSTEM_UI_FLAG_FULLSCREEN or
                View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
    }

    /** 播放页沉浸：横竖屏切换 / 控制层开关后重新收起状态栏与导航栏。 */
    internal fun playerUiActive() = screen == "player"

    private fun applyPlayerImmersive() {
        if (screen != "player") return
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        // Android 11+ 走 WindowInsetsController，系统（含 MIUI/HyperOS）才会真正常驻隐藏状态栏。
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowCompat.getInsetsController(window, window.decorView).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }
        window.decorView.systemUiVisibility =
            View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or
                View.SYSTEM_UI_FLAG_FULLSCREEN or
                View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        // 弹窗关闭、通知栏下拉等系统交互后状态栏会回来，重新获得焦点时再收一次。
        if (!hasFocus) return
        if (screen == "player") applyPlayerImmersive() else applySystemBars()
    }

    // 内容页总入口：复用顶部导航，只替换当前栏目的内容。
    private fun showCatalog(
        load: Boolean = false,
        focusNav: Boolean = false,
        focusType: Boolean = false,
    ) {
        applyBrowseOrientation()
        holdFrameForRebuild()
        val loadRemote = load && !localCatalog()
        relatedSection = null
        detailTrail.clear()
        reservationFilters.clear()
        initialCatalogPending = false
        restoreStoppedPage = false
        pendingDetail = null
        // Never cache a new page number with the previous page's results while a request is
        // pending.
        if (loadRemote) {
            val cached =
                if (tab == 0 && page == 1 && collection == null) library.cachedHome(ContentType.COMIC) else null
            catalog = cached?.items ?: emptyList()
            hasMore = cached?.hasMore ?: false
            ranking = null
            homeFromCache = cached != null
        }
        invalidatePage()
        screen = "catalog"
        releaseCatalogViews()
        if (tab == 3) mirrorCloudFavoritesToLocal()
        val shell = catalogShell?.takeIf { it.parent === root } ?: CatalogShell(this, phoneLayout = phoneUi(), phone = { anchor -> phoneConsole.show(anchor) }) { next -> switchTab(next) }.also {
            root.removeAllViews()
            root.setBackgroundColor(TvStyle.background)
            root.addView(it, FrameLayout.LayoutParams(-1, -1))
            catalogShell = it
            // 新建外壳会清空 root，把上一帧遮罩重新压回顶层，首屏切换也不露出黑底。
            rebuildVeil?.takeIf { veil -> veil.parent == null }?.let { veil ->
                root.addView(veil, FrameLayout.LayoutParams(-1, -1))
            }
        }
        shell.clearBody()
        shell.select(tab)
        // 排行榜没有通栏大图，必须和其它页一样让出状态栏，否则顶栏会钻到状态栏底下。
        shell.updatePhoneChrome(tab == 0 || tab == 8)
        shell.updateImmersive(phoneUi() && tab == 8)
        if (phoneUi() && tab == 8) applyFeedImmersive()
        nav.addAll(shell.navigation)
        val container = shell.body
        if (tab != 0 && tab != 8 && foreground && library.isLoaded && !favoriteMonitor.running)
            main.post { if (foreground && screen == "catalog") favoriteMonitor.check() }
        if (tab == 6) {
            val body = column()
            container.addView(body, lp(-1, 0).apply { weight = 1f })
            settings(body, if (phoneUi()) phoneSettingsDetail else null)
            settingsSidebar.getOrNull(settingsGroup)?.let { nav[tab].nextFocusDownId = it.id }
            if (focusNav) nav[tab].requestFocus()
            return
        }
        if (tab == 8) {
            favoriteMonitor.stop()
            homeFeedIdentity = cloudAccount.recommendationIdentity
            if (cloudAccount.recommendationLoading) {
                container.addView(text("正在恢复账号推荐…", 18f, muted))
                if (focusNav) nav[8].requestFocus()
                return
            }
            val feed = createHomeFeed(listOf(nav[8]))
            homeFeed = feed
            container.addView(feed, lp(-1, 0).apply { weight = 1f })
            feed.start(foreground, focusNav)
            return
        }
        if (tab == 2) {
            val ranks =
                RankingScreen(
                    this,
                    phoneUi(),
                    rankBrowser,
                    nav,
                    tvTools,
                    ::loadCover,
                    { item -> openSeries(item) },
                    { item, anchor -> quickActions(item, anchor) },
                    { board, done ->
                        // 榜单加载走独立并行通道：不与全局 work() 互相取消，快速切换
                        // 多个榜单时各自的读取都会完成并写入会话缓存。
                        rankWorker.submit {
                            val result = runCatching { repository.rankSnapshot(board) }
                            main.post {
                                if (isDestroyed) return@post
                                result.fold(
                                    { done(it, null) },
                                    { done(null, it.message ?: "网络暂不可用") },
                                )
                            }
                        }
                    },
                    openStats = { showPhoneViewingStats() },
                    openSettings = { switchTab(6) },
                    exit = { switchTab(0) },
                )
            rankingScreen = ranks
            container.addView(ranks, lp(-1, 0).apply { weight = 1f })
            ranks.start(load, focusNav)
            return
        }
        if (tab == 1) {

            val browser = DiscoveryScreen(
            this, discoveryBrowser, nav[tab], ::loadCover,
            { openSeries(it) }, ::quickActions,
            { selection, cursor, done ->
                work({ repository.filteredDiscovery(selection, cursor) },
                    { done(it, null) }, { done(null, it) })
            },
            // 手机分区页（真人剧/漫剧/AI 剧）左上角返回：清掉分区条件回到发现页。
            exit = {
                phoneGenreTitle = null
                discoveryBrowser.selection = DiscoverySelection()
                switchTab(0)
            },
            topInset = if (phoneUi()) statusBarInset() else 0,
            )
            discoveryScreen = browser
            browser.setTitle(phoneGenreTitle)
            // 在找剧页里换类型（真人剧/漫剧/AI 剧）时标题跟着变，重置成全部类型就回到"找剧"。
            browser.genreChanged = { genre ->
                phoneGenreTitle = phoneGenres.firstOrNull { it.first == genre }?.second
                browser.setTitle(phoneGenreTitle)
            }
            browser.setSideEntry(nav[1])
            container.addView(browser, lp(-1, 0).apply { weight = 1f })
            nav.forEach { it.nextFocusDownId = browser.entry().id }
            browser.navigationChanged = { nav.forEach { it.nextFocusDownId = browser.entry().id } }
            browser.start(!focusNav)
            if (focusNav) nav[tab].requestFocus()
            return
        }
        if (tab == 7 && phoneUi()) {
            container.addView(phoneSearchBar(), lp(-1, -2))
            if (query.isBlank()) {
                phoneSearchLanding(container)
                return
            }
        } else if (tab == 7) {
            val panel =
                TvSearchPanel(
                    this,
                    searchDraft ?: query,
                    library.searches().map { it.query },
                    nav[tab],
                    repository::searchSuggestions,
                    ::runSearch,

                )
            tvSearchPanel = panel
            searchEditState?.let { panel.restore(it) }
            if (query.isNotBlank()) { panel.resultTitle(query); panel.showResults() }
            searchInput = panel.input
            searchButton = panel.searchButton
            searchSuggestions = panel.suggestions
            panel.resultEntry = { continuousCatalog?.grid?.takeIf { catalog.isNotEmpty() } }
            container.addView(panel, lp(-1, 0).apply { weight = 1f })
            nav.forEach { it.nextFocusDownId = panel.entry().id }
            if (query.isBlank()) {
                panel.results.addView(TvEmptyState(this, "想看什么？", "输入剧名或拼音，选择联想词或按搜索\n也可以用手机输入"), lp(-1, -1))
                panel.entry().requestFocus()
                return
            }
        } else if (tab > 2) {
            val personalTabs = row()
            listOf(3 to "收藏", 4 to "观看历史", 5 to "预约").forEach { (index, label) ->
                addButton(personalTabs, label, index == tab) { switchTab(index) }
            }
            container.addView(personalTabs)
            // 遥控器：侧栏下键进入本页的分页/操作区，避免焦点被困在导航栏。
            val personalIndex = (tab - 3).coerceIn(0, personalTabs.childCount - 1)
            nav.forEach { it.nextFocusDownId = personalTabs.getChildAt(personalIndex).id }
            for (i in 0 until personalTabs.childCount) {
                personalTabs.getChildAt(i).nextFocusUpId = nav[tab].id
            }
            val phone = phoneUi()
            if (phone) {
                // 手机端把追剧 / 最近观看拆成独立页，隐藏旧分页条，改用官方头部。
                personalTabs.visibility = View.GONE
                phonePersonalHeader(container, tab)
                nav.forEach { it.nextFocusDownId = container.getChildAt(container.childCount - 1).id }
            }
            val heading =
                if (phone) column().apply { visibility = View.GONE }
                else row().apply { setPadding(0, dp(4), 0, dp(4)) }
            heading.addView(
                text(
                        when (tab) {
                            3 -> "追剧"
                            4 -> "观看历史"
                            else -> "账户预约"
                        },
                        if (phone) 18f else 22f,
                    )
                    .apply {
                        typeface = TvType.strong
                        if (phone) setPadding(0, dp(4), 0, dp(2))
                    },
                if (phone) lp(-1, -2)
                else lp(0, -2).apply { weight = 1f },
            )
            val actions = if (phone) row() else heading
            if (isFavorites())
                favoriteCheck =
                    addButton(actions, "检查更新") { favoriteMonitor.check(force = true) }
                        .apply { nextFocusUpId = nav[tab].id }
            if (isHistory() && library.history().isNotEmpty()) {
                historyManage =
                    addButton(actions, "管理本机记录") {
                            val rows = library.history()
                            tvTools.choose(
                                "选择要管理的本机观看记录",
                                rows.map { it.series.title },
                                historyManage,
                                { index -> manageHistory(rows[index].series, historyManage) },
                                "清空本机记录",
                            ) {
                                tvTools.confirm(
                                    "清空本机观看记录",
                                    "只删除这台电视的观看进度，账户历史和本机收藏均保留。",
                                    historyManage,
                                ) {
                                    library.clearHistory()
                                    catalogFocus = ""
                                    showCatalog()
                                }
                            }
                        }
                        .apply { nextFocusUpId = nav[tab].id }
            }
            if (accountCatalog()) {
                historyManage =
                    addButton(
                            actions,
                            if (!cloudAccount.signedIn) "登录红果"
                            else
                                when {
                                    isFavorites() -> "刷新收藏"
                                    isHistory() -> "刷新历史"
                                    else -> "刷新预约"
                                },
                        ) {
                            if (!cloudAccount.signedIn) cloudAccount.show()
                            else refreshAccountSection()
                        }
                        .apply { nextFocusUpId = nav[tab].id }
                addButton(actions, "账号管理") { cloudAccount.show() }
                    .apply { nextFocusUpId = nav[tab].id }
            }
            container.addView(heading)
            heading.visibility = if (phone) View.GONE else View.VISIBLE
            if (phone) {
                actions.visibility = View.GONE
                container.addView(actions)
            }
            if (!phone && (tab == 3 || tab == 4)) {
                val note = if (!cloudAccount.signedIn) "本机记录 · 登录后在这里合并显示账户记录"
                    else if (tab == 3) "本机与账户追剧已合并 · 相同剧集只显示一次 · ${cloudAccount.favoriteState().message}"
                    else "本机与账户历史已合并 · 按最近观看排序 · ${cloudAccount.historyStatus}"
                container.addView(text(note, 12f, muted).apply { maxLines = 2 })
            }
            if (tab == 5 && !phone) {
                val state = cloudAccount.reservationState(reservationOnline)
                val filters = row().apply { setPadding(0, dp(2), 0, dp(4)) }
                for (online in listOf(true, false)) {
                    val category = cloudAccount.reservationState(online)
                    val count = if (category.loaded) category.rows.size.toString() else "—"
                    reservationFilters +=
                        addButton(
                                filters,
                                "${if(online) "已上线" else "待上线"} · $count",
                                reservationOnline == online,
                            ) {
                                reservationOnline = online
                                page = 1
                                catalogFocus = ""
                                showCatalog()
                            }
                            .apply { nextFocusUpId = historyManage!!.id }
                }
                filters.addView(
                    text(
                            "${cloudAccount.accountLabel} · ${state.message}\n每类读取最近 20 部预约，以下数量为当前已加载数",
                            12f,
                            muted,
                        )
                        .apply {
                            maxLines = 2
                            ellipsize = TextUtils.TruncateAt.END
                            setPadding(dp(10), 0, 0, 0)
                        },
                    lp(0, -2).apply { weight = 1f },
                )
                container.addView(filters)
                historyManage?.nextFocusDownId =
                    reservationFilters[if (reservationOnline) 0 else 1].id
                nav.forEach { it.nextFocusDownId = historyManage!!.id }
            }
        }
        val body = column()
        catalogBody = body
        (tvSearchPanel?.results ?: container).addView(body, lp(-1, 0).apply { weight = 1f })
        if (localCatalog()) {
            catalog = localItems()
            ranking = null
            page = 1
            hasMore = false
        }
        if (loadRemote) {
            if (tab == 0) catalogGrid(body, focusNav, focusType, loading = true)
            else {
                message(body, "正在加载…")
                if (tvSearchPanel != null) tvSearchPanel?.entry()?.requestFocus()
                else if (focusType) typeButtons[hotContentType]?.requestFocus()
                else nav[tab].requestFocus()
            }
            val requestTab = tab
            val requestPage = page
            val requestQuery = query
            val requestType = if (collection == "hotMore") hotContentType else ContentType.COMIC
            work(
                {
                    val result =
                        when (requestTab) {
                            0 -> repository.home(requestPage, requestType)
                            2 -> repository.comicRanking(requestPage)
                            else -> repository.searchAll(requestQuery, requestPage)
                        }
                    result
                },
                { result ->
                    if (requestTab == 0 && requestPage == 1 && collection == null)
                        library.cacheHome(requestType, result.items, result.hasMore)
                    run {
                        catalog =
                            if (requestPage > 1) (catalog + result.items).distinctBy { it.id }
                            else result.items
                        hasMore = result.hasMore
                        catalogInfiniteLoading = false
                        ranking = result.ranking
                        val keepNav = nav.any { it.hasFocus() }
                        val keepType = typeButtons.values.any { it.hasFocus() }
                        val keepInput = searchInput?.hasFocus() == true
                        val keepSuggestion =
                            tvSearchPanel?.findFocus() ?: searchSuggestions?.findFocus()
                        rankSubtitle?.text =
                            ranking?.updatedText?.ifBlank { "来源：红果漫剧热播榜" } ?: "来源：红果漫剧热播榜"
                        val focusResults = submittedSearch == requestQuery &&
                            !keepNav &&
                            tvSearchPanel?.entry()?.hasFocus() == true
                        homeScreen?.capturePosition()?.let { homePosition = it; catalogFocus = it.focus }
                        // 刷新拿到新数据后重铺海报时，先用上一帧快照盖住，避免清空到解码之间闪黑。
                        holdFrameForRebuild()
                        body.removeAllViews()
                        catalogGrid(body, keepNav || focusNav, keepType || focusType)
                        if (submittedSearch == requestQuery) submittedSearch = null
                        if (focusResults && catalog.isNotEmpty()) continuousCatalog?.enter()
                        else if (keepInput) searchInput?.requestFocus()
                        else if (keepSuggestion != null) keepSuggestion.requestFocus()
                    }
                },
                { problem ->
                    if (requestTab == 0 && requestPage == 1 && collection == null) {
                        homeScreen?.showStatus(if (catalog.isEmpty()) "热门暂时无法加载，请稍后重新进入首页" else "")
                        return@work
                    }
                    catalogInfiniteLoading = false
                    catalog = emptyList()
                    hasMore = false
                    ranking = null
                    rankSubtitle?.text = "榜单加载失败"
                    if (problem is SearchSessionExpiredException) {
                        page = 1
                        catalogFocus = ""
                        Toast.makeText(this, "搜索结果已过期，已回到第 1 页刷新", Toast.LENGTH_LONG).show()
                        showCatalog(true)
                    } else {
                        holdFrameForRebuild()
                        body.removeAllViews()
                        addCollectionHeader(body)
                        error(body, problem) { showCatalog(true) }
                        searchSuggestions?.updateNavigation()
                        if (focusType) typeButtons[hotContentType]?.requestFocus()
                        else if (resumeCards.isNotEmpty()) resumeCards.first().requestFocus()
                    }
                },
            )
        } else catalogGrid(body, focusNav, focusType)
    }

    /** 手机分类页头部：圆形返回 + 标题 + 三段等宽玻璃胶囊，替代电视端的大文字按钮。 */
    private fun phoneCollectionHeader(body: LinearLayout) {
        val root = column()
        root.setPadding(0, phoneTopSafeInset(), 0, 0)
        val side = dp(16)
        val top = row().apply {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(56)
            setPadding(side, dp(8), side, dp(4))
        }
        val back = ImageView(this).apply {
            id = View.generateViewId()
            setImageDrawable(TvGlyph(30, dp(24), TvStyle.text))
            scaleType = ImageView.ScaleType.CENTER
            background = TvStyle.glass(this@MainActivity, radius = TvStyle.RADIUS_FULL)
            isFocusable = true
            isClickable = true
            contentDescription = "返回首页"
            setOnClickListener {
                leaveCollection()
                showCatalog()
            }
        }
        collectionBack = back
        top.addView(back, lp(dp(40), dp(40)).apply { rightMargin = dp(12) })
        val heading = row().apply { gravity = Gravity.CENTER_VERTICAL }
        heading.addView(
            text(
                when (collection) {
                    "later" -> "稍后看"
                    "updates" -> "收藏有更新"
                    "resume" -> "接着看"
                    "hot", "hotMore" -> "热门剧"
                    else -> "发现"
                },
                UiType.HEADING,
            ).apply { typeface = TvType.strong },
        )
        if (catalog.isNotEmpty()) {
            heading.addView(text(" · ${catalog.size}", UiType.CAPTION, muted).apply { setPadding(dp(4), dp(4), 0, 0) })
        }
        top.addView(heading, lp(0, -2).apply { weight = 1f })
        top.addView(
            ImageView(this).apply {
                setImageDrawable(TvGlyph(31, dp(24), TvStyle.text))
                scaleType = ImageView.ScaleType.CENTER
                background = TvStyle.glass(this@MainActivity, radius = TvStyle.RADIUS_FULL)
                isFocusable = true
                isClickable = true
                contentDescription = "刷新"
                setOnClickListener { showCatalog(true) }
            },
            lp(dp(40), dp(40)),
        )
        root.addView(top, lp(-1, -2))

        if (collection == "hot" || collection == "hotMore") {
            typeButtons.clear()
            val selected = if (collection == "hot") ContentType.COMIC else hotContentType
            val segment = row().apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(4), dp(4), dp(4), dp(4))
                background = TvStyle.glass(this@MainActivity, radius = TvStyle.RADIUS_FULL)
            }
            ContentType.entries.forEach { type ->
                val cell = TvTextView(this).apply {
                    text = type.label
                    textSize = UiType.BODY
                    includeFontPadding = false
                    gravity = Gravity.CENTER
                    isClickable = true
                    setTextColor(if (selected == type) TvStyle.onAccent else muted)
                    typeface = if (selected == type) Typeface.create("sans-serif", Typeface.BOLD) else TvType.regular
                    background =
                        if (selected == type) TvStyle.shape(this@MainActivity, TvStyle.selection, radius = TvStyle.RADIUS_FULL)
                        else TvStyle.shape(this@MainActivity, Color.TRANSPARENT, radius = TvStyle.RADIUS_FULL)
                    setOnClickListener { switchContentType(type) }
                }
                typeButtons[type] = cell
                segment.addView(cell, LinearLayout.LayoutParams(0, dp(UiSize.CHIP), 1f))
            }
            root.addView(
                segment,
                lp(-1, dp(44)).apply {
                    leftMargin = side
                    rightMargin = side
                    topMargin = dp(4)
                    bottomMargin = dp(8)
                },
            )
        } else {
            root.addView(
                text(
                    when (collection) {
                        "later" -> "还没开看的短剧，按加入时间排列"
                        "updates" -> "追剧里有新集数的作品"
                        "resume" -> "看过但还没看完的短剧"
                        else -> ""
                    },
                    12f,
                    muted,
                ).apply { setPadding(side, dp(2), side, dp(8)) },
                lp(-1, -2),
            )
        }
        body.addView(root, lp(-1, -2))
    }

    private fun addCollectionHeader(body: LinearLayout) {
        collectionBack = null
        if (collection != null) {
            if (phoneUi()) {
                phoneCollectionHeader(body)
                return
            }
            val heading = row()
            collectionBack =
                addButton(heading, "‹ 返回首页") {
                        leaveCollection()
                        showCatalog()
                    }
                    .apply {
                        nextFocusUpId = id
                        nextFocusDownId = id
                    }
            if (collection != "hot" && collection != "hotMore") heading.addView(
                text(
                    when (collection) {
                        "later" -> "稍后看"
                        "updates" -> "收藏有更新"
                        else -> "接着看"
                    },
                    22f,
                )
            )
            if (collection == "hot" || collection == "hotMore") {
                typeButtons.clear()
                val selected = if (collection == "hot") ContentType.COMIC else hotContentType
                ContentType.entries.forEach { type ->
                    typeButtons[type] = addButton(heading, type.label, selected == type) { switchContentType(type) }
                        .apply { nextFocusUpId = id; nextFocusDownId = id }
                }
            }
            body.addView(heading)
        }
    }

    private fun catalogGrid(
        body: LinearLayout,
        focusNav: Boolean,
        focusType: Boolean = false,
        loading: Boolean = false,
    ) {
        if (tab == 0 && page == 1 && collection == null) {
            renderHome(body, focusNav, focusType, loading)
            return
        }
        resumeCards.clear()
        catalogCards.clear()
        cardImages.clear()
        addCollectionHeader(body)
        catalogPageKey =
            "$tab:${collection.orEmpty()}:$page:$query:${if(accountCatalog()) cloudAccount.historyScope else 0}:$reservationOnline"
        if (tab == 7 && collection == null) {
            renderContinuousDiscovery(body, focusNav, focusType)
            return
        }
        val preview = SeriesPreview(this)
        // 收藏/历史卡片自身已带剧名，电视端不再额外占一行选中标题。
        preview.visibility = View.GONE
        selectionPreview = preview
        body.addView(preview)
        val scroll =
            ScrollView(this).apply {
                isFillViewport = false
                isVerticalScrollBarEnabled = false
                clipToPadding = false
            }
        catalogScroll = scroll
        val list = column().apply { if (phoneUi()) setPadding(0, 0, 0, dp(112)) }
        scroll.addView(list)
        body.addView(scroll, lp(-1, 0).apply { weight = 1f })
        var restoringScroll = true
        val displayed =
            if (tab == 0) catalog.filterNot { it.id in library.hidden() } else catalog
        if (displayed.isEmpty()) {
            val empty =
                when {
                    tab == 1 -> if (query.isBlank()) "该分类暂无剧集，可切换题材或输入关键词搜索" else "没有找到相关剧集，换个关键词试试"
                    isFavorites() ->
                        if (!cloudAccount.signedIn) "还没有追剧，可在剧集详情点「＋ 追」，或登录后合并账户追剧"
                        else if (cloudAccount.favoriteState().loading) "正在读取账户收藏…"
                        else if (!cloudAccount.favoriteState().loaded) "账户追剧读取失败，请按上方刷新重试"
                        else "还没有追剧，可在剧集详情点「＋ 追剧」，或在手机追剧后刷新"
                    isHistory() ->
                        if (!cloudAccount.signedIn) "暂无观看历史，播放后会自动记录；登录后可合并显示账户历史"
                        else if (cloudAccount.historyLoading) "正在读取账户观看历史…"
                        else if (!cloudAccount.historyReady) "账户历史读取失败，请按上方刷新重试"
                        else "暂无观看历史，播放后会自动记录"
                    tab == 5 ->
                        if (!cloudAccount.signedIn) "登录红果账号后，在这里同步手机预约"
                        else if (cloudAccount.reservationState(reservationOnline).loading)
                            "正在读取预约记录…"
                        else if (!cloudAccount.reservationState(reservationOnline).loaded)
                            "预约读取失败，请按上方刷新预约重试"
                        else if (reservationOnline) "当前没有已上线的预约" else "当前没有待上线的预约"
                    else -> "本页没有更多内容"
                }
            preview.visibility = View.GONE
            if (phoneUi() && (isFavorites() || isHistory())) {
                val emptyBox = column().apply { gravity = Gravity.CENTER_HORIZONTAL; setPadding(dp(24), dp(120), dp(24), 0) }
                val icon =
                    ImageView(this).apply {
                        setImageDrawable(TvGlyph(if (isFavorites()) 16 else 15, dp(88), TvStyle.muted))
                        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    }
                emptyBox.addView(icon, lp(dp(88), dp(88)))
                emptyBox.addView(
                    text(if (isFavorites()) "还没有追剧" else "还没有观看记录", UiType.HEADING).apply {
                        typeface = TvType.strong
                        gravity = Gravity.CENTER
                        setPadding(0, dp(14), 0, 0)
                    },
                    lp(-1, -2),
                )
                emptyBox.addView(
                    text(
                            if (isFavorites()) "去发现页，挑一部喜欢的短剧。" else "播放过的短剧会出现在这里。",
                            UiType.BODY,
                            muted,
                        ).apply { gravity = Gravity.CENTER; setPadding(0, dp(12), 0, 0) },
                    lp(-1, -2),
                )
                list.addView(emptyBox, lp(-1, -2))
            } else {
                message(list, if (loading) "正在加载推荐…" else empty)
                if (!loading && (isHistory() || isFavorites())) {
                    addButton(list, "去首页看看") { switchTab(0) }
                }
            }
            // 空页不再显示翻页按钮，后续内容由滚动自动加载。
            if (resumeCards.isNotEmpty()) {
                typeButtons.values.forEach { it.nextFocusDownId = resumeCards.first().id }
                resumeCards.forEach { it.nextFocusDownId = it.id }
            }
            if (focusType) typeButtons[hotContentType]?.requestFocus()
            else if (collectionBack != null && !focusNav) collectionBack?.requestFocus()
            else if (focusNav || resumeCards.isEmpty()) nav[tab].requestFocus()
            else resumeCards.first().requestFocus()
            return
        }
        if (phoneUi() && (isFavorites() || isHistory())) {
            phonePersonalList(list, displayed, tab)
            return
        }
        val cards = mutableListOf<View>()
        val phone = phoneUi()
        val count = if (phone) UiScale.phoneColumns(this) else UiScale.tvColumns(this)
        val gap = dp(if (phone) 10 else 14)
        val gridSide = if (phone) dp(16) else 0
        val reserved = if (phone) gridSide * 2 else dp(48)
        val width =
            ((resources.displayMetrics.widthPixels - reserved - gap * (count - 1)) / count).toInt()
        displayed.chunked(count).forEach { items ->
            val line = row().apply {
                gravity = Gravity.TOP
                if (phone) setPadding(gridSide, 0, gridSide, 0)
            }
            items.forEachIndexed { columnIndex, item ->
                val card = column()
                card.setPadding(if (phone) 0 else dp(4), dp(4), if (phone) 0 else dp(4), dp(6))
                focusStyle(card)
                card.contentDescription = item.title
                card.tag = item.id
                catalogCards[item.id] = card
                val position = if (tab == 2) ranking?.positions?.get(item.id) else null
                val artwork = FrameLayout(this).apply {
                    background = TvStyle.shape(this@MainActivity, TvStyle.surface, radius = TvStyle.RADIUS_L)
                }
                card.addView(
                    artwork,
                    lp(-1, ((width - dp(8)) / TvStyle.POSTER_ASPECT).roundToInt()),
                )
                val image =
                    ImageView(this).apply {
                        scaleType = ImageView.ScaleType.CENTER_CROP
                        clipToOutline = true
                        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    }
                artwork.addView(image, FrameLayout.LayoutParams(-1, -1))
                artwork.addView(
                    View(this).apply {
                        background = GradientDrawable(
                            GradientDrawable.Orientation.BOTTOM_TOP,
                            intArrayOf(Color.argb(178, 0, 0, 0), Color.TRANSPARENT),
                        )
                        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    },
                    FrameLayout.LayoutParams(-1, -1),
                )
                loadCover(image, item.cover)
                cardImages[item.id] = image to item.cover
                if (tab == 2) {
                    val rankLabel = position?.rank?.let { "第 $it 名" } ?: "名次暂无"
                    artwork.addView(
                        text(rankLabel, 15f).apply {
                            typeface = TvType.strong
                            setPadding(dp(8), dp(5), dp(8), dp(5))
                            background =
                                rounded(
                                    if ((position?.rank ?: Int.MAX_VALUE) <= 3) accent
                                    else Color.rgb(28, 31, 39)
                                )
                        },
                        FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.START),
                    )
                    card.contentDescription =
                        "$rankLabel，${item.title}，${position?.heat?.ifBlank { "热度暂无" } ?: "热度暂无"}"
                }
                card.addView(
                    text(item.title, if (phoneUi()) 13.5f else 14f).apply {
                        maxLines = 2
                        minLines = 2
                        ellipsize = TextUtils.TruncateAt.END
                        setPadding(if (phone) 0 else dp(3), dp(5), if (phone) 0 else dp(3), 0)
                    },
                    lp(-1, -2).apply { weight = 1f },
                )
                val cloud = if (isHistory()) mergedCloudProgress(item.id) else null
                val progress =
                    cloud?.let {
                        WatchProgress(
                            it.series,
                            it.episodeId,
                            it.episodeIndex,
                            it.position,
                            it.duration,
                            false,
                            it.updatedAt,
                        )
                    }
                        ?: if (isHistory() || collection == "resume") library.progress(item.id)
                        else null
                val summary =
                    when {
                        tab == 5 -> collectionEpisodeLabel(item) + "\n" + selectionStatus(item)
                        tab == 3 -> collectionEpisodeLabel(item)
                        tab == 4 ->
                            collectionEpisodeLabel(item) +
                                (progress?.let { " · ${formatTime(it.position)}" } ?: "")
                        tab == 2 -> position?.heat?.ifBlank { "热度暂无" } ?: "热度暂无"
                        else -> item.badge
                    }
                val badge =
                    text(summary, if (phoneUi()) 11.5f else 12f, if (tab == 2) accent else muted)
                        .apply {
                            maxLines = if (tab == 5) 3 else if (tab == 3 || tab == 4) 2 else 1
                            minLines = maxLines
                            minHeight =
                                dp(if (tab == 5) 45 else if (tab == 3 || tab == 4) 31 else 18)
                            ellipsize = TextUtils.TruncateAt.END
                            setPadding(if (phone) 0 else dp(3), 0, 0, 0)
                        }
                card.addView(badge, lp(-1, -2))
                if (isFavorites()) favoriteBadges[item.id] = badge
                card.setOnClickListener {
                    if (reservationNotice(item, card)) return@setOnClickListener
                    catalogFocus = item.id
                    tapPoster = posterSeedOf(card) ?: tapPoster
                    // 普通海报入口统一遵循“电视默认进入全屏播放”；
                    // 历史进度由 openSeries/openDetail 内部按续播规则取。
                    openSeries(item, isHistory() || collection == "resume" || collection == "updates")
                }
                card.setOnLongClickListener {
                    catalogFocus = item.id
                    quickActions(item, card)
                    true
                }
                card.setOnKeyListener { _, key, event ->
                    if (key == KeyEvent.KEYCODE_MENU) {
                        if (event.action == KeyEvent.ACTION_UP) {
                            catalogFocus = item.id
                            quickActions(item, card)
                        }
                        true
                    } else false
                }
                card.setOnFocusChangeListener { _, focused ->
                    card.background = TvStyle.card(this, focused)
                    if (focused) {
                        catalogFocus = item.id
                        loadCover(image, item.cover)
                        preview.show(collectionPreviewSeries(item), selectionStatus(item))
                        if (!restoringScroll)
                            scroll.post {
                                scroll.smoothScrollTo(
                                    0,
                                    when {
                                        line.top < scroll.scrollY -> line.top
                                        line.bottom > scroll.scrollY + scroll.height ->
                                            if (line.height >= scroll.height) line.top
                                            else (line.bottom - scroll.height).coerceAtLeast(0)
                                        else -> scroll.scrollY
                                    },
                                )
                            }
                    }
                }
                // The row measures its tallest card, then stretches siblings to keep badges
                // aligned.
                line.addView(
                    card,
                    lp(width, -1).apply { if (columnIndex < count - 1) rightMargin = gap },
                )
                cards += card
            }
            list.addView(line, lp(-1, -2).apply { bottomMargin = dp(12) })
        }
        // 无限滚动：不再放上一页/下一页按钮；电视端在最后一行继续按“下”自动续载。
        val loadProbe =
            if (!phoneUi() && hasMore && cards.isNotEmpty())
                View(this).apply {
                    id = View.generateViewId()
                    isFocusable = true
                    isFocusableInTouchMode = true
                    alpha = 0f
                    setOnFocusChangeListener { _, focused -> if (focused) loadMoreCatalog(scroll) }
                }
            else null
        loadProbe?.let { list.addView(it, lp(dp(4), dp(1))) }
        val next: View? = loadProbe
        val prev: View? = null
        cards.forEachIndexed { index, card ->
            card.nextFocusLeftId = if (index % count == 0) nav[tab].id else cards[index - 1].id
            card.nextFocusRightId =
                if (index % count == count - 1 || index == cards.lastIndex) card.id
                else cards[index + 1].id
            card.nextFocusUpId =
                if (index < count)
                    (searchInput?.id
                        ?: collectionBack?.id
                        ?: reservationFilters.getOrNull(if (reservationOnline) 0 else 1)?.id
                        ?: typeButtons[hotContentType]?.id
                        ?: rankRefresh?.id
                        ?: favoriteCheck?.id
                        ?: historyManage?.id
                        ?: resumeCards.getOrNull(minOf(index, 2))?.id
                        ?: nav[tab].id)
                else cards[index - count].id
            card.nextFocusDownId =
                if (index + count < cards.size) cards[index + count].id
                else if (index / count < cards.lastIndex / count) cards.last().id
                else
                    next?.takeIf { it.isFocusable }?.id
                        ?: prev?.takeIf { it.isFocusable }?.id
                        ?: card.id
        }
        nav.forEach {
            it.nextFocusDownId =
                searchInput?.id
                    ?: typeButtons[hotContentType]?.id
                    ?: rankRefresh?.id
                    ?: favoriteCheck?.id
                    ?: historyManage?.id
                    ?: cards.first().id
        }
        rankRefresh?.nextFocusDownId = cards.first().id
        historyManage?.nextFocusDownId =
            reservationFilters.getOrNull(if (reservationOnline) 0 else 1)?.id ?: cards.first().id
        reservationFilters.forEach { it.nextFocusDownId = cards.first().id }
        favoriteCheck?.nextFocusDownId = cards.first().id
        collectionBack?.nextFocusDownId = cards.first().id
        typeButtons.values.forEach { it.nextFocusDownId = cards.first().id }
        resumeCards.forEachIndexed { index, v ->
            v.nextFocusDownId = cards[minOf(index, cards.lastIndex)].id
        }
        if (resumeCards.isNotEmpty())
            cards.take(count).forEachIndexed { index, v ->
                v.nextFocusUpId = resumeCards[minOf(index, resumeCards.lastIndex)].id
            }
        else
            homeUpdates?.let { updates ->
                updates.nextFocusUpId = typeButtons[hotContentType]?.id ?: nav[0].id
                updates.nextFocusDownId = cards.first().id
                cards.take(count).forEach { it.nextFocusUpId = updates.id }
            }
        typeButtons.values.forEach {
            it.nextFocusDownId =
                searchInput?.id
                    ?: resumeCards.firstOrNull()?.id
                    ?: homeUpdates?.id
                    ?: cards.first().id
        }
        searchInput?.nextFocusDownId = cards.first().id
        searchButton?.nextFocusDownId = cards[minOf(4, cards.lastIndex)].id
        searchActions.forEach { it.nextFocusDownId = cards[minOf(4, cards.lastIndex)].id }
        if (focusType) typeButtons[hotContentType]?.requestFocus()
        else if (focusNav) nav[tab].requestFocus()
        else if (
            resumeCards.isNotEmpty() &&
                (catalogFocus.isEmpty() || catalogFocus.startsWith("resume:"))
        )
            (resumeCards.firstOrNull { it.tag == catalogFocus } ?: resumeCards.first())
                .requestFocus()
        else cards[displayed.indexOfFirst { it.id == catalogFocus }.coerceAtLeast(0)].requestFocus()
        attachInfiniteScroll(scroll) { restoringScroll }
        val savedScroll = scrollPositions[catalogPageKey]
        val pendingScroll = pendingCatalogScrollY
        pendingCatalogScrollY = null
        scroll.post {
            if (catalogScroll !== scroll) return@post
            if (pendingScroll != null) {
                scroll.scrollTo(0, pendingScroll)
                restoringScroll = false
                return@post
            }
            savedScroll?.let { scroll.scrollTo(0, it) }
            (cards.firstOrNull { it.hasFocus() }?.parent as? View)?.let { line ->
                val y =
                    when {
                        line.top < scroll.scrollY -> line.top
                        line.bottom > scroll.scrollY + scroll.height ->
                            if (line.height >= scroll.height) line.top
                            else line.bottom - scroll.height
                        else -> scroll.scrollY
                    }
                scroll.scrollTo(0, y.coerceAtLeast(0))
            }
            restoringScroll = false
        }
    }

    private fun loadMoreCatalog(scroll: ScrollView) {
        if (catalogInfiniteLoading || !hasMore || localCatalog() || screen != "catalog") return
        if (page >= 100) {
            hasMore = false
            return
        }
        catalogInfiniteLoading = true
        pendingCatalogScrollY = scroll.scrollY
        page++
        showCatalog(true)
    }

    private fun attachInfiniteScroll(scroll: ScrollView, restoring: () -> Boolean) {
        scroll.setOnScrollChangeListener { _, _, y, _, _ ->
            if (restoring() || catalogInfiniteLoading || !hasMore || localCatalog()) return@setOnScrollChangeListener
            val child = scroll.getChildAt(0) ?: return@setOnScrollChangeListener
            if (child.height > scroll.height && y + scroll.height >= child.height - dp(320)) {
                loadMoreCatalog(scroll)
            }
        }
    }

    private fun renderContinuousDiscovery(
        body: LinearLayout,
        focusNav: Boolean,
        focusType: Boolean,
    ) {
        val requestQuery = query
        continuousKey = requestQuery
        val upper = tvSearchPanel?.resultBackEntry() ?: searchInput ?: nav[tab]
        lateinit var browser: ContinuousCatalogView
        browser =
            ContinuousCatalogView(
                this,
                if (phoneUi()) UiScale.phoneColumns(this)
                else UiScale.tvColumns(this),
                upper,
                { item, recycled ->
                    if (tvSearchPanel != null) {
                        val card = recycled as? SearchResultCard ?: SearchResultCard(this)
                        card.show(item)
                        loadCover(card.image, item.cover)
                        card
                    } else {
                        val card = recycled as? CatalogPosterCard ?: CatalogPosterCard(this)
                        card.show(item)
                        loadCover(card.image, item.cover)
                        card
                    }
                },
                { item -> catalogFocus = item.id },
                { item ->
                    catalogFocus = item.id
                    openSeries(item)
                },
                { item, anchor ->
                    catalogFocus = item.id
                    quickActions(item, anchor)
                },
                {
                    val nextPage = page + 1
                    if (nextPage > 100) {
                        hasMore = false
                        browser.append(emptyList(), false)
                    } else
                        work(
                            { repository.searchAll(requestQuery, nextPage) },
                            { result ->
                                if (continuousCatalog === browser) {
                                    val seen = catalog.mapTo(HashSet()) { it.id }
                                    catalog = catalog + result.items.filter { seen.add(it.id) }
                                    page = nextPage
                                    hasMore = result.hasMore && page < 100
                                    browser.append(result.items, hasMore)
                                    if (tvSearchPanel?.showingResults == true && catalog.size < 12 && hasMore && page < 5)
                                        browser.post { if (continuousCatalog === browser) browser.requestMore(false) }
                                }
                            },
                            { problem ->
                                if (continuousCatalog === browser) {
                                    browser.fail(problem)
                                    if (problem is SearchSessionExpiredException)
                                        tvTools.confirm(
                                            "搜索结果已过期",
                                            "当前列表已保留，是否重新搜索？",
                                            browser.next,
                                        ) {
                                            runSearch(requestQuery)
                                        }
                                }
                            },
                        )
                },
            )
        if (tvSearchPanel != null) browser.useSearchPresentation()
        if (phoneUi()) browser.useTouchPresentation()
        else if (tvSearchPanel == null) browser.useRemoteNavigation()
        continuousCatalog = browser
        body.addView(browser, lp(-1, 0).apply { weight = 1f })
        val position =
            catalogFocus
                .takeIf { it.isNotBlank() }
                ?.let { id ->
                    continuousPositions[continuousKey]?.takeIf { it.id == id }
                        ?: ContinuousCatalogView.Position(id, 0)
                }
        browser.show(catalog, hasMore && page < 100, position)
        if (tvSearchPanel?.showingResults == true && catalog.size < 12 && hasMore && page < 5)
            browser.post { if (continuousCatalog === browser) browser.requestMore(false) }
        nav.forEach { it.nextFocusDownId = searchInput?.id ?: upper.id }
        searchInput?.nextFocusDownId = browser.grid.id
        searchButton?.nextFocusDownId = browser.grid.id
        searchActions.forEach { it.nextFocusDownId = browser.grid.id }
        searchSuggestions?.updateNavigation()
        tvSearchPanel?.let { panel ->
            panel.updateNavigation()
            browser.setSideEntry(if (panel.showingResults) panel.resultBackEntry() else panel.middleEntry() ?: panel.entry())
            nav.forEach { it.nextFocusDownId = panel.entry().id }
        }
        if (focusNav) nav[tab].requestFocus()
        else if (focusType) upper.requestFocus() else browser.enter()
    }

    private fun reservationNotice(series: Series, anchor: View): Boolean {
        if (tab != 5) return false
        val row =
            cloudAccount.reservationState(reservationOnline).rows.firstOrNull {
                it.series.id == series.id
            } ?: return true
        if (row.online) return false
        tvTools.info(series.title, reservationDescription(row) + "\n上线后可在「已上线」中打开观看。", anchor)
        return true
    }

    /** Homepage overlay reuses the account reservation flow without changing detail pages. */
    private fun showHomeRelated(series: Series, anchor: View) {
        fun stillCurrent() = screen == "catalog" && tab == 8 && homeFeedState.current?.id == series.id
        Toast.makeText(this, "正在读取相关作品…", Toast.LENGTH_SHORT).show()
        work(
            { RelatedWorks.ordered(series, repository.related(series.id)) },
            { rows ->
                if (stillCurrent()) {
                    if (rows.isEmpty()) tvTools.info("相关剧集", "暂无相关剧集或可预约作品", anchor)
                    else tvTools.choose(
                        "${series.title} · 相关剧集",
                        rows.map { "${it.series.title} · ${if (it.upcoming) cloudAccount.reservationLabel(it) else "查看剧集"}" },
                        anchor,
                        { index ->
                            val chosen = rows[index]
                            if (!chosen.upcoming) openDetail(chosen.series, false)
                            else if (!cloudAccount.signedIn) cloudAccount.show()
                            else {
                                val accountScope = cloudAccount.historyScope
                                val toast = { message: String ->
                                    if (stillCurrent() && accountScope == cloudAccount.historyScope)
                                        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
                                }
                                if (cloudAccount.reservationLabel(chosen) == "已预约")
                                    tvTools.confirm(
                                        "取消预约",
                                        "取消《${chosen.series.title}》的红果预约？会尝试同步删除官方账号里的预约。",
                                        anchor,
                                    ) { cloudAccount.cancelReservation(chosen.series.id, toast) }
                                else cloudAccount.reserve(chosen, toast)
                            }
                        },
                        covers = rows.map { it.series.cover },
                        loadCover = ::loadCover,
                    )
                }
            },
            { if (stillCurrent()) tvTools.choose("相关剧集读取失败", listOf("重试"), anchor, { showHomeRelated(series, anchor) }) },
        )
    }

    private fun reservationDescription(row: CloudReservation): String {
        if (row.online) return "已上线 · 可观看"
        if (row.publishText.isNotBlank()) return "待上线 · ${row.publishText}"
        return if (row.publishAt > 0)
            "待上线 · 预计 " +
                java.text
                    .SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.CHINA)
                    .format(java.util.Date(row.publishAt))
        else "待上线 · 上线时间暂未公布"
    }

    private fun selectionStatus(series: Series): String {
        if (tab == 5)
            return cloudAccount
                .reservationState(reservationOnline)
                .rows
                .firstOrNull { it.series.id == series.id }
                ?.let(::reservationDescription)
                .orEmpty()
        if (isHistory() && mergedCloudProgress(series.id) != null)
            return mergedCloudProgress(series.id)
                ?.let { "账号进度 · 第 ${it.episodeIndex+1} 集 · ${formatTime(it.position)}" }
                .orEmpty()
        val progress = library.progress(series.id)
        return listOf(
                if (library.favorite(series.id)) "已在本机收藏" else "",
                if (library.queued(series.id)) "稍后看" else "",
                if (library.watched(series.id)) "整剧已看完"
                else
                    progress
                        ?.let { "上次第 ${it.episodeIndex+1} 集 · ${formatTime(it.position)}" }
                        .orEmpty(),
            )
            .filter { it.isNotBlank() }
            .joinToString(" · ")
    }

    private fun renderHome(
        body: LinearLayout,
        focusNav: Boolean,
        focusType: Boolean,
        loading: Boolean,
    ) {
        if (phoneUi()) {
            renderPhoneHome(body, focusNav, loading)
            return
        }
        homeUpdateCount = library.updatedFavorites()
        val preview = SeriesPreview(this)
        if (phoneUi()) preview.visibility = View.GONE
        selectionPreview = preview
        val filter = nav[0]
        val shelves = homeShelves()
        val home =
            HomeScreen(
                this,
                UiScale.tvColumns(this),
                filter,
                ::loadCover,
                { item, label ->
                    preview.show(
                        item,
                        if (label.startsWith("第 ")) selectionStatus(item)
                        else
                            listOf(label, selectionStatus(item))
                                .filter { it.isNotBlank() }
                                .joinToString(" · "),
                    )
                },
                { item, resume -> openSeries(item, resume) },
                ::quickActions,
                { catalogFocus = it },
            )
        home.setSideEntry(nav[0])
        shelves.firstOrNull { it.key == "resume" }?.entries?.firstOrNull()?.let { entry ->
            home.setLeadingSection(HomeSpotlight(this, entry.series, entry.label, true, ::loadCover) { resume ->
                openSeries(entry.series, resume)
            })
        }
        homeScreen = home
        body.addView(home, lp(-1, 0).apply { weight = 1f })
        val hot = catalog.filterNot { it.id in library.hidden() }
        home.render(
            shelves,
            catalogFocus,
            !focusNav && !focusType,
            if (hasMore) {
                {
                    showMoreHot()
                }
            } else null,
            homePosition,
        )
        home.showStatus(if (loading && hot.isEmpty()) "正在加载热门…" else "")
        if (focusNav || focusType) nav[0].requestFocus()
        if (hot.isNotEmpty() && !homeContentLogged) {
            homeContentLogged = true
            body.post {
                android.util.Log.i(
                    "HongguoTV",
                    "Home content ready cached=$homeFromCache elapsedMs=${android.os.SystemClock.elapsedRealtime()-activityStarted}",
                )
            }
        }
        if (launchStarted > 0) {
            val started = launchStarted
            launchStarted = 0
            body.post {
                android.util.Log.i(
                    "HongguoTV",
                    "Home displayed cached=$homeFromCache elapsedMs=${android.os.SystemClock.elapsedRealtime()-started}",
                )
            }
        }
    }

    /** 手机搜索页：系统输入法 + 搜索历史，不再使用电视遥控键盘。 */
    private fun phoneSearchBar(): View {
        val bar = column().apply { setPadding(dp(UiSize.PHONE_PAD), dp(4), dp(UiSize.PHONE_PAD), dp(4)) }
        val line = row().apply { gravity = Gravity.CENTER_VERTICAL }
        val back =
            ImageView(this).apply {
                setImageDrawable(TvGlyph(30, dp(24), muted))
                scaleType = ImageView.ScaleType.CENTER
                background = TvStyle.glass(this@MainActivity, radius = TvStyle.RADIUS_FULL)
                isFocusable = true
                isClickable = true
                contentDescription = "返回"
                setOnClickListener { switchTab(0) }
            }
        line.addView(back, lp(dp(40), dp(40)).apply { rightMargin = dp(12) })
        val box =
            row().apply {
                gravity = Gravity.CENTER_VERTICAL
                background = TvStyle.shape(this@MainActivity, TvStyle.surface, radius = TvStyle.RADIUS_FULL)
                setPadding(dp(12), 0, dp(8), 0)
            }
        box.addView(
            ImageView(this).apply {
                setImageDrawable(TvGlyph(7, dp(24), muted))
                scaleType = ImageView.ScaleType.CENTER
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            },
            lp(dp(24), dp(24)),
        )
        val edit =
            EditText(this).apply {
                hint = "搜索剧名或拼音"
                setSingleLine()
                textSize = UiType.BODY
                setTextColor(white)
                setHintTextColor(muted)
                background = null
                includeFontPadding = false
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(8), 0, 0, 0)
                imeOptions = EditorInfo.IME_ACTION_SEARCH
                setText(searchDraft ?: query)
                setSelection(text.length)
                isFocusableInTouchMode = true
                setOnClickListener {
                    requestFocus()
                    postDelayed(
                        {
                            val imm =
                                getSystemService(android.content.Context.INPUT_METHOD_SERVICE)
                                    as android.view.inputmethod.InputMethodManager
                            imm.showSoftInput(this, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)
                        },
                        120,
                    )
                }
                setOnEditorActionListener { view, actionId, event ->
                    val submit =
                        actionId == EditorInfo.IME_ACTION_SEARCH ||
                            actionId == EditorInfo.IME_ACTION_DONE ||
                            (event?.keyCode == KeyEvent.KEYCODE_ENTER &&
                                event.action == KeyEvent.ACTION_DOWN)
                    if (submit) {
                        runSearch(view.text.toString())
                        true
                    } else false
                }
            }
        searchInput = edit
        box.addView(edit, lp(0, dp(UiSize.CONTROL)).apply { weight = 1f })
        line.addView(box, lp(0, dp(UiSize.CONTROL)).apply { weight = 1f; rightMargin = dp(8) })
        line.addView(
            TvTextView(this).apply {
                text = "搜索"
                textSize = UiType.LABEL
                includeFontPadding = false
                setTextColor(TvStyle.onAccent)
                gravity = Gravity.CENTER
                setPadding(dp(24), 0, dp(24), 0)
                background = TvStyle.shape(this@MainActivity, TvStyle.accent, radius = TvStyle.RADIUS_FULL)
                isClickable = true
                setOnClickListener { runSearch(edit.text.toString()) }
            },
            lp(-2, dp(UiSize.CONTROL)),
        )
        bar.addView(line, lp(-1, -2))
        return bar
    }

    /** 手机搜索落地页：搜索历史逐行列出，避免长剧名把按钮挤出屏幕。 */
    private fun phoneSearchLanding(container: LinearLayout) {
        val list = column()
        list.setPadding(dp(UiSize.PHONE_PAD), dp(12), dp(UiSize.PHONE_PAD), dp(8))
        val history = library.searches().map { it.query }.distinct().take(12)
        val items =
            if (history.isEmpty()) listOf("神明弃我", "剑宗团宠小师妹", "全球死考", "文盲修仙")
            else history
        list.addView(
            text(if (history.isEmpty()) "大家都在搜" else "搜索历史", UiType.CAPTION, muted)
                .apply { setPadding(dp(2), dp(4), dp(2), dp(8)) },
        )
        items.forEach { q ->
            list.addView(
                text(q, UiType.BODY).apply {
                    gravity = Gravity.CENTER_VERTICAL
                    includeFontPadding = false
                    setPadding(dp(16), dp(12), dp(12), dp(12))
                    background = TvStyle.shape(this@MainActivity, TvStyle.surface, radius = TvStyle.RADIUS_M)
                    isClickable = true
                    setOnClickListener { runSearch(q) }
                },
                lp(-1, dp(UiSize.ROW)).apply { bottomMargin = dp(8) },
            )
        }
        container.addView(list, lp(-1, -2))
    }

    /** 手机竖屏首页：三列剧卡网格，铺满整屏并可继续加载。 */
    private var heroCycle: Runnable? = null

    /** 发现页分类分区：上游分类 id 与展示名。 */
    private val phoneGenres =
        listOf("short_play" to "真人剧", "comic_series" to "漫剧", "ai_series" to "AI 剧")

    /** 找剧页标题：从某个分区点进来就记成分区名，从底部"找剧"进来为空（显示"找剧"）。 */
    private var phoneGenreTitle: String? = null

    private val phoneGenreRows = mutableMapOf<String, List<Series>>()
    private val phoneGenreLoading = mutableSetOf<String>()

    /** 已经从网络拉到过的分类。缓存铺完之后仍要靠它判断"要不要再去拉一次"。 */
    private val phoneGenreFresh = mutableSetOf<String>()

    /** 发现页专用并发通道：不走全局单飞 work()，免得和首页请求互相取消。 */
    private val homeIo =
        java.util.concurrent.Executors.newFixedThreadPool(4) { runnable ->
            Thread(runnable, "tangsanguo-home").apply { isDaemon = true }
        }

    private val genrePrefs by lazy { getSharedPreferences("native-genre-cache-v1", MODE_PRIVATE) }

    /** 分类首屏快照：冷启动先把上次的 12 张卡铺出来，网络回来再覆盖。 */
    private fun genreSnapshot(genre: String): List<Series>? =
        runCatching {
                CatalogSnapshot.decode(
                    genrePrefs.getString("g-" + genre, null).orEmpty(),
                    System.currentTimeMillis(),
                )
                    ?.items
            }
            .getOrNull()

    private fun genreSnapshotSave(genre: String, items: List<Series>) {
        if (items.isEmpty()) return
        runCatching {
            genrePrefs
                .edit()
                .putString("g-" + genre, CatalogSnapshot.encode(items.take(12), false, System.currentTimeMillis()))
                .apply()
        }
    }
    private var phoneHomeLoading = false
    private var phoneHomeHasMore = false

    /** 手机发现页：横幅 + 榜单入口 + 分类分区（点进去可无限刷）+ 推荐流（滚到底自动续页）。 */
    private fun renderPhoneHome(body: LinearLayout, focusNav: Boolean, loading: Boolean) {
        homeMoreLoading = false
        catalogCards.clear()
        cardImages.clear()
        catalogPageKey = "phone-home:${page}:${query}"
        val scroll =
            ScrollView(this).apply {
                isVerticalScrollBarEnabled = false
                clipToPadding = false
            }
        catalogScroll = scroll
        val list = column().apply { setPadding(0, 0, 0, dp(96)) }
        scroll.addView(list, lp(-1, -2))
        // 滚动区外面再套一层，专门用来托住"固定不滚"的顶部控件。
        val stage = FrameLayout(this)
        body.addView(stage, lp(-1, 0).apply { weight = 1f })
        stage.addView(scroll, FrameLayout.LayoutParams(-1, -1))
        val topScrim =
            View(this).apply {
                background =
                    GradientDrawable(
                        GradientDrawable.Orientation.TOP_BOTTOM,
                        intArrayOf(Color.argb(170, 8, 7, 7), Color.argb(0, 8, 7, 7)),
                    )
            }
        stage.addView(
            topScrim,
            FrameLayout.LayoutParams(-1, statusBarInset() + dp(88)).apply { gravity = Gravity.TOP },
        )
        stage.addView(
            phoneDiscoverTopRow(),
            FrameLayout.LayoutParams(-1, dp(58) + statusBarInset()).apply { gravity = Gravity.TOP },
        )

        val items = catalog.filterNot { it.id in library.hidden() }
        if (items.isEmpty()) {
            if (loading) list.addView(phoneSkeletonRow(2), lp(-1, -2).apply { topMargin = dp(14) })
            phoneLoadGenres()
            phoneRenderGenres(list)
            if (!loading && focusNav) nav[0].requestFocus()
            scroll.post { scrollPositions[catalogPageKey]?.let { scroll.scrollTo(0, it) } }
            return
        }

        phoneBanner(list, items)
        phoneRenderGenres(list)

        // 和三个分类区同一个标题组件：红条、字号、上下间距完全一致。
        list.addView(PhoneKit.section(this, "为你推荐", action = null), lp(-1, -2))

        val firstCards = phoneAppendCards(list, items)

        list.addView(
            text("内容来自红果短剧，仅作个人学习与研究使用", 10f, muted).apply {
                setPadding(dp(16), dp(12), dp(16), dp(20))
            },
            lp(-1, -2),
        )

        // 滚到底自动续页：上游每页 24 条，最多 100 页，够刷很久。
        phoneHomeHasMore = hasMore
        phoneHomeLoading = false
        scroll.setOnScrollChangeListener { v, _, y, _, _ ->
            val host = v as? ScrollView ?: return@setOnScrollChangeListener
            val child = host.getChildAt(0) ?: return@setOnScrollChangeListener
            if (phoneHomeLoading || !phoneHomeHasMore) return@setOnScrollChangeListener
            if (y + host.height >= child.height - dp(320)) phoneLoadMoreHome(list)
        }

        if (focusNav) nav[0].requestFocus()
        else firstCards.firstOrNull()?.takeIf { catalogFocus.isBlank() }?.requestFocus()
        scroll.post { scrollPositions[catalogPageKey]?.let { scroll.scrollTo(0, it) } }
    }

    /** 加载中的占位：先把海报框和标题条的位置占住，图片回来就原地替换，页面不会先空一块再跳。 */
    private fun phoneSkeletonRow(rows: Int = 1): View {
        val columns = UiScale.phoneColumns(this)
        val gap = dp(10)
        val side = dp(16)
        val wrap = column()
        repeat(rows.coerceAtLeast(1)) {
            val line = row().apply { gravity = Gravity.TOP; setPadding(side, 0, side, dp(12)) }
            repeat(columns) { index ->
                val cell = column().apply { if (index > 0) setPadding(gap, 0, 0, 0) }
                val poster =
                    PosterBox(this).apply {
                        background = TvStyle.shape(this@MainActivity, TvStyle.raised, radius = 14)
                        breathe(this)
                    }
                cell.addView(poster, lp(-1, -2))
                cell.addView(
                    View(this).apply {
                        background = TvStyle.shape(this@MainActivity, TvStyle.raised, radius = 5)
                        alpha = .7f
                        breathe(this)
                    },
                    lp(-1, dp(13)).apply { topMargin = dp(8) },
                )
                cell.addView(
                    View(this).apply {
                        background = TvStyle.shape(this@MainActivity, TvStyle.raised, radius = 5)
                        alpha = .55f
                        breathe(this)
                    },
                    lp(-1, dp(10)).apply { rightMargin = dp(46); topMargin = dp(5) },
                )
                line.addView(cell, lp(0, -2).apply { weight = 1f })
            }
            wrap.addView(line, lp(-1, -2))
        }
        return wrap
    }

    /** 骨架块的呼吸感：0.25~0.6 往复，离开窗口自动停，避免留着空转。 */
    private fun breathe(view: View) {
        val animator =
            android.animation.ObjectAnimator.ofFloat(view, "alpha", .25f, .6f).apply {
                duration = 900
                repeatMode = android.animation.ValueAnimator.REVERSE
                repeatCount = android.animation.ValueAnimator.INFINITE
                start()
            }
        view.addOnAttachStateChangeListener(
            object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) {}

                override fun onViewDetachedFromWindow(v: View) {
                    animator.cancel()
                    v.removeOnAttachStateChangeListener(this)
                }
            }
        )
    }

    private fun phoneGenreSectionTitle(genre: String, label: String): View {
        return PhoneKit.section(this, label, "查看全部") { openPhoneGenre(genre) }
    }

    /** 每个分类分区自己的容器：数据回来就往里补卡，整页不重建，滚动位置也不会跳。 */
    private val phoneGenreHosts = mutableMapOf<String, LinearLayout>()

    /** 分类数据回来后只刷新这一块；容器已经不在了才退回整页重绘。 */
    private fun phoneGenrePatch(genre: String, rows: List<Series>) {
        val host = phoneGenreHosts[genre]
        if (host == null || host.parent == null) {
            if (tab == 0 && foreground && screen == "catalog") showCatalog()
            return
        }
        host.removeAllViews()
        phoneAppendCards(host, rows.take(6))
    }

    /** 三个分类分区：各取首页 6 部，点标题或卡片进对应分类页。 */
    private fun phoneRenderGenres(list: LinearLayout) {
        phoneLoadGenres()
        phoneGenreHosts.clear()
        phoneGenres.forEach { (genre, label) ->
            if (!phoneGenreRows.containsKey(genre) && genre !in phoneGenreLoading) {
                genreSnapshot(genre)?.takeIf { it.isNotEmpty() }?.let { phoneGenreRows[genre] = it }
            }
            list.addView(phoneGenreSectionTitle(genre, label), lp(-1, -2))
            val host = column()
            phoneGenreHosts[genre] = host
            list.addView(host, lp(-1, -2))
            val rows = phoneGenreRows[genre]
            when {
                rows == null ->
                    if (genre in phoneGenreLoading) {
                        host.addView(phoneSkeletonRow(), lp(-1, -2))
                    } else {
                        host.addView(
                            text("暂时取不到$label，稍后重试", 12.5f, muted)
                                .apply { setPadding(dp(16), dp(2), dp(16), dp(12)) },
                            lp(-1, -2),
                        )
                    }
                rows.isEmpty() ->
                    host.addView(
                        text("暂无$label", 12.5f, muted).apply { setPadding(dp(16), dp(2), dp(16), dp(12)) },
                        lp(-1, -2),
                    )
                else -> phoneAppendCards(host, rows.take(6))
            }
        }
    }

    /** 进入分类频道：预置类型条件后切到找剧页，那里有子分类筛选与无限续页。 */
    private fun openPhoneGenre(genre: String) {
        discoveryBrowser.selection = DiscoverySelection(mapOf("genre" to genre))
        discoveryBrowser.groups = emptyList()
        discoveryBrowser.items = emptyList()
        discoveryBrowser.next = null
        discoveryBrowser.loaded = false
        discoveryBrowser.position = null
        switchTab(1)
        // 标题跟着分区走：真人剧点进来就是"真人剧"，不再是笼统的"找剧"。
        phoneGenreTitle = phoneGenres.firstOrNull { it.first == genre }?.second
        discoveryScreen?.setTitle(phoneGenreTitle)
    }

    /**
     * 三个分类各自并发去拉，谁先回来谁先落库；缓存已经铺过的分类只在第一次刷新时补拉一次。
     * 走 homeIo 而不是 work()：work() 是全局单飞，会把首页请求顶掉。
     */
    private fun phoneLoadGenres() {
        val pending =
            phoneGenres
                .map { it.first }
                .filter { it !in phoneGenreFresh && it !in phoneGenreLoading }
        if (pending.isEmpty()) return
        phoneGenreLoading.addAll(pending)
        val left = java.util.concurrent.atomic.AtomicInteger(pending.size)
        pending.forEach { genre ->
            homeIo.execute {
                val page =
                    runCatching {
                            repository.filteredDiscovery(DiscoverySelection(mapOf("genre" to genre)), null)
                        }
                        .getOrNull()
                main.post {
                    if (isDestroyed) return@post
                    phoneGenreLoading.remove(genre)
                    if (page != null) {
                        val rows = page.items.take(12)
                        phoneGenreRows[genre] = rows
                        phoneGenreFresh.add(genre)
                        genreSnapshotSave(genre, rows)
                    }
                    if (page != null && tab == 0 && foreground && screen == "catalog") {
                        phoneGenrePatch(genre, phoneGenreRows[genre].orEmpty())
                    }
                }
            }
        }
    }

    /** 推荐流续页：成功后直接追加到当前列表底部，不重建整页。 */
    private fun phoneLoadMoreHome(list: LinearLayout) {
        if (phoneHomeLoading || !phoneHomeHasMore) return
        phoneHomeLoading = true
        val next = page + 1
        homeIo.execute {
            val result = runCatching { repository.home(next, ContentType.SHORT) }.getOrNull()
            main.post {
                phoneHomeLoading = false
                if (isDestroyed || result == null) return@post
                if (result.items.isEmpty()) {
                    phoneHomeHasMore = false
                    return@post
                }
                page = next
                catalog = (catalog + result.items).distinctBy { it.id }
                hasMore = result.hasMore
                phoneHomeHasMore = result.hasMore
                val fresh = result.items.filterNot { it.id in library.hidden() }
                if (fresh.isEmpty()) phoneLoadMoreHome(list) else phoneAppendCards(list, fresh)
            }
        }
    }

    /**
     * 海报框：高度永远按自己量到的宽度算 3:4。
     *
     * 以前卡宽是建卡时用 displayMetrics.widthPixels 算死的。切换界面模式会 recreate 并重排，
     * 那一刻 metrics 有时还是上一屏（电视横屏）的宽度，于是海报被算成两倍大、横向被裁掉。
     * 现在宽度交给 LinearLayout 的 weight 均分，高度在 onMeasure 里按实际宽度算，跟屏幕方向无关。
     */
    internal class PosterBox(context: android.content.Context) : android.widget.FrameLayout(context) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val width = MeasureSpec.getSize(widthMeasureSpec)
            val height = (width / TvStyle.POSTER_ASPECT).roundToInt()
            super.onMeasure(
                MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY),
            )
        }
    }

    /** 按手机列数铺一批剧卡，返回第一张卡用于焦点。 */
    private fun phoneAppendCards(list: LinearLayout, items: List<Series>): MutableList<View> {
        val columns = UiScale.phoneColumns(this)
        val gap = dp(10)
        val side = dp(16)
        val firstCards = mutableListOf<View>()
        items.chunked(columns).forEach { lineItems ->
            val line = row().apply { gravity = Gravity.TOP; setPadding(side, 0, side, dp(12)) }
            lineItems.forEachIndexed { index, item ->
                val card = column().apply { setPadding(0, 0, 0, 0) }
                focusStyle(card)
                card.contentDescription = item.title
                card.tag = item.id
                catalogCards[item.id] = card
                val artwork =
                    ImageView(this).apply {
                        scaleType = ImageView.ScaleType.CENTER_CROP
                        background = TvStyle.shape(context, TvStyle.raised, TvStyle.outline, TvStyle.RADIUS_POSTER)
                        clipToOutline = true
                        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    }
                val poster = PosterBox(this)
                poster.addView(artwork, lp(-1, -1))
                card.addView(poster, lp(-1, -2))
                loadCover(artwork, item.cover)
                card.addView(
                    text(item.title, 13.5f).apply {
                        maxLines = 2
                        minLines = 2
                        ellipsize = TextUtils.TruncateAt.END
                        setPadding(0, dp(7), 0, 0)
                    },
                    lp(-1, -2),
                )
                card.addView(
                    text(item.badge.ifBlank { "查看剧集" }, 11f, muted).apply {
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                        setPadding(0, dp(3), 0, 0)
                    },
                    lp(-1, -2),
                )
                card.setOnClickListener {
                    catalogFocus = item.id
                    tapPoster = posterSeedOf(artwork) ?: tapPoster
                    openSeries(item)
                }
                card.setOnLongClickListener {
                    catalogFocus = item.id
                    quickActions(item, card)
                    true
                }
                card.alpha = 0f
                card.translationY = dp(10).toFloat()
                card.animate().alpha(1f).translationY(0f).setDuration(200).start()
                // 宽度用权重均分，不再依赖建卡瞬间的屏幕宽度。
                line.addView(
                    card,
                    LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = if (index == lineItems.lastIndex) 0 else gap },
                )
                firstCards += card
            }
            list.addView(line, lp(-1, -2))
        }
        return firstCards
    }

    /**
     * 发现页顶部那排控件（同步/小智/刷一刷/榜单/追剧日历）现在独立成一层，固定贴在状态栏下方。
     *
     * 以前它挂在横幅图片里，跟着 ScrollView 一起滚：手指一上滑，这排按钮就顶进状态栏被切掉。
     * 现在它和滚动区井水不犯河水，只是压在横幅上方，滚动时纹丝不动。
     */
    private fun phoneDiscoverTopRow(): View {
        val inset = statusBarInset()
        val topRow = row().apply { gravity = Gravity.END }
        topRow.setPadding(dp(16), dp(14) + inset, dp(16), 0)
        fun circle(icon: Int, description: String, action: () -> Unit): FrameLayout =
            FrameLayout(this).apply {
                background =
                    TvStyle.shape(
                        context,
                        Color.argb(196, 20, 24, 31),
                        Color.argb(46, 255, 255, 255),
                        radius = 21,
                    )
                elevation = dp(2).toFloat()
                isClickable = true
                contentDescription = description
                setOnClickListener { action() }
                addView(
                    ImageView(this@MainActivity).apply {
                        setImageResource(icon)
                        setColorFilter(Color.WHITE)
                        scaleType = ImageView.ScaleType.FIT_CENTER
                        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    },
                    FrameLayout.LayoutParams(dp(24), dp(24), Gravity.CENTER),
                )
            }
        fun pending(label: String) {
            Toast.makeText(this, "${label}功能暂未接入，可在设置中登录红果", Toast.LENGTH_SHORT).show()
        }
        val syncCircle =
            text("⇅", 20f, Color.WHITE).apply {
                gravity = Gravity.CENTER
                background =
                    TvStyle.shape(
                        this@MainActivity,
                        Color.argb(196, 20, 24, 31),
                        Color.argb(46, 255, 255, 255),
                        22,
                    )
                elevation = dp(2).toFloat()
                isClickable = true
                contentDescription = "打开追剧同步"
                setOnClickListener { deviceConsole.show(1) }
            }
        topRow.addView(syncCircle, lp(dp(44), dp(44)).apply { leftMargin = dp(8) })
        syncEntryChip = syncCircle
        // 小智入口做成带文字的胶囊：原来只有一个麦克风图标，电视前的人根本不知道是干什么的。
        // 连上 xiaozhi 智能体后变绿，和手机端「智能互联」在线态一致，一眼能看出是否可用。
        val aiEntry =
            row().apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(12), 0, dp(14), 0)
                isClickable = true
                isFocusable = true
                contentDescription = "小智 AI 找剧"
                setOnClickListener { showAiFinder() }
                addView(
                    ImageView(this@MainActivity).apply {
                        setImageResource(R.drawable.ic_home_mic)
                        setColorFilter(Color.WHITE)
                        scaleType = ImageView.ScaleType.FIT_CENTER
                        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    },
                    LinearLayout.LayoutParams(dp(20), dp(20)).apply { rightMargin = dp(7) },
                )
                addView(
                    text("小智 AI", 13.5f, Color.WHITE).apply {
                        typeface = TvType.strong
                        maxLines = 1
                    },
                )
                fun paint(focused: Boolean) {
                    val green = xiaozhiOnline
                    val alpha = if (focused) 255 else 232
                    val border = if (focused) 255 else 120
                    background =
                        TvStyle.shape(
                            this@MainActivity,
                            when {
                                green -> Color.argb(alpha, 255, 59, 48)
                                else -> Color.argb(alpha, 36, 31, 28)
                            },
                            Color.argb(border, 255, 255, 255),
                            22,
                        )
                }
                tag = "aiEntryChip"
                paint(false)
                setOnFocusChangeListener { view, focused ->
                    view.animate().scaleX(if (focused) 1.06f else 1f).scaleY(if (focused) 1.06f else 1f)
                        .setDuration(120).start()
                    paint(focused)
                }
            }
        aiEntryChip = aiEntry
        paintAiEntryChip()
        topRow.addView(aiEntry, lp(dp(118), dp(44)).apply { leftMargin = dp(8) })
        topRow.addView(circle(R.drawable.ic_home_swipe, "刷一刷") { switchTab(8) }, lp(dp(44), dp(44)).apply { leftMargin = dp(8) })
        topRow.addView(circle(R.drawable.ic_home_chart, "榜单") { switchTab(2) }, lp(dp(44), dp(44)).apply { leftMargin = dp(8) })
        topRow.addView(
            circle(R.drawable.ic_home_calendar, "追剧日历") {
                if (phoneUi()) showNewDramaCalendar()
                else {
                    rankBrowser.select(RankBoard.NEW)
                    switchTab(2)
                }
            },
            lp(dp(44), dp(44)).apply { leftMargin = dp(8) },
        )
        return topRow
    }

    /** 官方发现页顶部：整屏轮播图 + 标题/类型/简介 + 圆点 + 右上圆形入口。 */
    private fun phoneBanner(parent: LinearLayout, items: List<Series>) {
        val slides = items.take(5)
        val inset = statusBarInset()
        // 字号放大时 Banner 也要跟着长高，否则标题/简介会把底部信息顶出画面。
        val base = if (tabletUi()) 380 else 430
        val fontScale = resources.configuration.fontScale.coerceIn(1f, 1.3f)
        val height = (dp((base * (0.65f + 0.35f * fontScale)).toInt())) + inset
        val hero = FrameLayout(this)
        parent.addView(hero, lp(-1, height))
        val images = mutableListOf<ImageView>()
        slides.forEach { item ->
            val image =
                ImageView(this).apply {
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    alpha = 0f
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }
            hero.addView(image, FrameLayout.LayoutParams(-1, -1))
            loadCover(image, item.cover)
            images += image
        }
        val fade =
            View(this).apply {
                background =
                    GradientDrawable(
                        GradientDrawable.Orientation.BOTTOM_TOP,
                        intArrayOf(Color.argb(255, 16, 14, 15), Color.argb(120, 16, 14, 15), Color.argb(0, 16, 14, 15)),
                    )
            }
        hero.addView(
            fade,
            FrameLayout.LayoutParams(-1, (height * 0.72f).toInt()).apply { gravity = Gravity.BOTTOM },
        )


        val info = column().apply { setPadding(dp(16), 0, dp(16), dp(18)) }
        hero.addView(info, FrameLayout.LayoutParams(-1, -2).apply { gravity = Gravity.BOTTOM })
        val titleView =
            text("", 26f).apply {
                typeface = TvType.strong
                gravity = Gravity.START
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                setShadowLayer(3f, 0f, 1f, Color.argb(120, 0, 0, 0))
            }
        info.addView(titleView, lp(-1, -2))
        val metaView =
            text("", 13f, Color.parseColor("#D9D1C9")).apply {
                gravity = Gravity.START
                setPadding(0, dp(10), 0, 0)
            }
        info.addView(metaView, lp(-1, -2))
        val descView =
            text("", 12.5f, Color.parseColor("#B8AFA6")).apply {
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                setPadding(0, dp(10), 0, 0)
                setLineSpacing(dp(3).toFloat(), 1f)
            }
        info.addView(descView, lp(-1, -2))
        val dotRow = row().apply { gravity = Gravity.START; setPadding(0, dp(16), 0, 0) }
        info.addView(dotRow, lp(-1, -2))
        val dots = mutableListOf<View>()
        slides.indices.forEach { _ ->
            val dot = View(this)
            dots += dot
            dotRow.addView(dot, lp(dp(6), dp(6)).apply { leftMargin = dp(3); rightMargin = dp(3) })
        }

        var current = 0
        fun showSlide(index: Int) {
            val item = slides[index]
            images.forEachIndexed { n, image ->
                image.animate().alpha(if (n == index) 1f else 0f).setDuration(320).start()
            }
            titleView.text = item.title
            metaView.text =
                listOf(item.tags.ifBlank { "热门短剧" }, item.badge).filter { it.isNotBlank() }
                    .joinToString(" · ")
            descView.text = item.description.ifBlank { "点击查看剧集与演员信息" }
            dots.forEachIndexed { n, dot ->
                dot.layoutParams =
                    lp(if (n == index) dp(16) else dp(6), dp(6)).apply {
                        leftMargin = dp(3)
                        rightMargin = dp(3)
                    }
                dot.background =
                    TvStyle.shape(
                        this@MainActivity,
                        if (n == index) TvStyle.text else Color.argb(90, 255, 255, 255),
                        radius = 4,
                    )
            }
            current = index
        }
        showSlide(0)
        hero.setOnClickListener {
            slides.getOrNull(current)?.let { item ->
                catalogFocus = item.id
                tapPoster = images.getOrNull(current)?.drawable ?: posterSeedOf(hero)
                openSeries(item)
            }
        }

        heroCycle?.let { main.removeCallbacks(it) }
        val cycle =
            object : Runnable {
                override fun run() {
                    if (slides.size < 2) return
                    showSlide((current + 1) % slides.size)
                    main.postDelayed(this, 5200)
                }
            }
        heroCycle = cycle
        hero.postDelayed(cycle, 5200)
        hero.addOnAttachStateChangeListener(
            object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) {
                    updateSyncEntryChip()
                }
                override fun onViewDetachedFromWindow(v: View) {
                    main.removeCallbacks(cycle)
                }
            },
        )
        updateSyncEntryChip()
    }

    /** 追剧页顶部更多菜单：只放常用操作，避免把标题栏塞满图标。 */
    private fun phonePersonalMore(tab: Int, anchor: View) {
        val actions = mutableListOf<Pair<String, () -> Unit>>()
        if (tab == 3) actions += "检查追剧更新" to { favoriteMonitor.check(force = true) }
        actions += "云预约" to { switchTab(5) }
        actions += "追剧同步" to { deviceConsole.show(1) }
        if (tab == 4) {
            actions += "管理本机记录" to {
                val rows = library.history()
                if (rows.isEmpty()) {
                    Toast.makeText(this, "本机还没有观看记录", Toast.LENGTH_SHORT).show()
                } else {
                    tvTools.choose(
                        "选择要管理的本机观看记录",
                        rows.map { it.series.title },
                        anchor,
                        { index -> manageHistory(rows[index].series, anchor) },
                        "清空本机记录",
                    ) {
                        tvTools.confirm("清空本机记录", "只删除本机进度，红果账户记录不受影响。", anchor) {
                            library.clearHistory()
                            showCatalog()
                        }
                    }
                }
            }
        }
        actions += "设置" to { switchTab(6) }
        tvTools.choose("更多", actions.map { it.first }, anchor, { actions[it].second() }, compact = true)
    }

    /** 追剧页磨砂续看卡：参考版的一条大卡，而不是再堆一张海报。 */
    private fun phoneResumeCard(parent: LinearLayout, tab: Int) {
        if (tab != 3) return
        val resume = personalHistoryRows().maxByOrNull { it.updatedAt } ?: return
        val card =
            row().apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(14), dp(12), dp(14), dp(12))
                background = TvStyle.glass(this@MainActivity, radius = 16)
                isClickable = true
                setOnClickListener { openDetail(resume.series, true, cloudProgress = if (personalCloudSelected()) mergedCloudProgress(resume.series.id) else null) }
            }
        card.addView(
            TvTextView(this).apply {
                text = "▶"
                textSize = UiType.snap(14f)
                setTextColor(TvStyle.onAccent)
                gravity = Gravity.CENTER
                background = TvStyle.shape(this@MainActivity, TvStyle.selection, radius = TvStyle.RADIUS_FULL)
            },
            lp(dp(44), dp(44)).apply { rightMargin = dp(12) },
        )
        val copy = column()
        copy.addView(text("继续观看", 10.5f, muted))
        copy.addView(
            text(resume.series.title, 14f).apply {
                typeface = TvType.strong
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setPadding(0, dp(2), 0, 0)
            },
            lp(-1, -2),
        )
        copy.addView(
            text("第 ${resume.episodeIndex + 1} 集 · ${formatTime(resume.position)}", 10.5f, muted)
                .apply { setPadding(0, dp(2), 0, 0) },
        )
        card.addView(copy, lp(0, -2).apply { weight = 1f })
        card.addView(
            text(if (resume.completed) "已看完" else "接着看", 10.5f, muted),
            lp(-2, -2),
        )
        parent.addView(card, lp(-1, -2).apply { leftMargin = dp(16); rightMargin = dp(16); bottomMargin = dp(10) })
    }

    /** 手机追剧 / 最近观看页：三列海报网格，贴合官方收藏页。 */
    private fun phonePersonalList(parent: LinearLayout, items: List<Series>, tab: Int) {
        phonePersonalItemsHost = parent
        if (tab == 4) {
            phonePersonalHistory(parent, personalHistoryRows(), personalSearch.trim())
            return
        }
        val query = personalSearch.trim()
        val visible =
            if (query.isBlank()) items
            else items.filter { it.title.contains(query, ignoreCase = true) || it.tags.contains(query, ignoreCase = true) }
        parent.removeAllViews()
        phoneResumeCard(parent, tab)
        if (visible.isEmpty()) {
            phonePersonalEmpty(parent, tab, query)
            return
        }
        val columns = UiScale.phoneColumns(this)
        val gap = dp(10)
        val side = dp(16)
        visible.chunked(columns).forEach { rowItems ->
            val line = row().apply { gravity = Gravity.TOP }
            rowItems.forEachIndexed { index, item ->
                val cell = column().apply { isClickable = true; contentDescription = item.title }
                cell.setOnClickListener {
                    catalogFocus = item.id
                    openDetail(
                        item,
                        isHistory(),
                        cloudProgress = if (isHistory()) mergedCloudProgress(item.id) else null,
                    )
                }
                if (tab == 4) {
                    cell.setOnLongClickListener {
                        manageHistory(item, it)
                        true
                    }
                }
                val poster = PosterBox(this).apply {
                    clipToOutline = true
                    background = TvStyle.shape(this@MainActivity, TvStyle.raised, TvStyle.outline, TvStyle.RADIUS_POSTER)
                }
                val image =
                    ImageView(this).apply {
                        scaleType = ImageView.ScaleType.CENTER_CROP
                        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    }
                loadCover(image, item.cover)
                poster.addView(image, FrameLayout.LayoutParams(-1, -1))
                // 右上角更多：不遮挡卡片点击，长按仍可管理。
                poster.addView(
                    text("⋯", 15f, Color.WHITE).apply {
                        gravity = Gravity.CENTER
                        background = TvStyle.shape(this@MainActivity, Color.argb(150, 0, 0, 0), radius = TvStyle.RADIUS_FULL)
                        isClickable = true
                        contentDescription = "更多操作"
                        setOnClickListener { quickActions(item, it) }
                    },
                    FrameLayout.LayoutParams(dp(26), dp(26), Gravity.TOP or Gravity.END).apply {
                        topMargin = dp(7)
                        rightMargin = dp(7)
                    },
                )
                val state =
                    when {
                        (library.favoriteUpdate(item.id)?.added ?: 0) > 0 -> "有更新"
                        (library.progress(item.id) != null && !library.progress(item.id)!!.completed) -> "在看"
                        library.later().any { it.id == item.id } -> "想看"
                        else -> ""
                    }
                if (state.isNotBlank()) {
                    // 全站只有正红一种彩色：有更新用红，其余用压暗玻璃，不再出现橙/蓝/绿三色。
                    val update = state == "有更新"
                    poster.addView(
                        text(state, 10f, if (update) TvStyle.onAccent else TvStyle.text).apply {
                            setPadding(dp(7), dp(3), dp(7), dp(3))
                            background =
                                TvStyle.shape(
                                    this@MainActivity,
                                    if (update) TvStyle.selection else Color.argb(150, 0, 0, 0),
                                    radius = 6,
                                )
                        },
                        FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.START).apply {
                            leftMargin = dp(7)
                            bottomMargin = dp(7)
                        },
                    )
                }
                val countLabel = item.badge.ifBlank { "短剧" }.replace("全", "共")
                if (state.isBlank()) {
                    poster.addView(
                        text(countLabel, 10f, Color.WHITE).apply {
                            setPadding(dp(6), dp(3), dp(6), dp(3))
                            background = TvStyle.shape(this@MainActivity, Color.argb(145, 0, 0, 0), radius = 5)
                        },
                        FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.START).apply {
                            leftMargin = dp(7)
                            bottomMargin = dp(7)
                        },
                    )
                }
                cell.addView(poster, lp(-1, -2))
                cell.addView(
                    text(item.title, 13.5f).apply {
                        maxLines = 2
                        ellipsize = TextUtils.TruncateAt.END
                        setPadding(dp(2), dp(7), dp(2), 0)
                        gravity = Gravity.START
                    },
                    lp(-1, -2),
                )
                val progress = library.progress(item.id)
                cell.addView(
                    text(
                        if (progress != null) "第 ${progress.episodeIndex + 1} 集 · ${formatTime(progress.position)}"
                        else item.badge.ifBlank { item.tags.ifBlank { "短剧" } },
                        10.5f,
                        muted,
                    ).apply {
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                        setPadding(dp(2), dp(3), dp(2), 0)
                    },
                    lp(-1, -2),
                )
                line.addView(cell, lp(0, -2).apply {
                    weight = 1f
                    rightMargin = if (index == rowItems.lastIndex) 0 else gap
                })
            }
            parent.addView(line, lp(-1, -2).apply { bottomMargin = dp(16) })
        }
        parent.setPadding(side, dp(2), side, dp(108))
    }

    /** 最近观看：官方同款横向记录卡，一张一条，带封面、进度和“还剩多久”。 */
    private fun phonePersonalHistory(parent: LinearLayout, rows: List<PersonalHistory>, query: String) {
        val visible =
            if (query.isBlank()) rows
            else rows.filter { it.series.title.contains(query, ignoreCase = true) }
        parent.removeAllViews()
        if (visible.isEmpty()) {
            phonePersonalEmpty(parent, 4, query)
            return
        }
        val side = dp(16)
        // 底部导航是悬浮胶囊，列表必须留出可滚到最后一行的空间。
        parent.setPadding(side, dp(2), side, dp(108))

        if (!personalCloudSelected()) {
            val resume = visible.firstOrNull { it.duration > 0 && it.position > 0 }
            if (resume != null) {
                val banner =
                    row().apply {
                        gravity = Gravity.CENTER_VERTICAL
                        setPadding(dp(14), 0, dp(14), 0)
                        background = TvStyle.shape(this@MainActivity, TvStyle.surface, border = TvStyle.outline, radius = 16)
                        isClickable = true
                        setOnClickListener {
                            openDetail(
                                resume.series,
                                true,
                                cloudProgress = if (personalCloudSelected()) mergedCloudProgress(resume.series.id) else null,
                            )
                        }
                    }
                banner.addView(text("▶", 14f, accent).apply {
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }, lp(-2, -2).apply { rightMargin = dp(8) })
                banner.addView(
                    text("继续观看 · ${resume.series.title}", 14f).apply {
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                        typeface = TvType.strong
                    },
                    lp(0, -2).apply { weight = 1f },
                )
                banner.addView(
                    text("第 ${resume.episodeIndex + 1} 集  ${formatTime(resume.position)}", 12f, muted),
                    lp(-2, -2).apply { leftMargin = dp(8) },
                )
                parent.addView(banner, lp(-1, dp(52)).apply { bottomMargin = dp(12) })
            }
        }

        val columns = UiScale.phoneColumns(this)
        val gap = dp(10)

        visible.chunked(columns).forEach { rowItems ->
            val line = row().apply { gravity = Gravity.TOP }
            rowItems.forEachIndexed { index, entry ->
                val item = entry.series
                val cell =
                    column().apply {
                        isClickable = true
                        contentDescription = item.title
                        setOnClickListener {
                            catalogFocus = item.id
                            openDetail(
                                item,
                                true,
                                cloudProgress = if (personalCloudSelected()) mergedCloudProgress(item.id) else null,
                            )
                        }
                        setOnLongClickListener {
                            manageHistory(item, it)
                            true
                        }
                    }
                val poster =
                    PosterBox(this).apply {
                        clipToOutline = true
                        background = TvStyle.shape(this@MainActivity, TvStyle.raised, TvStyle.outline, TvStyle.RADIUS_POSTER)
                    }
                val image =
                    ImageView(this).apply {
                        scaleType = ImageView.ScaleType.CENTER_CROP
                        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    }
                loadCover(image, item.cover)
                poster.addView(image, FrameLayout.LayoutParams(-1, -1))
                val count = if (entry.episodeCount > 0) "共 ${entry.episodeCount} 集" else item.badge
                poster.addView(
                    text(count, 11f, Color.WHITE).apply {
                        setPadding(dp(6), dp(3), dp(6), dp(3))
                        background = TvStyle.shape(this@MainActivity, Color.argb(145, 0, 0, 0), radius = 5)
                    },
                    FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.START).apply {
                        leftMargin = dp(8)
                        topMargin = dp(8)
                    },
                )
                val progress =
                    ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
                        max = 100
                        this.progress =
                            if (entry.duration > 0)
                                ((entry.position * 100L / entry.duration).coerceIn(0L, 100L)).toInt()
                            else 0
                        progressTintList =
                            android.content.res.ColorStateList.valueOf(accent)
                        backgroundTintList =
                            android.content.res.ColorStateList.valueOf(Color.argb(90, 0, 0, 0))
                    }
                poster.addView(
                    progress,
                    FrameLayout.LayoutParams(-1, dp(3), Gravity.BOTTOM or Gravity.START),
                )
                cell.addView(poster, lp(-1, -2))
                cell.addView(
                    text(item.title, 13.5f).apply {
                        maxLines = 2
                        ellipsize = TextUtils.TruncateAt.END
                        setPadding(dp(2), dp(7), dp(2), 0)
                    },
                    lp(-1, -2),
                )
                cell.addView(
                    text(personalHistoryLabel(entry), 11.5f, muted).apply {
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                        setPadding(dp(2), dp(3), dp(2), 0)
                    },
                    lp(-1, -2),
                )
                line.addView(cell, lp(0, -2).apply {
                    weight = 1f
                    rightMargin = if (index == rowItems.lastIndex) 0 else gap
                })
            }
            parent.addView(line, lp(-1, -2).apply { bottomMargin = dp(14) })
        }
    }

    private fun phonePersonalEmpty(parent: LinearLayout, tab: Int, query: String) {
        val emptyBox =
            column().apply {
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(dp(24), dp(130), dp(24), 0)
            }
        emptyBox.addView(
            ImageView(this).apply {
                setImageDrawable(TvGlyph(if (tab == 3) 16 else 15, dp(48), muted))
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            },
            lp(dp(48), dp(48)),
        )
        emptyBox.addView(
            text(
                    when {
                        query.isNotBlank() -> "没找到「$query」"
                        tab == 3 -> "还没有追剧"
                        else -> "还没有观看记录"
                    },
                    18f,
                ).apply {
                    typeface = TvType.strong
                    gravity = Gravity.CENTER
                    setPadding(0, dp(16), 0, 0)
                },
            lp(-1, -2),
        )
        emptyBox.addView(
            text(
                    when {
                        query.isNotBlank() -> "换个关键词试试。"
                        tab == 3 -> "去发现页，挑一部喜欢的短剧。"
                        else -> "播放过的短剧会出现在这里。"
                    },
                    13f,
                    muted,
                ).apply { gravity = Gravity.CENTER; setPadding(0, dp(8), 0, 0) },
            lp(-1, -2),
        )
        parent.addView(emptyBox, lp(-1, -2))
    }

    private fun refreshPersonalItems() {
        val host = phonePersonalItemsHost ?: return
        if (!phoneUi() || !(isFavorites() || isHistory())) return
        val all = personalRows(tab)
        val total = personalRowsAll(tab).size
        val query = personalSearch.trim()
        val visible =
            if (query.isBlank()) all
            else all.filter { it.title.contains(query, ignoreCase = true) || it.tags.contains(query, ignoreCase = true) }
        personalCountLabel?.text = personalTitle(tab, total)
        host.removeAllViews()
        when {
            visible.isEmpty() -> phonePersonalEmpty(host, tab, query)
            tab == 4 -> phonePersonalHistory(host, personalHistoryRows(), query)
            else -> phonePersonalGridOnly(host, visible, tab)
        }
    }

    private fun phonePersonalGridOnly(parent: LinearLayout, items: List<Series>, tab: Int) {
        // 复用同一套网格，但不再重复设置搜索监听。
        val oldSearch = personalSearch
        personalSearch = ""
        phonePersonalList(parent, items, tab)
        personalSearch = oldSearch
    }

    /** 手机追剧 / 最近观看页头部，对齐官方的搜索胶囊 + 本机 / 红果分段。 */
    /** 本机预约：不依赖任何服务器，账号没登录也能用；上线时本机弹通知。 */
    private fun phoneLocalReservationBlock(parent: LinearLayout) {
        val list = reservations.active()
        val box =
            column().apply {
                setPadding(dp(16), 0, dp(16), dp(10))
            }
        box.addView(
            text("本机预约 · ${list.size} 部 · 不用登录，上线本机提醒", 12f, muted),
        )
        val actions = row().apply { gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(8), 0, 0) }
        fun chip(label: String, action: () -> Unit) =
            addButton(actions, label, onClick = action).also {
                (it.layoutParams as? LinearLayout.LayoutParams)?.let { lp ->
                    lp.width = -2
                    lp.rightMargin = dp(8)
                }
            }
        chip("立即检查") {
            Toast.makeText(this, "正在检查预约是否上线…", Toast.LENGTH_SHORT).show()
            io.execute {
                runCatching { ReservationCenter.check(this) }
                main.post { Toast.makeText(this, "检查完成", Toast.LENGTH_SHORT).show(); showCatalog() }
            }
        }
        chip("导出备份") { exportReservations() }
        chip("恢复备份") { importReservations() }
        box.addView(actions, lp(-1, -2))
        list.take(8).forEach { item ->
            val line =
                row().apply {
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(0, dp(6), 0, 0)
                }
            line.addView(text(item.title, 13f, TvStyle.text).apply { maxLines = 1 }, lp(0, -2).apply { weight = 1f })
            line.addView(
                tvTextView("取消").apply {
                    textSize = UiType.snap(12f)
                    setTextColor(accent)
                    isClickable = true
                    setPadding(dp(10), dp(4), dp(2), dp(4))
                    setOnClickListener {
                        reservations.cancel(item.id)
                        showCatalog()
                    }
                },
            )
            box.addView(line, lp(-1, -2))
        }
        parent.addView(box, lp(-1, -2))
    }

    private fun tvTextView(label: String) = TvTextView(this).apply { text = label }

    private fun exportReservations() {
        val data = reservations.export()
        pendingReservationExport = data
        val intent =
            Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "application/json"
                putExtra(Intent.EXTRA_TITLE, "唐三果预约备份-${System.currentTimeMillis() / 86400000}.json")
            }
        try {
            startActivityForResult(intent, reservationExportRequest)
        } catch (_: Exception) {
            pendingReservationExport = null
            Toast.makeText(this, "当前设备没有文件选择器", Toast.LENGTH_SHORT).show()
        }
    }

    private fun importReservations() {
        val intent =
            Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "application/json"
            }
        try {
            startActivityForResult(intent, reservationImportRequest)
        } catch (_: Exception) {
            Toast.makeText(this, "当前设备没有文件选择器", Toast.LENGTH_SHORT).show()
        }
    }

    private fun phoneReservationHeader(parent: LinearLayout) {
        val state = cloudAccount.reservationState(reservationOnline)
        val count = state.rows.size
        val titleRow =
            row().apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(16), dp(16), dp(16), dp(8))
            }
        titleRow.addView(
            TvTextView(this).apply {
                text = "‹"
                textSize = UiType.snap(22f)
                setTextColor(TvStyle.text)
                gravity = Gravity.CENTER
                background = TvStyle.glass(this@MainActivity, radius = 20)
                isClickable = true
                contentDescription = "返回"
                setOnClickListener { switchTab(3) }
            },
            lp(dp(40), dp(40)).apply { rightMargin = dp(12) },
        )
        val heading = row().apply { gravity = Gravity.CENTER_VERTICAL }
        heading.addView(text("云预约", 22f).apply { typeface = TvType.strong })
        heading.addView(text(" · $count", 13f, muted).apply { setPadding(dp(3), dp(4), 0, 0) })
        titleRow.addView(heading, lp(0, -2).apply { weight = 1f })
        titleRow.addView(
            TvTextView(this).apply {
                text = "↻"
                textSize = UiType.snap(20f)
                setTextColor(TvStyle.text)
                gravity = Gravity.CENTER
                background = TvStyle.glass(this@MainActivity, radius = 20)
                isClickable = true
                contentDescription = "刷新预约"
                setOnClickListener {
                    if (cloudAccount.signedIn) {
                        cloudAccount.refreshReservations()
                        main.postDelayed({ showCatalog() }, 900)
                    } else cloudAccount.show()
                }
            },
            lp(dp(40), dp(40)).apply { rightMargin = dp(10) },
        )
        titleRow.addView(
            TvTextView(this).apply {
                text = "⋯"
                textSize = UiType.snap(21f)
                setTextColor(TvStyle.text)
                gravity = Gravity.CENTER
                background = TvStyle.glass(this@MainActivity, radius = 20)
                isClickable = true
                contentDescription = "管理预约"
                setOnClickListener {
                    val rows = cloudAccount.reservationState(reservationOnline).rows
                    if (rows.isEmpty()) {
                        Toast.makeText(this@MainActivity, "当前没有可管理的预约", Toast.LENGTH_SHORT).show()
                        return@setOnClickListener
                    }
                    tvTools.choose(
                        "选择要取消的预约",
                        rows.map { it.series.title },
                        this,
                        { index ->
                            val row = rows[index]
                            tvTools.confirm(
                                "取消云预约",
                                "将从红果账号中取消《${row.series.title}》的预约。",
                                this,
                            ) {
                                cloudAccount.cancelReservation(row.series.id) {
                                    Toast.makeText(this@MainActivity, it, Toast.LENGTH_SHORT).show()
                                    showCatalog()
                                }
                            }
                        },
                        "关闭",
                    ) {}
                }
            },
            lp(dp(40), dp(40)),
        )
        parent.addView(titleRow, lp(-1, -2))
        phoneLocalReservationBlock(parent)

        val status =
            when {
                !cloudAccount.signedIn -> "登录红果账号后可查看官方云预约"
                state.loaded -> "${cloudAccount.accountLabel} · ${state.rows.size} 部 · 最近读取 20 部"
                else -> "${cloudAccount.accountLabel} · ${state.message}"
            }
        parent.addView(
            text(status, 12f, muted).apply {
                maxLines = 2
                setPadding(dp(18), 0, dp(16), dp(6))
            },
            lp(-1, -2),
        )

        val filters = row().apply { setPadding(dp(16), dp(4), dp(16), dp(8)) }
        listOf(true to "已上线", false to "待上线").forEach { (online, label) ->
            val selected = reservationOnline == online
            filters.addView(
                TvTextView(this).apply {
                    text = "$label · ${cloudAccount.reservationState(online).rows.size}"
                    textSize = UiType.snap(13.5f)
                    setTypeface(null, if (selected) Typeface.BOLD else Typeface.NORMAL)
                    setTextColor(if (selected) TvStyle.text else muted)
                    gravity = Gravity.CENTER
                    setPadding(0, dp(8), dp(24), dp(8))
                    isClickable = true
                    setOnClickListener {
                        reservationOnline = online
                        page = 1
                        catalogFocus = ""
                        showCatalog()
                    }
                },
                lp(-2, dp(38)),
            )
        }
        parent.addView(filters, lp(-1, -2))

        val actions = row().apply { setPadding(dp(16), 0, dp(16), dp(6)) }
        actions.addView(
            TvTextView(this).apply {
                text = if (cloudAccount.signedIn) "刷新预约" else "登录红果"
                textSize = UiType.snap(12.5f)
                setTextColor(TvStyle.text)
                gravity = Gravity.CENTER
                setPadding(dp(16), dp(9), dp(16), dp(9))
                background = TvStyle.glass(this@MainActivity, radius = TvStyle.RADIUS_FULL)
                isClickable = true
                setOnClickListener {
                    if (cloudAccount.signedIn) {
                        cloudAccount.refreshReservations()
                        main.postDelayed({ showCatalog() }, 900)
                    } else cloudAccount.show()
                }
            },
            lp(-2, -2).apply { rightMargin = dp(10) },
        )
        actions.addView(
            TvTextView(this).apply {
                text = "去发现页预约"
                textSize = UiType.snap(12.5f)
                setTextColor(TvStyle.text)
                gravity = Gravity.CENTER
                setPadding(dp(16), dp(9), dp(16), dp(9))
                background = TvStyle.glass(this@MainActivity, radius = TvStyle.RADIUS_FULL)
                isClickable = true
                setOnClickListener { switchTab(0) }
            },
            lp(-2, -2),
        )
        parent.addView(actions, lp(-1, -2))
    }

    private fun phonePersonalHeader(parent: LinearLayout, tab: Int) {
        if (tab == 5) {
            phoneReservationHeader(parent)
            return
        }
        val count = personalRowsAll(tab).size
        personalCountLabel =
            text(personalTitle(tab, count), 1f, muted).apply { visibility = View.GONE }
        lateinit var moreButton: View
        moreButton =
            PhoneKit.action(
                this,
                text("⋯", 21f, TvStyle.text).apply { gravity = Gravity.CENTER },
                "更多",
            ) { phonePersonalMore(tab, moreButton) }
        val refreshButton =
            PhoneKit.action(
                this,
                ImageView(this).apply {
                    setImageDrawable(TvGlyph(12, dp(22), TvStyle.text))
                    scaleType = ImageView.ScaleType.CENTER
                },
                "刷新",
            ) {
                if (personalCloudSelected() && cloudAccount.signedIn) refreshAccountSection()
                else showCatalog()
            }
        parent.addView(
            PhoneKit.appBar(
                this,
                if (tab == 4) "最近观看" else "追剧",
                { switchTab(0) },
                listOf(refreshButton, moreButton),
                subtitle = "共 $count 部",
            ),
            lp(-1, -2),
        )

        // 搜索 + 本机 / 红果来源分段放在同一行，避免占掉整行高度。
        val tools = row().apply { gravity = Gravity.CENTER_VERTICAL; setPadding(dp(16), dp(6), dp(16), dp(8)) }
        lateinit var search: EditText
        fun openKeyboard() {
            search.requestFocus()
            search.postDelayed(
                {
                    val imm =
                        getSystemService(android.content.Context.INPUT_METHOD_SERVICE)
                            as android.view.inputmethod.InputMethodManager
                    imm.showSoftInput(search, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)
                },
                120,
            )
        }
        val searchBox =
            row().apply {
                gravity = Gravity.CENTER_VERTICAL
                background = TvStyle.shape(this@MainActivity, TvStyle.surface, radius = TvStyle.RADIUS_FULL)
                setPadding(dp(14), 0, dp(8), 0)
                isClickable = true
                setOnClickListener { openKeyboard() }
            }
        searchBox.addView(
            ImageView(this).apply {
                setImageDrawable(TvGlyph(7, dp(24), muted))
                scaleType = ImageView.ScaleType.CENTER
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            },
            lp(dp(24), dp(24)),
        )
        search =
            EditText(this).apply {
                hint =
                    when {
                        tab == 4 && personalCloudSelected() -> "搜索红果记录"
                        tab == 4 -> "搜索观看记录"
                        personalCloudSelected() -> "搜索红果追剧"
                        else -> "搜索追剧"
                    }
                setHintTextColor(muted)
                setTextColor(TvStyle.text)
                textSize = UiType.snap(13.5f)
                background = null
                setSingleLine(true)
                isFocusableInTouchMode = true
                gravity = Gravity.CENTER_VERTICAL
                includeFontPadding = false
                setOnClickListener { openKeyboard() }
                setPadding(dp(8), 0, 0, 0)
                imeOptions = EditorInfo.IME_ACTION_SEARCH
                addTextChangedListener(
                    object : TextWatcher {
                        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                        override fun afterTextChanged(s: Editable?) {
                            personalSearch = s?.toString().orEmpty()
                            refreshPersonalItems()
                        }
                    },
                )
            }
        searchBox.addView(search, lp(0, dp(44)).apply { weight = 1f })
        tools.addView(searchBox, lp(0, dp(44)).apply { weight = 1f; rightMargin = dp(10) })

        val segment =
            row().apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(3), dp(3), dp(3), dp(3))
                background = TvStyle.shape(this@MainActivity, TvStyle.surface, border = TvStyle.outline, radius = 21)
            }
        fun segmentCell(label: String, cloud: Boolean, selected: Boolean) {
            val cell =
                row().apply {
                    gravity = Gravity.CENTER
                    background =
                        if (selected)
                            TvStyle.shape(this@MainActivity, Color.parseColor("#F2F0EA"), radius = TvStyle.RADIUS_FULL)
                        else TvStyle.shape(this@MainActivity, Color.TRANSPARENT, radius = TvStyle.RADIUS_FULL)
                    isClickable = true
                    setOnClickListener {
                        if (cloud && !cloudAccount.signedIn) {
                            cloudAccount.show()
                            return@setOnClickListener
                        }
                        personalCloudScope = cloud
                        personalSearch = ""
                        if (cloud) refreshAccountSection()
                        showCatalog()
                    }
                }
            if (cloud) {
                cell.addView(
                    View(this).apply {
                        background = TvStyle.shape(this@MainActivity, Color.parseColor("#22C55E"), radius = 3)
                    },
                    lp(dp(6), dp(6)).apply { rightMargin = dp(5) },
                )
            }
            cell.addView(
                text(label, 12.5f, if (selected) Color.parseColor("#161616") else muted).apply {
                    setTypeface(if (selected) TvType.strong else TvType.regular)
                },
            )
            segment.addView(cell, lp(0, dp(38)).apply { weight = 1f })
        }
        segmentCell("本机", false, !personalCloudSelected())
        segmentCell("红果", true, personalCloudSelected())
        tools.addView(segment, lp(dp(112), dp(44)))
        parent.addView(tools, lp(-1, -2))
        if (tab == 3) {
            val filterRow = row().apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(16), dp(2), dp(16), dp(4))
            }
            val filterViews = mutableListOf<TextView>()
            fun paintFilters() {
                filterViews.forEach { view ->
                    val selected = view.text.toString() == personalFilter
                    view.setTextColor(if (selected) TvStyle.text else muted)
                    view.typeface = if (selected) TvType.strong else TvType.regular
                }
            }
            listOf("全部", "想看", "在看", "有更新").forEach { label ->
                val chip = TvTextView(this).apply {
                    text = label
                    textSize = UiType.snap(13.5f)
                    gravity = Gravity.CENTER
                    setPadding(0, dp(8), dp(24), dp(8))
                    isClickable = true
                    setOnClickListener {
                        personalFilter = label
                        paintFilters()
                        refreshPersonalItems()
                    }
                }
                filterViews += chip
                filterRow.addView(chip, lp(-2, dp(38)))
            }
            filterRow.addView(View(this), lp(0, dp(1)).apply { weight = 1f })
            val reservationCount = cloudAccount.reservationState(false).rows.size
            filterRow.addView(
                text("☁ 云预约 · $reservationCount", 11.5f, muted).apply {
                    setPadding(dp(8), dp(9), 0, dp(9))
                    isClickable = true
                    setOnClickListener { switchTab(5) }
                },
                lp(-2, -2),
            )
            paintFilters()
            parent.addView(filterRow, lp(-1, -2))
        }

        fun actionChip(label: String, action: () -> Unit): TextView =
            TvTextView(this).apply {
                text = label
                textSize = UiType.snap(12f)
                gravity = Gravity.CENTER
                setTextColor(TvStyle.text)
                setPadding(dp(12), 0, dp(12), 0)
                background = TvStyle.shape(this@MainActivity, TvStyle.surface, border = TvStyle.outline, radius = TvStyle.RADIUS_FULL)
                isClickable = true
                setOnClickListener { action() }
            }
        val actions = row().apply { setPadding(dp(16), dp(8), dp(16), dp(2)) }
        fun addChip(chip: TextView) {
            actions.addView(chip, lp(-2, dp(44)).apply { rightMargin = dp(8) })
        }
        if (tab == 4) {
            if (personalCloudSelected()) {
                addChip(actionChip("↻  刷新") {
                    refreshAccountSection()
                    Toast.makeText(this@MainActivity, "正在刷新红果观看记录…", Toast.LENGTH_SHORT).show()
                })
                addChip(actionChip("⤓  同步封面") {
                    refreshAccountSection()
                    Toast.makeText(this@MainActivity, "正在拉取剧名和封面…", Toast.LENGTH_SHORT).show()
                })
                addChip(actionChip(if (cloudAccount.signedIn) "☁  红果同步" else "☁  登录红果") {
                    cloudAccount.show()
                })
            } else {
                addChip(actionChip("⌫  清空记录") {
                    tvTools.confirm(
                        "清空本机观看记录",
                        "只删除这台设备上的观看进度，红果账户的记录不受影响。",
                        actions,
                    ) {
                        library.clearHistory()
                        personalSearch = ""
                        showCatalog()
                    }
                })
                if (cloudAccount.signedIn && library.history().isNotEmpty()) {
                    addChip(actionChip("⇧  上传本机") { uploadLocalHistory(actions) })
                }
                addChip(actionChip(if (cloudAccount.signedIn) "☁  红果同步" else "☁  登录红果") {
                    cloudAccount.show()
                })
                addChip(actionChip("▣  预约下一季") { switchTab(5) })
            }
        } else if (personalCloudSelected()) {
            addChip(actionChip("▣  预约下一季") { switchTab(5) })
        }
        val scroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(actions, lp(-2, -2))
        }
        parent.addView(scroll, lp(-1, dp(44)).apply { topMargin = dp(0) })
    }

    private fun badgeChip(label: String, selected: Boolean = false, action: () -> Unit): TextView =
        TvTextView(this).apply {
            text = label
            textSize = UiType.snap(12f)
            gravity = Gravity.CENTER
            setPadding(dp(14), 0, dp(14), 0)
            setTextColor(if (selected) TvStyle.text else muted)
            background =
                TvStyle.shape(
                    this@MainActivity,
                    if (selected) TvStyle.raised else Color.TRANSPARENT,
                    border = if (selected) TvStyle.outline else Color.argb(90, 120, 112, 106),
                    radius = 16,
                )
            isClickable = true
            setOnClickListener { action() }
        }

    /** 手机设置页分类胶囊自绘选中态，避免电视焦点红框出现在触屏界面。 */
    private fun paintPhoneSettingsChips() {
        if (!phoneUi()) return
        settingsSidebar.forEachIndexed { index, chip ->
            val selected = settingsGroup == index
            chip.background =
                TvStyle.shape(
                    this,
                    if (selected) Color.argb(238, 255, 255, 255) else TvStyle.raised,
                    border = if (selected) accent else Color.argb(50, 120, 112, 106),
                    radius = TvStyle.RADIUS_FULL,
                )
            (chip as? TextView)?.setTextColor(if (selected) accent else TvStyle.text)
        }
    }

    /** 手机设置页顶部的「登录红果」卡，对齐官方的星座渐变卡。 */
    private fun phoneAccountCard(parent: LinearLayout) {
        val card =
            column().apply {
                setPadding(dp(18), dp(14), dp(18), dp(14))
                background =
                    TvStyle.shape(this@MainActivity, TvStyle.raised, border = TvStyle.outline, radius = 16)
                isClickable = true
                setOnClickListener { cloudAccount.show() }
            }
        val top = row().apply { gravity = Gravity.CENTER_VERTICAL }
        top.addView(
            text("CONSTELLATION", 10f, Color.parseColor("#E0B48A")).apply { letterSpacing = 0.12f },
            lp(0, -2).apply { weight = 1f },
        )
        top.addView(text(if (cloudAccount.signedIn) "红果 · 已连接" else "红果 · 尚未连接", 12f, muted))
        card.addView(top, lp(-1, -2))
        card.addView(
            text(
                    if (cloudAccount.signedIn) cloudAccount.accountLabel
                    else "登录红果后可手动同步观看记录",
                    17f,
                ).apply { typeface = TvType.strong; setPadding(0, dp(6), 0, 0) },
            lp(-1, -2),
        )
        val stats = row().apply { setPadding(0, dp(10), 0, 0) }
        fun stat(label: String, value: String) {
            val cell = column()
            cell.addView(text(value, 18f).apply { typeface = TvType.strong })
            cell.addView(text(label, 11f, muted))
            stats.addView(cell, lp(0, -2).apply { weight = 1f })
        }
        stat("追剧", library.favorites().size.toString())
        stat("历史", library.history().size.toString())
        stat("预约", cloudAccount.reservationState(true).rows.size.toString())
        card.addView(stats, lp(-1, -2))
        val login =
            text(if (cloudAccount.signedIn) "账号管理  ›" else "立即登录  ›", 13f, TvStyle.text).apply {
                setPadding(dp(18), dp(8), dp(18), dp(8))
                background = TvStyle.shape(this@MainActivity, TvStyle.raised, TvStyle.outline, 18)
                gravity = Gravity.CENTER
                isClickable = true
                setOnClickListener { cloudAccount.show() }
            }
        card.addView(login, lp(-2, dp(44)).apply { topMargin = dp(12); gravity = Gravity.END })
        parent.addView(card, lp(-1, -2).apply { leftMargin = dp(16); rightMargin = dp(16); bottomMargin = dp(10) })
    }

    private fun homeShelves(): List<HomeScreen.Shelf> {
        val recent = library.history().filterNot { library.watched(it.series.id) }
        val updates = library.favorites().filter { (library.favoriteUpdate(it.id)?.added ?: 0) > 0 }
        val later = library.later()
        val hidden = library.hidden()
        val hot = catalog.filterNot { it.id in hidden }
        return listOf(
            HomeScreen.Shelf(
                "resume",
                "接着看",
                recent.take(8).map { p ->
                    HomeScreen.Entry(
                        p.series,
                        "第 ${p.episodeIndex+1} 集 · ${if(p.completed) "接着看下一集" else formatTime(p.position)}",
                        true,
                        if (p.duration > 0) (p.position * 100 / p.duration).toInt().coerceIn(0, 100)
                        else null,
                    )
                },
                if (recent.size > 8) {
                    { showCollection("resume") }
                } else null,
            ),
            HomeScreen.Shelf(
                "updates",
                "收藏有更新",
                updates.take(8).map { HomeScreen.Entry(it, library.favoriteLabel(it.id), true) },
                if (updates.size > 8) {
                    { showCollection("updates") }
                } else null,
            ),
            HomeScreen.Shelf(
                "later",
                "稍后看",
                later.take(10).map { HomeScreen.Entry(it, "稍后看 · 长按管理") },
                if (later.size > 10) {
                    { showCollection("later") }
                } else null,
            ),
            HomeScreen.Shelf(
                "hot",
                "热门发现",
                hot.take(10).map { HomeScreen.Entry(it, it.badge.ifBlank { "查看剧集" }) },
                if (hot.size > 10) {
                    { showCollection("hot") }
                } else null,
            ),
        )
    }

    private fun refreshLibraryCards(changedId: String, removed: Boolean = false) {
        if (screen != "catalog") return
        val home = homeScreen
        if (home != null) {
            home.updateShelves(homeShelves(), requestFocus = true)
            home.refreshSelection()
            return
        }
        if (removed && (localCatalog() || tab == 0)) {
            val oldIds = catalogCards.keys.toList()
            val index = oldIds.indexOf(changedId).coerceAtLeast(0)
            if (localCatalog()) {
                catalog = localItems()
                page = page.coerceIn(1, maxOf(1, (catalog.size + pageSize - 1) / pageSize))
                hasMore = page * pageSize < catalog.size
            }
            val remaining =
                if (localCatalog()) catalog.drop((page - 1) * pageSize).take(pageSize)
                else catalog.filterNot { it.id in library.hidden() }
            catalogFocus =
                remaining
                    .getOrNull(index.coerceAtMost((remaining.size - 1).coerceAtLeast(0)))
                    ?.id
                    .orEmpty()
            val y = catalogScroll?.scrollY ?: 0
            scrollPositions[catalogPageKey] = y
            artwork.cancelPage()
            favoriteBadges.clear()
            catalogBody?.let { body ->
                body.removeAllViews()
                catalogGrid(body, false)
            }
        } else {
            catalog
                .firstOrNull { it.id == changedId }
                ?.let { selectionPreview?.show(collectionPreviewSeries(it), selectionStatus(it)) }
            catalog
                .firstOrNull { it.id == changedId }
                ?.let { favoriteBadges[changedId]?.text = collectionEpisodeLabel(it) }
        }
    }

    private fun quickActions(series: Series, anchor: View) {
        if (reservationNotice(series, anchor)) return
        val actions = mutableListOf<Pair<String, () -> Unit>>()
        actions +=
            (if (
                library.progress(series.id) != null ||
                    isHistory() && cloudAccount.progress(series.id) != null
            )
                "继续观看"
            else "直接播放") to
                {
                    openDetail(
                        series,
                        true,
                        cloudProgress =
                            if (isHistory()) mergedCloudProgress(series.id) else null,
                    )
                }
        actions += "查看剧集详情" to { openDetail(series) }
        actions +=
            cloudAccount.favoriteActionLabel(series.id) to { accountFavoriteAction(series, anchor) }
        actions +=
            (if (library.favorite(series.id)) "取消本机收藏" else "加入本机收藏") to
                {
                    val added = library.toggle(series)
                    Toast.makeText(this, if (added) "已加入本机收藏" else "已取消本机收藏", Toast.LENGTH_SHORT)
                        .show()
                    refreshLibraryCards(
                        series.id,
                        !added && (isFavorites() || collection == "updates"),
                    )
                    if (added) favoriteMonitor.check()
                }
        actions += "查看完整标题" to { tvTools.info("完整标题", series.title, anchor) }
        if (isHistory() && (library.progress(series.id) != null || cloudAccount.progress(series.id) != null))
            actions += "管理观看记录" to { manageHistory(series, anchor) }
        tvTools.choose(
            series.title,
            actions.map { it.first },
            anchor,
            { actions[it].second() },
            compact = true,
        )
    }

    private fun detailFollowActive(id: String): Boolean =
        library.favorite(id) || (cloudAccount.signedIn && cloudAccount.accountFavorite(id))

    private fun refreshDetailFollow(id: String) {
        val button = accountFavoriteButton ?: return
        button.text = if (phoneUi()) {
            if (detailFollowActive(id)) "✓" else "＋"
        } else detailFavoriteLabel(id)
        button.contentDescription = detailFavoriteLabel(id)
    }

    private fun detailFavoriteLabel(id: String): String =
        if (cloudAccount.signedIn) {
            when {
                cloudAccount.favoriteState().loading -> "追剧同步中…"
                cloudAccount.favoriteNeedsRefresh(id) ->
                    if (cloudAccount.favoriteTarget(id)) "追剧待同步…" else "取消待同步…"
                cloudAccount.accountFavorite(id) -> "✓ 已追"
                else -> "＋ 追"
            }
        } else if (library.favorite(id)) "✓ 已追"
        else "＋ 追"

    private fun paintPlayerFavoriteChip() {
        val chip = playerFavoriteChip ?: return
        val series = detail?.series ?: return
        val active = detailFollowActive(series.id)
        chip.text = if (active) "已追" else "追"
        chip.contentDescription = if (active) "已加入追剧，点按取消" else "点按加入追剧"
        if (chip.tag == "player-favorite-phone") {
            chip.setTextColor(Color.WHITE)
            chip.background = TvStyle.shape(
                this,
                if (active) TvStyle.selection else Color.argb(58, 255, 255, 255),
                if (active) TvStyle.selection else Color.argb(76, 255, 255, 255),
                radius = TvStyle.RADIUS_FULL,
            )
        }
    }

    private fun togglePlayerFavorite(anchor: View?) {
        val series = detail?.series ?: return
        toggleFollowEverywhere(series, anchor)
        paintPlayerFavoriteChip()
        main.postDelayed({ paintPlayerFavoriteChip() }, 1200)
    }

    private fun toggleFollowEverywhere(series: Series, anchor: View?) {
        favoriteMonitor.stop()
        val local = library.favorite(series.id)
        val signed = cloudAccount.signedIn
        val remote = signed && cloudAccount.accountFavorite(series.id)
        val adding = !(local || remote)
        fun addLocal() {
            if (local) return
            val saved = library.toggle(series)
            if (saved)
                library.observeFavorite(
                    series.id,
                    EpisodeSummary.total(series.badge),
                    System.currentTimeMillis(),
                    acknowledge = true,
                )
        }
        fun removeLocal() {
            if (local) library.toggle(series)
        }
        val refresh = { refreshDetailFollow(series.id) }
        if (adding) {
            addLocal()
            refresh()
            if (signed && !remote)
                cloudAccount.changeFavorite(series, true) { message ->
                    refresh()
                    Toast.makeText(
                        this,
                        if (message.contains("失败") || message.contains("错误")) "已加入本机追剧，红果同步失败"
                        else "已加入追剧，本机和红果已同步",
                        Toast.LENGTH_SHORT,
                    ).show()
                }
            else
                Toast.makeText(this, "已加入追剧，可在底部「追剧」查看", Toast.LENGTH_SHORT).show()
        } else {
            val remove = {
                removeLocal()
                refresh()
                if (signed && remote)
                    cloudAccount.changeFavorite(series, false) { message ->
                        refresh()
                        Toast.makeText(
                            this,
                            if (message.contains("失败") || message.contains("错误")) "已取消本机追剧，红果同步失败"
                            else "已取消追剧，本机和红果已同步",
                            Toast.LENGTH_SHORT,
                        ).show()
                    }
                else
                    Toast.makeText(this, "已取消追剧", Toast.LENGTH_SHORT).show()
            }
            if (signed && remote)
                tvTools.confirm(
                    "取消追剧",
                    "将《${series.title}》从本机和红果追剧列表移除？",
                    anchor,
                ) { remove() }
            else remove()
        }
    }

    /** 已登录时，把红果追剧镜像到本机，保证「本机」标签也有内容。 */
    private fun mirrorCloudFavoritesToLocal() {
        if (!cloudAccount.signedIn) return
        val state = cloudAccount.favoriteState()
        if (!state.loaded || state.loading || state.rows.isEmpty()) return
        state.rows.asReversed().forEach { row ->
            if (!library.favorite(row.series.id)) {
                val added = library.toggle(row.series)
                if (added)
                    library.observeFavorite(
                        row.series.id,
                        EpisodeSummary.total(row.series.badge),
                        System.currentTimeMillis(),
                        acknowledge = true,
                    )
            }
        }
    }

    private fun accountFavoriteAction(series: Series, anchor: View?) {
        if (!cloudAccount.signedIn) {
            cloudAccount.show()
            return
        }
        if (cloudAccount.favoriteState().loading) {
            Toast.makeText(this, "追剧正在同步，请稍候", Toast.LENGTH_SHORT).show()
            return
        }
        val pending = cloudAccount.favoriteNeedsRefresh(series.id)
        val add = cloudAccount.favoriteTarget(series.id)
        val scope = cloudAccount.historyScope
        val apply = {
            if (scope == cloudAccount.historyScope && cloudAccount.signedIn)
                cloudAccount.changeFavorite(series, add) { message ->
                    val display =
                        when {
                            message.contains("已收藏") -> "已加入追剧，可在底部「追剧」查看"
                            message.contains("取消") -> "已取消追剧"
                            else -> message.replace("收藏", "追剧")
                        }
                    refreshDetailFollow(series.id)
                    Toast.makeText(this, display, Toast.LENGTH_SHORT).show()
                }
        }
        if (add || pending) apply()
        else tvTools.confirm("取消追剧", "将《${series.title}》从追剧列表移除？", anchor, apply)
    }

    private fun refreshFavoriteLabels() {
        if (screen != "catalog" || !library.isLoaded) return
        favoriteBadges.forEach { (id, label) ->
            val value =
                catalog.firstOrNull { it.id == id }?.let(::collectionEpisodeLabel)
                    ?: return@forEach
            if (label.text.toString() != value) label.text = value
        }
        favoriteStatus?.text = favoriteMonitor.status
        favoriteCheck?.text = if (favoriteMonitor.running) "正在检查…" else "检查更新"
        homeUpdates?.text = "收藏更新 ${library.updatedFavorites()} 部"
        val home = homeScreen
        if (
            screen == "catalog" &&
                tab == 0 &&
                page == 1 &&
                collection == null &&
                home != null &&
                library.updatedFavorites() != homeUpdateCount
        ) {
            // A stable resume key can be restored without moving the user's selection.
            if (
                !tvTools.showing &&
                    !updater.showing &&
                    currentFocus?.tag?.toString()?.startsWith("resume:") == true
            ) {
                homeUpdateCount = library.updatedFavorites()
                home.updateShelves(homeShelves())
            } else {
                home.showStatus("收藏更新 ${library.updatedFavorites()} 部")
            }
        }
    }

    private fun accountSettingsLabel() =
        if (cloudAccount.signedIn) "当前已登录红果账户" else "当前未登录，可继续使用本机收藏与历史"

    /** 手机模式：竖屏导航改为底部栏，内边距压缩；电视模式保持原布局。 */
    private fun phoneUi(): Boolean = DisplayModeSupport.isPhone(this, library.displayMode)

    /** 供弹窗等外部控件判断是否触摸布局（触摸布局下不要抢焦点）。 */
    internal fun isTouchUi(): Boolean = phoneUi()

    /**
     * 手动选的界面模式和设备本身对不上：电视选了手机模式，或触摸屏选了电视模式。
     * 这种状态下很容易出现遥控器没有焦点、触摸又没有控件的“全锁死”。
     */
    private fun displayModeMismatch(): Boolean {
        val mode = library.displayMode
        if (mode == DisplayMode.AUTO) return false
        return (mode == DisplayMode.PHONE) != DisplayModeSupport.deviceLooksTouch(this)
    }

    private val syncChipTicker =
        object : Runnable {
            override fun run() {
                updateSyncEntryChip()
                main.postDelayed(this, 3000)
            }
        }

    /** 小智胶囊配色：连上智能体是绿色（可控），没连上是红色（入口底色）。 */
    private fun paintAiEntryChip() {
        val chip = aiEntryChip ?: return
        chip.background = aiChipBackground(xiaozhiOnline, chip.hasFocus())
        chip.contentDescription =
            if (xiaozhiOnline) "小智 AI 找剧，已连接智能体" else "小智 AI 找剧，未连接"
    }

    private fun aiChipBackground(online: Boolean, focused: Boolean) =
        TvStyle.shape(
            this,
            when {
                online -> Color.argb(if (focused) 255 else 232, 22, 163, 74)
                else -> Color.argb(if (focused) 255 else 232, 240, 82, 69)
            },
            Color.argb(if (focused) 255 else 120, 255, 255, 255),
            22,
        )

    private fun updateSyncEntryChip() {
        val chip = syncEntryChip ?: return
        if (!::deviceConsole.isInitialized || !phoneUi() || screen != "catalog" || collection != null || tab != 0 || !deviceConsole.homeEntryEnabled()) {
            chip.visibility = View.GONE
            return
        }
        val connected = deviceConsole.statusShort().startsWith("已连接")
        val syncing = deviceConsole.statusShort().startsWith("同步中")
        chip.visibility = View.VISIBLE
        chip.text = when {
            syncing -> "⇅"
            connected -> "⇅"
            deviceConsole.statusShort().startsWith("同步异常") -> "!"
            else -> "⇅"
        }
        chip.contentDescription = "打开追剧同步，${deviceConsole.statusShort()}，${deviceConsole.lastSyncLabel()}"
        chip.background =
            TvStyle.shape(
                this,
                if (connected) Color.argb(210, 22, 101, 52) else Color.argb(196, 24, 30, 38),
                if (connected) Color.argb(100, 134, 239, 172) else Color.argb(70, 255, 255, 255),
                22,
            )
    }

    private fun updateModeRescueChip() {
        val chip = modeRescueChip ?: return
        // 用户已经明确选择电视模式时，不再显示可聚焦的「切回手机界面」按钮。
        // 模拟器本身是触摸设备，旧逻辑会一直判定 mismatch，遥控器焦点一旦落到
        // 这个按钮，按确认就像“返回键掉回手机版”。电视/手机切换统一留在设置里。
        if (library.displayMode == DisplayMode.TV) {
            chip.visibility = View.GONE
            modeRescueShown = false
            return
        }
        if (!displayModeMismatch()) {
            chip.visibility = View.GONE
            modeRescueShown = false
            return
        }
        val touch = DisplayModeSupport.deviceLooksTouch(this)
        chip.text = if (touch) "↩ 切回手机界面" else "↩ 切回电视界面"
        chip.contentDescription =
            if (touch) "当前是电视界面，点这里切回手机界面" else "当前是手机界面，点这里切回电视界面"
        chip.visibility = View.VISIBLE
        if (!modeRescueShown) {
            modeRescueShown = true
            // 电视上没有触摸，必须把焦点先给这个逃生按钮，遥控器确认键才能按到。
            if (!touch) chip.post { if (chip.visibility == View.VISIBLE) chip.requestFocus() }
        }
    }

    /** 一键回到与设备匹配的界面，不再让用户困在错误模式里。 */
    private fun rescueDisplayMode() {
        val touch = DisplayModeSupport.deviceLooksTouch(this)
        val target = if (touch) DisplayMode.PHONE else DisplayMode.TV
        if (library.displayMode == target) return
        library.displayMode = target
        catalogShell = null
        Toast.makeText(this, "已切回${target.label}", Toast.LENGTH_SHORT).show()
        recreate()
    }

    /** 平板：触摸交互同手机，仅放宽网格栏数与间距。 */
    private fun tabletUi(): Boolean = DisplayModeSupport.isTablet(this, library.displayMode)

    // 分类与内容并列显示；焦点位置仅在当前应用会话内记忆。
    private fun sourcePrefs() = getSharedPreferences("source-manager-v1", MODE_PRIVATE)

    /** 红果站源更新：每次最多续 3 页，记录去重后的总数和本次新增。 */
    private fun startSourceUpdate(onDone: () -> Unit) {
        if (sourceUpdateRunning) return
        sourceUpdateRunning = true
        io.execute {
            val prefs = sourcePrefs()
            val seen = (prefs.getStringSet("seen", emptySet()) ?: emptySet()).toMutableSet()
            var page = prefs.getInt("page", 0)
            var hasMore = prefs.getBoolean("hasMore", true)
            var newCount = 0
            var firstPageItems: List<Series>? = null
            var failure: String? = null
            try {
                if (!hasMore) {
                    page = 0
                    hasMore = true
                }
                var rounds = 0
                while (rounds < 3 && hasMore) {
                    val next = page + 1
                    val result = repository.home(next, ContentType.SHORT)
                    if (result.items.isEmpty()) {
                        hasMore = false
                        break
                    }
                    if (page == 0) firstPageItems = result.items
                    result.items.forEach { if (seen.add(it.id)) newCount++ }
                    page = next
                    hasMore = result.hasMore
                    rounds++
                }
                prefs.edit()
                    .putInt("page", page)
                    .putBoolean("hasMore", hasMore)
                    .putInt("total", seen.size)
                    .putInt("new", newCount)
                    .putLong("at", System.currentTimeMillis())
                    .putStringSet("seen", seen.toSet())
                    .remove("updateError")
                    .apply()
            } catch (problem: Throwable) {
                failure = problem.message ?: problem.javaClass.simpleName
                prefs.edit().putString("updateError", failure).apply()
            }
            main.post {
                sourceUpdateRunning = false
                firstPageItems?.let { library.cacheHome(ContentType.SHORT, it, hasMore) }
                onDone()
                Toast.makeText(
                    this,
                    if (failure == null) "更新完成，新增 $newCount 部" else "更新失败：$failure",
                    Toast.LENGTH_SHORT,
                ).show()
            }
        }
    }

    /** 真取一次首页、详情和第一集播放地址，确认内容接口和播放接口都能用。 */
    /**
     * 检测连接与播放。
     *
     * 之前的实现走的是老的 video-info 接口，而正片播放早就改成移动端播放模型了：
     * 老接口现在经常直接回 0 字节，于是“明明能播却提示检测失败”。这里改成和播放
     * 完全相同的一条链路（streamLadderWithCompatibility + 真拉一段流），并且优先
     * 拿本机最近看过的剧当样本，单个推荐位取不到流不再判整机失败。
     */
    private fun startSourceCheck(onDone: () -> Unit) {
        if (sourceCheckRunning) return
        sourceCheckRunning = true
        io.execute {
            var status = "失败 · 未检测"
            var ok = false
            val started = android.os.SystemClock.elapsedRealtime()
            try {
                val home =
                    try {
                        repository.home(1, ContentType.SHORT)
                    } catch (problem: Throwable) {
                        throw IllegalStateException(
                            "首页接口不通 · ${problem.message ?: problem.javaClass.simpleName}"
                        )
                    }
                // 本机最近观看 = 用户确实播成功过的样本，优先拿它检测。
                val candidates = linkedMapOf<String, Pair<String, String?>>()
                library.history().take(3).forEach { item ->
                    val id = item.series.id
                    if (id.isNotBlank()) {
                        candidates.putIfAbsent(id, item.series.title to item.episodeId.takeIf { it.isNotBlank() })
                    }
                }
                home.items.take(6).forEach { series ->
                    if (series.id.isNotBlank()) candidates.putIfAbsent(series.id, series.title to null)
                }
                var tried = 0
                var last = ""
                for ((seriesId, sample) in candidates) {
                    if (android.os.SystemClock.elapsedRealtime() - started > 20_000) break
                    tried++
                    val title = sample.first
                    try {
                        val episode = sample.second
                            ?: repository.detail(seriesId).episodes.firstOrNull()
                            ?: throw IllegalStateException("没有剧集")
                        val ladder = repository.streamLadderWithCompatibility(episode)
                        val rendition =
                            ladder.select(library.maxQuality) { CodecCapabilities.supports(it) }
                                ?: throw IllegalStateException("没有本机可解码的清晰度")
                        // 地址拿到了不代表能播：按播放器的方式真取一小段，能解出轨道才算通。
                        com.hongguotv.core.RemoteVideo(repository.http, rendition.toStreamInfo()).use { remote ->
                            remote.prepare()
                            val track = remote.trackInfo()
                            check(track != null) { "拉流成功但没有视频轨道" }
                        }
                        status =
                            "正常 · $title 可播（${rendition.quality}P ${rendition.codec.uppercase()}）"
                        ok = true
                        break
                    } catch (problem: Throwable) {
                        last = "$title：${problem.message ?: problem.javaClass.simpleName}"
                    }
                }
                if (!ok) {
                    status = when {
                        tried == 0 -> "失败 · 首页和本机记录都没有可检测的剧集"
                        last.isNotBlank() -> "失败 · 试了 $tried 部都取不到流，最后一处 $last"
                        else -> "失败 · 取流未通过"
                    }
                }
            } catch (problem: Throwable) {
                status = "失败 · ${problem.message ?: problem.javaClass.simpleName}"
            }
            sourcePrefs().edit()
                .putString("checked", status)
                .putLong("checkedAt", System.currentTimeMillis())
                .apply()
            main.post {
                sourceCheckRunning = false
                onDone()
                Toast.makeText(
                    this,
                    if (ok) "连接和播放正常 · ${status.removePrefix("正常 · ")}"
                    else "检测失败：$status",
                    Toast.LENGTH_LONG,
                ).show()
            }
        }
    }

    /** 只清播放设备身份，不动收藏、观看记录和账号。 */
    private fun confirmResetPlayerDevice(onDone: () -> Unit) {
        AlertDialog.Builder(this)
            .setTitle("重置设备身份？")
            .setMessage(
                "将清空本机的 device_id、install_id、cdid、openudid、clientudid、device_token 和 Cookie，" +
                    "下次播放会重新注册一次。收藏、观看记录、账号登录都不受影响。\n\n" +
                    "如果整台设备或 IP 已被上游限流，单重置可能仍然播放为空。"
            )
            .setNegativeButton("取消", null)
            .setPositiveButton("重置") { _, _ ->
                repository.resetPlaybackIdentity()
                sourcePrefs().edit()
                    .putString("checked", "设备身份已重置，等待下次播放重新注册")
                    .remove("checkedAt")
                    .apply()
                onDone()
                Toast.makeText(this, "设备身份已重置，下次播放会注册一次新身份", Toast.LENGTH_LONG).show()
            }
            .show()
    }

    private fun backupFileName(): String {
        val stamp =
            java.text.SimpleDateFormat("yyyyMMdd-HHmm", java.util.Locale.getDefault())
                .format(java.util.Date())
        return "唐三果备份-$stamp.json"
    }

    private fun exportBackup(anchor: View?) {
        pendingBackupExport = LibraryBackup.encode(library.snapshot())
        val intent =
            Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "application/json"
                putExtra(Intent.EXTRA_TITLE, backupFileName())
            }
        try {
            startActivityForResult(intent, backupExportRequest)
        } catch (_: Exception) {
            pendingBackupExport = null
            tvTools.info("导出备份", "当前设备没有文件选择器，请改用「手机扫码备份」。", anchor)
        }
    }

    /** 日志只导本地文件，由用户自己发出去；不上传、不联网。 */
    private fun exportLog() {
        pendingLogExport = DebugLog.dump(this, CrashLog.latest(this))
        val stamp = java.text.SimpleDateFormat("yyyyMMdd-HHmm", java.util.Locale.getDefault())
            .format(java.util.Date())
        val intent =
            Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "text/plain"
                putExtra(Intent.EXTRA_TITLE, "唐三果日志-$stamp.txt")
            }
        try {
            startActivityForResult(intent, logExportRequest)
        } catch (_: Exception) {
            pendingLogExport = null
            Toast.makeText(this, "当前设备没有文件选择器，日志已复制到剪贴板", Toast.LENGTH_LONG).show()
            copyToClipboard("唐三果日志", DebugLog.dump(this, CrashLog.latest(this)))
        }
    }

    private fun copyToClipboard(label: String, text: String) {
        runCatching {
            val manager = getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
            manager.setPrimaryClip(android.content.ClipData.newPlainText(label, text))
        }
    }

    private fun importBackup(anchor: View?) {
        val intent =
            Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "application/json"
            }
        try {
            startActivityForResult(intent, backupImportRequest)
        } catch (_: Exception) {
            tvTools.info("恢复备份", "当前设备没有文件选择器，请改用「手机扫码恢复」。", anchor)
        }
    }

    private fun showUpstreamRouteSourceConfig(onSaved: () -> Unit) {
        val input =
            EditText(this).apply {
                hint = "https://你的域名/routes.json"
                setText(UpstreamRouteSync.customUrl(this@MainActivity))
                textSize = UiType.snap(15f)
                setTextColor(TvStyle.text)
                setHintTextColor(TvStyle.muted)
                setSingleLine(true)
                setPadding(dp(12), dp(10), dp(12), dp(10))
                background = TvVisual.row(this@MainActivity, false)
                inputType = android.text.InputType.TYPE_CLASS_TEXT or
                    android.text.InputType.TYPE_TEXT_VARIATION_URI
            }
        val panel =
            LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(18), dp(10), dp(18), dp(6))
            }
        panel.addView(
            text(
                "返回 JSON 格式：{\"routes\":[{\"host\":\"api5-normal-sinfonlinea.fqnovel.com\",\"path\":\"/reading/bookapi/video_tab/video_model/v1/\"}]}",
                12.5f,
                muted,
            ),
        )
        panel.addView(input, lp(-1, -2).apply { topMargin = dp(8) })
        val dialog =
            AlertDialog.Builder(this)
                .setTitle("线路更新源")
                .setView(ScrollView(this).apply { addView(panel) })
                .setNegativeButton("取消", null)
                .setNeutralButton("恢复默认", null)
                .setPositiveButton("保存", null)
                .create()
        dialog.setOnShowListener {
            dialog.window?.setLayout(if (isTouchUi()) -1 else dp(620), -2)
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                UpstreamRouteSync.setCustomUrl(this, UpstreamRouteSync.DEFAULT_URL)
                onSaved()
                dialog.dismiss()
            }
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val url = input.text.toString().trim()
                if (url.isNotBlank() && !url.startsWith("http://") && !url.startsWith("https://")) {
                    input.error = "请填写 http:// 或 https:// 开头的地址"
                    return@setOnClickListener
                }
                UpstreamRouteSync.setCustomUrl(this, url)
                onSaved()
                dialog.dismiss()
            }
        }
        dialog.show()
    }

    private fun showRouteSourcesManager(onSaved: () -> Unit) {
        val panel =
            LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(18), dp(10), dp(18), dp(8))
            }
        lateinit var dialog: AlertDialog

        fun redraw() {
            panel.removeAllViews()
            val sources = UpstreamRouteSync.routeSources(this)
            val health = UpstreamRouteSync.sourceHealth()
            panel.addView(
                text(
                    "全自动维护：正常播放不会联网拉取；播放失败时才自动补拉一次。没有新增、编辑、删除和排序，用户不需要管。",
                    12.5f,
                    muted,
                ).apply { setPadding(0, 0, 0, dp(8)) },
            )
            panel.addView(
                text(
                    "当前尝试顺序：" + sources.joinToString(" → ") { it.name },
                    13f,
                    accent,
                ).apply { setPadding(0, 0, 0, dp(8)) },
            )
            panel.addView(
                text(
                    UpstreamRouteSync.remoteSummary(this),
                    13f,
                    TvStyle.text,
                ).apply { setPadding(0, 0, 0, dp(8)) },
            )
            panel.addView(
                text(
                    UpstreamRouteSync.protocolSummary(this),
                    13f,
                    TvStyle.text,
                ).apply { setPadding(0, 0, 0, dp(8)) },
            )
            sources.forEachIndexed { index, source ->
                val card =
                    LinearLayout(this).apply {
                        orientation = LinearLayout.VERTICAL
                        setPadding(dp(12), dp(9), dp(12), dp(9))
                        background = TvStyle.shape(this@MainActivity, TvStyle.surface, TvStyle.outline, radius = TvStyle.RADIUS_S)
                    }
                card.addView(
                    text(
                        "${index + 1}. ${source.name}",
                        14.5f,
                        if (source.enabled) TvStyle.text else muted,
                    ),
                )
                val detail =
                    when (source.type) {
                        "webdav" -> source.url.ifBlank { "未填写 WebDAV 地址" }
                        "http" -> source.url.ifBlank { "未填写地址" }
                        "github_direct" -> "raw.githubusercontent.com（电视通常不可直连，仅作兜底）"
                        "github_proxy" -> source.url.trimEnd('/').ifBlank { "gh-proxy.com / gh-proxy.org" }
                        "builtin" -> "内置 A/B 两条兜底线路"
                        else -> ""
                    }
                val state = health[source.id]
                val stateText =
                    when {
                        !source.enabled -> "已停用"
                        source.type == "builtin" && state == null -> "内置 A/B · 常驻保底"
                        state == null -> "尚未检测 · 点下方按钮可测"
                        else -> state.text
                    }
                val stateColor =
                    when {
                        !source.enabled -> muted
                        state?.ok == true -> Color.rgb(34, 197, 94)
                        state != null -> Color.rgb(239, 68, 68)
                        else -> muted
                    }
                card.addView(
                    text(
                        listOf(detail, stateText).filter { it.isNotBlank() }.joinToString(" · "),
                        12.5f,
                        stateColor,
                    ).apply { setPadding(0, dp(3), 0, 0) },
                )
                panel.addView(card, lp(-1, -2).apply { topMargin = dp(6) })
            }
            panel.addView(
                text(
                    "首次仅在本机没有缓存时补拉；之后只在播放失败时自动拉，10 分钟内最多一次。远端返回空或格式不对时，绝不覆盖上一份可用配置。",
                    12.5f,
                    muted,
                ).apply { setPadding(0, dp(10), 0, dp(4)) },
            )
            panel.addView(
                text("⟳ 立即重新检测并更新缓存", 14f, accent).apply {
                    gravity = android.view.Gravity.CENTER
                    setPadding(dp(10), dp(12), dp(10), dp(12))
                    isClickable = true
                    isFocusable = true
                    background = TvStyle.shape(this@MainActivity, TvStyle.surface, TvStyle.outline, radius = TvStyle.RADIUS_S)
                    setOnFocusChangeListener { v, _ ->
                        v.background =
                            if (v.hasFocus()) TvVisual.tab(this@MainActivity, true, false)
                            else TvStyle.shape(this@MainActivity, TvStyle.surface, TvStyle.outline, radius = TvStyle.RADIUS_S)
                    }
                    setOnClickListener {
                        Toast.makeText(this@MainActivity, "正在检测远程与内置是否一致…", Toast.LENGTH_SHORT).show()
                        UpstreamRouteSync.refresh(this@MainActivity) {
                            runOnUiThread {
                                redraw()
                                onSaved()
                                Toast.makeText(
                                    this@MainActivity,
                                    UpstreamRouteSync.remoteSummary(this@MainActivity),
                                    Toast.LENGTH_LONG,
                                ).show()
                            }
                        }
                    }
                },
                lp(-1, -2).apply { topMargin = dp(8) },
            )
        }

        redraw()
        dialog =
            AlertDialog.Builder(this)
                .setTitle("线路自动维护")
                .setView(ScrollView(this).apply { addView(panel) })
                .setNegativeButton("关闭", null)
                .create()
        dialog.setOnShowListener {
            dialog.window?.setLayout(if (isTouchUi()) -1 else dp(760), -2)
            // 打开状态页本身就是一次明确的手动检查，直接测一次远程与内置。
            UpstreamRouteSync.refresh(this@MainActivity) {
                runOnUiThread { if (dialog.isShowing) redraw() }
            }
        }
        dialog.show()
    }

    private fun pickNewRouteSourceType(onPick: (String) -> Unit) {
        val types =
            arrayOf(
                "自定义 HTTP routes.json" to "http",
                "WebDAV（坚果云等）" to "webdav",
                "GitHub 直连" to "github_direct",
                "GitHub 加速" to "github_proxy",
            )
        AlertDialog.Builder(this)
            .setTitle("新增线路源")
            .setItems(types.map { it.first }.toTypedArray()) { _, which ->
                onPick(types[which].second)
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showRouteSourceEditor(
        existing: UpstreamRouteSync.SourceConfig?,
        type: String,
        onDone: (UpstreamRouteSync.SourceConfig) -> Unit,
    ) {
        val panel =
            LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(18), dp(10), dp(18), dp(6))
            }
        fun field(hint: String, value: String, password: Boolean = false): EditText =
            EditText(this).apply {
                this.hint = hint
                setText(value)
                textSize = UiType.snap(15f)
                setTextColor(TvStyle.text)
                setHintTextColor(TvStyle.muted)
                setSingleLine(true)
                setPadding(dp(12), dp(10), dp(12), dp(10))
                background = TvVisual.row(this@MainActivity, false)
                inputType =
                    if (password) android.text.InputType.TYPE_CLASS_TEXT or
                        android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
                    else android.text.InputType.TYPE_CLASS_TEXT or
                        android.text.InputType.TYPE_TEXT_VARIATION_URI
                panel.addView(this, lp(-1, -2).apply { bottomMargin = dp(8) })
            }
        panel.addView(text("类型：${UpstreamRouteSync.typeLabel(type)}", 12.5f, muted))
        panel.addView(text("显示名称", 12.5f, muted))
        val name = field("显示名称", existing?.name ?: UpstreamRouteSync.typeLabel(type))
        var url: EditText? = null
        var account: EditText? = null
        var password: EditText? = null
        var path: EditText? = null
        if (type == "http" || type == "webdav") {
            panel.addView(text(if (type == "webdav") "WebDAV 目录地址" else "routes.json 完整地址", 12.5f, muted))
            url = field(if (type == "webdav") "https://dav.jianguoyun.com/dav/" else "https://你的域名/routes.json", existing?.url.orEmpty())
        }
        if (type == "webdav") {
            panel.addView(text("账号", 12.5f, muted))
            account = field("WebDAV 账号", existing?.account.orEmpty())
            panel.addView(text("密码", 12.5f, muted))
            password = field("WebDAV 密码", existing?.password.orEmpty(), password = true)
            panel.addView(text("线路文件相对路径（默认 routes.json）", 12.5f, muted))
            path = field("routes.json", existing?.path ?: "routes.json")
        }
        panel.addView(
            text(
                "只接受 fqnovel 官方域名和 video_tab/video_model 路径；拉不到会继续用已有线路。",
                12.5f,
                muted,
            ).apply { setPadding(0, dp(4), 0, 0) },
        )

        fun build(): UpstreamRouteSync.SourceConfig? {
            val sourceUrl = url?.text?.toString()?.trim().orEmpty()
            if ((type == "http" || type == "webdav") &&
                (sourceUrl.isBlank() || !sourceUrl.startsWith("http://") && !sourceUrl.startsWith("https://")
                )
            ) {
                url?.error = "请填写 http:// 或 https:// 开头的地址"
                return null
            }
            return UpstreamRouteSync.SourceConfig(
                id = existing?.id ?: UpstreamRouteSync.newSourceId(type),
                type = type,
                name = name.text.toString().trim().ifBlank { UpstreamRouteSync.typeLabel(type) },
                url = sourceUrl,
                account = account?.text?.toString().orEmpty(),
                password = password?.text?.toString().orEmpty(),
                path = path?.text?.toString()?.trim()?.ifBlank { "routes.json" } ?: "routes.json",
                enabled = existing?.enabled ?: true,
            )
        }

        val dialog =
            AlertDialog.Builder(this)
                .setTitle(if (existing == null) "新增线路源" else "编辑线路源")
                .setView(ScrollView(this).apply { addView(panel) })
                .setNegativeButton("取消", null)
                .setNeutralButton("测试", null)
                .setPositiveButton("保存", null)
                .create()
        dialog.setOnShowListener {
            dialog.window?.setLayout(if (isTouchUi()) -1 else dp(620), -2)
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                val next = build() ?: return@setOnClickListener
                Toast.makeText(this, "正在测试…", Toast.LENGTH_SHORT).show()
                io.execute {
                    val result = UpstreamRouteSync.testSource(this@MainActivity, next)
                    main.post { Toast.makeText(this@MainActivity, result, Toast.LENGTH_LONG).show() }
                }
            }
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val next = build() ?: return@setOnClickListener
                dialog.dismiss()
                onDone(next)
            }
        }
        dialog.show()
    }

    private fun showRouteDavConfig(onSaved: () -> Unit) {
        val config = UpstreamRouteSync.davConfig(this)
        val panel =
            LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(18), dp(10), dp(18), dp(6))
            }
        fun field(hint: String, value: String, password: Boolean = false): EditText =
            EditText(this).apply {
                this.hint = hint
                setText(value)
                textSize = UiType.snap(15f)
                setTextColor(TvStyle.text)
                setHintTextColor(TvStyle.muted)
                setSingleLine(true)
                setPadding(dp(12), dp(10), dp(12), dp(10))
                background = TvVisual.row(this@MainActivity, false)
                inputType =
                    if (password) android.text.InputType.TYPE_CLASS_TEXT or
                        android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
                    else android.text.InputType.TYPE_CLASS_TEXT or
                        android.text.InputType.TYPE_TEXT_VARIATION_URI
                panel.addView(this, lp(-1, -2).apply { bottomMargin = dp(8) })
            }
        panel.addView(text("WebDAV 目录地址（坚果云示例：https://dav.jianguoyun.com/dav/）", 12.5f, muted))
        val url = field("https://dav.jianguoyun.com/dav/", config.url)
        panel.addView(text("账号", 12.5f, muted))
        val account = field("WebDAV 账号", config.account)
        panel.addView(text("密码", 12.5f, muted))
        val password = field("WebDAV 密码", config.password, password = true)
        panel.addView(text("线路文件路径（相对上面的目录，默认 routes.json）", 12.5f, muted))
        val path = field("routes.json", config.path)
        panel.addView(text(
            "这个文件只放 {\"routes\":[...]} 线路配置，和备份文件分开。填好后会立即尝试读取，成功后作为 GitHub 之后的备用源。",
            12.5f,
            muted,
        ))
        val dialog =
            AlertDialog.Builder(this)
                .setTitle("WebDAV 线路源")
                .setView(ScrollView(this).apply { addView(panel) })
                .setNegativeButton("取消", null)
                .setNeutralButton("清除", null)
                .setPositiveButton("保存并测试", null)
                .create()
        dialog.setOnShowListener {
            dialog.window?.setLayout(if (isTouchUi()) -1 else dp(620), -2)
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                UpstreamRouteSync.saveDav(this, UpstreamRouteSync.DavConfig())
                onSaved()
                dialog.dismiss()
                Toast.makeText(this, "已清除 WebDAV 线路源", Toast.LENGTH_SHORT).show()
            }
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val next =
                    UpstreamRouteSync.DavConfig(
                        url.text.toString().trim(),
                        account.text.toString(),
                        password.text.toString(),
                        path.text.toString().trim().ifBlank { "routes.json" },
                    )
                if (next.url.isBlank() || !next.url.startsWith("http://") && !next.url.startsWith("https://")) {
                    url.error = "请填写 http:// 或 https:// 开头的地址"
                    return@setOnClickListener
                }
                UpstreamRouteSync.saveDav(this, next)
                onSaved()
                dialog.dismiss()
                io.execute {
                    val result = UpstreamRouteSync.testDav(this@MainActivity, next)
                    main.post {
                        Toast.makeText(this@MainActivity, result, Toast.LENGTH_LONG).show()
                        onSaved()
                    }
                }
            }
        }
        dialog.show()
    }

    private fun migrateName(): String = android.os.Build.MODEL?.takeIf { it.isNotBlank() } ?: "旧手机"

    /** 旧手机：生成 6 位配对码并广播，等新手机在同一局域网拉取。 */
    private fun showMigrateSend(anchor: View?) {
        val address = NetworkCompat.lanAddress(NetworkCompat.manager(this))
        if (address == null) {
            Toast.makeText(this, "请让两台手机连到同一个 Wi-Fi", Toast.LENGTH_SHORT).show()
            return
        }
        val backup =
            runCatching { LibraryBackup.encode(library.snapshot()) }.getOrNull().orEmpty()
        if (backup.isBlank()) {
            Toast.makeText(this, "本机没有可迁移的记录", Toast.LENGTH_SHORT).show()
            return
        }
        val code = (100_000..999_999).random().toString()
        val panel =
            LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(20), dp(12), dp(20), dp(8))
            }
        panel.addView(text("配对码", 13f, TvStyle.muted))
        panel.addView(
            text(code, 36f, accent).apply {
                typeface = TvType.strong
                letterSpacing = 0.18f
                setPadding(0, dp(4), 0, dp(12))
            },
        )
        panel.addView(
            text(
                "1. 新手机打开 设置 → 数据与更新 → 换机迁移 · 我是新手机\n" +
                    "2. 输入这 6 位码\n" +
                    "3. 追剧进度、观看记录、收藏、稍后看、搜索和播放设置直接经局域网过去，不经过任何服务器",
                13.5f,
                TvStyle.muted,
            ).apply { setPadding(0, 0, 0, dp(10)) },
        )
        val status = text("等待新手机连接…（同一 Wi-Fi，5 分钟内有效）", 13.5f, TvStyle.muted)
        panel.addView(status)
        val dialog =
            AlertDialog.Builder(this)
                .setTitle("换机迁移 · 我是旧手机")
                .setView(ScrollView(this).apply { addView(panel) })
                .setNegativeButton("关闭", null)
                .create()
        var server: MigrateServer? = null
        dialog.setOnShowListener {
            dialog.window?.setLayout(if (isTouchUi()) -1 else dp(620), -2)
            if (server != null) return@setOnShowListener
            server =
                runCatching {
                    MigrateServer(
                        address,
                        migrateName(),
                        code,
                        backup,
                        onPulled = {
                            main.post {
                                status.text = "已发送，请在新手机上确认合并"
                                status.setTextColor(android.graphics.Color.rgb(34, 197, 94))
                            }
                        },
                        onExpired = {
                            main.post {
                                if (dialog.isShowing) status.text = "配对码已过期，请关闭后重新生成"
                            }
                        },
                    )
                }.getOrNull()
            if (server == null) status.text = "无法开启迁移服务，请检查网络后重试"
        }
        dialog.setOnDismissListener {
            server?.close()
            server = null
        }
        dialog.show()
    }

    /** 新手机：输入配对码 → 自动发现旧手机 → 拉取并按需合并。 */
    private fun showMigrateReceive(anchor: View?, onChanged: () -> Unit) {
        val panel =
            LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(20), dp(12), dp(20), dp(8))
            }
        val codeField =
            EditText(this).apply {
                hint = "6 位配对码"
                textSize = UiType.snap(20f)
                setTextColor(TvStyle.text)
                setHintTextColor(TvStyle.muted)
                setSingleLine(true)
                inputType = android.text.InputType.TYPE_CLASS_NUMBER
                filters = arrayOf(android.text.InputFilter.LengthFilter(6))
                setPadding(dp(12), dp(10), dp(12), dp(10))
                background = TvVisual.row(this@MainActivity, false)
                panel.addView(this, lp(-1, -2).apply { bottomMargin = dp(10) })
            }
        val status = text("在旧手机上打开「换机迁移 · 我是旧手机」，把上面的 6 位码填在这里。", 13.5f, TvStyle.muted)
        panel.addView(status)
        val dialog =
            AlertDialog.Builder(this)
                .setTitle("换机迁移 · 我是新手机")
                .setView(ScrollView(this).apply { addView(panel) })
                .setNegativeButton("取消", null)
                .setPositiveButton("搜索旧手机", null)
                .create()
        dialog.setOnShowListener {
            dialog.window?.setLayout(if (isTouchUi()) -1 else dp(620), -2)
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener { button ->
                val code = codeField.text.toString().trim()
                if (!MigrateClient.isValidCode(code)) {
                    codeField.error = "请输入旧手机上的 6 位配对码"
                    return@setOnClickListener
                }
                button.isEnabled = false
                status.text = "正在搜索同一 Wi-Fi 下的旧手机…"
                status.setTextColor(TvStyle.muted)
                io.execute {
                    val peers = runCatching { MigrateClient.discover() }.getOrNull().orEmpty()
                    if (peers.isEmpty()) {
                        main.post {
                            button.isEnabled = true
                            status.text = "没找到旧手机：确认它已打开「我是旧手机」页面，且两台手机连同一个 Wi-Fi"
                        }
                        return@execute
                    }
                    var result: Pair<BackupData?, String> = null to "连接失败"
                    for (peer in peers) {
                        result = MigrateClient.pull(peer, code)
                        if (result.first != null) break
                    }
                    main.post {
                        button.isEnabled = true
                        val data = result.first
                        if (data == null) {
                            status.text = result.second
                            return@post
                        }
                        dialog.dismiss()
                        tvTools.confirm(
                            "收到旧手机记录",
                            "共 ${data.favorites.size} 部收藏、${data.history.size} 条观看记录、${data.later.size} 部稍后看、${data.searches.size} 条搜索。\n\n" +
                                "继续会把它们合并进本机：收藏合并、观看位置取较新的那条，播放设置一并恢复；不会删除已下载的视频。",
                            anchor,
                        ) {
                            library.restore(data, true)
                            Toast.makeText(this, "换机迁移完成", Toast.LENGTH_SHORT).show()
                            onChanged()
                        }
                    }
                }
            }
        }
        dialog.show()
    }

    private fun showWebDavConfig(anchor: View?, onSaved: () -> Unit) {
        val config = webDav.config()
        val panel =
            LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(18), dp(10), dp(18), dp(6))
            }
        fun field(hint: String, value: String, password: Boolean = false): EditText =
            EditText(this).apply {
                this.hint = hint
                setText(value)
                textSize = UiType.snap(15f)
                setTextColor(TvStyle.text)
                setHintTextColor(TvStyle.muted)
                setSingleLine(true)
                setPadding(dp(12), dp(10), dp(12), dp(10))
                background = TvVisual.row(this@MainActivity, false)
                inputType =
                    if (password) android.text.InputType.TYPE_CLASS_TEXT or
                        android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
                    else android.text.InputType.TYPE_CLASS_TEXT
                panel.addView(this, lp(-1, -2).apply { bottomMargin = dp(8) })
            }
        panel.addView(text("目录地址（WebDAV 根目录，或直接填 .json 文件地址）", 12.5f, muted))
        val url = field("https://dav.example.com/remote.php/dav/files/name/", config.url)
        panel.addView(text("账号", 12.5f, muted))
        val account = field("WebDAV 账号", config.account)
        panel.addView(text("密码", 12.5f, muted))
        val password = field("WebDAV 密码", config.password, password = true)
        panel.addView(text("同步空间（多台设备填同一个值）", 12.5f, muted))
        val folder = field("default", config.folder)
        panel.addView(text("自动同步周期（分钟，1～1440）", 12.5f, muted))
        val interval =
            field("15", config.intervalMinutes.toString()).apply {
                inputType = android.text.InputType.TYPE_CLASS_NUMBER
            }
        val enabled =
            CheckBox(this).apply {
                text = "启动时按周期自动同步"
                isChecked = config.enabled
                setTextColor(TvStyle.text)
                buttonTintList =
                    android.content.res.ColorStateList(
                        arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                        intArrayOf(accent, TvStyle.outline),
                    )
            }
        panel.addView(enabled, lp(-1, -2).apply { topMargin = dp(4) })
        val dialog =
            AlertDialog.Builder(this)
                .setTitle("WebDAV 同步")
                .setView(ScrollView(this).apply { addView(panel) })
                .setNegativeButton("取消", null)
                .setPositiveButton("保存并测试", null)
                .create()
        dialog.setOnShowListener {
            dialog.window?.setLayout(if (isTouchUi()) -1 else dp(620), -2)
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val next =
                    WebDavSync.Config(
                        url.text.toString().trim(),
                        account.text.toString(),
                        password.text.toString(),
                        folder.text.toString().trim().ifBlank { "default" },
                        enabled.isChecked,
                        interval.text.toString().toIntOrNull() ?: 15,
                    )
                if (next.url.isBlank() || !next.url.startsWith("http://") && !next.url.startsWith("https://")) {
                    url.error = "请填写 http:// 或 https:// 开头的地址"
                    return@setOnClickListener
                }
                webDav.save(next)
                onSaved()
                dialog.dismiss()
                io.execute {
                    val result = runCatching { webDav.test(next) }.getOrElse { it.message ?: "连接失败" }
                    main.post {
                        webDav.mark(result)
                        tvTools.info("WebDAV 连接测试", result, anchor)
                        onSaved()
                    }
                }
            }
        }
        dialog.show()
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).requestFocus()
    }

    private fun webDavTest(anchor: View?, onChanged: () -> Unit) {
        val config = webDav.config()
        if (config.url.isBlank()) {
            tvTools.info("WebDAV 测试", "请先填写 WebDAV 目录地址。", anchor)
            return
        }
        io.execute {
            val result = runCatching { webDav.test(config) }.getOrElse { it.message ?: "连接失败" }
            main.post {
                webDav.mark(result)
                onChanged()
                tvTools.info("WebDAV 连接测试", result, anchor)
            }
        }
    }

    private fun webDavSync(
        anchor: View?,
        restoreOnly: Boolean,
        onChanged: () -> Unit,
        quiet: Boolean = false,
    ) {
        val config = webDav.config()
        if (config.url.isBlank()) {
            if (!quiet) tvTools.info("WebDAV 同步", "请先填写 WebDAV 目录地址。", anchor)
            return
        }
        val local = library.snapshot()
        io.execute {
            try {
                val remote = webDav.download(config)
                if (restoreOnly && remote == null) throw java.io.IOException("云端还没有备份文件")
                val data =
                    if (restoreOnly) remote!!
                    else {
                        val merged = remote?.let { LibraryBackup.merge(local, it, true) } ?: local
                        webDav.upload(config, merged)
                        merged
                    }
                webDav.mark(if (restoreOnly) "已恢复云端备份" else "双向同步完成")
                main.post {
                    library.restore(data, restoreSettings = true)
                    onChanged()
                    if (quiet) {
                        Toast.makeText(this, "WebDAV 已自动同步", Toast.LENGTH_SHORT).show()
                    } else {
                        tvTools.info(
                            "WebDAV 同步",
                            if (restoreOnly) "已用云端备份恢复本机记录。" else "本机与云端已双向合并。",
                            anchor,
                        )
                    }
                }
            } catch (error: Exception) {
                val reason = error.message ?: "同步失败"
                webDav.mark("失败：$reason")
                main.post {
                    onChanged()
                    if (quiet) Toast.makeText(this, "WebDAV 自动同步失败：$reason", Toast.LENGTH_LONG).show()
                    else tvTools.info("WebDAV 同步", "同步失败：$reason", anchor)
                }
            }
        }
    }

    private fun maybeAutoSync() {
        val config = webDav.config()
        if (!config.enabled || config.url.isBlank()) return
        val now = System.currentTimeMillis()
        if (now - lastAutoSyncAt < config.intervalMinutes * 60_000L) return
        lastAutoSyncAt = now
        webDavSync(null, restoreOnly = false, onChanged = { if (tab == 4) showCatalog(load = true) }, quiet = true)
    }

    /** 手机设置首页：参考版的「分组卡片 + 彩色圆图标 + 标题/副标题/箭头」。 */
    private fun phoneSettingsRoot(parent: LinearLayout) {
        val header = row().apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(8))
        }
        header.addView(
            TvTextView(this).apply {
                text = "‹"
                textSize = UiType.snap(22f)
                setTextColor(TvStyle.text)
                gravity = Gravity.CENTER
                background = TvStyle.glass(this@MainActivity, radius = 20)
                isClickable = true
                contentDescription = "返回"
                setOnClickListener { switchTab(0) }
            },
            lp(dp(40), dp(40)).apply { rightMargin = dp(12) },
        )
        header.addView(
            text("设置", 22f).apply { typeface = TvType.strong },
            lp(0, -2).apply { weight = 1f },
        )
        header.addView(
            TvTextView(this).apply {
                text = "⋯"
                textSize = UiType.snap(21f)
                setTextColor(TvStyle.text)
                gravity = Gravity.CENTER
                background = TvStyle.glass(this@MainActivity, radius = 20)
                isClickable = true
                contentDescription = "更多"
                setOnClickListener {
                    tvTools.info(
                        "设置",
                        "所有设置立即生效，并随本机备份一起保存。\n当前版本：${BuildConfig.VERSION_NAME}",
                        this,
                    )
                }
            },
            lp(dp(40), dp(40)),
        )
        parent.addView(header, lp(-1, -2))

        val scroll = ScrollView(this).apply { isVerticalScrollBarEnabled = false; isFillViewport = false }
        val list = column().apply { setPadding(dp(16), dp(6), dp(16), dp(220)) }
        scroll.addView(list, lp(-1, -2))
        parent.addView(scroll, lp(-1, 0).apply { weight = 1f })

        fun openSection(index: Int) {
            phoneSettingsDetail = index
            settingsPositions[index] = 0
            showCatalog()
        }

        fun sectionLabel(label: String) {
            list.addView(
                text(label, 11.5f, muted).apply {
                    letterSpacing = .04f
                    setPadding(dp(6), dp(16), dp(6), dp(7))
                },
            )
        }

        fun group(rows: List<Pair<String, () -> Unit>>) {
            val card = column().apply {
                background = TvStyle.glass(this@MainActivity, radius = 16)
            }
            rows.forEachIndexed { index, (label, action) ->
                val parts = label.split("｜", limit = 2)
                val title = parts[0]
                val subtitle = parts.getOrElse(1) { "" }
                val tint =
                    when {
                        title.contains("设备") || title.contains("互联") -> Color.rgb(139, 92, 246)
                        title.contains("WebDAV") || title.contains("同步") -> Color.rgb(59, 130, 246)
                        title.contains("站源") -> Color.rgb(107, 114, 128)
                        title.contains("红果") -> Color.rgb(249, 115, 22)
                        title.contains("网络") -> Color.rgb(245, 158, 11)
                        title.contains("播放") -> Color.rgb(239, 68, 68)
                        title.contains("下载") -> Color.rgb(34, 197, 94)
                        title.contains("界面") || title.contains("外观") -> Color.rgb(59, 130, 246)
                        title.contains("统计") -> Color.rgb(168, 85, 247)
                        title.contains("数据") -> Color.rgb(59, 130, 246)
                        title.contains("更新") -> Color.rgb(244, 63, 94)
                        else -> Color.rgb(113, 113, 122)
                    }
                val glyph =
                    when {
                        title.contains("设备") -> "⌁"
                        title.contains("WebDAV") -> "☁"
                        title.contains("同步") -> "⇅"
                        title.contains("站源") -> "▤"
                        title.contains("红果") -> "●"
                        title.contains("网络") -> "◎"
                        title.contains("播放") -> "▶"
                        title.contains("下载") -> "↓"
                        title.contains("界面") || title.contains("外观") -> "▧"
                        title.contains("统计") -> "◔"
                        title.contains("数据") -> "⇄"
                        title.contains("更新") -> "↻"
                        else -> "ⓘ"
                    }
                val row = row().apply {
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(14), dp(12), dp(12), dp(12))
                    minimumHeight = dp(72)
                    isClickable = true
                    contentDescription = title
                    setOnClickListener { action() }
                }
                row.addView(
                    TvTextView(this).apply {
                        text = glyph
                        textSize = UiType.snap(17f)
                        setTextColor(Color.WHITE)
                        gravity = Gravity.CENTER
                        background = TvStyle.shape(this@MainActivity, tint, radius = 17)
                    },
                    lp(dp(36), dp(36)).apply { rightMargin = dp(12) },
                )
                val textColumn = column().apply { gravity = Gravity.CENTER_VERTICAL }
                textColumn.addView(
                    text(title, 15.5f).apply { typeface = TvType.strong },
                )
                if (subtitle.isNotBlank()) {
                    textColumn.addView(
                        text(subtitle, 11.5f, muted).apply {
                            maxLines = 2
                            ellipsize = TextUtils.TruncateAt.END
                            setPadding(0, dp(3), 0, 0)
                        },
                    )
                }
                row.addView(textColumn, lp(0, -2).apply { weight = 1f })
                row.addView(text("›", 18f, muted), lp(-2, -2))
                card.addView(row, lp(-1, -2))
                if (index != rows.lastIndex) {
                    card.addView(
                        View(this).apply { setBackgroundColor(TvStyle.outline) },
                        lp(-1, dp(1)).apply { leftMargin = dp(62) },
                    )
                }
            }
            list.addView(card, lp(-1, -2))
        }

        sectionLabel("设备与同步")
        group(
            listOf(
                "设备互联｜局域网自动同步追剧与推送播放" to { deviceConsole.show(0) },
                "WebDAV 同步｜用网盘同步，不在同一局域网也能用" to { showWebDavConfig(parent, {}) },
                "追剧同步｜查看本机与电视的同步状态" to { deviceConsole.show(1) },
            ),
        )
        sectionLabel("内容与站源")
        group(
            listOf(
                "内容与站源｜站源更新、连接检测、协议同步与设备身份" to { openSection(4) },
                "红果账号｜扫码登录后看官方历史、收藏与预约" to { cloudAccount.show() },
            ),
        )
        sectionLabel("界面与播放")
        group(
            listOf(
                "播放设置｜清晰度、倍速、弹幕、画面与解码" to { openSection(0) },
                "外观设置｜界面模式、UI 大小与排列" to { openSection(2) },
                "下载设置｜下载设置、任务管理与本地空间" to { openSection(1) },
                "观看统计｜今天、近 7 天看了多久与常看的剧" to { showPhoneViewingStats() },
            ),
        )
        sectionLabel("数据与更新")
        group(
            listOf(
                "数据与同步｜备份恢复、手机遥控、WebDAV 与账号" to { openSection(3) },
                "关于与高级｜版本、软件更新、开源许可与免责声明" to { openSection(5) },
            ),
        )
    }

    /** 设置二级页标题：返回后仍在设置首页，不会掉回发现页。 */
    private fun phoneSettingsDetailHeader(parent: LinearLayout, section: Int) {
        val categories =
            listOf("播放设置", "下载设置", "外观设置", "数据与同步", "内容与站源", "关于与高级")
        val header = row().apply {
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(
            TvTextView(this).apply {
                text = "‹"
                textSize = UiType.snap(22f)
                setTextColor(TvStyle.text)
                gravity = Gravity.CENTER
                background = TvStyle.glass(this@MainActivity, radius = 20)
                isClickable = true
                contentDescription = "返回设置"
                setOnClickListener {
                    phoneSettingsDetail = null
                    showCatalog()
                }
            },
            lp(dp(40), dp(40)).apply { rightMargin = dp(12) },
        )
        header.addView(
            text(categories.getOrElse(section) { "设置" }, 21f).apply { typeface = TvType.strong },
            lp(0, -2).apply { weight = 1f },
        )
        header.addView(
            TvTextView(this).apply {
                text = "⋯"
                textSize = UiType.snap(21f)
                setTextColor(TvStyle.text)
                gravity = Gravity.CENTER
                background = TvStyle.glass(this@MainActivity, radius = 20)
                isClickable = true
                contentDescription = "设置说明"
                setOnClickListener {
                    tvTools.info(
                        "设置说明",
                        "这里的修改立即生效。返回上一级可继续调整其他项目。",
                        this,
                    )
                }
            },
            lp(dp(40), dp(40)),
        )
        parent.addView(header, lp(-1, -2).apply { bottomMargin = dp(6) })
    }

    private fun settings(parent: LinearLayout, phoneSection: Int? = null) {
        val phone = phoneUi()
        if (phone && phoneSection == null) {
            phoneSettingsRoot(parent)
            return
        }
        if (!phone) parent.addView(Space(this), lp(1, dp(20)))
        val layout = if (phone) column() else row().apply { gravity = Gravity.TOP }
        parent.addView(layout, lp(-1, 0).apply { weight = 1f })
        val sidebar = column()
        // 分类多到 6 个，1080p 电视一屏放不下；放进 ScrollView，遥控上下移动时自动滚动，
        // 「内容与站源」「关于与高级」才不会掉到屏幕外点不到。
        val sidebarHost = ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            isFillViewport = false
            clipToPadding = false
            addView(sidebar, android.widget.FrameLayout.LayoutParams(-1, -2))
        }
        if (phone) {
            sidebar.setPadding(dp(16), dp(8), dp(16), dp(4))
            layout.addView(sidebarHost, lp(-1, -2))
            phoneSettingsDetailHeader(sidebar, phoneSection ?: 0)
        } else {
            layout.addView(sidebarHost, lp(dp(170), -1).apply { rightMargin = dp(22) })
        }
        val scroll = ScrollView(this).apply { isVerticalScrollBarEnabled = false; isFillViewport = false }
        val content = column().apply {
            setPadding(dp(if (phone) 16 else 20), dp(if (phone) 6 else 14), dp(if (phone) 16 else 20), dp(if (phone) 112 else 14))
            if (!phone) background = TvVisual.panel(this@MainActivity)
        }
        scroll.addView(content, android.widget.FrameLayout.LayoutParams(-1, -2))
        // 竖排时权重作用在高度上，不能再把宽度写成 0。
        layout.addView(scroll, if (phone) lp(-1, 0).apply { weight = 1f } else lp(0, -1).apply { weight = 1f })
        val categories =
            listOf("播放设置", "下载设置", "外观设置", "数据与同步", "内容与站源", "关于与高级")
        val entries = mutableListOf<View>()
        fun setting(label: String, action: () -> Unit): TextView {
            val view = SettingsValueView(this).apply {
                text = label
                textSize = UiType.LABEL
                minimumHeight = dp(UiSize.ROW)
                focusStyle(this)
                setPadding(dp(20), dp(8), dp(18), dp(8))
                background = TvVisual.row(this@MainActivity, false)
                setOnFocusChangeListener { _, focused ->
                    background = TvVisual.row(this@MainActivity, focused)
                    invalidate()
                }
                setOnClickListener { action() }
            }
            content.addView(view, lp(-1, -2).apply { bottomMargin = dp(4) })
            entries += view
            return view
        }
        fun toggle(label: String, checked: Boolean, change: (Boolean) -> Unit) {
            val view = row().apply {
                focusStyle(this)
                setPadding(dp(20), dp(12), dp(16), dp(12))
                minimumHeight = dp(UiSize.ROW)
                background = TvVisual.row(this@MainActivity, false)
                setOnFocusChangeListener { _, focused -> background = TvVisual.row(this@MainActivity, focused) }
            }
            view.addView(text(label, UiType.LABEL), lp(0, -2).apply { weight = 1f })
            val control = SettingsSwitch(this).apply {
                isChecked = checked
                isClickable = false
                isFocusable = false
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                if (android.os.Build.VERSION.SDK_INT >= 23) thumbTintList = android.content.res.ColorStateList.valueOf(white)
                if (android.os.Build.VERSION.SDK_INT >= 23) trackTintList = android.content.res.ColorStateList(arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()), intArrayOf(accent, TvStyle.outline))
            }
            view.addView(control)
            view.setOnFocusChangeListener { _, focused ->
                view.background = TvVisual.row(this@MainActivity, focused)
                (view.getChildAt(0) as? TextView)?.setTextColor(TvVisual.primary)
                control.rowFocused = focused
            }
            fun describe() { view.contentDescription = "$label，${if (control.isChecked) "开启" else "关闭"}，按确定切换" }
            describe()
            view.setOnClickListener { control.isChecked = !control.isChecked; change(control.isChecked); describe() }
            content.addView(view, lp(-1, -2).apply { bottomMargin = dp(8) })
            entries += view
        }
        fun section(label: String) {
            content.addView(
                text(label, UiType.CAPTION, muted).apply {
                    letterSpacing = .04f
                    setPadding(dp(4), dp(18), dp(4), dp(6))
                },
            )
        }
        lateinit var render: (Int) -> Unit
        val buttons =
            if (phone) emptyList()
            else categories.mapIndexed { index, title ->
                button(title, onClick = {
                    if (settingsGroup != index) render(index)
                    settingsRows.getOrNull(settingsPositions[index].coerceAtMost(settingsRows.lastIndex))?.requestFocus()
                }).apply {
                    tag = "settings-category-$index"
                    minHeight = dp(56)
                    gravity = Gravity.CENTER
                    textSize = UiType.LABEL
                    setPadding(dp(22), dp(10), dp(12), dp(10))
                    sidebar.addView(this, lp(-1, -2).apply { bottomMargin = dp(8) })
                    setOnFocusChangeListener { _, focused ->
                        if (focused) render(index)
                        background = TvVisual.row(this@MainActivity, focused, settingsGroup == index, category = true)
                        setTextColor(if (focused || settingsGroup == index) TvVisual.focusedValue else muted)
                    }
                }
            }
        settingsSidebar = buttons
        paintPhoneSettingsChips()
        render = { index ->
            settingsGroup = index
            entries.clear()
            settingsAccountStatus = null
            content.removeAllViews()
            scroll.scrollTo(0, 0)
            val heading = categories[index]
            if (!phone) {
                content.addView(text(heading, 20f).apply { typeface = TvType.strong })
                content.addView(View(this).apply { setBackgroundColor(TvStyle.outline) }, lp(-1, dp(1)).apply { topMargin = dp(12); bottomMargin = dp(10) })
            }
            when (index) {
                0 -> {
                    section("播放设置")
                    lateinit var qualityButton: TextView
                    qualityButton = setting("默认清晰度  ·  ${library.maxQuality}P") { showQualityPicker(qualityButton, false) }
                    lateinit var speed: TextView
                    speed = setting("默认倍速  ·  ${PlaybackSpeed.label(library.playbackSpeed)}") { showSpeedPicker(speed, false) }
                    lateinit var danmaku: TextView
                    danmaku = setting("弹幕设置") { social.settings(danmaku) }
                    lateinit var frame: TextView
                    frame = setting("画面模式  ·  ${library.frameMode.label}") { showFramePicker(frame, false) }
                    lateinit var decoder: TextView
                    decoder = setting("解码方式  ·  ${library.videoDecoderMode.label}") { showVideoDecoderPicker(decoder, false) }
                    setting("播放内核  ·  MPV 自检（双架构）") {
                        startActivity(
                            android.content.Intent(this@MainActivity, com.hongguotv.nativeapp.mpv.MpvPlayerActivity::class.java)
                                .putExtra(com.hongguotv.nativeapp.mpv.MpvPlayerActivity.EXTRA_TITLE, "MPV 内核自检")
                                .putExtra(com.hongguotv.nativeapp.mpv.MpvPlayerActivity.EXTRA_PHONE, phoneUi()),
                        )
                    }
                    section("界面信息")
                    toggle("常驻播放进度", library.alwaysShowProgress) { library.alwaysShowProgress = it }
                    toggle("分辨率显示", library.showResolution) {
                        library.showResolution = it
                        paintResolutionBadge()
                    }
                    section("播放显示")
                    content.addView(
                        text(
                            "全屏播放时控制条收起后，仍然留在画面左上角的信息。控制条一唤出，这几项照常显示。",
                            13f,
                            muted,
                        ).apply { setPadding(0, 0, 0, dp(6)) },
                    )
                    toggle("剧名", library.showPlayerTitle) {
                        library.showPlayerTitle = it
                        updatePlaybackInfo()
                    }
                    toggle("集数", library.showPlayerEpisode) {
                        library.showPlayerEpisode = it
                        updatePlaybackInfo()
                    }
                    toggle("网速", library.showPlayerSpeed) {
                        library.showPlayerSpeed = it
                        updatePlaybackInfo()
                    }
                    toggle("时间", library.showPlayerClock) {
                        library.showPlayerClock = it
                        updateClock()
                        updatePlaybackInfo()
                    }
                    val hideOptions = listOf(3, 4, 5, 6, 8, 10, 12, 15)
                    lateinit var autoHide: TextView
                    autoHide = setting("播放界面自动消失  ·  ${library.playerAutoHideSeconds} 秒") {
                        tvTools.choose(
                            "控制条自动消失",
                            hideOptions.map { "$it 秒" },
                            autoHide,
                            { choice ->
                                library.playerAutoHideSeconds = hideOptions[choice]
                                autoHide.text = "播放界面自动消失  ·  ${hideOptions[choice]} 秒"
                            },
                            selected = hideOptions.indexOf(library.playerAutoHideSeconds)
                                .coerceAtLeast(0),
                        )
                    }
                    section("遥控与按键")
                    val menuActions = listOf("弹出剧集面板", "开关弹幕", "不响应")
                    lateinit var menuKey: TextView
                    menuKey = setting("菜单键动作  ·  ${menuActions[library.menuKeyAction]}") {
                        tvTools.choose(
                            "菜单键动作",
                            menuActions,
                            menuKey,
                            { choice ->
                                library.menuKeyAction = choice
                                menuKey.text = "菜单键动作  ·  ${menuActions[choice]}"
                            },
                            selected = library.menuKeyAction,
                        )
                    }
                    toggle("长按返回键直接退出（仅电视首页，默认关）", library.longBackExit) {
                        library.longBackExit = it
                    }
                    section("播放与性能")
                    toggle("下一集预加载", library.preloadNext) { library.preloadNext = it }
                    toggle("无缝连播（自动换集不弹控制条）", library.seamlessPlayback) {
                        library.seamlessPlayback = it
                    }
                    toggle("无操作自动收起控制条（${library.playerAutoHideSeconds} 秒）", library.autoHideControls) {
                        library.autoHideControls = it
                    }
                    lateinit var episodePage: TextView
                    episodePage = setting("选集每页  ·  ${EpisodePages.size(this)} 集") {
                        val sizes = EpisodePages.options
                        tvTools.choose(
                            "选集每页",
                            sizes.map { "$it 集" },
                            episodePage,
                            { choice ->
                                EpisodePages.save(this, sizes[choice])
                                episodePage.text = "选集每页  ·  ${sizes[choice]} 集"
                                Toast.makeText(this, "下次打开选集生效", Toast.LENGTH_SHORT).show()
                            },
                            selected = sizes.indexOf(EpisodePages.size(this)),
                        )
                    }
                    toggle("始终竖屏播放（手机模式默认）", library.alwaysPortrait) { library.alwaysPortrait = it }
                    if (!phone) toggle("电视默认进入全屏播放（长按看详情）", library.defaultFullscreen) {
                        library.defaultFullscreen = it
                    }
                }
                1 -> {
                    section("下载概览")
                    val downloads = OfflineDownloads.groups()
                    val doneCount = downloads.sumOf { it.completed }
                    val totalCount = downloads.sumOf { it.tasks.size }
                    content.addView(
                        text(
                            "已下载 $doneCount 集 · 共 $totalCount 个任务 · ${OfflineDownloads.formatBytes(OfflineDownloads.totalBytes())}",
                            15f,
                            accent,
                        ).apply { setPadding(0, 0, 0, dp(6)) },
                    )
                    content.addView(
                        text(
                            "视频保存在 App 私有目录，不会出现在系统相册；卸载 App 会一起清除。下载中的集完成后才能离线播放。",
                            13f,
                            muted,
                        ).apply { setPadding(0, 0, 0, dp(14)) },
                    )
                    setting("下载合集 · 查看、播放、批量删除") {
                        startActivity(
                            Intent(this@MainActivity, DownloadManagerActivity::class.java)
                                .putExtra(DownloadManagerActivity.EXTRA_TV_MODE, !phoneUi()),
                        )
                    }
                    setting(
                        "下载设置 · ${OfflineDownloads.qualityLabel(OfflineDownloads.settingsQuality())} · ${OfflineDownloads.settingsConcurrency()} 并发",
                    ) {
                        startActivity(
                            Intent(this@MainActivity, DownloadSettingsActivity::class.java)
                                .putExtra(DownloadManagerActivity.EXTRA_TV_MODE, !phoneUi()),
                        )
                    }
                    setting("继续全部未完成任务") {
                        OfflineDownloads.resumeAll()
                        Toast.makeText(this, "已恢复未完成任务", Toast.LENGTH_SHORT).show()
                    }
                    if (doneCount > 0) {
                        setting("清理全部已下载视频") {
                            tvTools.confirm(
                                "清理全部下载",
                                "会删除 $doneCount 集已下载视频和全部下载记录，无法恢复。",
                                content,
                            ) {
                                downloads.flatMap { it.tasks }.forEach { OfflineDownloads.remove(it.id) }
                                Toast.makeText(this, "已清理全部下载", Toast.LENGTH_SHORT).show()
                                render(1)
                            }
                        }
                    }
                }
                2 -> {
                    section("外观与布局")
                    lateinit var display: TextView
                    display = setting("界面模式  ·  ${DisplayModeSupport.modeLabel(this, library.displayMode)}") {
                        tvTools.choose("界面模式", DisplayMode.entries.map { it.label }, display, { choice ->
                            library.displayMode = DisplayMode.entries[choice]
                            display.text = "界面模式  ·  ${library.displayMode.label}"
                            catalogShell = null
                            recreate()
                        }, selected = library.displayMode.ordinal)
                    }
                    section("界面缩放与排列")
                    lateinit var uiSize: TextView
                    uiSize = setting("UI 大小  ·  ${UiScale.sizeLabel(this)}") {
                        tvTools.choose(
                            "UI 大小", UiScale.sizes, uiSize,
                            { choice ->
                                UiScale.setValue(this, UiScale.sizes[choice].toFloat())
                                recreate()
                            },
                            selected = UiScale.sizes.indexOf(UiScale.sizeLabel(this)).coerceAtLeast(0),
                            extra = "数值越大，文字越大；电视/平板布局不跟随。",
                        )
                    }
                    lateinit var phoneColumns: TextView
                    phoneColumns = setting("手机竖屏每行  ·  ${UiScale.phoneColumnLabel(this)}") {
                        tvTools.choose(
                            "手机竖屏每行几张", UiScale.phoneColumnOptions, phoneColumns,
                            { choice ->
                                UiScale.setPhoneColumns(this, choice + 2)
                                phoneColumns.text = "手机竖屏每行  ·  ${UiScale.phoneColumnLabel(this)}"
                                // 设置页不会自己重建网格，立刻回目录页让新列数生效。
                                catalogShell = null
                                showCatalog()
                            },
                            selected = UiScale.phoneColumns(this) - 2,
                        )
                    }
                    lateinit var tvColumns: TextView
                    tvColumns = setting("TV 横屏每行  ·  ${UiScale.tvColumnLabel(this)}") {
                        val values = listOf(4, 5, 6, 8)
                        tvTools.choose(
                            "TV 横屏每行几张", UiScale.tvColumnOptions, tvColumns,
                            { choice ->
                                UiScale.setTvColumns(this, values[choice])
                                tvColumns.text = "TV 横屏每行  ·  ${UiScale.tvColumnLabel(this)}"
                            },
                            selected = values.indexOf(UiScale.tvColumns(this)).coerceAtLeast(0),
                        )
                    }
                    section("启动与播放界面")
                    val labels = listOf("首页", "找剧", "排行榜", "收藏", "观看历史", "账户预约", "设置", "搜索", "刷一刷")
                    lateinit var startup: TextView
                    startup = setting("启动页面  ·  ${labels[library.startupPage]}") {
                        tvTools.choose("启动页面", labels, startup, { choice ->
                            library.startupPage = choice
                            startup.text = "启动页面  ·  ${labels[choice]}"
                        }, selected = library.startupPage)
                    }
                    toggle("随心看自动播放", library.homeAutoplay) { library.homeAutoplay = it }
                    val clocks = listOf("关闭", "操作时显示", "始终显示")
                    lateinit var clock: TextView
                    clock = setting("播放时钟  ·  ${clocks[library.clockMode]}") {
                        tvTools.choose("播放时钟", clocks, clock, { choice ->
                            library.clockMode = choice
                            clock.text = "播放时钟  ·  ${clocks[choice]}"
                        }, selected = library.clockMode)
                    }
                }
                3 -> {
                    content.addView(text(accountSettingsLabel(), 15f, muted).apply {
                        settingsAccountStatus = this
                        setPadding(0, 0, 0, dp(14))
                    })
                    setting("登录与账户管理") { cloudAccount.show() }
                    setting("手机控制台 · 遥控与账户") { phoneConsole.show(null) }
                    setting("手机遥控 · 连接状态") { showPhoneLinkStatus() }
                    setting("预约提醒 · 本机 ${reservations.active().size} 部") { showReservationStatus() }
                    if (phone) {
                        setting("追剧同步 · ${deviceConsole.statusShort()}") { deviceConsole.show(1) }
                        setting("手机遥控电视 · 局域网双机互联") { deviceConsole.show(0) }
                    }
                    setting("小智 AI · 设备码 / 绑定状态") { showXiaozhiPanel() }
                    content.addView(
                        text("本机数据", 17f).apply {
                            typeface = TvType.strong
                            setPadding(0, dp(20), 0, dp(4))
                        },
                    )
                    val snapshot = library.snapshot()
                    content.addView(
                        text(
                            "本机快照：${snapshot.favorites.size} 部追剧 · ${snapshot.history.size} 条历史 · ${snapshot.searches.size} 条搜索",
                            15f,
                            accent,
                        ).apply { setPadding(0, 0, 0, dp(6)) },
                    )
                    content.addView(
                        text("备份只含记录和偏好设置，不含视频文件；恢复采用合并策略，不会删除已下载视频。", 13.5f, muted)
                            .apply { setPadding(0, 0, 0, dp(16)) },
                    )
                    lateinit var export: TextView
                    export = setting("导出本机 JSON 备份") { exportBackup(export) }
                    lateinit var importFile: TextView
                    importFile = setting("从 JSON 备份恢复") { importBackup(importFile) }
                    lateinit var transfer: TextView
                    transfer =
                        setting("手机扫码备份 / 恢复（同一局域网）") {
                            tvTools.libraryTransfer(
                                LibraryBackup.encode(library.snapshot()),
                                transfer,
                            ) { data, restoreSettings ->
                                library.restore(data, restoreSettings)
                                render(3)
                            }
                        }
                    lateinit var migrateSend: TextView
                    migrateSend =
                        setting("换机迁移 · 我是旧手机（发送）") { showMigrateSend(migrateSend) }
                    lateinit var migrateReceive: TextView
                    migrateReceive =
                        setting("换机迁移 · 我是新手机（接收）") {
                            showMigrateReceive(migrateReceive) { if (settingsGroup == 3) render(3) }
                        }
                    content.addView(
                        text("WebDAV 同步", 17f).apply {
                            typeface = TvType.strong
                            setPadding(0, dp(20), 0, dp(4))
                        },
                    )
                    val config = webDav.config()
                    content.addView(
                        text(
                            if (config.url.isBlank()) "尚未配置。填一个 WebDAV 目录，多台设备用同一个同步空间即可共用记录。"
                            else "目录：${config.url}\n状态：${webDav.status()}",
                            13f,
                            if (config.url.isBlank()) muted else Color.rgb(34, 197, 94),
                        ).apply { setPadding(0, 0, 0, dp(10)) },
                    )
                    lateinit var webdavConfig: TextView
                    webdavConfig =
                        setting(if (config.url.isBlank()) "WebDAV 配置" else "WebDAV 配置 · 已填写") {
                            showWebDavConfig(webdavConfig) { if (settingsGroup == 3) render(3) }
                        }
                    lateinit var webdavTest: TextView
                    webdavTest =
                        setting("测试 WebDAV 连接") {
                            webDavTest(webdavTest) { if (settingsGroup == 3) render(3) }
                        }
                    lateinit var webdavSync: TextView
                    webdavSync =
                        setting("立即双向同步") {
                            webDavSync(webdavSync, restoreOnly = false, onChanged = { if (settingsGroup == 3) render(3) })
                        }
                    lateinit var webdavRestore: TextView
                    webdavRestore =
                        setting("从云端备份恢复") {
                            tvTools.confirm(
                                "从云端恢复",
                                "会读取云端 JSON 并与本机合并，播放设置一并恢复；不会删除已下载视频。",
                                webdavRestore,
                            ) {
                                webDavSync(webdavRestore, restoreOnly = true, onChanged = {
                                    if (settingsGroup == 3) render(3)
                                })
                            }
                        }
                    toggle("启动时自动同步", config.enabled) {
                        webDav.save(config.copy(enabled = it))
                        if (settingsGroup == 3) render(3)
                    }
                }
                4 -> {
                    val deviceChecked = sourcePrefs().getString("checked", "") ?: ""
                    content.addView(text("设备身份", 19f).apply {
                        typeface = TvType.strong
                        setPadding(0, dp(12), 0, dp(6))
                    })
                    content.addView(text(
                        "遇到「播放信息为空 / 200 但 0 字节」时用这里。重置会清空本机的 device_id、install_id、cdid、openudid、clientudid、device_token 和 Cookie，下次播放只重新注册一次，不再自动换号。收藏、观看记录、账号登录都不受影响。如果整台设备或 IP 已被上游限流，单重置可能仍为空，需要同时换网络或换新设备指纹。",
                        13.5f,
                        muted,
                    ).apply { setPadding(0, 0, 0, dp(10)) })
                    content.addView(text(
                        if (deviceChecked.isBlank()) "尚未检测连接" else "检测状态：$deviceChecked",
                        13f,
                        when {
                            deviceChecked.startsWith("正常") -> Color.rgb(34, 197, 94)
                            deviceChecked.startsWith("失败") -> Color.rgb(239, 68, 68)
                            else -> muted
                        },
                    ).apply { setPadding(0, 0, 0, dp(10)) })
                    setting("⟳ 重置设备身份（被限流时用）") {
                        confirmResetPlayerDevice { if (settingsGroup == 4) render(4) }
                    }
                    content.addView(
                        text("站源与设备", 17f).apply {
                            typeface = TvType.strong
                            setPadding(0, dp(20), 0, dp(4))
                        },
                    )
                    val sp = sourcePrefs()
                    val total = sp.getInt("total", 0)
                    val page = sp.getInt("page", 0)
                    val hasMore = sp.getBoolean("hasMore", true)
                    val lastNew = sp.getInt("new", 0)
                    val at = sp.getLong("at", 0L)
                    val checked = sp.getString("checked", "") ?: ""
                    content.addView(text("各站源可分别更新和检测。更新会查找新剧、继续加载一页历史内容，并分批补齐资料；离开此页后任务继续。", 13.5f, muted).apply {
                        setPadding(0, 0, 0, dp(16))
                    })
                    content.addView(text("红果", 19f).apply {
                        typeface = TvType.strong
                        setPadding(0, 0, 0, dp(4))
                    })
                    content.addView(text("$total 部", 15f, accent).apply { setPadding(0, 0, 0, dp(4)) })
                    val loadedText =
                        if (page > 0) "已加载至第 $page 页" + if (hasMore) "（可续载）" else "（已更新完）"
                        else "尚未加载"
                    val atText =
                        if (at > 0) java.text.SimpleDateFormat("M/d HH:mm", Locale.getDefault())
                            .format(java.util.Date(at))
                        else "尚未更新"
                    content.addView(text("最近更新：$atText · $loadedText", 13f, muted).apply {
                        setPadding(0, 0, 0, dp(10))
                    })
                    setting(if (sourceUpdateRunning) "⟳ 正在更新…" else "⟳ 更新") {
                        if (sourceUpdateRunning) {
                            Toast.makeText(this, "正在更新，请稍候", Toast.LENGTH_SHORT).show()
                        } else {
                            startSourceUpdate { if (settingsGroup == 4) render(4) }
                        }
                    }
                    setting(if (sourceCheckRunning) "⌁ 正在检测…" else "⌁ 检测连接与播放") {
                        if (sourceCheckRunning) {
                            Toast.makeText(this, "正在检测，请稍候", Toast.LENGTH_SHORT).show()
                        } else {
                            startSourceCheck { if (settingsGroup == 4) render(4) }
                        }
                    }
                    val updateError = sp.getString("updateError", "") ?: ""
                    content.addView(text(
                        if (updateError.isNotBlank()) "更新失败：$updateError"
                        else if (at > 0) "已完成 · 新增 $lastNew 部" else "尚未更新",
                        13f,
                        if (updateError.isNotBlank()) Color.rgb(239, 68, 68)
                        else if (at > 0) Color.rgb(34, 197, 94) else muted,
                    ).apply { setPadding(0, dp(8), 0, dp(20)) })
                    content.addView(
                        text("线路与协议", 17f).apply {
                            typeface = TvType.strong
                            setPadding(0, dp(20), 0, dp(4))
                        },
                    )
                    content.addView(text(
                        "线路和 field21/flags 会从 GitHub 与自建 routes.json 自动同步；正常播放不联网，播放失败才补拉，10 分钟内最多一次。",
                        13f,
                        muted,
                    ).apply { setPadding(0, 0, 0, dp(10)) })
                    content.addView(text(
                        UpstreamRouteSync.status(this),
                        12.5f,
                        TvStyle.text,
                    ).apply { setPadding(0, 0, 0, dp(8)) })
                    content.addView(text(
                        UpstreamRouteSync.protocolSummary(this),
                        12.5f,
                        TvStyle.text,
                    ).apply { setPadding(0, 0, 0, dp(10)) })
                    lateinit var routeSync: TextView
                    routeSync = setting("⟳ 手动同步线路与协议") {
                        routeSync.text = "⟳ 正在同步…"
                        routeSync.isEnabled = false
                        UpstreamRouteSync.refresh(this@MainActivity) {
                            runOnUiThread {
                                if (settingsGroup == 4) render(4)
                                Toast.makeText(
                                    this@MainActivity,
                                    "同步完成：${UpstreamRouteSync.remoteSummary(this@MainActivity)}",
                                    Toast.LENGTH_LONG,
                                ).show()
                            }
                        }
                    }
                    setting("查看线路源与检测结果") {
                        showRouteSourcesManager { if (settingsGroup == 4) render(4) }
                    }
                }
                5 -> {
                    lateinit var about: TextView
                    about = setting("关于唐三果  ·  ${BuildConfig.VERSION_NAME}") {
                        tvTools.info(
                            "关于唐三果",
                            "唐三果（测试版）\n" +
                                "版本：${BuildConfig.VERSION_NAME}（构建 ${BuildConfig.VERSION_CODE}）\n" +
                                "包名：com.duanjuzhijia.shortplay\n\n" +
                                "个人开发的非官方测试客户端，与红果短剧及其运营方无任何隶属、合作或授权关系。\n\n" +
                                "项目仓库：https://github.com/jiaguoliang2022/hongguo\n" +
                                "更新站：https://jiaguoliang2022.github.io/hongguo/\n" +
                                "问题反馈：仓库 Issues\n\n" +
                                "上游参考：N3urda/hongguoTV、tsukiyo-zero/hongguoTV、Amor5207/lvguo-core\n" +
                                "（仅借鉴协议与播放实现，代码按 GPL-3.0 开源）",
                            about,
                        )
                    }
                    lateinit var updates: TextView
                    updates = setting("软件更新  ·  ${BuildConfig.VERSION_NAME}") {
                        updater.show(updates)
                    }
                    lateinit var license: TextView
                    license = setting("开源许可与致谢") {
                        tvTools.info(
                            "开源许可与致谢",
                            "本应用以 GPL-3.0 发布，完整源码：\n" +
                                "https://github.com/jiaguoliang2022/hongguo\n\n" +
                                "androidx.core 1.8.0 — Apache-2.0\n" +
                                "AndroidX Media3（ExoPlayer / HLS / UI / Effect）1.8.0 — Apache-2.0\n" +
                                "OkHttp 4.12.0 — Apache-2.0\n" +
                                "ZXing core 3.5.3 — Apache-2.0\n" +
                                "Kotlin 标准库 — Apache-2.0\n" +
                                "Bouncy Castle bcprov 1.79 — MIT\n" +
                                "jsoup 1.23.2 — MIT\n" +
                                "Concentus（Opus 解码）1.0.2 — BSD-3-Clause\n" +
                                "org.json 20240303 — Public Domain\n" +
                                "FFmpeg（软解模块，来自 decoder-ffmpeg）— LGPL-2.1-or-later\n\n" +
                                "协议与加密处理参考 drpys（22261ad）、N3urda/hongguoTV 等上游项目，在此致谢。\n" +
                                "各组件版权归其原作者所有。",
                            license,
                        )
                    }
                    lateinit var disclaimer: TextView
                    disclaimer = setting("免责声明") {
                        tvTools.info("免责声明", DISCLAIMER_TEXT, disclaimer)
                    }
                    section("诊断")
                    val diagPrefs = getSharedPreferences("diag", 0)
                    var debugOn = diagPrefs.getBoolean("debug", false)
                    lateinit var debugRow: TextView
                    debugRow = setting("调试模式  ·  ${if (debugOn) "开" else "关"}") {
                        debugOn = !debugOn
                        diagPrefs.edit().putBoolean("debug", debugOn).apply()
                        debugRow.text = "调试模式  ·  ${if (debugOn) "开" else "关"}"
                        Toast.makeText(
                            this,
                            if (debugOn) "已开启：播放事件会写进运行日志" else "已关闭日志记录",
                            Toast.LENGTH_SHORT,
                        ).show()
                    }
                    lateinit var logView: TextView
                    logView = setting("查看最近运行日志") {
                        val text = DebugLog.dump(this).lines().takeLast(48).joinToString("\n")
                        tvTools.info("最近运行日志", text.ifBlank { "暂无日志" }, logView)
                    }
                    var hudOn = diagPrefs.getBoolean("hudinfo", false)
                    lateinit var hudRow: TextView
                    hudRow = setting("播放页调试信息（码率/丢帧）  ·  ${if (hudOn) "开" else "关"}") {
                        hudOn = !hudOn
                        diagPrefs.edit().putBoolean("hudinfo", hudOn).apply()
                        hudRow.text = "播放页调试信息（码率/丢帧）  ·  ${if (hudOn) "开" else "关"}"
                        Toast.makeText(this, if (hudOn) "播放页右上角会叠加码率与丢帧" else "已关闭", Toast.LENGTH_SHORT).show()
                    }
                    setting("导出日志（txt 文件）") { exportLog() }
                }
            }
            settingsRows = entries.toList()
            if (!phone) {
                settingsRows.forEachIndexed { position, view ->
                    view.nextFocusLeftId = buttons[index].id
                    view.nextFocusRightId = view.id
                    view.nextFocusUpId = settingsRows.getOrNull(position - 1)?.id ?: nav[tab].id
                    view.nextFocusDownId = settingsRows.getOrNull(position + 1)?.id ?: view.id
                    val paint = view.onFocusChangeListener
                    view.setOnFocusChangeListener { target, focused ->
                        paint?.onFocusChange(target, focused)
                        if (focused) settingsPositions[index] = position
                    }
                }
                buttons.forEachIndexed { category, view ->
                    view.nextFocusRightId = settingsRows[settingsPositions[index].coerceAtMost(settingsRows.lastIndex)].id
                    view.nextFocusUpId = buttons.getOrNull(category - 1)?.id ?: nav[tab].id
                    view.nextFocusDownId = buttons.getOrNull(category + 1)?.id ?: view.id
                    view.background = TvVisual.row(this@MainActivity, view.hasFocus(), category == index, category = true)
                    view.setTextColor(if (view.hasFocus() || category == index) TvVisual.focusedValue else muted)
                }
                nav.forEach { it.nextFocusDownId = buttons[index].id }
            }
        }
        render(if (phone) (phoneSection ?: 0) else settingsGroup)
        paintPhoneSettingsChips()
        if (!phone) {
            parent.addView(text("↑↓ 选择  ·  → 进入选项  ·  ← 返回分类  ·  返回：分类 / 顶部导航", 12f, Color.rgb(112, 122, 140)).apply { setPadding(0, dp(12), 0, 0) })
            settingsRows.getOrNull(settingsPositions[settingsGroup].coerceAtMost(settingsRows.lastIndex))?.requestFocus()
        }
    }

    private fun saveSearchDraft() {
        (searchInput as? EditText)?.let { searchDraft = it.text.toString() }
    }

    private fun clearSearch() {
        query = ""
        searchDraft = ""
        page = 1
        catalog = emptyList()
        hasMore = false
        catalogFocus = ""
        (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager)
            .hideSoftInputFromWindow(searchInput?.windowToken, 0)
        showCatalog(load = false)
    }

    // 统一接收键盘、历史等来源的搜索词，保存历史并重置到第一页。
    private fun runSearch(value: String) {
        val clean = value.trim().take(80)
        if (clean.isEmpty()) {
            clearSearch()
            return
        }
        (searchInput as? EditText)?.let {
            (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager)
                .hideSoftInputFromWindow(it.windowToken, 0)
        }
        library.rememberSearch(clean, ContentType.SHORT)
        searchEditState = tvSearchPanel?.capture()
        searchDraft = clean
        query = clean
        submittedSearch = clean
        tab = 7
        page = 1
        catalogFocus = ""
        showCatalog(true)
    }

    private fun showSearchHistory(anchor: View) {
        val history = library.searches().distinctBy { it.query }
        if (history.isEmpty()) {
            tvTools.info("搜索历史", "搜索过的剧名会保存在这里，最多保留 20 条。", anchor)
            return
        }
        tvTools.choose(
            "搜索历史",
            history.map { it.query },
            anchor,
            { index -> runSearch(history[index].query) },
            "清空历史",
        ) {
            tvTools.confirm("清空搜索历史", "清除本机保存的搜索词？", anchor) { library.clearSearches() }
        }
    }

    /** Only new or changed local rows need cloud writes; re-uploading all rows churns red-fruit history. */
    private fun pendingLocalHistory(rows: List<WatchProgress>): List<WatchProgress> {
        val cloud = cloudAccount.historyRows()
        if (cloud.isEmpty()) return rows
        return rows.filter { local ->
            val remote = cloud.firstOrNull { it.series.id == local.series.id }
            remote == null ||
                remote.episodeIndex != local.episodeIndex ||
                kotlin.math.abs(remote.position - local.position) > 2_000L ||
                (local.duration > 0 && remote.duration > 0 &&
                    kotlin.math.abs(remote.duration - local.duration) > 2_000L)
        }
    }

    /** 手动把本机观看记录写入当前红果账号；播放过程中不再自动上传。 */
    private fun uploadLocalHistory(anchor: View) {
        if (!cloudAccount.signedIn) {
            cloudAccount.show()
            return
        }
        val rows = pendingLocalHistory(library.history())
        if (rows.isEmpty()) {
            Toast.makeText(this, "本机记录都已同步，暂无待上传内容", Toast.LENGTH_SHORT).show()
            return
        }
        tvTools.confirm(
            "上传本机记录到红果",
            "将本机 ${rows.size} 条新增或有变化的观看记录上传到当前红果账号。\n" +
                "已同步过的条目不会重复上传；播放和退出时仍然不会自动同步。",
            anchor,
        ) {
            val items =
                rows.map { progress ->
                    CloudProgress(
                        progress.series,
                        progress.episodeId,
                        progress.episodeIndex,
                        progress.position,
                        progress.duration,
                        progress.updatedAt,
                    ) to EpisodeSummary.total(progress.series.badge)
                }
            cloudAccount.uploadBatch(items) { success, failed ->
                val message =
                    if (failed == 0) "已上传 $success 条到红果"
                    else "上传完成：成功 $success 条，失败 $failed 条"
                Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
                if (screen == "catalog") showCatalog()
            }
        }
    }

    private fun manageHistory(series: Series, anchor: View?) {
        val localDelete = "删除本机记录"
        val syncedDelete = "删除本机 + 云端记录"
        val labels =
            listOf(
                "继续观看",
                if (library.watched(series.id)) "恢复未看状态" else "标记整剧已看",
                localDelete,
            ) + if (cloudAccount.signedIn) listOf(syncedDelete) else emptyList()
        tvTools.choose(
            series.title,
            labels,
            anchor,
            { index ->
                when (labels[index]) {
                    "继续观看" -> openDetail(series, true)
                    "恢复未看状态", "标记整剧已看" -> {
                        library.setWatched(series.id, !library.watched(series.id))
                        catalogFocus = series.id
                        showCatalog()
                    }
                    localDelete ->
                        tvTools.confirm("删除本机观看记录", "删除《${series.title}》的本机观看进度？收藏会保留。", anchor) {
                            library.removeHistory(series.id)
                            showCatalog()
                        }
                    syncedDelete ->
                        tvTools.confirm(
                            "删除本机 + 云端记录",
                            "删除《${series.title}》的本机进度，并尝试同步删除红果云端记录？\n云端结果会重新读取确认，失败则只删本机。",
                            anchor,
                        ) {
                            library.removeHistory(series.id)
                            cloudAccount.deleteCloudHistory(series) { message ->
                                Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
                                if (screen == "catalog") showCatalog()
                            }
                        }
                }
            },
        )
    }

    // ── AI 找剧助手：真实连 xiaozhi 智能体，本机剧库以 MCP 工具注册给智能体调用 ──
    private var aiFinderDialog: Dialog? = null
    private var aiVoicePressedAt = 0L
    private var aiVoiceHeardAt = 0L
    private var aiAgent: XiaozhiAgent? = null
    private var aiSendText: ((String) -> Unit)? = null

    // 手机遥控电视时的语音入口：手机负责听，电视负责执行。
    private var pendingPermissionAction: (() -> Unit)? = null
    private var awaitingSettingsPermission: PermissionGate.Kind? = null
    private var permissionPromptQueued = false
    private var noticeStarted = false
    private val remoteVoiceRequest = 0x5A21
    private val remoteVoicePermissionRequest = 0x5A22
    private var remoteVoiceCallback: ((String) -> Unit)? = null
    private var pendingRemoteVoice: ((String) -> Unit)? = null

    /**
     * 由遥控面板调用：先确认录音权限，再拉起语音识别。
     *
     * 之前直接 startActivity 会撞到系统语音引擎的“需要您的授权”——识别器拿到的是空权限，
     * 于是面板里点语音只弹失败提示。这里先把 RECORD_AUDIO 申请下来，授权后自动续上同一次识别。
     */
    /**
     * 需要某个权限时统一走这里：已授权直接执行；没授权先申请；
     * 被拒绝过就弹出说明，永久拒绝则引导去系统设置，回来后自动复查并继续。
     */
    internal fun ensurePermission(kind: PermissionGate.Kind, then: () -> Unit) {
        if (PermissionGate.granted(this, kind)) {
            then()
            return
        }
        if (PermissionGate.asked(this, kind) && !shouldShowRequestPermissionRationale(kind.permission)) {
            // 被永久拒绝：只能去系统设置里开，回来后在 onResume 里复查。
            awaitingSettingsPermission = kind
            pendingPermissionAction = then
            AlertDialog.Builder(this)
                .setTitle("需要${kind.title}权限")
                .setMessage(kind.why + "\n\n系统已经不再弹授权框，需要在设置里手动打开；回来后会自动继续。")
                .setNegativeButton("取消", null)
                .setPositiveButton("去设置") { _, _ -> PermissionGate.openSystemSettings(this) }
                .show()
            return
        }
        pendingPermissionAction = then
        PermissionGate.markAsked(this, kind)
        requestPermissions(arrayOf(kind.permission), PermissionGate.REQUEST)
    }

    /** 安装或更新后第一次启动：一次性把要用的权限问清楚，别等用到才弹。 */
    private fun promptPermissionsOnce() {
        if (permissionPromptQueued) return
        permissionPromptQueued = true
        val prefs = getSharedPreferences("permissions", MODE_PRIVATE)
        val prompted = prefs.getInt("promptedVersion", 0)
        if (prompted == BuildConfig.VERSION_CODE) return
        val missing = PermissionGate.missing(this)
        if (missing.isEmpty()) {
            prefs.edit().putInt("promptedVersion", BuildConfig.VERSION_CODE).apply()
            return
        }
        main.postDelayed({
            if (isFinishing || isDestroyed) return@postDelayed
            AlertDialog.Builder(this)
                .setTitle("先给两个权限，功能才完整")
                .setMessage(missing.joinToString("\n\n") { "${it.title}：${it.why}" })
                .setNegativeButton("以后再说") { _, _ ->
                    prefs.edit().putInt("promptedVersion", BuildConfig.VERSION_CODE).apply()
                }
                .setPositiveButton("去授权") { _, _ ->
                    prefs.edit().putInt("promptedVersion", BuildConfig.VERSION_CODE).apply()
                    missing.forEach { PermissionGate.markAsked(this, it) }
                    requestPermissions(missing.map { it.permission }.toTypedArray(), PermissionGate.REQUEST)
                }
                .show()
        }, 1800)
    }

    internal fun startRemoteVoice(callback: (String) -> Unit) {
        ensurePermission(PermissionGate.Kind.AUDIO) { launchRemoteVoice(callback) }
    }

    private fun launchRemoteVoice(callback: (String) -> Unit) {
        remoteVoiceCallback = callback
        runCatching {
            startActivityForResult(
                Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                    .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "zh-CN")
                    .putExtra(RecognizerIntent.EXTRA_PROMPT, "说剧名，电视会直接搜"),
                remoteVoiceRequest,
            )
        }.onFailure {
            remoteVoiceCallback = null
            Toast.makeText(this, "这台手机没有可用的语音识别，直接打字发给电视", Toast.LENGTH_LONG).show()
        }
    }
    /** 未绑定设备时先记住用户这句话，绑定成功后自动接着执行。 */
    private var aiPendingAfterBind: String? = null
    /** 重新确认绑定状态后重跑同一句时，不再重复显示用户气泡。 */
    private var aiSuppressEchoOnce = false
    /** 上一轮聊天里展示过的卡片；“最新/第一季/第二季”从这批里选。 */
    private var aiLastRows: List<Series> = emptyList()
    private var aiStartFresh = false
    /** 已经选中、等用户说“可以/播放”的那一部。 */
    private var aiPendingPlay: Series? = null
    /** 语音已在本机处理时，短暂忽略服务端随后的文字/卡片/语音，避免同一句话回两遍。 */
    private var aiSuppressServerUntil = 0L
    /** 本机刚执行过播放指令的时间，用来忽略服务端随后到达的同一条重复控制。 */
    private var lastLocalPlayerActionAt = 0L
    private var aiAssistantBubble: TextView? = null
    private var aiAssistantAt = 0L
    private var aiAssistantSeq = 0L
    private var aiServerAudio = false
    private var ttsEngine: TextToSpeech? = null
    private var ttsReady = false
    private val aiVoiceRequest = 9101
    private val aiVoicePermissionRequest = 9102
    private val xiaozhiDevice by lazy { XiaozhiDevice(this) }
    private val xiaozhiAccount by lazy { XiaozhiAccount(this) }
    private val aiMemory by lazy { AiConversationMemory(this) }
    private val aiChatHistory by lazy { AiChatHistory(this) }

    private fun showXiaozhiPanel() {
        val dialog = Dialog(this)
        val content = column().apply {
            setPadding(dp(22), dp(18), dp(22), dp(14))
            background = TvStyle.shape(this@MainActivity, TvStyle.surface, TvStyle.outline, 20)
        }
        val deviceHeader = row().apply { gravity = Gravity.CENTER_VERTICAL }
        deviceHeader.addView(
            text("小智 AI 设备", 18f, white).apply { typeface = TvType.strong },
            lp(0, -2).apply { weight = 1f },
        )
        deviceHeader.addView(
            text("✕", 18f, muted).apply {
                gravity = Gravity.CENTER
                setPadding(dp(12), dp(2), dp(2), dp(2))
                isClickable = true
                contentDescription = "关闭"
                setOnClickListener { dialog.dismiss() }
            },
        )
        content.addView(deviceHeader)
        content.addView(
            text("手机号登录后会自动把这台设备绑到你的账号；也可以复制设备信息，去 xiaozhi.me 手动添加。", 12f, muted)
                .apply { setPadding(0, dp(6), 0, dp(10)) }
        )

        val status = text("", 13f, muted)
        content.addView(status, lp(-1, -2).apply { bottomMargin = dp(10) })

        val quick = row().apply { gravity = Gravity.CENTER_VERTICAL }
        val login =
            text("手机号登录并激活", 14f, Color.WHITE).apply {
                gravity = Gravity.CENTER
                setPadding(dp(10), dp(12), dp(10), dp(12))
                background = TvStyle.shape(this@MainActivity, accent, accent, 14)
                typeface = TvType.strong
                isClickable = true
                setOnClickListener {
                    showXiaozhiLogin {
                        if (dialog.isShowing) {
                            dialog.dismiss()
                            showXiaozhiPanel()
                        }
                    }
                }
            }
        val tutorial =
            text("查看配对教程", 12.5f, Color.parseColor("#FDBA74")).apply {
                gravity = Gravity.CENTER
                setPadding(dp(8), dp(12), dp(8), dp(12))
                background = TvStyle.shape(this@MainActivity, Color.parseColor("#3A2117"), Color.parseColor("#7C3A1D"), 14)
                isClickable = true
                setOnClickListener { showXiaozhiTutorial { showXiaozhiLogin { } } }
            }
        quick.addView(login, lp(0, -2).apply { weight = 1.4f; rightMargin = dp(8) })
        quick.addView(tutorial, lp(0, -2).apply { weight = 1f })
        content.addView(quick, lp(-1, -2).apply { bottomMargin = dp(4) })
        lateinit var render: (XiaozhiDevice.State) -> Unit

        content.addView(text("设备 ID（MAC）", 11f, muted))
        val macText = text("", 14f, white).apply { setPadding(0, dp(3), 0, dp(10)) }
        content.addView(macText)

        content.addView(text("验证码", 11f, muted))
        val codeText =
            text("------", 32f, accent).apply {
                setPadding(0, dp(2), 0, dp(6))
                gravity = Gravity.CENTER
                letterSpacing = 0.14f
                typeface = TvType.strong
            }
        content.addView(codeText)
        val hint = text("", 11.5f, muted).apply { gravity = Gravity.CENTER; setPadding(0, 0, 0, dp(12)) }
        content.addView(hint)

        val buttons = row()
        fun chip(label: String, action: () -> Unit) =
            text(label, 13f, white).apply {
                gravity = Gravity.CENTER
                setPadding(dp(6), dp(10), dp(6), dp(10))
                background = TvStyle.shape(this@MainActivity, TvStyle.raised, TvStyle.outline, 12)
                isClickable = true
                setOnClickListener { action() }
            }
        val copy = chip("复制设备信息") {
            val clipboard = getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
            val state = xiaozhiDevice.state
            clipboard.setPrimaryClip(
                android.content.ClipData.newPlainText(
                    "小智设备",
                    "设备ID：${state.deviceId}\n验证码：${state.code.ifBlank { "（请先刷新）" }}",
                )
            )
            Toast.makeText(this, "已复制，粘贴到 xiaozhi.me 添加设备", Toast.LENGTH_SHORT).show()
        }
        val refresh = chip("核对账号绑定") {
            status.text = "正在登录态下核对控制台设备列表…"
            status.setTextColor(muted)
            Thread {
                val check = xiaozhiAccount.verifyDeviceBinding(xiaozhiDevice.stored().deviceId)
                runOnUiThread {
                    when {
                        check == "正常" -> {
                            xiaozhiDevice.markBound()
                            if (dialog.isShowing) render(xiaozhiDevice.stored())
                            status.text = "已绑定 · 小智账号设备列表已确认"
                            hint.text = "官方账号里确实有这台设备，正在强制重连智能体"
                            aiAgent?.reconnectNow(force = true)
                            Toast.makeText(this@MainActivity, "账号已确认绑定，正在重连", Toast.LENGTH_SHORT).show()
                        }
                        check == "设备未绑定" || check == "没有智能体" -> {
                            val oldCode = xiaozhiDevice.stored().code
                            xiaozhiDevice.markUnbound(oldCode)
                            xiaozhiDevice.refresh { state ->
                                runOnUiThread {
                                    if (dialog.isShowing) render(state)
                                    status.text = "未绑定 · 小智账号里没有这台设备"
                                    hint.text = "已重新获取激活码，点上方按钮登录/绑定"
                                }
                            }
                            Toast.makeText(this@MainActivity, "账号里没有这台设备，已重新获取激活码", Toast.LENGTH_SHORT).show()
                        }
                        check == "未登录" -> {
                            xiaozhiDevice.refresh { state -> runOnUiThread { if (dialog.isShowing) render(state) } }
                            Toast.makeText(this@MainActivity, "还没登录小智账号，只能刷新设备码", Toast.LENGTH_SHORT).show()
                        }
                        else -> {
                            status.text = check
                            status.setTextColor(Color.parseColor("#EF4444"))
                            Toast.makeText(this@MainActivity, check, Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            }.start()
        }
        val delete =
            text("删除 ID 并重新生成", 13f, Color.parseColor("#EF4444")).apply {
                gravity = Gravity.CENTER
                setPadding(dp(6), dp(10), dp(6), dp(10))
                background = TvStyle.shape(this@MainActivity, TvStyle.raised, TvStyle.outline, 12)
                isClickable = true
                setOnClickListener {
                    AlertDialog.Builder(this@MainActivity)
                        .setTitle("删除当前设备 ID？")
                        .setMessage("删除后这台设备在小智控制台里的绑定会失效，需要重新用新码添加。")
                        .setNegativeButton("取消", null)
                        .setPositiveButton("删除并重新生成") { _, _ ->
                            status.text = "正在生成新设备码…"
                            xiaozhiDevice.reset { runOnUiThread { if (dialog.isShowing) render(it) } }
                        }
                        .show()
                }
            }
        buttons.addView(copy, lp(0, -2).apply { weight = 1f; rightMargin = dp(8) })
        buttons.addView(refresh, lp(0, -2).apply { weight = 1f })
        content.addView(buttons)
        content.addView(delete, lp(-1, -2).apply { topMargin = dp(8) })
        content.addView(
            text("绑定后即可在「AI 找剧助手」里与真实智能体会话；智能体会调用本机剧库工具返回可播放的卡片。", 10.5f, muted)
                .apply { setPadding(0, dp(10), 0, 0) }
        )

        render = { state ->
            macText.text = state.deviceId
            codeText.text = state.code.ifBlank { "------" }
            status.text =
                when {
                    state.loading -> "正在读取设备码…"
                    state.error.isNotBlank() -> "查询失败：${state.error}"
                    state.bound -> "已绑定 · 小智控制台可看到这台设备"
                    else -> "未绑定 · 点上方「手机号登录并激活」"
                }
            status.setTextColor(
                when {
                    state.bound -> Color.parseColor("#16A34A")
                    state.error.isNotBlank() -> Color.parseColor("#EF4444")
                    else -> muted
                }
            )
            hint.text = state.message.replace("\n", " · ").ifBlank {
                if (state.bound) "以后可在这里删除 ID 重新绑定"
                else "登录后会自动绑定；也可以复制设备信息到 xiaozhi.me 手动添加"
            }
        }
        render(xiaozhiDevice.stored())

        dialog.setContentView(content)
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setGravity(Gravity.BOTTOM)
            setLayout(-1, -2)
        }
        dialog.show()
        xiaozhiDevice.refresh { runOnUiThread { if (dialog.isShowing) render(it) } }
    }

    /**
     * App 内完成小智账号登录 + 设备绑定。
     *
     * 登录页用官方页面（手机号 / 图形码 / 短信验证码都由官方处理），登录成功后读取页面里的
     * token，直接调用控制台绑定接口，不再要求用户跳浏览器自己找“添加设备”。
     */
    private fun showXiaozhiLogin(onActivated: () -> Unit = {}) {
        val dialog = Dialog(this)
        val root = column().apply {
            setPadding(dp(14), dp(12), dp(14), dp(10))
            background = TvStyle.shape(this@MainActivity, TvStyle.surface, TvStyle.outline, 20)
        }

        val head = row().apply { gravity = Gravity.CENTER_VERTICAL }
        val titles = column()
        titles.addView(
            text(if (xiaozhiAccount.signedIn()) "自动绑定小智设备" else "手机号登录小智", 18f, white)
                .apply { typeface = TvType.strong }
        )
        titles.addView(
            text(
                if (xiaozhiAccount.signedIn()) "已记住上次登录，不用再输手机号和验证码"
                else "登录后自动绑定本机，不用再去网页添加设备",
                11.5f,
                muted,
            )
                .apply { setPadding(0, dp(3), 0, 0) }
        )
        head.addView(titles, lp(0, -2).apply { weight = 1f })
        head.addView(
            text("✕", 18f, muted).apply {
                setPadding(dp(14), dp(4), dp(2), dp(4))
                isClickable = true
                setOnClickListener { dialog.dismiss() }
            }
        )
        root.addView(head, lp(-1, -2).apply { bottomMargin = dp(8) })

        val web =
            android.webkit.WebView(this).apply {
                setBackgroundColor(Color.TRANSPARENT)
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                settings.databaseEnabled = true
                settings.loadsImagesAutomatically = true
                settings.mediaPlaybackRequiresUserGesture = false
                settings.mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
                android.webkit.CookieManager.getInstance().setAcceptCookie(true)
                android.webkit.CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                webViewClient =
                    object : android.webkit.WebViewClient() {
                        override fun onPageFinished(view: android.webkit.WebView?, url: String?) {
                            injectTokenProbe(view)
                        }
                    }
            }
        root.addView(web, lp(-1, 0).apply { weight = 1f })

        val foot = column().apply {
            setPadding(dp(12), dp(9), dp(12), dp(4))
            background = TvStyle.shape(this@MainActivity, Color.parseColor("#1C1C22"), TvStyle.outline, 14)
        }
        val codeLine = row().apply { gravity = Gravity.CENTER_VERTICAL }
        val codeText =
            text(xiaozhiDevice.stored().code.ifBlank { "------" }, 22f, accent).apply {
                letterSpacing = 0.12f
                typeface = TvType.strong
            }
        codeLine.addView(codeText, lp(0, -2).apply { weight = 1f })
        codeLine.addView(
            text("复制", 12f, white).apply {
                setPadding(dp(12), dp(6), dp(12), dp(6))
                background = TvStyle.shape(this@MainActivity, TvStyle.raised, TvStyle.outline, 10)
                isClickable = true
                setOnClickListener {
                    val state = xiaozhiDevice.stored()
                    (getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager).setPrimaryClip(
                        android.content.ClipData.newPlainText("小智激活码", state.code)
                    )
                    Toast.makeText(this@MainActivity, "激活码已复制", Toast.LENGTH_SHORT).show()
                }
            }
        )
        foot.addView(codeLine, lp(-1, -2))
        val status = text("正在打开小智官方登录页…", 11.5f, muted).apply { setPadding(0, dp(3), 0, dp(3)) }
        foot.addView(status, lp(-1, -2))
        val manual =
            row().apply {
                visibility = View.GONE
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(2), 0, dp(2))
            }
        val retry =
            text("重试自动绑定", 11.5f, Color.parseColor("#FDBA74")).apply {
                setPadding(dp(6), dp(6), dp(10), dp(4))
                isClickable = true
            }
        val manualOpen =
            text("打开控制台手动添加", 11.5f, muted).apply {
                setPadding(dp(4), dp(6), dp(6), dp(4))
                isClickable = true
                setOnClickListener { web.loadUrl("https://xiaozhi.me/console/agents") }
            }
        manual.addView(retry)
        manual.addView(manualOpen)
        foot.addView(manual, lp(-1, -2))
        root.addView(foot, lp(-1, -2).apply { topMargin = dp(8) })

        var bindingStarted = false
        var bindingDone = false
        fun updateCode(state: XiaozhiDevice.State) {
            codeText.text = state.code.ifBlank { "------" }
        }

        fun finishSuccess(message: String) {
            if (bindingDone) return
            bindingDone = true
            // 绑定控制台成功后先写本地，OTA 的激活码缓存可能还要过一会才消失。
            xiaozhiDevice.markBound()
            // 立刻强制重连一次：旧连接若还停在 connecting/online，普通重连会被忽略。
            aiAgent?.reconnectNow(force = true)
            // 几秒后再刷一次 OTA，只有确实还没连上才再重连，避免把刚建立的会话打断。
            main.postDelayed(
                {
                    xiaozhiDevice.refresh { state ->
                        if (state.bound && aiAgent?.isReady != true) {
                            runOnUiThread { aiAgent?.reconnectNow(force = true) }
                        }
                    }
                },
                3000L,
            )
            status.setTextColor(Color.parseColor("#4ADE80"))
            status.text = "✓ $message"
            manual.visibility = View.GONE
            main.postDelayed(
                {
                    if (dialog.isShowing) dialog.dismiss()
                    onActivated()
                },
                1300,
            )
        }

        // 登录后用户可能还要在控制台点“添加设备”，这一步没法靠页面回调感知。
        // 所以登录成功后在对话框存活期间轮询账号设备列表，绑上就立刻恢复 AI，不用重开 App。
        var watchingBinding = false
        fun watchBinding() {
            if (watchingBinding || bindingDone) return
            watchingBinding = true
            var tries = 0
            fun schedule() {
                if (bindingDone || !dialog.isShowing || tries++ >= 40) {
                    watchingBinding = false
                    return
                }
                main.postDelayed(
                    {
                        if (bindingDone || !dialog.isShowing) {
                            watchingBinding = false
                            return@postDelayed
                        }
                        if (!xiaozhiAccount.signedIn()) {
                            schedule()
                            return@postDelayed
                        }
                        Thread {
                            val result =
                                runCatching {
                                    xiaozhiAccount.verifyDeviceBinding(xiaozhiDevice.stored().deviceId)
                                }.getOrElse { "检查失败" }
                            runOnUiThread {
                                if (bindingDone || !dialog.isShowing) {
                                    watchingBinding = false
                                } else if (result == "正常") {
                                    status.setTextColor(Color.parseColor("#4ADE80"))
                                    status.text = "控制台已出现这台设备，正在恢复智能体…"
                                    finishSuccess("检测到设备已绑定")
                                } else {
                                    schedule()
                                }
                            }
                        }.start()
                    },
                    3_500L,
                )
            }
            schedule()
        }

        fun startActivation() {
            if (bindingStarted) return
            bindingStarted = true
            if (xiaozhiAccount.signedIn()) watchBinding()
            manual.visibility = View.GONE
            status.setTextColor(Color.parseColor("#FB923C"))
            status.text = "登录成功，正在获取最新激活码…"
            xiaozhiDevice.refresh { state ->
                runOnUiThread {
                    updateCode(state)
                    when {
                        state.bound -> {
                            // OTA 说“已绑定”只能证明设备身份，不能证明账号里真有这台设备。
                            // 登录态下必须再核对控制台设备列表，否则会把假绑定当成成功，AI 仍旧连不上。
                            if (!xiaozhiAccount.signedIn()) {
                                finishSuccess("这台设备已经绑定好了")
                            } else {
                                status.text = "正在核对账号里是否真的有这台设备…"
                                Thread {
                                    val check =
                                        runCatching {
                                            xiaozhiAccount.verifyDeviceBinding(xiaozhiDevice.stored().deviceId)
                                        }.getOrElse { "检查失败" }
                                    runOnUiThread {
                                        when (check) {
                                            "正常" -> finishSuccess("账号设备列表已确认绑定")
                                            "设备未绑定", "没有智能体" -> {
                                                xiaozhiDevice.markUnbound(state.code)
                                                bindingStarted = false
                                                startActivation()
                                            }
                                            else -> {
                                                bindingStarted = false
                                                status.setTextColor(Color.parseColor("#F87171"))
                                                status.text = check
                                                manual.visibility = View.VISIBLE
                                            }
                                        }
                                    }
                                }.start()
                            }
                        }
                        state.code.isBlank() -> {
                            bindingStarted = false
                            status.setTextColor(Color.parseColor("#F87171"))
                            status.text = "官方没有下发激活码：${state.error.ifBlank { "请点重试" }}"
                            manual.visibility = View.VISIBLE
                        }
                        else -> {
                            status.text = "正在自动绑定设备 ${state.code}…"
                            Thread {
                                val result = xiaozhiAccount.bindDevice(state.code)
                                runOnUiThread {
                                    if (result.ok) {
                                        finishSuccess("激活成功，${result.message}")
                                    } else {
                                        bindingStarted = false
                                        status.setTextColor(Color.parseColor("#F87171"))
                                        status.text = "登录成功，自动绑定未完成：${result.message}"
                                        manual.visibility = View.VISIBLE
                                    }
                                }
                            }.start()
                        }
                    }
                }
            }
        }

        retry.setOnClickListener { startActivation() }

        var capturedToken = ""
        web.addJavascriptInterface(
            object {
                @android.webkit.JavascriptInterface
                fun onPage(url: String) {
                    runOnUiThread {
                        if (xiaozhiAccount.signedIn()) return@runOnUiThread
                        status.text =
                            when {
                                url.contains("/login") -> "输入手机号和图形验证码，点“发送验证码”，短信会发到你手机上。"
                                url.contains("/console") -> "已登录，正在读取账号…"
                                else -> status.text
                            }
                    }
                }

                @android.webkit.JavascriptInterface
                fun onToken(value: String) {
                    if (value.isBlank()) return
                    if (value == capturedToken) return
                    capturedToken = value
                    runOnUiThread {
                        if (xiaozhiAccount.token() != value) {
                            xiaozhiAccount.saveToken(value)
                        }
                        startActivation()
                    }
                }
            },
            "XZBridge",
        )

        // 已登录过：不用再走登录页，直接拿 token 绑。
        if (xiaozhiAccount.signedIn()) {
            web.loadUrl("https://xiaozhi.me/console/agents")
            startActivation()
        } else {
            web.loadUrl("https://xiaozhi.me/login")
        }

        dialog.setContentView(root)
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setGravity(Gravity.CENTER)
            setLayout(-1, -1)
            setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
        dialog.show()
        dialog.setOnDismissListener {
            web.stopLoading()
            web.destroy()
            // 用户可能刚在控制台点完“添加设备”就关掉弹窗，最后再核对一次。
            if (!bindingDone && xiaozhiAccount.signedIn()) {
                val mac = xiaozhiDevice.stored().deviceId
                Thread {
                    val check = runCatching { xiaozhiAccount.verifyDeviceBinding(mac) }.getOrNull()
                    if (check == "正常") {
                        runOnUiThread {
                            xiaozhiDevice.markBound()
                            aiAgent?.reconnectNow(force = true)
                            onActivated()
                        }
                    }
                }.start()
            }
        }
    }

    /** 在官方登录页里轮询 localStorage.token；登录成功就交给原生层自动绑定。 */
    private fun injectTokenProbe(view: android.webkit.WebView?) {
        view?.evaluateJavascript(
            """
            (function(){
              try { if (window.XZBridge && window.XZBridge.onPage) window.XZBridge.onPage(location.href); } catch (e) {}
              if (window.__xzTokenTimer) return;
              function push(){
                try {
                  var t = localStorage.getItem('token');
                  if (t && t.length > 10) window.XZBridge.onToken(t);
                } catch (e) {}
              }
              push();
              window.__xzTokenTimer = setInterval(push, 1500);
            })();
            """.trimIndent(),
            null,
        )
    }

    private fun showXiaozhiTutorial(onLogin: () -> Unit) {
        val dialog = Dialog(this)
        val sheet = column().apply {
            setPadding(dp(22), dp(18), dp(22), dp(12))
            background = TvStyle.shape(this@MainActivity, TvStyle.surface, TvStyle.outline, 20)
        }
        val tutorialHeader = row().apply { gravity = Gravity.CENTER_VERTICAL }
        tutorialHeader.addView(
            text("小智配对教程", 18f, white).apply { typeface = TvType.strong },
            lp(0, -2).apply { weight = 1f },
        )
        tutorialHeader.addView(
            text("✕", 18f, muted).apply {
                gravity = Gravity.CENTER
                setPadding(dp(12), dp(2), dp(2), dp(2))
                isClickable = true
                contentDescription = "关闭"
                setOnClickListener { dialog.dismiss() }
            },
        )
        sheet.addView(tutorialHeader)
        sheet.addView(
            text("从注册到能用的完整步骤，全部在 App 内完成。", 11.5f, muted)
                .apply { setPadding(0, dp(4), 0, dp(12)) }
        )
        listOf(
            "1. 点「手机号登录激活」，输入手机号和官方图形验证码。" to "没注册的手机号会在登录时自动建号；验证码短信会发到你手机上。",
            "2. 输入短信验证码，完成登录。" to "登录成功后 App 会自动读取本机的 6 位激活码。",
            "3. App 自动把本机绑定到你的小智账号。" to "一般 2 秒内完成，状态变成「已绑定」后即可直接和小智聊。",
            "4. 如果自动绑定失败。" to "在登录页点右上角「+ 添加设备」，输入卡片上的 6 位激活码；回 App 点「立即检测一次」。",
        ).forEach { (title, desc) ->
            val line = column().apply {
                setPadding(dp(12), dp(9), dp(12), dp(9))
                background = TvStyle.shape(this@MainActivity, TvStyle.raised, TvStyle.outline, 12)
            }
            line.addView(text(title, 13f, white).apply { typeface = TvType.strong })
            line.addView(text(desc, 11.5f, muted).apply { setPadding(0, dp(3), 0, 0) })
            sheet.addView(line, lp(-1, -2).apply { topMargin = dp(6) })
        }
        val go =
            text("手机号登录并自动激活", 14f, Color.WHITE).apply {
                gravity = Gravity.CENTER
                setPadding(dp(10), dp(12), dp(10), dp(12))
                background = TvStyle.shape(this@MainActivity, accent, accent, 14)
                typeface = TvType.strong
                isClickable = true
                setOnClickListener {
                    dialog.dismiss()
                    onLogin()
                }
            }
        sheet.addView(go, lp(-1, -2).apply { topMargin = dp(12) })
        sheet.addView(
            text("也可以复制设备 MAC + 激活码，到 xiaozhi.me 手动添加。", 10.5f, muted)
                .apply {
                    gravity = Gravity.CENTER
                    setPadding(0, dp(8), 0, 0)
                },
            lp(-1, -2),
        )

        dialog.setContentView(
            ScrollView(this).apply {
                isVerticalScrollBarEnabled = false
                addView(sheet)
            }
        )
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setGravity(Gravity.BOTTOM)
            setLayout(-1, (resources.displayMetrics.heightPixels * 0.9f).toInt())
        }
        dialog.show()
    }

    /** 排行榜右上角「观看统计」：浅色全屏页，展示本机累计时长与最近观看。 */
    /** 页内全屏层栈：新剧榜、观看统计这类整页，盖在 contentHost 上，而不是另开系统窗口。 */
    private val sheets = ArrayDeque<Sheet>()

    private inner class Sheet(val layer: FrameLayout) {
        val isOpen: Boolean get() = layer.parent != null

        fun dismiss() {
            if (sheets.remove(this)) contentHost.removeView(layer)
        }
    }

    /**
     * 打开一层页内全屏页。
     *
     * 以前这两页是 Dialog：Dialog 自带一个系统窗口，在小米这类 ROM 上窗口只铺到状态栏下面，
     * 状态栏那条露出的是上一页海报；再给内容补一条状态栏高度，返回键就整体下沉一整条。
     * 现在改成跟首页同一个窗口里的覆盖层，状态栏从物理上被盖住，位置只由一次 inset 决定。
     */
    private fun openSheet(): Sheet {
        val layer =
            FrameLayout(this).apply {
                setBackgroundColor(TvStyle.background)
                isClickable = true
                isFocusable = true
            }
        contentHost.addView(layer, FrameLayout.LayoutParams(-1, -1))
        val sheet = Sheet(layer)
        sheets.addLast(sheet)
        return sheet
    }

    /** 有覆盖层时，返回键先关最上面那层。 */
    private fun closeTopSheet(): Boolean {
        val top = sheets.lastOrNull() ?: return false
        top.dismiss()
        return true
    }

    private fun showPhoneViewingStats() {
        val ink = TvStyle.text
        val soft = TvStyle.muted
        val sheet = openSheet()
        val root = column().apply { setPadding(0, statusBarInset(), 0, 0) }
        sheet.layer.addView(root, FrameLayout.LayoutParams(-1, -1))

        // 顶栏走 PhoneKit，和其它页同一颗返回键、同一高度，不再各写一套 44dp。
        root.addView(PhoneKit.appBar(this, "观看统计", { sheet.dismiss() }))

        fun glyph() =
            object : View(this@MainActivity) {
                private val paint =
                    Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        color = TvStyle.muted
                        style = Paint.Style.STROKE
                    }

                override fun onDraw(canvas: Canvas) {
                    val d = resources.displayMetrics.density
                    paint.strokeWidth = 2.4f * d
                    val w = width.toFloat()
                    val h = height.toFloat()
                    val path =
                        Path().apply {
                            moveTo(w * 0.10f, h * 0.74f)
                            lineTo(w * 0.34f, h * 0.47f)
                            lineTo(w * 0.54f, h * 0.58f)
                            lineTo(w * 0.88f, h * 0.22f)
                        }
                    canvas.drawPath(path, paint)
                    paint.style = Paint.Style.FILL
                    listOf(
                        0.10f to 0.74f,
                        0.34f to 0.47f,
                        0.54f to 0.58f,
                        0.88f to 0.22f,
                    ).forEach { (x, y) -> canvas.drawCircle(w * x, h * y, 3f * d, paint) }
                    paint.strokeWidth = 1.5f * d
                    paint.style = Paint.Style.STROKE
                    val stars =
                        listOf(
                            Triple(0.72f, 0.05f, 0.10f),
                            Triple(0.94f, 0.12f, 0.055f),
                        )
                    stars.forEach { (x, y, r) ->
                        canvas.drawLine(w * x, h * (y - r), w * x, h * (y + r), paint)
                        canvas.drawLine(w * (x - r), h * y, w * (x + r), h * y, paint)
                    }
                }
            }

        val records = runCatching { library.history() }.getOrElse { emptyList() }
        val playedMinutes = records.sumOf { it.position.coerceAtLeast(0) } / 60_000
        if (playedMinutes <= 0) {
            val stage = FrameLayout(this)
            val empty = column().apply {
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(dp(28), 0, dp(28), dp(90))
            }
            empty.addView(glyph(), lp(dp(58), dp(58)).apply { gravity = Gravity.CENTER_HORIZONTAL })
            empty.addView(
                text("还没有观看记录", 20f, ink).apply {
                    typeface = TvType.strong
                    gravity = Gravity.CENTER
                    setPadding(0, dp(14), 0, 0)
                },
                lp(-1, -2),
            )
            empty.addView(
                text("播放时会自动计时，暂停、缓冲和拖动进度条不算。", 13.5f, soft).apply {
                    gravity = Gravity.CENTER
                    setLineSpacing(dp(4).toFloat(), 1f)
                    setPadding(0, dp(14), 0, 0)
                },
                lp(-1, -2),
            )
            empty.addView(
                text("开启红果同步后，其它设备的时长也会合到这里。", 13.5f, soft).apply {
                    gravity = Gravity.CENTER
                    setLineSpacing(dp(4).toFloat(), 1f)
                    setPadding(0, dp(12), 0, 0)
                },
                lp(-1, -2),
            )
            stage.addView(empty, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER))
            root.addView(stage, lp(-1, 0).apply { weight = 1f })
                return
        }

        val hours = playedMinutes / 60
        val minutes = playedMinutes % 60
        val scroll = ScrollView(this).apply { isVerticalScrollBarEnabled = false }
        val content = column().apply { setPadding(dp(16), dp(8), dp(16), dp(28)) }
        val summary =
            column().apply {
                setPadding(dp(18), dp(18), dp(18), dp(18))
                background =
                    TvStyle.shape(this@MainActivity, TvStyle.surface, TvStyle.outline, TvStyle.RADIUS_L)
            }
        summary.addView(text("累计观看", 12f, soft))
        summary.addView(
            text(
                if (hours > 0) "$hours 小时 $minutes 分钟" else "$minutes 分钟",
                28f,
                ink,
            ).apply {
                typeface = TvType.strong
                setPadding(0, dp(6), 0, 0)
            },
        )
        summary.addView(
            text("${records.size} 集观看记录 · 按实际播放时长统计", 12f, soft)
                .apply { setPadding(0, dp(8), 0, 0) },
        )
        content.addView(summary, lp(-1, -2).apply { bottomMargin = dp(18) })
        content.addView(text("最近观看", 15f, ink).apply { typeface = TvType.strong })
        records.take(12).forEach { record ->
            val line = row().apply {
                setPadding(0, dp(11), 0, dp(11))
                background =
                    TvStyle.shape(this@MainActivity, TvStyle.surface, TvStyle.outline, TvStyle.RADIUS_M)
            }
            val cover = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
            if (record.series.cover.isNotBlank()) loadCover(cover, record.series.cover)
            cover.clipToOutline = true
            cover.outlineProvider =
                object : ViewOutlineProvider() {
                    override fun getOutline(view: View, outline: Outline) {
                        outline.setRoundRect(0, 0, view.width, view.height, dp(8).toFloat())
                    }
                }
            line.addView(cover, lp(dp(52), dp(70)).apply { leftMargin = dp(10); topMargin = dp(10); bottomMargin = dp(10) })
            val info = column().apply { setPadding(dp(12), dp(10), dp(10), dp(10)) }
            info.addView(
                text(record.series.title, 14f, ink).apply {
                    typeface = TvType.strong
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                },
            )
            info.addView(
                text("第 ${record.episodeIndex + 1} 集 · 已看 ${formatTime(record.position)}", 11.5f, soft)
                    .apply { setPadding(0, dp(6), 0, 0) },
            )
            line.addView(info, lp(0, -2).apply { weight = 1f })
            content.addView(line, lp(-1, -2).apply { bottomMargin = dp(8) })
        }
        scroll.addView(content)
        root.addView(scroll, lp(-1, 0).apply { weight = 1f })
    }

    /** 手机「追剧日历」：官方新剧榜的日历/推荐双视图，不再复用排行榜网格。 */
    private fun showNewDramaCalendar() {
        val paper = TvStyle.background
        val ink = TvStyle.text
        val soft = TvStyle.muted
        val line = TvStyle.outline
        val sheet = openSheet()
        val root = column().apply { setPadding(0, statusBarInset(), 0, 0) }
        sheet.layer.addView(root, FrameLayout.LayoutParams(-1, -1))

        // 顶栏走 PhoneKit，返回键位置与其它页完全一致。
        lateinit var moreButton: View
        moreButton =
            PhoneKit.action(this, PhoneKit.dots(this), "更多") {
                AlertDialog.Builder(this)
                    .setItems(arrayOf("观看统计", "设置")) { _, which ->
                        sheet.dismiss()
                        if (which == 0) showPhoneViewingStats() else switchTab(6)
                    }
                    .show()
            }
        root.addView(PhoneKit.appBar(this, "新剧榜", { sheet.dismiss() }, listOf(moreButton)))

        val segment = row().apply {
            setPadding(dp(2), dp(2), dp(2), dp(2))
            background = TvStyle.shape(this@MainActivity, TvStyle.raised, TvStyle.outline, TvStyle.RADIUS_FULL)
        }
        val calendarTab = text("上新日历", 14f, ink).apply { gravity = Gravity.CENTER; isClickable = true }
        val recommendTab = text("新剧推荐", 14f, ink).apply { gravity = Gravity.CENTER; isClickable = true }
        segment.addView(calendarTab, lp(0, dp(44)).apply { weight = 1f })
        segment.addView(recommendTab, lp(0, dp(44)).apply { weight = 1f })
        root.addView(segment, lp(-1, dp(48)).apply { leftMargin = dp(16); rightMargin = dp(16); topMargin = dp(4) })

        val scroll = ScrollView(this).apply { isVerticalScrollBarEnabled = false }
        val content = column().apply { setPadding(dp(16), dp(6), dp(16), dp(28)) }
        scroll.addView(content)
        root.addView(scroll, lp(-1, 0).apply { weight = 1f })

        var items: List<Series> = emptyList()
        var picked = 0
        var mode = 0

        fun open(item: Series) {
            sheet.dismiss()
            openDetail(item, fromPhone = phoneUi())
        }

        fun dateAt(offset: Int): Calendar =
            Calendar.getInstance().apply { add(Calendar.DAY_OF_YEAR, offset) }

        fun dayItems(offset: Int): List<Series> {
            if (offset > 0 || items.isEmpty()) return emptyList()
            val start = (-offset) * 15
            return items.drop(start).take(15)
        }

        fun paintSegment() {
            val selected = TvStyle.shape(this@MainActivity, TvStyle.selection, radius = TvStyle.RADIUS_FULL)
            val plain = TvStyle.shape(this@MainActivity, Color.TRANSPARENT, radius = TvStyle.RADIUS_FULL)
            calendarTab.background = if (mode == 0) selected else plain
            recommendTab.background = if (mode == 1) selected else plain
            calendarTab.setTextColor(if (mode == 0) TvStyle.onAccent else soft)
            recommendTab.setTextColor(if (mode == 1) TvStyle.onAccent else soft)
            calendarTab.setTypeface(null, if (mode == 0) Typeface.BOLD else Typeface.NORMAL)
            recommendTab.setTypeface(null, if (mode == 1) Typeface.BOLD else Typeface.NORMAL)
        }

        fun cardRow(item: Series): View {
            val card = row().apply {
                setPadding(dp(10), dp(10), dp(10), dp(10))
                background = TvStyle.shape(this@MainActivity, TvStyle.surface, TvStyle.outline, TvStyle.RADIUS_L)
                isClickable = true
                setOnClickListener { open(item) }
            }
            val coverBox = FrameLayout(this).apply {
                clipToOutline = true
                background = TvStyle.shape(this@MainActivity, TvStyle.raised, TvStyle.outline, TvStyle.RADIUS_S)
            }
            coverBox.addView(text(item.title.take(1), 16f, accent).apply { gravity = Gravity.CENTER }, FrameLayout.LayoutParams(-1, -1))
            val image = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
            if (item.cover.isNotBlank()) loadCover(image, item.cover)
            coverBox.addView(image, FrameLayout.LayoutParams(-1, -1))
            card.addView(coverBox, lp(dp(78), dp(104)))
            val info = column().apply { setPadding(dp(12), 0, 0, 0) }
            info.addView(
                text(item.title, 16f, ink).apply {
                    typeface = TvType.strong
                    maxLines = 2
                    ellipsize = TextUtils.TruncateAt.END
                },
            )
            val tags = item.tags.split(" · ").filter(String::isNotBlank).take(2)
            if (tags.isNotEmpty()) {
                val tagRow = row().apply { setPadding(0, dp(6), 0, 0) }
                tags.forEach { tag ->
                    tagRow.addView(text(tag, 10f, soft).apply {
                        background = TvStyle.shape(this@MainActivity, TvStyle.raised, radius = TvStyle.RADIUS_S)
                        setPadding(dp(8), dp(2), dp(8), dp(2))
                    }, lp(-2, dp(20)).apply { rightMargin = dp(5) })
                }
                info.addView(tagRow)
            }
            if (item.description.isNotBlank()) {
                info.addView(
                    text(item.description, 11.5f, soft).apply {
                        maxLines = 2
                        ellipsize = TextUtils.TruncateAt.END
                        setPadding(0, dp(6), 0, 0)
                    },
                )
            }
            val footer = row().apply { setPadding(0, dp(7), 0, 0) }
            val stamp = dateAt(picked)
            footer.addView(
                text(String.format("%02d-%02d 00:04", stamp.get(Calendar.MONTH) + 1, stamp.get(Calendar.DAY_OF_MONTH)), 10.5f, soft),
                lp(0, -2).apply { weight = 1f },
            )
            footer.addView(
                text("▶ 观看", 12f, TvStyle.onAccent).apply {
                    contentDescription = "观看"
                    gravity = Gravity.CENTER
                    background = TvStyle.shape(this@MainActivity, TvStyle.selection, radius = TvStyle.RADIUS_FULL)
                    isClickable = true
                    setOnClickListener { open(item) }
                },
                lp(dp(64), dp(30)),
            )
            info.addView(footer)
            card.addView(info, lp(0, -2).apply { weight = 1f })
            return card
        }

        fun renderCalendar() {
            content.removeAllViews()
            val dates = row()
            val dateScroll = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
            for (offset in -3..3) {
                val date = dateAt(offset)
                val panel = text(
                    "${listOf("周日", "周一", "周二", "周三", "周四", "周五", "周六")[date.get(Calendar.DAY_OF_WEEK) - 1]}\n${date.get(Calendar.DAY_OF_MONTH)}",
                    13f,
                    ink,
                ).apply {
                    gravity = Gravity.CENTER
                    setLineSpacing(0f, 1f)
                    isSelected = offset == picked
                    background = TvStyle.shape(
                        this@MainActivity,
                        if (isSelected) TvStyle.selection else TvStyle.surface,
                        if (isSelected) Color.TRANSPARENT else line,
                        TvStyle.RADIUS_L,
                    )
                    setTextColor(if (isSelected) TvStyle.onAccent else ink)
                    isClickable = true
                    setOnClickListener {
                        picked = offset
                        renderCalendar()
                    }
                }
                dates.addView(panel, lp(dp(58), dp(62)).apply { rightMargin = dp(7) })
            }
            dateScroll.addView(dates)
            content.addView(dateScroll)
            val date = dateAt(picked)
            val count = dayItems(picked).size
            val titleRow = row().apply { setPadding(0, dp(14), 0, dp(10)) }
            titleRow.addView(
                text(
                    "${date.get(Calendar.MONTH) + 1}月${date.get(Calendar.DAY_OF_MONTH)}日 · ${
                        when {
                            picked == 0 -> "今日上新"
                            picked > 0 -> "待上新"
                            else -> "当日上新"
                        }
                    }",
                    17f,
                    ink,
                ).apply { typeface = TvType.strong },
                lp(0, -2).apply { weight = 1f },
            )
            titleRow.addView(text("共 $count 部", 12f, soft))
            content.addView(titleRow)
            val rows = dayItems(picked)
            if (rows.isEmpty()) {
                content.addView(
                    text(if (picked > 0) "这一天还没有上新剧，先看看「新剧推荐」。" else "正在读取新剧…", 13f, soft)
                        .apply { setPadding(0, dp(20), 0, dp(20)) },
                )
            } else {
                rows.forEach { item ->
                    content.addView(cardRow(item), lp(-1, -2).apply { bottomMargin = dp(10) })
                }
            }
        }

        fun renderRecommend() {
            content.removeAllViews()
            content.addView(
                text("近期上新的新剧，按热度推荐", 12f, soft).apply { setPadding(0, dp(4), 0, dp(10)) },
            )
            val visible = items.take(60)
            if (visible.isEmpty()) {
                content.addView(text("正在读取新剧…", 13f, soft).apply { setPadding(0, dp(20), 0, dp(20)) })
                return
            }
            // 海报统一成 3:4 + 16dp 圆角，和发现页、分类页完全一致；
            // 以前这里写死 dp(142) 高度、8dp 圆角，一进来就和前两页对不上。
            val posterGap = dp(8)
            val posterWidth = ((resources.displayMetrics.widthPixels - dp(32) - posterGap * 2) / 3)
                .coerceAtLeast(1)
            val posterHeight = (posterWidth / TvStyle.POSTER_ASPECT).toInt()
            visible.chunked(3).forEach { group ->
                val line = row().apply { setPadding(0, 0, 0, dp(14)) }
                group.forEachIndexed { index, item ->
                    val cell = column().apply {
                        isClickable = true
                        setOnClickListener { open(item) }
                    }
                    val coverBox = FrameLayout(this).apply {
                        clipToOutline = true
                        background = TvStyle.shape(this@MainActivity, TvStyle.raised, TvStyle.outline, TvStyle.RADIUS_POSTER)
                    }
                    coverBox.addView(text(item.title.take(1), 18f, accent).apply { gravity = Gravity.CENTER }, FrameLayout.LayoutParams(-1, -1))
                    val image = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
                    if (item.cover.isNotBlank()) loadCover(image, item.cover)
                    coverBox.addView(image, FrameLayout.LayoutParams(-1, -1))
                    cell.addView(coverBox, lp(-1, posterHeight))
                    cell.addView(
                        text(item.title, 12.5f, ink).apply {
                            maxLines = 2
                            ellipsize = TextUtils.TruncateAt.END
                            setPadding(0, dp(5), 0, 0)
                        },
                    )
                    line.addView(
                        cell,
                        lp(0, -2).apply {
                            weight = 1f
                            if (index < group.lastIndex) rightMargin = posterGap
                        },
                    )
                }
                repeat(3 - group.size) {
                    line.addView(Space(this), lp(0, 1).apply { weight = 1f })
                }
                content.addView(line)
            }
        }

        fun render() {
            paintSegment()
            if (mode == 1) renderRecommend() else renderCalendar()
        }

        calendarTab.setOnClickListener { if (mode != 0) { mode = 0; render() } }
        recommendTab.setOnClickListener { if (mode != 1) { mode = 1; render() } }
        paintSegment()

        val cached = rankBrowser.snapshots[RankBoard.NEW]
        if (cached != null) {
            items = cached.items
            render()
        } else {
            content.addView(text("正在读取新剧…", 13f, soft).apply { setPadding(0, dp(20), 0, dp(20)) })
            rankWorker.submit {
                val result = runCatching { repository.rankSnapshot(RankBoard.NEW) }
                main.post {
                    if (sheet.layer.parent == null) return@post
                    result.fold(
                        { snapshot ->
                            items = snapshot.items
                            render()
                        },
                        {
                            content.removeAllViews()
                            content.addView(text("读取失败，请返回后重试", 13f, soft).apply { setPadding(0, dp(20), 0, dp(20)) })
                        },
                    )
                }
            }
        }
        sheet.layer.post { nav.getOrNull(0)?.requestFocus() }
    }

    /** 首页「追剧日历」：把预约/追的剧按上线日期分组，而不是只给一个列表。 */
    private fun showDramaCalendar() {
        val dialog = Dialog(this)
        val sheet = column().apply {
            setPadding(dp(18), dp(14), dp(18), dp(12))
            background = TvStyle.shape(this@MainActivity, TvStyle.surface, TvStyle.outline, 20)
        }
        val header = row().apply { gravity = Gravity.CENTER_VERTICAL }
        header.addView(
            text("追剧日历", 18f, white).apply { typeface = TvType.strong },
            lp(0, -2).apply { weight = 1f },
        )
        header.addView(
            text("✕", 16f, muted).apply {
                setPadding(dp(14), dp(4), 0, dp(4))
                isClickable = true
                setOnClickListener { dialog.dismiss() }
            }
        )
        sheet.addView(header)
        val summary = text("正在读取你的预约…", 12f, muted).apply { setPadding(0, dp(4), 0, dp(10)) }
        sheet.addView(summary)
        val body = column()
        sheet.addView(
            ScrollView(this).apply {
                isVerticalScrollBarEnabled = false
                addView(body)
            },
            lp(-1, 0).apply { weight = 1f },
        )

        fun open(series: Series) {
            dialog.dismiss()
            if (series.id.startsWith("reservation:")) {
                Thread {
                    val found =
                        runCatching { repository.search(series.title).items }
                            .getOrDefault(emptyList())
                            .firstOrNull { it.title.contains(series.title.take(6)) }
                    runOnUiThread {
                        if (found != null) openDetail(found, fromPhone = phoneUi())
                        else Toast.makeText(this@MainActivity, "这部剧还没上线，暂时没有详情页", Toast.LENGTH_SHORT).show()
                    }
                }.start()
            } else {
                openDetail(series, fromPhone = phoneUi())
            }
        }

        fun render(state: ReservationState) {
            body.removeAllViews()
            val rows = state.rows
            if (rows.isEmpty()) {
                summary.text = state.message.ifBlank { "还没有预约记录" }
                body.addView(
                    text(
                        if (cloudAccount.signedIn) "还没有预约的新剧。去「新剧榜」看到感兴趣的剧，点预约就会出现在这里。"
                        else "登录红果后，这里会按上线日期显示你预约的剧。",
                        13f,
                        muted,
                    ).apply { setPadding(0, dp(18), 0, dp(18)) }
                )
                return
            }
            val pending = rows.filter { !it.online }.sortedBy { if (it.publishAt > 0) it.publishAt else Long.MAX_VALUE }
            val online = rows.filter { it.online }
            summary.text = "共 ${rows.size} 部 · 待上线 ${pending.size} 部 · 已上线 ${online.size} 部"
            val fmt = java.text.SimpleDateFormat("M月d日 EEEE", java.util.Locale.CHINA)
            fun section(title: String, items: List<CloudReservation>) {
                if (items.isEmpty()) return
                body.addView(
                    text(title, 13f, accent).apply {
                        typeface = TvType.strong
                        setPadding(0, dp(12), 0, dp(4))
                    }
                )
                items.forEach { row ->
                    val item =
                        row().apply {
                            setPadding(dp(8), dp(7), dp(8), dp(7))
                            background = TvStyle.shape(this@MainActivity, TvStyle.raised, TvStyle.outline, 12)
                            isClickable = true
                            setOnClickListener {
                                if (row.online) open(row.series)
                                else Toast.makeText(
                                    this@MainActivity,
                                    "《${row.series.title}》${reservationDescription(row)}",
                                    Toast.LENGTH_SHORT,
                                ).show()
                            }
                        }
                    val coverBox =
                        FrameLayout(this).apply {
                            clipToOutline = true
                            background = TvStyle.shape(this@MainActivity, bg, TvStyle.outline, 7)
                        }
                    coverBox.addView(
                        text(row.series.title.take(1), 16f, accent).apply {
                            gravity = Gravity.CENTER
                        },
                        FrameLayout.LayoutParams(-1, -1),
                    )
                    val cover =
                        ImageView(this).apply {
                            scaleType = ImageView.ScaleType.CENTER_CROP
                        }
                    if (row.series.cover.isNotBlank()) loadCover(cover, row.series.cover)
                    coverBox.addView(cover, FrameLayout.LayoutParams(-1, -1))
                    item.addView(coverBox, lp(dp(42), dp(56)))
                    val info = column().apply { setPadding(dp(10), 0, 0, 0) }
                    info.addView(
                        text(row.series.title, 13.5f, white).apply {
                            maxLines = 1
                            ellipsize = TextUtils.TruncateAt.END
                        }
                    )
                    info.addView(
                        text(reservationDescription(row), 11.5f, muted).apply {
                            setPadding(0, dp(4), 0, 0)
                            maxLines = 1
                            ellipsize = TextUtils.TruncateAt.END
                        }
                    )
                    item.addView(info, lp(0, -2).apply { weight = 1f })
                    item.addView(
                        text(if (row.online) "观看 ›" else "待上线", 11.5f, if (row.online) accent else muted)
                    )
                    body.addView(item, lp(-1, -2).apply { topMargin = dp(5) })
                }
            }
            val groups = LinkedHashMap<String, MutableList<CloudReservation>>()
            pending.forEach { row ->
                val key =
                    when {
                        row.publishAt > 0 -> fmt.format(java.util.Date(row.publishAt))
                        row.publishText.contains("预计") ||
                            row.publishText.contains("月") ||
                            row.publishText.contains("日") -> row.publishText
                        else -> "上线时间待定"
                    }
                groups.getOrPut(key) { mutableListOf() }.add(row)
            }
            groups.forEach { (day, items) -> section("$day · ${items.size} 部", items) }
            section("已上线 · 可直接观看", online)
        }

        if (!cloudAccount.signedIn) {
            summary.text = "未登录红果"
            body.addView(
                text("登录红果后，这里会按上线日期显示你预约的剧。", 13f, muted).apply { setPadding(0, dp(18), 0, dp(18)) }
            )
            body.addView(
                aiChip("去登录红果") {
                    dialog.dismiss()
                    cloudAccount.show()
                },
                lp(-1, dp(44))
            )
        } else {
            cloudAccount.refreshReservations()
            var tries = 0
            lateinit var poll: () -> Unit
            poll = {
                if (dialog.isShowing) {
                    val state = cloudAccount.reservationState(false)
                    if (state.loading && tries < 15) {
                        tries++
                        main.postDelayed(poll, 400)
                    } else {
                        render(state)
                    }
                }
            }
            main.postDelayed(poll, 300)
        }

        dialog.setContentView(sheet, ViewGroup.LayoutParams(-1, -1))
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setGravity(Gravity.BOTTOM)
            setLayout(-1, (resources.displayMetrics.heightPixels * 0.82f).toInt())
        }
        dialog.show()
    }

    private fun aiTasteTags(): List<String> {
        val counters = mutableMapOf<String, Int>()
        val skip = setOf("短剧", "热门", "推荐", "完结", "全集", "更新", "漫剧", "真人剧", "AI剧", "爽剧")
        fun feed(tags: String, weight: Int = 1) {
            tags.split('·', '/', '|', ',', '、', ' ', '　')
                .map { it.trim() }
                .filter { it.length in 2..8 && it !in skip }
                .forEach { counters[it] = (counters[it] ?: 0) + weight }
        }
        // 收藏是明确的“我喜欢”，权重最高；云端历史按时间从近到远递减。
        runCatching {
            cloudAccount.favoriteState().rows.take(30).forEach { feed(it.series.tags, 4) }
        }
        runCatching {
            cloudAccount.historyRows().take(20).forEachIndexed { index, row ->
                feed(row.series.tags, maxOf(1, 7 - index / 3))
            }
        }
        library.favorites().take(30).forEach { feed(it.tags, 3) }
        library.history().take(20).forEachIndexed { index, row ->
            feed(row.series.tags, maxOf(1, 5 - index / 4))
        }
        return counters.entries
            .sortedByDescending { it.value }
            .map { it.key }
            .take(5)
    }

    private fun aiChip(label: String, action: () -> Unit) =
        text(label, 12f, white).apply {
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(dp(6), dp(9), dp(6), dp(9))
            background = TvStyle.shape(this@MainActivity, TvStyle.raised, TvStyle.outline, 12)
            isClickable = true
            setOnClickListener { action() }
        }

    private fun ensureTts() {
        if (ttsEngine != null) return
        val engine =
            TextToSpeech(this) { status ->
                main.post {
                    ttsReady = status == TextToSpeech.SUCCESS
                    if (ttsReady) {
                        runCatching {
                            ttsEngine?.language = Locale.CHINA
                            ttsEngine?.setSpeechRate(1.02f)
                        }
                    }
                }
            }
        ttsEngine = engine
    }

    private fun speakOut(text: String) {
        if (!ttsReady || text.isBlank()) return
        // 服务端已经下发 Opus 语音时，别让系统 TTS 和它抢着说。
        if (aiServerAudio) return
        runCatching {
            ttsEngine?.speak(text, TextToSpeech.QUEUE_ADD, null, "xiaozhi-${System.currentTimeMillis()}")
        }
    }

    /** 依据本机 + 云端观看记录，给智能体 recommend 工具用的真实候选。 */
    private fun agentRecommend(exclude: Set<String> = emptySet()): List<Series> {
        val taste = aiTasteTags()
        val seen =
            (library.history().map { it.series.id } +
                library.favorites().map { it.id } +
                runCatching { cloudAccount.historyRows().map { it.series.id } }.getOrDefault(emptyList()) +
                runCatching { cloudAccount.favoriteState().rows.map { it.series.id } }.getOrDefault(emptyList()) +
                exclude).toSet()
        val pool = LinkedHashMap<String, Series>()
        fun add(rows: List<Series>) {
            rows.forEach { if (it.id !in seen && it.id !in pool) pool[it.id] = it }
        }
        // 候选池：口味搜索 + 首页 + 热播，最后按标签重合度排序，不再只按“搜到什么算什么”。
        taste.forEach { tag -> runCatching { repository.search(tag).items.take(4) }.getOrDefault(emptyList()).let(::add) }
        runCatching { repository.home(1).items }.getOrDefault(emptyList()).let(::add)
        runCatching { repository.rankPage(RankBoard.ALL).items }.getOrDefault(emptyList()).let(::add)

        val weight = taste.withIndex().associate { (index, tag) -> tag to (taste.size - index) }
        val scored = pool.values.map { series ->
            val tagScore = series.tags.split('·', '/', '|', ',', '、', ' ', '　')
                .map { it.trim() }
                .sumOf { weight[it] ?: 0 }
            series to tagScore
        }
        val order = pool.keys.toList().withIndex().associate { (index, id) -> id to index }
        val ranked = scored
            .sortedWith(
                compareByDescending<Pair<Series, Int>> { it.second }
                    .thenBy { order[it.first.id] ?: Int.MAX_VALUE }
            )
            .map { it.first }
            .toMutableList()
        if (ranked.size < 8) {
            runCatching { repository.rankPage(RankBoard.ALL).items }
                .getOrDefault(emptyList())
                .filter { it.id !in seen && ranked.none { row -> row.id == it.id } }
                .take(8 - ranked.size)
                .forEach { ranked += it }
        }
        return ranked.take(8)
    }

    // 小智听到的题材常带“类/题材/剧”等口语后缀，直接拿去搜会把结果搜空。
    private fun normalizeDramaKeyword(input: String): String {
        var keyword = input.trim().replace(" ", "")
        listOf("类型的", "类型", "题材", "系列的", "系列", "短剧", "剧集", "片子", "影片").forEach {
            keyword = keyword.replace(it, "")
        }
        while (keyword.length > 2 &&
            (keyword.endsWith("类") || keyword.endsWith("剧") || keyword.endsWith("的"))
        ) {
            keyword = keyword.dropLast(1)
        }
        // “玄换/玄环/玄奘/玄藏/悬幻”都是常见的语音识别错误，统一纠正成“玄幻”。
        if (keyword.length <= 4 &&
            keyword.contains("玄") &&
            (keyword.contains("换") || keyword.contains("环") || keyword.contains("奘") ||
                keyword.contains("藏") || keyword.contains("唤") || keyword.contains("涣"))
        ) {
            keyword = "玄幻"
        } else if (keyword.length <= 4 && keyword.contains("悬") && keyword.contains("幻")) {
            keyword = "玄幻"
        }
        return keyword.ifBlank { input.trim() }
    }

    /**
     * 小智搜剧：手机端冷启动时第一次搜索可能拿到空结果，官方助手也是“先没找到、紧接着又找到”。
     * 所以这里短重试 3 次，第一次空结果时顺带拉一次首页把内容和会话热起来；仍为空再退回当前列表过滤。
     */
    private fun searchDramaRows(raw: String, limit: Int = 8): List<Series> {
        val base = normalizeDramaKeyword(raw)
        // “女主搞事业/不要霸总/甜宠”这类是题材口语，不是完整片名；
        // 不能按 >=3 字当片名只匹配标题，否则标签里明明有“大女主/甜宠”也搜不到。
        val themeLike =
            listOf(
                "大女主", "女主", "男主", "霸总", "甜宠", "虐", "爽剧", "逆袭",
                "复仇", "重生", "穿越", "古装", "悬疑", "玄幻", "都市", "爱情",
                "年代", "宫斗", "修仙", "萌宝", "闪婚", "离婚", "搞事业", "无cp",
            ).any { base.contains(it, ignoreCase = true) }
        val strictTitle = base.length >= 3 && !themeLike
        val keys = expandDramaKeywords(raw)
        val titleHits = linkedSetOf<Series>()
        val tagHits = linkedSetOf<Series>()
        keys.take(4).forEachIndexed { index, keyword ->
            repeat(if (index == 0) 2 else 1) { attempt ->
                val rows = runCatching { repository.search(keyword).items }.getOrDefault(emptyList())
                // 手机端短词（如“天命”）在短剧搜索里只回 1 部，但全内容搜索还有同名衍生剧。
                // 只在首个关键词、首次尝试时补一页，避免每个词都多打一次接口。
                val broadRows =
                    if (index == 0 && attempt == 0) {
                        runCatching { repository.searchAll(keyword).items }.getOrDefault(emptyList())
                    } else {
                        emptyList()
                    }
                (rows + broadRows).distinctBy { it.id }.forEach { series ->
                    // 完整片名（>=3 字）只认标题里包含整句的结果，避免“文盲修仙”被
                    // 服务端的模糊搜索带出一堆“寒门修仙/我是修仙大佬”。
                    val titleMatch =
                        if (strictTitle) series.title.contains(base, ignoreCase = true)
                        else keys.any { k -> series.title.contains(k, ignoreCase = true) }
                    if (titleMatch) {
                        titleHits += series
                    } else if (keys.any { k ->
                            series.tags.contains(k) || series.badge.contains(k)
                        }
                    ) {
                        tagHits += series
                    }
                }
                // 完整片名命中就先返回；短词/题材才继续补搜。
                if (strictTitle && titleHits.isNotEmpty()) return titleHits.take(limit)
                if (titleHits.size >= 3) return titleHits.take(limit)
                if (index == 0 && attempt == 0) runCatching { repository.home(1) }
                Thread.sleep(if (index == 0) 220L + attempt * 160L else 100L)
            }
        }
        if (tagHits.isNotEmpty()) return tagHits.take(limit)
        return catalog
            .filter { series ->
                if (strictTitle) series.title.contains(base)
                else keys.any { k -> series.title.contains(k) || series.tags.contains(k) || series.badge.contains(k) }
            }
            .take(limit)
    }

    /**
     * “肥宅减肥系列”这类口语不是片库里的完整标题，直接搜会空。
     * 先去掉“系列/题材/剧”等后缀，再补上片库常见写法（如“减肥系男神”），
     * 也把长句拆成几个短词，避免模型因为一个别名搜不到就说片库没有。
     */
    private fun expandDramaKeywords(raw: String): List<String> {
        val base = normalizeDramaKeyword(raw)
        val out = linkedSetOf(base)
        if (base.contains("减肥") || base.contains("肥宅")) {
            out += "减肥系男神"
            out += "减肥"
            out += "肥宅"
        }
        // 用户口语常把“谁让这个文盲修仙的”压成“文盲修仙”，补搜核心词。
        if (base.contains("文盲")) {
            out += "谁让这个文盲修仙的"
            out += "文盲"
        }
        if (base.contains("重生") && base.contains("八")) out += "重生八零"
        // 口语题材映射到片库常用标签：用户说“女主搞事业/不要霸总”，
        // 片库里对应的标签通常是“大女主/甜宠”，直接拿原话搜标题必然空。
        if (base.contains("搞事业") || base.contains("大女主") || base.contains("女主")) {
            out += "大女主"
        }
        if (base.contains("霸总") || base.contains("虐") || base.contains("甜")) {
            out += "甜宠"
        }
        if (base.contains("爽")) out += "爽剧"
        if (base.contains("双男主")) out += "双男主"
        if (base.length > 4) {
            base.split('·', '、', '，', ',', ' ', '　')
                .map { normalizeDramaKeyword(it) }
                .filter { it.length in 2..8 }
                .forEach { out += it }
        }
        return out.filter { it.length >= 2 }.take(4)
    }

    internal fun showAiFinder(seed: String? = null) {
        // 进面板先刷新云端历史和收藏，推荐才有“越看越准”的数据基础。
        if (cloudAccount.signedIn) {
            runCatching { cloudAccount.refreshHistory() }
            runCatching { cloudAccount.refreshFavorites() }
        }
        aiFinderDialog?.dismiss()
        aiAgent?.close()
        aiAgent = null
        if (xiaozhiOnline) {
            xiaozhiOnline = false
            paintAiEntryChip()
        }
        val dialog = Dialog(this)
        aiFinderDialog = dialog
        val sheet = column().apply {
            setPadding(dp(16), dp(12), dp(16), dp(12))
            background = TvStyle.shape(this@MainActivity, TvStyle.surface, TvStyle.outline, 20)
        }

        val header = column()
        val titleRow = row().apply { gravity = Gravity.CENTER_VERTICAL }
        titleRow.addView(
            text("小智 AI 找剧助手", 17f, white).apply {
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                typeface = TvType.strong
            },
            lp(0, -2).apply { weight = 1f },
        )
        titleRow.addView(
            text("✕", 16f, muted).apply {
                setPadding(dp(12), dp(4), 0, dp(4))
                isClickable = true
                setOnClickListener { dialog.dismiss() }
            }
        )
        header.addView(titleRow)
        val status =
            text("正在连接…", 11.5f, muted).apply {
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setPadding(0, dp(3), 0, 0)
            }
        header.addView(status, lp(-1, -2))
        sheet.addView(header)

        lateinit var activation: XiaozhiActivationCard
        var afterBound: () -> Unit = {}
        var connectNow: () -> Unit = {}
        activation =
            XiaozhiActivationCard(
                this,
                xiaozhiDevice,
                xiaozhiAccount,
                onLogin = {
                    showXiaozhiLogin {
                        activation.refresh()
                        afterBound()
                    }
                },
                onTutorial = {
                    showXiaozhiTutorial {
                        showXiaozhiLogin {
                            activation.refresh()
                            afterBound()
                        }
                    }
                },
                onBound = { afterBound() },
            )
        activation.render(xiaozhiDevice.stored())
        sheet.addView(activation, lp(-1, -2).apply { topMargin = dp(8); bottomMargin = dp(6) })

        // 用户一开始聊天就把大激活卡收成一条，别再占掉半个面板；绑定入口仍然一眼能看到。
        val miniActivation =
            text("设备待激活 · 点此用手机号登录并自动绑定", 11.5f, Color.parseColor("#FDBA74")).apply {
                gravity = Gravity.CENTER
                setPadding(dp(10), dp(5), dp(10), dp(5))
                background =
                    TvStyle.shape(
                        this@MainActivity,
                        Color.parseColor("#2A1A12"),
                        Color.parseColor("#7C3A1D"),
                        10,
                    )
                visibility = View.GONE
                isClickable = true
                setOnClickListener {
                    showXiaozhiLogin {
                        activation.refresh()
                        afterBound()
                    }
                }
            }
        sheet.addView(miniActivation, lp(-1, -2).apply { bottomMargin = dp(4) })

        afterBound = {
            activation.visibility = View.GONE
            miniActivation.visibility = View.GONE
            status.text = "已绑定，正在重新连接智能体…"
            status.setTextColor(muted)
            // 绑定完成后必须强制重连：旧 WebSocket 可能还停在 online/connecting，
            // 普通 reconnectNow 会被忽略，用户就会觉得“必须关掉 App 重开”。
            connectNow()
            // 用户在未绑定状态发的那句话不要丢：绑定完成后自动继续。
            val pending = aiPendingAfterBind
            aiPendingAfterBind = null
            if (!pending.isNullOrBlank()) {
                main.postDelayed({ aiSendText?.invoke(pending) }, 1200L)
            }
        }

        fun collapseActivation() {
            if (xiaozhiDevice.stored().bound) return
            if (activation.visibility == View.VISIBLE) {
                activation.visibility = View.GONE
                miniActivation.visibility = View.VISIBLE
            }
        }

        val chat = column().apply { setPadding(0, dp(6), 0, dp(6)) }
        val chatScroll =
            ScrollView(this).apply {
                isVerticalScrollBarEnabled = false
                isFillViewport = false
                addView(chat)
            }
        sheet.addView(chatScroll, lp(-1, 0).apply { weight = 1f })

        fun scrollDown() {
            chatScroll.post { chatScroll.fullScroll(View.FOCUS_DOWN) }
        }

        fun addBubble(
            value: String,
            mine: Boolean,
            system: Boolean = false,
            remember: Boolean = true,
        ): TextView {
            if (remember && value.isNotBlank()) {
                aiChatHistory.add(if (mine) "user" else "assistant", value, system)
            }
            val bubble =
                text(value, if (system) 11.5f else 13.5f, if (system) muted else white).apply {
                    setPadding(dp(11), dp(8), dp(11), dp(8))
                    background =
                        TvStyle.shape(
                            this@MainActivity,
                            if (mine) Color.parseColor("#3B2F63") else if (system) Color.TRANSPARENT else TvStyle.raised,
                            if (system) Color.TRANSPARENT else TvStyle.outline,
                            12,
                        )
                    maxWidth = dp(300)
                    setLineSpacing(dp(2f).toFloat(), 1f)
                }
            val line = row().apply {
                gravity = if (mine) Gravity.END else Gravity.START
                setPadding(0, dp(3), 0, dp(3))
            }
            line.addView(bubble)
            chat.addView(line, lp(-1, -2))
            scrollDown()
            return bubble
        }

        // 参考官方助手的“静默休眠”：4 分钟没互动，只加一条提示，不主动断 websocket，
        // 用户一说话就能继续，不用重新绑定或重连。
        var lastAiInteractionAt = System.currentTimeMillis()
        val aiIdleHint =
            Runnable {
                if (dialog.isShowing &&
                    System.currentTimeMillis() - lastAiInteractionAt >= 4 * 60 * 1000L
                ) {
                    runCatching { aiAgent?.stopSpeaking() }
                    addBubble(
                        "长时间没聊，我先眯一会儿。想找剧随时说话或打字，我在。",
                        false,
                        system = true,
                        remember = false,
                    )
                    scrollDown()
                }
            }
        fun touchAi() {
            lastAiInteractionAt = System.currentTimeMillis()
            main.removeCallbacks(aiIdleHint)
            main.postDelayed(aiIdleHint, 4 * 60 * 1000L)
        }
        touchAi()

        var cardTitlesForReply = emptyList<String>()

        /** 服务端偶尔会凭印象编一个剧名，和卡片对不上。选择句一律改成“第一部/第二部”。 */
        fun guardAssistantTitles(raw: String): String {
            if (cardTitlesForReply.isEmpty()) return raw
            return raw.replace(Regex("先看《[^》]+》还是《[^》]+》")) { match ->
                val quoted = Regex("《([^》]+)》").findAll(match.value).map { it.groupValues[1] }.toList()
                val allKnown = quoted.isNotEmpty() && quoted.all { q ->
                    cardTitlesForReply.any { t -> t == q || t.contains(q) || q.contains(t) }
                }
                if (allKnown) match.value else "先看第一部还是第二部？"
            }
        }

        fun addCards(rows: List<Series>, label: String) {
            if (rows.isEmpty()) return
            aiLastRows = rows.take(8)
            aiPendingPlay = null
            cardTitlesForReply = aiLastRows.map { it.title }
            aiMemory.rememberPushed(aiLastRows)
            addBubble(label.ifBlank { "找到 ${rows.size} 部，点封面直接看" }, false, system = true)

            // 参考小智官方助手的横向卡片：一屏能同时看到前几张，选“第几部”也对得上。
            val strip = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(dp(4), dp(4), dp(4), dp(8))
            }
            aiLastRows.forEach { series ->
                val card = column().apply {
                    isClickable = true
                    setOnClickListener {
                        dialog.dismiss()
                        playSeriesFromAi(series)
                    }
                }
                val coverWrap = FrameLayout(this)
                val cover = ImageView(this).apply {
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    clipToOutline = true
                    background = TvStyle.shape(this@MainActivity, bg, TvStyle.outline, 10)
                }
                if (series.cover.isNotBlank()) loadCover(cover, series.cover)
                coverWrap.addView(cover, FrameLayout.LayoutParams(dp(136), dp(184)))
                val playDot = text("▶", 13f, Color.WHITE).apply {
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    gravity = Gravity.CENTER
                    background = TvStyle.shape(this@MainActivity, accent, accent, 15)
                }
                coverWrap.addView(
                    playDot,
                    FrameLayout.LayoutParams(dp(30), dp(30), Gravity.END or Gravity.BOTTOM).apply {
                        rightMargin = dp(6)
                        bottomMargin = dp(6)
                    },
                )
                card.addView(coverWrap, lp(dp(136), dp(184)))
                card.addView(
                    text(series.title, 12.5f, white).apply {
                        maxLines = 2
                        minLines = 2
                        ellipsize = TextUtils.TruncateAt.END
                        setPadding(0, dp(5), 0, 0)
                    },
                    lp(dp(136), dp(38)),
                )
                card.addView(
                    text(series.badge.ifBlank { series.tags }.ifBlank { "唐三果" }, 10.5f, muted).apply {
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                    },
                    lp(dp(136), -2),
                )
                strip.addView(
                    card,
                    LinearLayout.LayoutParams(dp(136), -2).apply { rightMargin = dp(10) },
                )
            }
            val hsv = HorizontalScrollView(this).apply {
                isHorizontalScrollBarEnabled = false
                addView(strip)
            }
            chat.addView(hsv, lp(-1, dp(258)))
            scrollDown()
        }

        fun describe(rows: List<Series>, prefix: String): String {
            if (rows.isEmpty()) return "唐三果片库里没有找到匹配作品，换个题材或关键词再试。"
            val names = rows.map { it.title.trim() }.distinct().take(3).joinToString("；") { "《$it》" }
            return "$prefix 找到 ${rows.size} 部。可提到的片名（只能原样使用，最多点 3 个）：$names。" +
                "卡片已经展示了封面和集数，别逐条念标题；说完问一句“你想看哪一部？”。"
        }

        val host =
            object : XiaozhiAgent.ToolHost {
                override fun call(name: String, args: JSONObject): XiaozhiAgent.ToolResult {
                    // 工具返回前先取“上一轮”的上下文，再把本次结果写进记忆。
                    val context = aiMemory.contextLine()
                    val result = runCatching {
                        when (name) {
                            "self.drama.search" -> {
                                val raw = args.optString("keyword").trim().ifBlank { "热门" }
                                val keyword = normalizeDramaKeyword(raw)
                                var rows = searchDramaRows(raw)
                                if (rows.isEmpty() && keyword in setOf("热门", "推荐", "随便")) {
                                    rows = agentRecommend()
                                }
                                XiaozhiAgent.ToolResult(
                                    describe(rows, "搜索「$keyword」，"),
                                    rows,
                                    "搜索「$keyword」",
                                )
                            }
                            "self.drama.recommend" -> {
                                val rows = agentRecommend()
                                XiaozhiAgent.ToolResult(
                                    describe(rows, "按你的观看记录推荐，"),
                                    rows,
                                    "根据你的观看记录推荐",
                                )
                            }
                            "self.drama.trending" -> {
                                val rows = repository.rankPage(RankBoard.ALL).items.take(8)
                                XiaozhiAgent.ToolResult(describe(rows, "当前热播榜，"), rows, "当前热播榜")
                            }
                            "self.drama.play" -> {
                                val rawTitle = args.optString("title").trim().trim('《', '》', '“', '”', '"')
                                val generic = rawTitle in setOf(
                                    "", "播放", "播放吧", "播放一下", "继续", "继续播放",
                                    "接着播", "继续看", "随便", "一部", "一部短剧",
                                )
                                if (generic) {
                                    val last =
                                        cloudAccount.historyRows().firstOrNull()?.series
                                            ?: library.history().firstOrNull()?.series
                                            ?: repository.rankPage(RankBoard.ALL).items.firstOrNull()
                                    if (last == null) {
                                        XiaozhiAgent.ToolResult("还没有观看记录，片库也没拿到内容，先打开发现页选一部吧。")
                                    } else {
                                        XiaozhiAgent.ToolResult(
                                            "马上续播《${last.title}》。",
                                            listOf(last),
                                            "继续播放",
                                            openTitle = last.title,
                                        )
                                    }
                                } else {
                                    val found =
                                        runCatching { repository.search(normalizeDramaKeyword(rawTitle)).items.firstOrNull() }
                                            .getOrNull()
                                            ?: runCatching { repository.search(rawTitle).items.firstOrNull() }.getOrNull()
                                    if (found == null) {
                                        XiaozhiAgent.ToolResult("片库里没有找到《$rawTitle》，先确认剧名。")
                                    } else {
                                        XiaozhiAgent.ToolResult(
                                            "正在打开《${found.title}》并播放。",
                                            listOf(found),
                                            "为你打开《${found.title}》",
                                            openTitle = found.title,
                                        )
                                    }
                                }
                            }
                            "self.player.control" -> {
                                val requested = args.optString("action").trim().lowercase()
                                val episode = args.optInt("episode", 0)
                                val action = when (requested) {
                                    "play", "pause", "next", "previous", "repeat" -> requested
                                    "resume" -> "play"
                                    "episode" -> if (episode > 0) "episode:$episode" else "play"
                                    else -> "play"
                                }
                                val text = when {
                                    requested == "pause" -> "好，暂停。"
                                    requested == "next" -> "好，下一集。"
                                    requested == "previous" -> "好，上一集。"
                                    requested == "repeat" -> "好，从头重播。"
                                    requested == "episode" && episode > 0 -> "好，播放第 $episode 集。"
                                    else -> "好，继续播放。"
                                }
                                XiaozhiAgent.ToolResult(text, action = action)
                            }
                            "self.drama.continue_watching" -> {
                                val cloudRows = cloudAccount.historyRows().take(8)
                                val rows =
                                    if (cloudRows.isNotEmpty()) cloudRows.map { it.series }
                                    else library.history().take(8).map { it.series }
                                val detail =
                                    if (cloudRows.isNotEmpty())
                                        cloudRows.joinToString("；") { "《${it.series.title}》第${it.episodeIndex + 1}集" }
                                    else
                                        library.history().take(8).joinToString("；") {
                                            "《${it.series.title}》第${it.episodeIndex + 1}集"
                                        }
                                XiaozhiAgent.ToolResult(
                                    if (rows.isEmpty()) "还没有观看记录，先去发现页看一集吧。"
                                    else "上次没看完：$detail。已经显示成卡片，点一下继续看。",
                                    rows,
                                    "继续观看",
                                )
                            }
                            "self.drama.reservations" -> {
                                val local = reservations.active()
                                if (!cloudAccount.signedIn) {
                                    if (local.isEmpty()) {
                                        XiaozhiAgent.ToolResult("现在还没有预约的剧。在详情页点「云预约」，上线后这台设备会提醒你。")
                                    } else {
                                        XiaozhiAgent.ToolResult(
                                            "你本机预约了 ${local.size} 部：" + local.take(8).joinToString("；") { "《${it.title}》" } + "。",
                                            local.take(8).map { Series(it.id, it.title, it.cover) },
                                            "我的预约",
                                        )
                                    }
                                } else {
                                    cloudAccount.refreshReservations()
                                    var state = cloudAccount.reservationState(false)
                                    var spin = 0
                                    while (state.loading && spin < 12) {
                                        Thread.sleep(400)
                                        state = cloudAccount.reservationState(false)
                                        spin++
                                    }
                                    val rows = state.rows.take(8).map { it.series }
                                    XiaozhiAgent.ToolResult(
                                        if (rows.isEmpty()) state.message.ifBlank { "现在还没有预约的新剧。" }
                                        else "你预约了 ${rows.size} 部：${
                                            state.rows.take(8).joinToString("；") { "《${it.series.title}》" + it.publishText }
                                        }。",
                                        rows,
                                        "我的追剧 · 预约新剧",
                                    )
                                }
                            }
                            else -> XiaozhiAgent.ToolResult("未知工具：$name")
                        }
                    }.getOrElse { XiaozhiAgent.ToolResult("剧库工具执行失败：${it.message ?: "未知错误"}") }
                    aiMemory.noteToolCall(name, args, result)
                    return result.copy(text = aiMemory.withContext(context, result.text))
                }
            }

        // 上次关掉面板或重启 App 前聊过的内容，按原顺序恢复；卡片本身不重放，
        // 但“找到 N 部”等文字和每一句对话都在，接着聊不会像失忆。
        aiChatHistory.lines().takeLast(80).forEach { line ->
            addBubble(
                line.text,
                line.role == "user",
                system = line.system,
                remember = false,
            )
        }

        val connectBubble =
            addBubble(
                if (xiaozhiDevice.stored().bound) {
                    "正在连接绑定在 xiaozhi.me 的智能体…"
                } else {
                    "设备还没激活；先点下面“手机号登录激活”，绑定后我自动继续刚才的话。"
                },
                false,
                system = true,
                remember = false,
            )

        var online = false
        var speaking = false
        var unbound = false
        var unboundCode = ""
        var bindingPromptShown = false
        var recoveringAgent = false
        var recoverDeleted: (String) -> Unit = {}
        fun renderStatus() {
            val activationState = xiaozhiDevice.stored()
            status.text =
                when {
                    unbound -> "设备未绑定" + if (unboundCode.isNotBlank()) " · 验证码 $unboundCode" else ""
                    !online -> status.text
                    !activationState.bound -> "在线 · 设备待激活"
                    speaking -> "在线 · 正在播报"
                    else -> "在线 · 智能体可调用剧库"
                }
            status.setTextColor(
                when {
                    unbound -> Color.parseColor("#EF4444")
                    !online -> muted
                    !activationState.bound -> Color.parseColor("#F59E0B")
                    speaking -> Color.parseColor("#F59E0B")
                    else -> Color.parseColor("#16A34A")
                }
            )
            if (activationState.bound && !unbound) {
                activation.visibility = View.GONE
                miniActivation.visibility = View.GONE
            } else {
                activation.visibility = View.VISIBLE
                miniActivation.visibility = View.GONE
                activation.render(
                    if (unbound && unboundCode.isNotBlank()) activationState.copy(code = unboundCode, bound = false) else activationState
                )
            }
        }

        val agent =
            XiaozhiAgent(
                this,
                xiaozhiDevice,
                host,
                object : XiaozhiAgent.Listener {
                    override fun onStatus(text: String, connected: Boolean, error: Boolean) {
                        online = connected
                        if (xiaozhiOnline != connected) {
                            xiaozhiOnline = connected
                            paintAiEntryChip()
                        }
                        status.text = text
                        connectBubble.text = when {
                            error -> if (text.startsWith("连接") || text.startsWith("网络")) text else "连接失败：$text"
                            connected && xiaozhiDevice.stored().bound ->
                                "已连上 xiaozhi.me 智能体（${xiaozhiDevice.stored().deviceId}）"
                            connected ->
                                "已连上 xiaozhi 服务器；设备未绑定，智能体工具暂不可用，本机找剧仍可用。"
                            else -> text
                        }
                        status.setTextColor(
                            if (error) Color.parseColor("#EF4444") else if (connected) Color.parseColor("#16A34A") else muted
                        )
                        // 403 是“智能体被删/设备被解绑”的明确信号。面板已经开着时不用用户
                        // 关掉重开：直接换新设备身份、重建并绑定，再把提示词写回去。
                        if (!recoveringAgent && text.contains("原智能体已被删除")) {
                            recoverDeleted(text)
                        }
                        if (connected) {
                            unbound = false
                            unboundCode = ""
                            speaking = false
                            renderStatus()
                        }
                    }

                    override fun onTranscript(text: String) {
                        if (text.isBlank()) return
                        aiVoiceHeardAt = SystemClock.elapsedRealtime()
                        touchAi()
                        aiAssistantBubble = null
                        aiAssistantSeq++
                        aiMemory.addTurn("user", text)
                        aiChatHistory.add("user", text)
                        // 语音识别结果同样先走本机播放指令，避免服务端模型只回一句“正在播放”而不操作。
                        // 先处理“可以/播放/好”这种对待确认剧的回复，再走播放器控制。
                        // 否则“播放”会被当成播放器指令，选中的那一季反而不会播。
                        val handledPendingVoice = handlePendingConfirm(
                            text,
                            onPlay = { series -> playSeriesFromAi(series) },
                            onSay = { message ->
                                addBubble(message, false, system = true)
                                speakOut(message)
                                scrollDown()
                            },
                        )
                        if (handledPendingVoice) {
                            aiSuppressServerUntil = System.currentTimeMillis() + 8_000L
                            runCatching { aiAgent?.stopSpeaking() }
                            return
                        }
                        if (handleLocalPick(
                                text,
                                onPlay = { series -> playSeriesFromAi(series) },
                                onSay = { message ->
                                    addBubble(message, false, system = true)
                                    speakOut(message)
                                    scrollDown()
                                },
                            )
                        ) {
                            aiSuppressServerUntil = System.currentTimeMillis() + 8_000L
                            runCatching { aiAgent?.stopSpeaking() }
                            return
                        }
                        if (handleLocalPlayerCommand(text)) {
                            if (aiFinderDialog?.isShowing == true && screen == "player") {
                                addBubble(text, true)
                                scrollDown()
                            }
                            return
                        }
                        // 语音也是主入口：选季、搜剧名都在本机先接住。
                        // 接住后短暂忽略服务端回复，并停掉这次服务端语音，避免同一句回两遍。
                        val handledVoiceLocal =
                            handleLocalSeason(
                                text,
                                onCards = { rows, title ->
                                    addCards(rows, title)
                                    scrollDown()
                                },
                                onSay = { message ->
                                    addBubble(message, false, system = true)
                                    speakOut(message)
                                    scrollDown()
                                },
                            ) ||
                                handleLocalDramaIntent(
                                    text,
                                    onCards = { rows, title ->
                                        addCards(rows, title)
                                        scrollDown()
                                    },
                                    onSuggest = { message ->
                                        addBubble(message, false, system = true)
                                        speakOut(message)
                                        scrollDown()
                                    },
                                    onEmpty = { message ->
                                        addBubble(message, false, system = true)
                                        speakOut(message)
                                        scrollDown()
                                    },
                                    onAck = { message ->
                                        addBubble(message, false, system = true)
                                        scrollDown()
                                    },
                                )
                        if (handledVoiceLocal) {
                            aiSuppressServerUntil = System.currentTimeMillis() + 8_000L
                            runCatching { aiAgent?.stopSpeaking() }
                        }
                    }

                    override fun onAssistant(text: String, done: Boolean) {
                        if (System.currentTimeMillis() < aiSuppressServerUntil) return
                        if (done) {
                            // 服务端可能按句发 stop；先等 1.4 秒，下一句很快到达就继续并到同一个气泡，
                            // 避免一段回复被切成七八条，读起来像机器人在一句一句蹦。
                            val bubble = aiAssistantBubble ?: return
                            val seq = ++aiAssistantSeq
                            main.postDelayed({
                                if (seq != aiAssistantSeq || aiAssistantBubble !== bubble) return@postDelayed
                                bubble.text.toString().removePrefix("小智：").takeIf { it.isNotBlank() }
                                    ?.let {
                                        aiMemory.addTurn("assistant", it)
                                        aiChatHistory.add("assistant", it)
                                    }
                                aiAssistantBubble = null
                            }, 1400L)
                            return
                        }
                        if (text.isBlank()) return
                        val lower = text.lowercase()
                        if ("please log in" in lower || "verification code" in lower ||
                            "登录控制台" in text || "添加设备" in text
                        ) {
                            val code = Regex("\\d{6}").find(text)?.value.orEmpty()
                            unbound = true
                            unboundCode = code
                            // 服务端已经明确说设备没绑，本地“已绑定”标记不能继续挡着激活卡。
                            xiaozhiDevice.markUnbound(code)
                            renderStatus()
                            if (bindingPromptShown) return
                            bindingPromptShown = true
                            val hint = addBubble(
                                "这台设备还没绑定到你的小智账号。设备码 ${xiaozhiDevice.stored().deviceId}" +
                                    (if (code.isNotBlank()) "，验证码 $code" else "") +
                                    "。点这里打开绑定面板，登录 xiaozhi.me 添加设备后再试。",
                                false,
                                system = true,
                                remember = false,
                            )
                            hint.setOnClickListener { showXiaozhiPanel() }
                            scrollDown()
                            return
                        }
                        aiAssistantSeq++
                        val now = System.currentTimeMillis()
                        val bubble =
                            aiAssistantBubble?.takeIf { now - aiAssistantAt <= 4000L }
                                ?: addBubble("小智：", false).also { aiAssistantBubble = it }
                        aiAssistantAt = now
                        bubble.text = bubble.text.toString() + guardAssistantTitles(text)
                        scrollDown()
                        // 真实会话的服务端 Opus 语音已是主播报，系统 TTS 只会在没有音频时兜底。
                        if (!online) speakOut(text)
                    }

                    override fun onSpeaking(value: Boolean) {
                        speaking = value
                        if (online) renderStatus()
                    }

                    override fun onServerAudio(active: Boolean) {
                        if (active && System.currentTimeMillis() < aiSuppressServerUntil) {
                            aiServerAudio = false
                            runCatching { aiAgent?.stopSpeaking() }
                            return
                        }
                        aiServerAudio = active
                        if (active) runCatching { ttsEngine?.stop() }
                    }

                    override fun onCards(rows: List<Series>, label: String) {
                        if (System.currentTimeMillis() < aiSuppressServerUntil) return
                        addCards(rows, label)
                    }

                    override fun onOpen(title: String) {
                        dialog.dismiss()
                        Thread {
                            val found =
                                runCatching { repository.search(title).items.firstOrNull() }.getOrNull()
                            runOnUiThread {
                                if (found != null) {
                                    aiMemory.rememberOpened(found)
                                    openDetail(found, resume = true, fromPhone = phoneUi())
                                } else {
                                    Toast.makeText(this@MainActivity, "没有找到《$title》", Toast.LENGTH_SHORT).show()
                                }
                            }
                        }.start()
                    }

                    override fun onPlayerAction(action: String) {
                        if (System.currentTimeMillis() - lastLocalPlayerActionAt < 4_000) return
                        dialog.dismiss()
                        aiPlayerAction(action)
                    }
                },
            )
        aiAgent = agent
        connectNow = { agent.reconnectNow(force = true) }

        fun showAiActionSheet(
            title: String,
            actions: List<Pair<String, () -> Unit>>,
            footerLabel: String? = null,
            onFooter: (() -> Unit)? = null,
        ) {
            val help = Dialog(this)
            val sheet = column().apply {
                setPadding(dp(20), dp(16), dp(20), dp(12))
                background = TvStyle.shape(this@MainActivity, TvStyle.surface, TvStyle.outline, 20)
            }
            val head = row().apply { gravity = Gravity.CENTER_VERTICAL }
            head.addView(
                text(title, 16f, white).apply { typeface = TvType.strong },
                lp(0, -2).apply { weight = 1f },
            )
            head.addView(
                text("✕", 15f, muted).apply {
                    setPadding(dp(12), dp(4), 0, dp(4))
                    isClickable = true
                    setOnClickListener { help.dismiss() }
                }
            )
            sheet.addView(head)
            actions.forEach { (label, action) ->
                sheet.addView(
                    text(label, 14f, white).apply {
                        gravity = Gravity.CENTER_VERTICAL
                        setPadding(dp(14), 0, dp(14), 0)
                        background = TvStyle.shape(this@MainActivity, TvStyle.raised, TvStyle.outline, 12)
                        isClickable = true
                        setOnClickListener {
                            help.dismiss()
                            action()
                        }
                    },
                    lp(-1, dp(48)).apply { topMargin = dp(6) },
                )
            }
            if (footerLabel != null && onFooter != null) {
                sheet.addView(
                    text(footerLabel, 10.5f, muted).apply {
                        gravity = Gravity.CENTER
                        setPadding(0, dp(10), 0, dp(2))
                        isClickable = true
                        setOnClickListener {
                            help.dismiss()
                            onFooter()
                        }
                    },
                    lp(-1, -2),
                )
            }
            sheet.addView(
                text("取消", 12f, muted).apply {
                    gravity = Gravity.CENTER
                    setPadding(0, dp(12), 0, dp(4))
                    isClickable = true
                    setOnClickListener { help.dismiss() }
                },
                lp(-1, -2),
            )
            help.setContentView(sheet)
            help.window?.apply {
                setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
                setGravity(Gravity.BOTTOM)
                setLayout(-1, -2)
            }
            help.show()
        }

        fun confirmResetBinding() {
            val confirm = Dialog(this)
            val box = column().apply {
                setPadding(dp(20), dp(18), dp(20), dp(14))
                background = TvStyle.shape(this@MainActivity, TvStyle.surface, TvStyle.outline, 20)
            }
            box.addView(
                text("重置设备绑定标识？", 16f, white).apply { typeface = TvType.strong }
            )
            box.addView(
                text(
                    "会生成一套新的设备 MAC，当前设备在小智账号里的绑定会失效，" +
                        "需要到 xiaozhi.me 重新添加。只是重新连接的话，不用点这里。",
                    12f,
                    muted,
                ).apply { setPadding(0, dp(8), 0, dp(12)) }
            )
            val buttons = row().apply { gravity = Gravity.END }
            buttons.addView(
                text("取消", 13f, muted).apply {
                    setPadding(dp(16), dp(10), dp(16), dp(10))
                    isClickable = true
                    setOnClickListener { confirm.dismiss() }
                }
            )
            buttons.addView(
                text("重置并重新绑定", 13f, Color.WHITE).apply {
                    setPadding(dp(14), dp(10), dp(14), dp(10))
                    background = TvStyle.shape(this@MainActivity, Color.parseColor("#B42318"), Color.parseColor("#B42318"), 12)
                    isClickable = true
                    setOnClickListener {
                        confirm.dismiss()
                        dialog.dismiss()
                        Toast.makeText(this@MainActivity, "正在生成新的设备码…", Toast.LENGTH_SHORT).show()
                        xiaozhiDevice.reset { state ->
                            runOnUiThread {
                                Toast.makeText(
                                    this@MainActivity,
                                    "新设备码 ${state.code.ifBlank { "已生成" }}，请重新绑定",
                                    Toast.LENGTH_LONG,
                                ).show()
                                showXiaozhiPanel()
                            }
                        }
                    }
                },
                lp(-2, -2).apply { leftMargin = dp(8) },
            )
            box.addView(buttons, lp(-1, -2))
            confirm.setContentView(box)
            confirm.window?.apply {
                setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
                setGravity(Gravity.CENTER)
                setLayout((resources.displayMetrics.widthPixels * 0.88f).toInt(), -2)
            }
            confirm.show()
        }

        fun showAiAdvancedMenu() {
            showAiActionSheet(
                "高级操作",
                listOf(
                    "清空本次对话" to {
                        aiMemory.clearChat()
                        aiChatHistory.clear()
                        chat.removeAllViews()
                        aiAssistantBubble = null
                        aiLastRows = emptyList()
                        aiPendingPlay = null
                        cardTitlesForReply = emptyList()
                        addBubble("对话已清空，设备绑定还在。", false, system = true, remember = false)
                        scrollDown()
                    },
                    "重置设备绑定标识（需重新绑定）" to { confirmResetBinding() },
                ),
            )
        }

        fun showAiHelpMenu() {
            showAiActionSheet(
                "小智助手",
                listOf(
                    "查看配对使用教程" to {
                        showXiaozhiTutorial {
                            showXiaozhiLogin {
                                activation.refresh()
                                afterBound()
                            }
                        }
                    },
                    "重新连接小智" to {
                        status.text = "正在重新连接…"
                        status.setTextColor(Color.parseColor("#F59E0B"))
                        online = false
                        agent.reconnectNow()
                    },
                ),
                footerLabel = "高级：清空对话 / 重置绑定",
                onFooter = { showAiAdvancedMenu() },
            )
        }

        // 头部只留“？”和“…”两个入口；清空/重置收进“…”里的高级操作，避免误点。
        titleRow.addView(
            text("?", 15f, muted).apply {
                setPadding(dp(10), dp(4), dp(6), dp(4))
                gravity = Gravity.CENTER
                isClickable = true
                setOnClickListener {
                    showXiaozhiTutorial {
                        showXiaozhiLogin {
                            activation.refresh()
                            afterBound()
                        }
                    }
                }
            },
            titleRow.childCount - 1,
            lp(-2, -2),
        )
        titleRow.addView(
            text("⋯", 17f, muted).apply {
                setPadding(dp(10), dp(4), dp(6), dp(4))
                gravity = Gravity.CENTER
                isClickable = true
                setOnClickListener { showAiHelpMenu() }
            },
            titleRow.childCount - 1,
            lp(-2, -2),
        )
        // 控制台智能体被删掉后，本机不能一直停在“已绑定，正在连接”。
        // 发现本地记住的智能体不存在：清本地绑定标记、换一套设备身份、重新取激活码，
        // 账号里没智能体就自动建一个并绑上，用户不需要再去控制台手动操作。
        fun recoverDeletedAgent(reason: String) {
            if (recoveringAgent) return
            recoveringAgent = true
            runOnUiThread {
                status.text = "原智能体已被删除，正在重新生成激活码…"
                status.setTextColor(Color.parseColor("#F59E0B"))
                activation.showDeleted()
                miniActivation.visibility = View.GONE
                Toast.makeText(
                    this@MainActivity,
                    "检测到原智能体已删除，正在自动重新激活",
                    Toast.LENGTH_LONG,
                ).show()
            }
            xiaozhiAccount.forgetBoundAgent()
            xiaozhiDevice.reset { fresh ->
                if (fresh.code.isBlank()) {
                    recoveringAgent = false
                    runOnUiThread {
                        activation.showDeletedReady("⚠ 原智能体已被删除，新激活码生成失败，点“立即检测一次”重试")
                        status.text =
                            "重新生成激活码失败：${fresh.error.ifBlank { "请点“立即检测一次”重试" }}"
                        status.setTextColor(Color.parseColor("#F59E0B"))
                        activation.refresh()
                    }
                    return@reset
                }
                val bind = xiaozhiAccount.bindDevice(fresh.code)
                if (bind.ok) {
                    xiaozhiDevice.markBound()
                    runCatching { xiaozhiAccount.ensureAgentPrompt() }
                    runOnUiThread {
                        Toast.makeText(
                            this@MainActivity,
                            "已自动重新激活，并写入找剧提示词",
                            Toast.LENGTH_LONG,
                        ).show()
                        activation.refresh()
                        afterBound()
                    }
                } else {
                    recoveringAgent = false
                    runOnUiThread {
                        activation.showDeletedReady()
                        status.text = "已生成新激活码，点“一键重新激活”再试：${bind.message}"
                        status.setTextColor(Color.parseColor("#F59E0B"))
                        activation.refresh()
                    }
                }
            }
        }
        recoverDeleted = { reason -> recoverDeletedAgent(reason) }

        // 已登录的账号：打开面板时先确认智能体还在，再同步找剧提示词。
        if (xiaozhiAccount.signedIn()) {
            Thread {
                when (val health = xiaozhiAccount.verifyBinding()) {
                    "没有智能体", "绑定已失效" -> recoverDeletedAgent(health)
                    "正常" -> {
                        val result = xiaozhiAccount.ensureAgentPrompt()
                        if (result.startsWith("提示词同步失败")) {
                            runOnUiThread {
                                Toast.makeText(
                                    this@MainActivity,
                                    "小智提示词没同步上：${result.removePrefix("提示词同步失败：")}",
                                    Toast.LENGTH_LONG,
                                ).show()
                            }
                        }
                    }
                }
            }.start()
        }
        aiSendText = { value ->
            val clean = value.trim()
            if (clean.isNotEmpty()) {
                touchAi()
                runCatching { ttsEngine?.stop() }
                aiAssistantBubble = null
                aiServerAudio = false
                collapseActivation()
                val echoed = !aiSuppressEchoOnce
                aiSuppressEchoOnce = false
                if (echoed) {
                    aiMemory.addTurn("user", clean)
                    addBubble(clean, true)
                }
                if (!xiaozhiDevice.stored().bound) {
                    // 刚打开面板时本地“已绑定”标记可能还没刷新回来，不能立刻判成未绑定。
                    // 先向官方确认一次：真绑定了就继续这句；确实没绑再出绑定卡片。
                    status.text = "正在确认绑定状态…"
                    xiaozhiDevice.refresh { state ->
                        runOnUiThread {
                            if (state.bound) {
                                aiSuppressEchoOnce = true
                                aiSendText?.invoke(clean)
                            } else {
                                // 这句话先存着，绑定成功后 afterBound 会自动接着执行。
                                aiPendingAfterBind = clean
                                addBubble(
                                    "这台设备还没绑定小智。先点上面的“手机号登录激活”，绑定好我马上接着帮你办，不用再说一遍。",
                                    false,
                                    system = true,
                                    remember = false,
                                )
                                activation.visibility = View.VISIBLE
                                miniActivation.visibility = View.GONE
                                status.text = "设备未绑定 · 先登录绑定，绑定后自动继续"
                                status.setTextColor(Color.parseColor("#F59E0B"))
                                scrollDown()
                            }
                        }
                    }
                } else {
                    // 如果上一轮刚选好季，“可以/播放”必须先确认这一季。
                    // 否则 handleLocalReference 会拿上一轮讨论的第七季当目标，先打开第七季，
                    // 随后 handlePendingConfirm 再打开第一季，两个详情竞争，画面就串季了。
                    val handledPending =
                        handlePendingConfirm(
                            clean,
                            onPlay = { series -> playSeriesFromAi(series) },
                            onSay = { message ->
                                addBubble(message, false, system = true)
                                speakOut(message)
                                scrollDown()
                            },
                        )
                    if (!handledPending) {
                        val handledPick =
                            handleLocalPick(
                                clean,
                                onPlay = { series -> playSeriesFromAi(series) },
                                onSay = { message ->
                                    addBubble(message, false, system = true)
                                    scrollDown()
                                },
                            )
                        if (!handledPick) {
                        // 再解“换一部/刚才那部”，然后走播放指令和题材兜底。
                        val handledReference =
                            handleLocalReference(
                                clean,
                                onCards = { rows, title ->
                                    addCards(rows, title)
                                    scrollDown()
                                },
                                onSay = { message ->
                                    addBubble(message, false, system = true)
                                    scrollDown()
                                },
                                onPlay = { title -> playTitleFromAi(title) },
                            )
                        if (!handledReference) {
                            val handledSeason =
                                handleLocalSeason(
                                    clean,
                                    onCards = { rows, title ->
                                        addCards(rows, title)
                                        scrollDown()
                                    },
                                    onSay = { message ->
                                        addBubble(message, false, system = true)
                                        speakOut(message)
                                        scrollDown()
                                    },
                                )
                            if (!handledSeason && !handleLocalPlayerCommand(clean)) {
                                // 题材/榜单/猜你喜欢也先在本机出结果，避免手机端智能体没调工具时只回“没搜到”。
                                val handledDrama =
                                    handleLocalDramaIntent(
                                        clean,
                                        onCards = { rows, title ->
                                            addCards(rows, title)
                                            scrollDown()
                                        },
                                        onSuggest = { message ->
                                            addBubble(message, false, system = true)
                                            speakOut(message)
                                            scrollDown()
                                        },
                                        onEmpty = { message ->
                                            addBubble(message, false, system = true)
                                            speakOut(message)
                                            scrollDown()
                                        },
                                        onAck = { message ->
                                            addBubble(message, false, system = true)
                                            scrollDown()
                                        },
                                    )
                                if (!handledDrama) agent.send(clean)
                            }
                        }
                        }
                    }
                }
            }
        }

        val input =
            EditText(this).apply {
                hint = "懒得说话？在这里打一句也行"
                setSingleLine(true)
                textSize = UiType.BODY
                setTextColor(white)
                setHintTextColor(muted)
                setPadding(dp(12), dp(9), dp(12), dp(9))
                background = TvStyle.shape(this@MainActivity, TvStyle.raised, TvStyle.outline, 12)
                imeOptions = EditorInfo.IME_ACTION_SEND
                setOnEditorActionListener { _, actionId, _ ->
                    if (actionId == EditorInfo.IME_ACTION_SEND) {
                        aiSendText?.invoke(text.toString())
                        text.clear()
                        true
                    } else {
                        false
                    }
                }
            }
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        val textRow =
            row().apply {
                visibility = View.GONE
                addView(input, lp(0, -2).apply { weight = 1f })
                addView(
                    aiChip("发送") {
                        aiSendText?.invoke(input.text.toString())
                        input.text.clear()
                    },
                    lp(dp(54), dp(44)).apply { leftMargin = dp(8) },
                )
            }
        val keyboardButton =
            aiChip("⌨") {}.apply {
                textSize = UiType.snap(18f)
                background = TvStyle.shape(this@MainActivity, TvStyle.raised, TvStyle.outline, 12)
            }
        val voiceButton =
            VoiceWaveTextView(this).apply {
                text = "🎙  按住 说话"
                textSize = UiType.snap(14.5f)
                setTextColor(white)
                gravity = Gravity.CENTER
                typeface = TvType.strong
                setPadding(dp(10), dp(12), dp(10), dp(12))
                background = TvStyle.shape(this@MainActivity, Color.parseColor("#F05245"), Color.parseColor("#F05245"), 24)
                isClickable = true
                isLongClickable = false
                contentDescription = "按住说话，上滑取消"
            }
        val voiceRed = Color.parseColor("#F05245")
        val voiceGray = Color.parseColor("#7A7F8A")
        var textMode = false
        var voiceActive = false
        var voiceDownY = 0f
        var voiceCancel = false
        fun paintVoiceButton() {
            voiceButton.text =
                if (voiceCancel) "↩  松开取消"
                else "🎙  松开发送 · 上滑取消"
            voiceButton.background =
                TvStyle.shape(
                    this@MainActivity,
                    if (voiceCancel) voiceGray else voiceRed,
                    if (voiceCancel) voiceGray else voiceRed,
                    24,
                )
        }
        val voiceMeter =
            object : Runnable {
                override fun run() {
                    if (!voiceActive) return
                    voiceButton.setLevel(agent.micLevel())
                    voiceButton.postDelayed(this, 50)
                }
            }
        fun stopVoiceNow(cancel: Boolean = false) {
            if (!voiceActive) return
            voiceActive = false
            voiceCancel = false
            voiceButton.removeCallbacks(voiceMeter)
            voiceButton.setTalking(false)
            voiceButton.text = "🎙  按住 说话"
            voiceButton.background =
                TvStyle.shape(this@MainActivity, voiceRed, voiceRed, 24)
            voiceButton.performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP)
            if (cancel) {
                agent.cancelVoice()
            } else {
                agent.stopVoice()
                val pressedAt = aiVoicePressedAt
                main.postDelayed({
                    if (aiVoiceHeardAt < pressedAt) {
                        Toast.makeText(
                            this@MainActivity,
                            "没收到语音识别结果：可能麦克风被占用或网络没通，可以先打字，或再按一次",
                            Toast.LENGTH_LONG,
                        ).show()
                        DebugLog.add("语音", "松手 9 秒无识别结果")
                    }
                }, 9_000L)
            }
        }
        fun showTextMode(on: Boolean) {
            textMode = on
            textRow.visibility = if (on) View.VISIBLE else View.GONE
            if (on) {
                input.requestFocus()
                input.post {
                    imm.showSoftInput(input, InputMethodManager.SHOW_IMPLICIT)
                    scrollDown()
                }
            } else {
                imm.hideSoftInputFromWindow(input.windowToken, 0)
                input.clearFocus()
            }
        }
        keyboardButton.setOnClickListener {
            if (textMode) {
                showTextMode(false)
            } else {
                keyboardButton.isSelected = true
                showTextMode(true)
            }
        }
        // 按住说话：按下开始录音，松手发送；按住期间在按钮上向上滑过阈值即取消。
        val voiceCancelDistance = dp(56).toFloat()
        fun beginVoiceUi(anchorY: Float) {
            voiceActive = true
            voiceCancel = false
            voiceDownY = anchorY
            voiceButton.isPressed = true
            voiceButton.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
            voiceButton.setTalking(true)
            voiceButton.setLevel(0f)
            paintVoiceButton()
            voiceButton.removeCallbacks(voiceMeter)
            voiceButton.post(voiceMeter)
            if (textMode) showTextMode(false)
        }
        voiceButton.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    if (!voiceActive) {
                        if (!PermissionGate.granted(this@MainActivity, PermissionGate.Kind.AUDIO)) {
                            ensurePermission(PermissionGate.Kind.AUDIO) {}
                            Toast.makeText(this@MainActivity, "允许录音后，再按住说话", Toast.LENGTH_SHORT).show()
                        } else if (agent.startVoice()) {
                            aiVoicePressedAt = SystemClock.elapsedRealtime()
                            beginVoiceUi(event.y)
                        } else {
                            // 刚停掉播报时 AudioRecord 有时要缓一拍，250ms 后重试一次再判失败。
                            val firstError = agent.lastVoiceError ?: "语音未就绪"
                            voiceButton.text = "🎙  正在开麦…"
                            main.postDelayed({
                                if (voiceActive || !dialog.isShowing) return@postDelayed
                                if (agent.startVoice()) {
                                    aiVoicePressedAt = SystemClock.elapsedRealtime()
                                    beginVoiceUi(voiceButton.height / 2f)
                                } else {
                                    val why = agent.lastVoiceError ?: firstError
                                    DebugLog.add("语音", "两次开麦失败：$why")
                                    voiceButton.setTalking(false)
                                    voiceButton.text = "🎙  按住 说话"
                                    Toast.makeText(
                                        this@MainActivity,
                                        "语音没接通（$why），改用系统语音识别",
                                        Toast.LENGTH_LONG,
                                    ).show()
                                    startRemoteVoice { heard -> if (heard.isNotBlank()) aiSendText?.invoke(heard) }
                                }
                            }, 260L)
                        }
                    }
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!voiceActive) false
                    else {
                        val armed = voiceDownY - event.y >= voiceCancelDistance
                        if (armed != voiceCancel) {
                            voiceCancel = armed
                            v.performHapticFeedback(
                                if (armed) android.view.HapticFeedbackConstants.LONG_PRESS
                                else android.view.HapticFeedbackConstants.KEYBOARD_TAP,
                            )
                            paintVoiceButton()
                        }
                        true
                    }
                }
                MotionEvent.ACTION_UP -> {
                    v.isPressed = false
                    if (voiceActive) stopVoiceNow(cancel = voiceCancel)
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    v.isPressed = false
                    if (voiceActive) stopVoiceNow(cancel = true)
                    true
                }
                else -> false
            }
        }

        fun ask(value: String) {
            aiSendText?.invoke(value)
        }

        val chipsRow =
            row().apply {
                addView(aiChip("✦ 按口味推荐") { ask("根据我平时的口味推荐几部短剧") },
                    lp(0, -2).apply { weight = 1f; rightMargin = dp(6) })
                addView(aiChip("🔥 热门榜单") { ask("热门榜单") }, lp(0, -2).apply { weight = 1f; rightMargin = dp(6) })
                addView(aiChip("◷ 继续观看") { ask("继续观看") }, lp(0, -2).apply { weight = 1f; rightMargin = dp(6) })
                addView(aiChip("📅 我的追剧") { ask("我的预约") }, lp(0, -2).apply { weight = 1f })
            }
        sheet.addView(chipsRow, lp(-1, -2).apply { topMargin = dp(6); bottomMargin = dp(6) })
        sheet.addView(textRow, lp(-1, -2).apply { bottomMargin = dp(8) })
        sheet.addView(
            row().apply {
                addView(keyboardButton, lp(dp(48), dp(48)))
                addView(voiceButton, lp(0, dp(48)).apply { weight = 1f; leftMargin = dp(8) })
            },
            lp(-1, -2),
        )
        val hintRow =
            text("按住 🎙 说话，松开发送，在按钮上向上滑即取消；点 ⌨ 才出现输入框。语音走小智，回复优先播服务端语音。", 10.5f, muted)
                .apply { setPadding(0, dp(7), 0, 0) }
        sheet.addView(hintRow)

        // 关键：Dialog 必须是全屏窗口 + ADJUST_RESIZE，不能再用固定 86% 高度。
        // 固定高度会让系统只“盖”键盘而不缩小窗口，底部输入条永远被盖住。
        // 这里用一层全屏 FrameLayout，面板靠顶部 14% 留白 + 底部贴边；键盘弹出时窗口缩短，
        // 面板自然从底部被顶起来，输入框始终在键盘上方。
        val panelRoot =
            FrameLayout(this).apply {
                setBackgroundColor(Color.TRANSPARENT)
                addView(
                    sheet,
                    FrameLayout.LayoutParams(-1, -1).apply {
                        topMargin = (resources.displayMetrics.heightPixels * 0.14f).toInt()
                    },
                )
            }
        // ADJUST_RESIZE 在部分小米/输入法上不缩短 Dialog 窗口，这里再兜一层：
        // 如果窗口高度没变、IME 仍报高度，就把面板底部垫到键盘上方。
        val sheetBaseBottom = sheet.paddingBottom
        ViewCompat.setOnApplyWindowInsetsListener(panelRoot) { view, insets ->
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
            val fullHeight = resources.displayMetrics.heightPixels
            val windowResized = view.height in 1 until (fullHeight - dp(80))
            val extra = if (!windowResized && ime > 0) ime else 0
            val wanted = sheetBaseBottom + extra
            if (sheet.paddingBottom != wanted) {
                sheet.setPadding(sheet.paddingLeft, sheet.paddingTop, sheet.paddingRight, wanted)
            }
            // 键盘弹出后把面板顶部留白压到最小、收起激活卡与提示行，聊天记录才能露出来。
            val baseTop = (resources.displayMetrics.heightPixels * 0.14f).toInt()
            val wantedTop = if (ime > 0) dp(20) else baseTop
            val sheetLp = sheet.layoutParams as? FrameLayout.LayoutParams
            if (sheetLp != null && sheetLp.topMargin != wantedTop) {
                sheetLp.topMargin = wantedTop
                sheet.layoutParams = sheetLp
            }
            hintRow.visibility = if (ime > 0) View.GONE else View.VISIBLE
            if (ime > 0) {
                collapseActivation()
                chatScroll.post { chatScroll.fullScroll(View.FOCUS_DOWN) }
            }
            insets
        }
        // 键盘弹出时窗口会缩短，但顶部 14% 留白 + 固定输入区会把聊天区挤成一条。
        // 这里直接盯 panelRoot 的实际高度：一旦被键盘压矮，就切成紧凑布局（顶部留白 8dp、隐藏提示行）。
        val baseTop = (resources.displayMetrics.heightPixels * 0.14f).toInt()
        fun applyImeCompact(compact: Boolean) {
            val lp = sheet.layoutParams as? FrameLayout.LayoutParams ?: return
            val target = if (compact) dp(8) else baseTop
            if (lp.topMargin != target) {
                lp.topMargin = target
                sheet.layoutParams = lp
            }
            hintRow.visibility = if (compact) View.GONE else View.VISIBLE
            chipsRow.visibility = if (compact) View.GONE else View.VISIBLE
            if (compact) {
                collapseActivation()
                chatScroll.post { chatScroll.fullScroll(View.FOCUS_DOWN) }
            }
        }
        val compactWatcher =
            android.view.ViewTreeObserver.OnGlobalLayoutListener {
                val height = panelRoot.height
                val full = resources.displayMetrics.heightPixels
                applyImeCompact(height in 1 until (full - dp(120)))
            }
        panelRoot.viewTreeObserver.addOnGlobalLayoutListener(compactWatcher)
        dialog.setContentView(panelRoot, ViewGroup.LayoutParams(-1, -1))
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setGravity(Gravity.BOTTOM)
            setSoftInputMode(
                WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or
                    WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN
            )
            setLayout(-1, -1)
        }
        var activationPoll: Runnable? = null
        dialog.setOnDismissListener {
            runCatching { panelRoot.viewTreeObserver.removeOnGlobalLayoutListener(compactWatcher) }
            stopVoiceNow(cancel = true)
            activationPoll?.let { main.removeCallbacks(it) }
            main.removeCallbacks(aiIdleHint)
            runCatching { imm.hideSoftInputFromWindow(input.windowToken, 0) }
            agent.close()
            if (aiFinderDialog === dialog) {
                aiAssistantBubble?.text?.toString()?.removePrefix("小智：")?.takeIf { it.isNotBlank() }
                    ?.let { aiChatHistory.add("assistant", it) }
                aiFinderDialog = null
                aiAgent = null
                aiSendText = null
                aiAssistantBubble = null
            }
            runCatching { ttsEngine?.stop() }
        }
        ensureTts()
        status.setOnClickListener { agent.reconnectNow() }
        dialog.show()
        activationPoll =
            object : Runnable {
                override fun run() {
                    if (!dialog.isShowing) return
                    if (activation.visibility != View.VISIBLE && miniActivation.visibility != View.VISIBLE) return
                    xiaozhiDevice.refresh { state ->
                        runOnUiThread {
                            if (dialog.isShowing) {
                                activation.render(state)
                                if (state.bound) {
                                    miniActivation.visibility = View.GONE
                                    status.text = "已绑定，正在连接智能体…"
                                    if (!online) agent.connect()
                                }
                            }
                        }
                    }
                    main.postDelayed(this, 7000)
                }
            }
        activationPoll?.let { main.postDelayed(it, 2500) }
        if (xiaozhiDevice.stored().bound) {
            agent.connect()
        } else {
            status.text = "设备待激活 · 绑定后自动连接"
        }
        if (seed != null) aiSendText?.invoke(seed)
    }

    /**
     * 小智面板里的本机播放指令。用户只说“播放”时不再绕到服务端等模型确认，
     * 直接续播当前剧/上次观看/热播第一部，保证“说一句播放就真的开播”。
     */
    private fun handleLocalPlayerCommand(raw: String): Boolean {
        val clean = raw.trim().trim('。', '！', '!', '，', ',', '？', '?', ' ')
        val compact = clean.replace(Regex("\\s+"), "")
        val exact = when (compact) {
            "播放", "播放吧", "播放一下", "开始播放", "放吧", "看吧", "继续",
            "继续播放", "接着播", "接着看", "继续看", "续播" -> "play"
            "暂停", "暂停一下", "停一下", "别放了", "先暂停" -> "pause"
            "下一集", "下集", "下一个", "看下一集" -> "next"
            "上一集", "上集", "上一个", "看上一集" -> "previous"
            "重播", "重新播放", "从头播", "从头播放" -> "repeat"
            else -> null
        }
        if (exact != null) {
            lastLocalPlayerActionAt = System.currentTimeMillis()
            aiPlayerAction(exact)
            closeAiPanelForAction()
            return true
        }
        val episode = Regex("^(?:播放|看|打开|我要看|我想看)?第?([0-9一二三四五六七八九十百零]{1,5})集(?:播放|开始|一下)?$")
            .find(compact)
        val episodeNo = episode?.groupValues?.get(1)?.let(::chineseNumber) ?: 0
        if (episodeNo > 0 && episodeNo <= 999) {
            lastLocalPlayerActionAt = System.currentTimeMillis()
            aiPlayerAction("episode:$episodeNo")
            closeAiPanelForAction()
            return true
        }
        val prefixed = Regex("^(播放|打开|我想看|我要看|给我播|放一下|看)(.*)$").find(compact)
        if (prefixed != null) {
            val title = prefixed.groupValues[2].trim().trim('《', '》', '“', '”', '"', ':', '：')
            val genreOnly =
                title in setOf(
                    "玄幻", "穿越", "逆袭", "复仇", "甜宠", "战神", "都市", "古装", "悬疑", "重生",
                    "修仙", "仙侠", "赘婿", "总裁", "年代", "萌宝", "宫斗", "末世", "灵异", "武侠",
                    "言情", "搞笑", "乡村", "校园", "医妃", "神豪", "系统", "大女主",
                )
            if (title.isNotBlank() && !genreOnly && title !in setOf("吧", "一下", "短剧", "剧")) {
                playTitleFromAi(title)
                return true
            }
        }
        return false
    }

    /** “第一部/第二个/最后一部”：直接按上一轮卡片序号选，不再去搜“第二部”这三个字。 */
    private fun handleLocalPick(
        raw: String,
        onPlay: (Series) -> Unit,
        onSay: (String) -> Unit,
    ): Boolean {
        if (aiLastRows.isEmpty()) return false
        val compact = raw.trim().replace(Regex("\\s+"), "").trim('。', '！', '!', '，', ',', '？', '?')
        val pick =
            if (compact in setOf("最后一部", "最后一个", "最后那个", "最后")) aiLastRows.lastIndex
            else if (compact in setOf("第一部", "第一个", "第一", "这部", "这个")) 0
            else {
                val m = Regex("^(?:就|看|要|选|播放)?第?([0-9一二三四五六七八九十]{1,2})(?:部|个)(?:吧|呗|呢)?$")
                    .matchEntire(compact)
                val number = m?.groupValues?.get(1)?.let(::chineseNumber) ?: return false
                number - 1
            }
        if (pick !in aiLastRows.indices) {
            onSay("这一批只有 ${aiLastRows.size} 部，说第一到第 ${aiLastRows.size} 部都行。")
            return true
        }
        val target = aiLastRows[pick]
        aiPendingPlay = null
        onSay("好，那就看《${target.title}》～")
        onPlay(target)
        return true
    }

    /**
     * 本机先解“换一部 / 刚才那部 / 继续刚才那部 / 看到哪了”。
     *
     * 这些指代不需要等模型猜：从持久化会话记忆里取上一批推荐和当前剧集，
     * 即使面板关过、App 重启过也能接上。
     */
    private fun handleLocalReference(
        raw: String,
        onCards: (List<Series>, String) -> Unit,
        onSay: (String) -> Unit,
        onPlay: (String) -> Unit,
    ): Boolean {
        val compact = raw.trim().replace(Regex("\\s+"), "").trim('。', '！', '!', '，', ',', '？', '?')
        val wantsContinue =
            listOf("继续刚才", "继续那部", "接着刚才", "接着那部", "播放刚才", "打开刚才", "看刚才那部").any {
                compact.contains(it)
            }
        val wantsNext =
            listOf("换一部", "换一个", "换部", "再换一部", "不要这部", "不要这个", "下一部").any {
                compact.contains(it)
            }
        val wantsPrevious =
            listOf("刚才那部", "刚刚那部", "刚才那个", "刚刚那个", "上一部", "前面那部", "之前那部", "那部呢").any {
                compact.contains(it)
            }
        val wantsWhere =
            listOf("看到哪了", "看到第几集", "我在看哪部", "正在看哪部", "看的哪部").any {
                compact.contains(it)
            }
        // 用户点完推荐只说“可以/行/就这个”时，直接当同意上一轮第一张卡片，不再让服务端追问。
        val wantsAccept =
            compact in setOf("可以", "行", "好", "好的", "就这个", "就这部", "第一部", "第一个", "看这个", "看这部")
        if (!wantsContinue && !wantsNext && !wantsPrevious && !wantsWhere && !wantsAccept) return false

        val current = aiMemory.current()
        val target =
            when {
                wantsNext -> aiMemory.nextPushed()
                wantsWhere -> current?.series ?: aiMemory.lastDiscussed()
                wantsAccept -> aiMemory.lastDiscussed() ?: current?.series
                else -> current?.series ?: aiMemory.lastDiscussed()
            }
        if (target == null) {
            onSay(
                if (wantsNext) "还没有推荐记录。先说要玄幻、逆袭还是哪部剧，我记下来再换。"
                else "还没有正在看的剧。先打开一部，我就记住剧名和集数了。"
            )
            return true
        }
        if (wantsWhere) {
            val episode = current?.takeIf { it.series.id == target.id }?.episode
            onSay(
                if (episode != null) "你正在看《${target.title}》第 $episode 集。"
                else "刚才说的是《${target.title}》，还没开始播。"
            )
            return true
        }
        if (wantsContinue || wantsAccept) {
            onPlay(target.title)
            return true
        }
        val label =
            if (wantsNext) "换一部 · 《${target.title}》"
            else current?.takeIf { it.series.id == target.id }?.let { "刚才那部 · 《${target.title}》第 ${it.episode} 集" }
                ?: "刚才那部 · 《${target.title}》"
        onCards(listOf(target), label)
        return true
    }

    /** 本机指令执行后收起面板，让用户马上看到播放器里的结果。 */
    private fun closeAiPanelForAction() {
        val dialog = aiFinderDialog ?: return
        main.postDelayed({ if (dialog.isShowing) dialog.dismiss() }, 380)
    }

    /**
     * 题材/榜单/猜我喜欢先走本机剧库。
     *
     * 手机端绑定的小智智能体不一定每次都调用 MCP 工具，服务端可能只回“没搜到”；
     * 本机先出卡片可以保证同一个词在手机和模拟器上表现一致，服务端工具仍是补充。
     */
    /** 短句/剧名/口语题材直接在本机搜一次，避免智能体没调工具时只会说“片库没有”。 */
    private fun looksLikeLocalDramaKeyword(input: String): Boolean {
        val q = normalizeDramaKeyword(input)
        if (q.length !in 2..14) return false
        if (q.any { it == '?' || it == '？' }) return false
        val skip =
            listOf(
                "怎么", "为什么", "谁", "哪部", "好看", "结局", "演员", "多少集", "介绍", "讲什么",
                "评价", "你好", "谢谢", "在吗", "推荐", "换", "播放", "暂停", "继续", "刚才",
                "可以", "行吗", "好吧", "看看", "首页", "设置", "最新", "第几季",
                "第一季", "第二季", "第三季", "第四季", "第五季",
            )
        return skip.none { q.contains(it) }
    }

    private fun handleLocalDramaIntent(
        raw: String,
        onCards: (List<Series>, String) -> Unit,
        onSuggest: (String) -> Unit,
        onEmpty: (String) -> Unit,
        onAck: (String) -> Unit = {},
    ): Boolean {
        val compact = raw.trim().replace(Regex("\\s+"), "").trim('。', '！', '!', '，', ',', '？', '?')
        // “不要霸总、女主搞事业”这类带具体条件的句子，本机快捷匹配容易直接判成“推荐”，
        // 会把整句吞掉、智能体永远看不到。交给服务端智能体，让它按记忆理解并选工具。
        val concreteCondition =
            listOf(
                "不要", "不看", "别", "女主", "男主", "霸总", "搞事业",
                "双男", "双女", "无cp", "虐", "甜", "逆袭", "复仇", "重生", "穿越",
            ).any { compact.contains(it, ignoreCase = true) }
        if (concreteCondition && compact.length > 12) return false
        val genres =
            listOf(
                "玄幻", "穿越", "逆袭", "复仇", "甜宠", "战神", "都市", "古装", "悬疑", "重生",
                "修仙", "仙侠", "赘婿", "总裁", "年代", "萌宝", "宫斗", "末世", "灵异", "武侠",
                "言情", "搞笑", "乡村", "校园", "医妃", "神豪", "系统", "大女主",
            )
        val normalized = normalizeDramaKeyword(compact)
        // “玄奘/玄奘”这类语音误识别会被 normalize 成“玄幻”，这里也跟着按题材处理。
        val genrePrefix = Regex("^(来点|找|看|推荐|有没有|想看|来几部)")
        val genre =
            genres.firstOrNull { g ->
                compact == g ||
                    compact == "${g}剧" ||
                    compact == "${g}类" ||
                    (compact.length <= 3 && (compact.contains(g) || normalized.contains(g))) ||
                    (genrePrefix.containsMatchIn(compact) && compact.contains(g))
            }
        val nearGenres =
            mapOf(
                "穿越" to listOf("古装", "重生", "逆袭"),
                "复仇" to listOf("逆袭", "战神"),
                "甜宠" to listOf("言情", "总裁"),
                "修仙" to listOf("玄幻", "仙侠"),
                "仙侠" to listOf("玄幻", "修仙"),
                "赘婿" to listOf("逆袭", "战神"),
                "宫斗" to listOf("古装", "医妃"),
                "末世" to listOf("玄幻", "灵异"),
                "悬疑" to listOf("灵异", "复仇"),
            )
        var nearbyUsed = ""
        val kind =
            when {
                genre != null -> "search:$genre"
                compact in setOf("猜我喜欢", "推荐", "推荐点", "随便看看", "来点推荐", "换一批", "不好看") ||
                    (compact.contains("推荐") && !concreteCondition) || compact.contains("口味") ||
                    compact.contains("换一批") || compact.contains("不好看") ||
                    compact.contains("还有别的") || compact.contains("再来几部") ||
                    (compact.contains("短剧") && compact.length <= 18) -> "recommend"
                compact in setOf("热门榜单", "热门", "热播榜", "排行榜", "榜单") -> "trending"
                compact in setOf("继续观看", "观看记录", "最近观看") -> "history"
                compact in setOf("我的预约", "我的追剧", "预约") -> "reservation"
                looksLikeLocalDramaKeyword(compact) -> "search:${normalizeDramaKeyword(compact)}"
                else -> null
            } ?: return false

        // 先给一句像朋友的回执，再出卡片；不要一上来就甩“找到 N 部”。
        val ack =
            when {
                kind == "recommend" -> "好，按你平时的口味挑几部～"
                kind == "trending" -> "来看看今天的热播榜～"
                kind == "history" -> "看看你最近追到哪了～"
                kind == "reservation" -> "看看你预约的新剧～"
                genre != null -> "好，帮你找「$genre」～"
                compact.length <= 3 -> "「$compact」？我帮你搜搜看～"
                else -> "好，帮你搜《$compact》～"
            }
        if (ack.isNotBlank()) onAck(ack)

        Thread {
            var fallbackPick = false
            var hotFallback = false
            var rows =
                when {
                    kind.startsWith("search:") -> {
                        val keyword = kind.removePrefix("search:")
                        var found = searchDramaRows(keyword, 8)
                        if (found.isEmpty()) {
                            nearGenres[keyword].orEmpty().forEach { near ->
                                if (found.isEmpty()) {
                                    val nearRows = searchDramaRows(near, 8)
                                    if (nearRows.isNotEmpty()) {
                                        nearbyUsed = near
                                        found = nearRows
                                    }
                                }
                            }
                        }
                        if (found.isEmpty()) {
                            val tasteRows = runCatching { agentRecommend() }.getOrDefault(emptyList())
                            if (tasteRows.isNotEmpty()) {
                                found = tasteRows
                                fallbackPick = true
                            }
                        }
                        found
                    }
                    kind == "recommend" ->
                        agentRecommend(
                            if (compact.contains("换一批") || compact.contains("还有别的") ||
                                compact.contains("再来几部") || compact.contains("不好看")
                            ) aiLastRows.map { it.id }.toSet() else emptySet()
                        )
                    kind == "trending" ->
                        runCatching { repository.rankPage(RankBoard.ALL).items.take(8) }
                            .getOrDefault(emptyList())
                    kind == "history" -> {
                        val cloud = runCatching { cloudAccount.historyRows().take(8).map { it.series } }
                            .getOrDefault(emptyList())
                        cloud.ifEmpty { library.history().take(8).map { it.series } }
                    }
                    else -> {
                        val state = runCatching { cloudAccount.reservationState(false) }.getOrNull()
                        state?.rows?.take(8)?.map { it.series }.orEmpty()
                    }
                }
            if (rows.isEmpty() && kind != "reservation") {
                val hot = runCatching { repository.rankPage(RankBoard.ALL).items.take(8) }
                    .getOrDefault(emptyList())
                if (hot.isNotEmpty()) {
                    rows = hot
                    hotFallback = true
                }
            }
            runOnUiThread {
                if (aiFinderDialog?.isShowing != true) return@runOnUiThread
                when {
                    rows.isEmpty() && kind == "reservation" ->
                        onEmpty("还没预约新剧。要不先看看今天热播的？说「热门」就行。")
                    rows.isEmpty() ->
                        onEmpty("片库暂时没找到「${genre ?: compact}」，先看看热播？说「热门」就行。")
                    else -> {
                        val title =
                            when {
                                fallbackPick ->
                                    "没搜到「$compact」 · 按你的口味挑了 ${rows.size} 部"
                                hotFallback -> "没搜到「${genre ?: compact}」 · 先看看热播 ${rows.size} 部"
                                genre != null && nearbyUsed.isNotBlank() ->
                                    "$genre · 片库没有同词，先给你相近「$nearbyUsed」${rows.size} 部"
                                genre != null -> "$genre · 找到 ${rows.size} 部，点封面直接看"
                                kind.startsWith("search:") -> "搜索「$compact」 · 找到 ${rows.size} 部"
                                kind == "recommend" -> "猜你喜欢 · ${rows.size} 部"
                                kind == "trending" -> "热门榜单 · ${rows.size} 部"
                                kind == "history" -> "继续观看 · ${rows.size} 部"
                                else -> "我的预约 · ${rows.size} 部"
                            }
                        onCards(rows, title)
                        // 默认锚定第一张；用户说“可以”直接播，说“第二部”再按卡片序号换。
                        aiPendingPlay = rows.first()
                        aiStartFresh = false
                        val distinctTitles = rows.map { it.title.trim() }.distinct()
                        val names =
                            distinctTitles.take(3).joinToString("、") { "《$it》" } +
                                if (distinctTitles.size > 3) "等等" else ""
                        val firstBadge = rows.first().badge.trim()
                        val ask =
                            when {
                                rows.size == 1 ->
                                    "只找到《${rows.first().title}》" +
                                        (if (firstBadge.isNotBlank()) "，$firstBadge" else "") +
                                        "。要现在播放吗？说「可以」就行。"
                                fallbackPick ->
                                    "片库里没找到《$compact》，先按你最近看的和收藏挑了 ${rows.size} 部，" +
                                        "有 $names。你想看哪一部？"
                                hotFallback ->
                                    "片库里没找到「${genre ?: compact}」，先看看今天热播的，" +
                                        "有 $names。你想看哪一部？"
                                genre != null && nearbyUsed.isNotBlank() ->
                                    "片库里没有「$genre」，先给你找了相近的「$nearbyUsed」${rows.size} 部，" +
                                        "有 $names。你想看哪一部？"
                                genre != null ->
                                    "帮你找到 ${rows.size} 部${genre}短剧，有 $names。你想看哪一部？"
                                kind.startsWith("search:") && compact.length <= 3 ->
                                    "找到 ${rows.size} 部跟「$compact」相关的，有 $names。你想看哪一部？"
                                kind.startsWith("search:") ->
                                    "找到啦！有 $names。" +
                                        (if (firstBadge.isNotBlank()) "第一部$firstBadge，" else "") +
                                        "你想看哪一部？"
                                kind == "recommend" ->
                                    "按你平时的口味挑了 ${rows.size} 部，有 $names。你想先看哪一部？"
                                kind == "trending" ->
                                    "今天热播榜前 ${rows.size} 部在这，有 $names。你想先看哪一部？"
                                kind == "history" ->
                                    "最近在追的有 $names。要接着看哪部？"
                                else ->
                                    "你预约了 ${rows.size} 部，有 $names。想看哪部？"
                            }
                        onSuggest(ask)
                    }
                }
            }
        }.start()
        return true
    }

    /** 选完季以后，用户只说“可以/播放/看吧”就直接进详情播放。 */
    private fun handlePendingConfirm(
        raw: String,
        onPlay: (Series) -> Unit,
        onSay: (String) -> Unit,
    ): Boolean {
        val target = aiPendingPlay ?: return false
        val compact = raw.trim().replace(Regex("\\s+"), "").trim('。', '！', '!', '，', ',', '？', '?')
        val accept =
            setOf(
                "可以", "行", "好", "好的", "好呀", "可以呀", "就这个", "就这部", "看这个", "看这部",
                "播放", "播吧", "播放吧", "开始", "开始吧", "看吧", "放吧",
            )
        if (compact !in accept) return false
        aiPendingPlay = null
        onSay("好，给你放《${target.title}》～")
        onPlay(target)
        return true
    }

    /** “最新/第一季/第二季”从上一轮卡片里选，选完问一句是否播放。 */
    private fun handleLocalSeason(
        raw: String,
        onCards: (List<Series>, String) -> Unit,
        onSay: (String) -> Unit,
    ): Boolean {
        if (aiLastRows.isEmpty()) return false
        val localized = aiLastRows
        val pick = AiSeasonPicker.pick(localized, raw)
        if (pick != null) {
            showSeasonPick(pick, onCards, onSay)
            return true
        }
        // 上一轮通常只返回“最新一季”，说“第一季”时本地卡片里没有第一季。
        // 用基础标题补搜全季，再选；不把“第一季”硬当成第七季。
        val wanted = AiSeasonPicker.requestedSeason(raw)
        val base = AiSeasonPicker.baseTitle(localized.first().title)
        if (wanted == null || base.isBlank()) return false
        Thread {
            val siblings = runCatching { repository.searchAll(base).items }
                .getOrDefault(emptyList())
                .filter { it.title.contains(base, ignoreCase = true) }
                .distinctBy { it.id }
            val found = AiSeasonPicker.pick(siblings, raw)
            runOnUiThread {
                if (found != null) {
                    showSeasonPick(found, onCards, onSay)
                } else {
                    val only = localized.firstOrNull()
                    if (only != null && wanted == 1) {
                        // 片库确实没有第一季时，不装作有；退一步只问这一部要不要看。
                        onCards(listOf(only), "第${AiSeasonPicker.seasonOf(only)}季 · 《${only.title}》")
                        aiPendingPlay = only
                        aiStartFresh = true
                        onSay("片库里现在只找到《${only.title}》，没有第一季。要播放这一部吗？说「可以」就行。")
                    } else {
                        onSay("片库里没找到《$base》第${wanted}季，要换个季数还是看最新一季？")
                    }
                }
            }
        }.start()
        return true
    }

    private fun showSeasonPick(
        pick: AiSeasonPicker.Pick,
        onCards: (List<Series>, String) -> Unit,
        onSay: (String) -> Unit,
    ) {
        val label =
            if (pick.latest) "最新一季 · 《${pick.series.title}》"
            else "第${pick.season}季 · 《${pick.series.title}》"
        onCards(listOf(pick.series), label)
        aiPendingPlay = pick.series
        aiStartFresh = true
        onSay(
            if (pick.latest) "最新一季是《${pick.series.title}》，现在播放吗？说「可以」就行。"
            else "找到《${pick.series.title}》，现在播放吗？说「可以」就行。"
        )
    }

    /** 已经选好具体季/具体剧，直接打开详情并自动播放，避免再按标题搜一次选错季。 */
    private fun playSeriesFromAi(series: Series) {
        aiFinderDialog?.dismiss()
        val fresh = aiStartFresh
        aiStartFresh = false
        openDetail(
            series,
            resume = true,
            autoplay = true,
            fromPhone = phoneUi(),
            startAtBeginning = fresh,
        )
    }

    /** 把“10 / 十 / 十一 / 一百零五”这类集数统一成数字。 */
    private fun chineseNumber(raw: String): Int {
        val text = raw.trim()
        if (text.all { it.isDigit() }) return text.toIntOrNull() ?: 0
        var total = 0
        var section = 0
        var digit = 0
        text.forEach { ch ->
            when (ch) {
                '零', '〇' -> digit = 0
                in '0'..'9' -> digit = ch.digitToInt()
                '一' -> digit = 1
                '二' -> digit = 2
                '三' -> digit = 3
                '四' -> digit = 4
                '五' -> digit = 5
                '六' -> digit = 6
                '七' -> digit = 7
                '八' -> digit = 8
                '九' -> digit = 9
                '十' -> {
                    section += (if (digit == 0) 1 else digit) * 10
                    digit = 0
                }
                '百' -> {
                    section += (if (digit == 0) 1 else digit) * 100
                    digit = 0
                }
            }
        }
        total = section + digit
        return total
    }

    private fun playTitleFromAi(rawTitle: String) {
        Toast.makeText(this, "小智正在找《$rawTitle》…", Toast.LENGTH_SHORT).show()
        Thread {
            val found = searchDramaRows(rawTitle, 1).firstOrNull()
            runOnUiThread {
                if (found != null) {
                    aiFinderDialog?.dismiss()
                    openDetail(found, resume = true, fromPhone = phoneUi())
                } else {
                    Toast.makeText(this, "片库里没找到《$rawTitle》", Toast.LENGTH_SHORT).show()
                }
            }
        }.start()
    }

    private fun aiPlayerAction(action: String) {
        when {
            action == "pause" -> {
                val p = player
                if (p != null && screen == "player") {
                    p.pause()
                    Toast.makeText(this, "小智：已暂停", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(this, "小智：当前没有正在播放的短剧", Toast.LENGTH_SHORT).show()
                }
            }
            action == "repeat" -> {
                val p = player
                if (p != null && screen == "player") {
                    p.seekTo(0)
                    p.play()
                    Toast.makeText(this, "小智：从头重播", Toast.LENGTH_SHORT).show()
                } else {
                    startAiPlayback()
                }
            }
            action == "next" || action == "previous" -> {
                val data = detail
                if (screen == "player" && data != null) {
                    val target = episodeIndex + if (action == "next") 1 else -1
                    if (target in data.episodes.indices) {
                        playEpisode(target)
                        Toast.makeText(
                            this,
                            "小智：${if (action == "next") "下一集" else "上一集"}，第 ${target + 1} 集",
                            Toast.LENGTH_SHORT,
                        ).show()
                    } else {
                        Toast.makeText(this, "小智：已经是${if (action == "next") "最后一集" else "第一集"}", Toast.LENGTH_SHORT).show()
                    }
                } else {
                    startAiPlayback()
                }
            }
            action.startsWith("episode:") -> {
                val number = action.removePrefix("episode:").toIntOrNull() ?: 1
                val data = detail
                if (screen == "player" && data != null && number in 1..data.episodes.size) {
                    playEpisode(number - 1)
                    Toast.makeText(this, "小智：播放第 $number 集", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(this, "小智：先拉起上次观看，再说“第 N 集”就能跳集", Toast.LENGTH_SHORT).show()
                    startAiPlayback()
                }
            }
            else -> startAiPlayback()
        }
    }

    private fun startAiPlayback() {
        if (screen == "player") {
            val p = player
            if (p != null) {
                p.play()
                Toast.makeText(this, "小智：继续播放", Toast.LENGTH_SHORT).show()
                return
            }
        }
        val current = (pendingDetail ?: detail?.series)
        if (screen == "detail" && current != null) {
            aiFinderDialog?.dismiss()
            openDetail(current, resume = true, fromPhone = phoneUi())
            return
        }
        Toast.makeText(this, "小智：正在拉起上次观看…", Toast.LENGTH_SHORT).show()
        Thread {
            val last =
                cloudAccount.historyRows().firstOrNull()?.series
                    ?: library.history().firstOrNull()?.series
                    ?: runCatching { repository.rankPage(RankBoard.ALL).items.firstOrNull() }.getOrNull()
            runOnUiThread {
                if (last != null) {
                    aiFinderDialog?.dismiss()
                    openDetail(last, resume = true, fromPhone = phoneUi())
                } else {
                    Toast.makeText(this, "小智：还没有能播放的短剧，先去发现页挑一部吧", Toast.LENGTH_SHORT).show()
                }
            }
        }.start()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        if (requestCode == PermissionGate.REQUEST) {
            val denied = permissions.filterIndexed { index, _ ->
                grantResults.getOrNull(index) != android.content.pm.PackageManager.PERMISSION_GRANTED
            }
            if (denied.isEmpty()) {
                val action = pendingPermissionAction
                pendingPermissionAction = null
                action?.invoke()
            } else {
                pendingPermissionAction = null
                val kind = PermissionGate.required().firstOrNull { it.permission in denied }
                val refusedForever = kind != null && !shouldShowRequestPermissionRationale(kind.permission)
                if (kind != null && refusedForever) {
                    awaitingSettingsPermission = kind
                    AlertDialog.Builder(this)
                        .setTitle("没拿到${kind.title}权限")
                        .setMessage(kind.why + "\n\n可以去系统设置里打开，回来后会自动检查。")
                        .setNegativeButton("算了", null)
                        .setPositiveButton("去设置") { _, _ -> PermissionGate.openSystemSettings(this) }
                        .show()
                } else {
                    Toast.makeText(this, "没授权，相关功能先不可用；用到时会再问你一次", Toast.LENGTH_SHORT).show()
                }
            }
            return
        }
        if (requestCode == remoteVoicePermissionRequest) {
            val granted = grantResults.isNotEmpty() && grantResults[0] == android.content.pm.PackageManager.PERMISSION_GRANTED
            val callback = pendingRemoteVoice
            pendingRemoteVoice = null
            if (granted && callback != null) {
                launchRemoteVoice(callback)
            } else if (!granted) {
                Toast.makeText(this, "没有麦克风权限，先在系统设置里允许录音；也可以直接打字发给电视", Toast.LENGTH_LONG).show()
            }
            return
        }
        if (requestCode == aiVoicePermissionRequest) {
            val granted = grantResults.isNotEmpty() && grantResults[0] == android.content.pm.PackageManager.PERMISSION_GRANTED
            Toast.makeText(
                this,
                if (granted) "已允许录音，按住 🎙 就能和小智说话" else "没有录音权限，只能用文字输入",
                Toast.LENGTH_SHORT,
            ).show()
            return
        }
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (requestCode == backupExportRequest) {
            val json = pendingBackupExport
            pendingBackupExport = null
            val uri = data?.data
            if (resultCode == RESULT_OK && json != null && uri != null) {
                io.execute {
                    val ok =
                        runCatching {
                                contentResolver.openOutputStream(uri)?.use {
                                    it.write(json.toByteArray(Charsets.UTF_8))
                                } ?: error("无法写入文件")
                                true
                            }
                            .getOrElse { false }
                    main.post {
                        Toast.makeText(this, if (ok) "备份已导出" else "备份写入失败", Toast.LENGTH_SHORT).show()
                    }
                }
            }
            return
        }
        if (requestCode == logExportRequest) {
            val text = pendingLogExport
            pendingLogExport = null
            val uri = data?.data
            if (resultCode == RESULT_OK && text != null && uri != null) {
                io.execute {
                    val ok =
                        runCatching {
                                contentResolver.openOutputStream(uri)?.use {
                                    it.write(text.toByteArray(Charsets.UTF_8))
                                } ?: error("无法写入文件")
                                true
                            }
                            .getOrElse { false }
                    main.post {
                        Toast.makeText(this, if (ok) "日志已导出，把文件发过来即可" else "日志写入失败", Toast.LENGTH_LONG).show()
                    }
                }
            }
            return
        }
        if (requestCode == backupImportRequest) {
            val uri = data?.data
            if (resultCode == RESULT_OK && uri != null) {
                io.execute {
                    val incoming =
                        runCatching {
                                contentResolver.openInputStream(uri)?.use {
                                    val bytes = it.readBytes()
                                    require(bytes.size <= LibraryBackup.MAX_BYTES * 2) { "备份文件过大" }
                                    LibraryBackup.decode(String(bytes, Charsets.UTF_8))
                                } ?: error("无法读取文件")
                            }
                            .getOrElse {
                                main.post {
                                    Toast.makeText(this, "备份无法识别：${it.message}", Toast.LENGTH_LONG).show()
                                }
                                null
                            }
                    if (incoming != null) {
                        main.post {
                            tvTools.confirm(
                                "恢复本机备份",
                                "备份含 ${incoming.favorites.size} 部追剧、${incoming.history.size} 条历史。恢复会合并本机记录，播放设置一并恢复；已下载视频不受影响。",
                                null,
                            ) {
                                library.restore(incoming, restoreSettings = true)
                                showCatalog(load = true)
                                Toast.makeText(this, "备份已恢复", Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                }
            }
            return
        }
        if (requestCode == reservationExportRequest) {
            val json = pendingReservationExport
            pendingReservationExport = null
            val uri = data?.data
            if (resultCode == RESULT_OK && json != null && uri != null) {
                io.execute {
                    val ok =
                        runCatching {
                            contentResolver.openOutputStream(uri)?.use { it.write(json.toByteArray()) } ?: error("无法写入")
                            true
                        }.getOrDefault(false)
                    main.post {
                        Toast.makeText(this, if (ok) "预约备份已导出" else "预约备份写入失败", Toast.LENGTH_SHORT).show()
                    }
                }
            }
            return
        }
        if (requestCode == reservationImportRequest) {
            val uri = data?.data
            if (resultCode == RESULT_OK && uri != null) {
                io.execute {
                    val text =
                        runCatching {
                            contentResolver.openInputStream(uri)?.use { input ->
                                val bytes = input.readBytes()
                                require(bytes.size <= 1024 * 1024) { "文件过大" }
                                String(bytes, Charsets.UTF_8)
                            } ?: error("无法读取")
                        }.getOrNull()
                    val merged = text?.let { runCatching { reservations.merge(it) }.getOrNull() }
                    main.post {
                        if (merged == null) {
                            Toast.makeText(this, "预约备份无法识别", Toast.LENGTH_SHORT).show()
                        } else {
                            Toast.makeText(this, "已恢复，共 $merged 部预约", Toast.LENGTH_SHORT).show()
                            showCatalog()
                        }
                    }
                }
            }
            return
        }
        if (requestCode == remoteVoiceRequest) {
            val spoken =
                if (resultCode == RESULT_OK)
                    data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.trim().orEmpty()
                else ""
            val callback = remoteVoiceCallback
            remoteVoiceCallback = null
            when {
                spoken.isNotBlank() -> callback?.invoke(spoken)
                resultCode == RESULT_OK -> Toast.makeText(this, "没听清，再说一次", Toast.LENGTH_SHORT).show()
                else -> Toast.makeText(this, "语音识别没启动，可能没有语音服务；直接打字发给电视也行", Toast.LENGTH_LONG).show()
            }
            return
        }
        if (requestCode == aiVoiceRequest) {
            val spoken =
                if (resultCode == RESULT_OK) {
                    data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.trim().orEmpty()
                } else {
                    ""
                }
            if (spoken.isNotBlank() && aiFinderDialog?.isShowing == true && aiSendText != null) {
                aiSendText?.invoke(spoken)
            } else {
                showAiFinder(spoken.ifBlank { null })
            }
            return
        }
        super.onActivityResult(requestCode, resultCode, data)
    }

    // 作品详情入口：衔接来源页面、详情数据与后续观看操作。
    /** 电视默认全屏：按确定直接进播放器；关闭该设置或手机模式仍先看详情。 */
    private fun openDownloadPicker(series: Series) {
        startActivity(
            Intent(this, DownloadPickerActivity::class.java)
                .putExtra(DownloadPickerActivity.EXTRA_TV_MODE, !phoneUi())
                .putExtra(DownloadPickerActivity.EXTRA_SERIES_ID, series.id)
                .putExtra(DownloadPickerActivity.EXTRA_SERIES_TITLE, series.title)
        )
    }

    private fun openSeries(series: Series, resume: Boolean = false) {
        if (!phoneUi() && library.defaultFullscreen) {
            openDetail(series, resume = true, autoplay = true)
            return
        }
        openDetail(series, resume)
    }

    /** 详情数据还没回来时的占位页：和真详情同一套排版，避免中间夹一张空白页。 */
    /** 从"全 80 集"这种角标里取出集数，取不到就返回 0（骨架按默认 10 格）。 */
    private fun badgeEpisodeCount(badge: String): Int =
        Regex("[0-9]+").findAll(badge).lastOrNull()?.value?.toIntOrNull() ?: 0

    private fun showDetailSkeleton(series: Series) {
        releaseCatalogViews()
        screen = "detail"
        val phone = phoneUi()
        val body = base(if (phone) null else "剧集详情")
        val scroll = ScrollView(this).apply { isVerticalScrollBarEnabled = false }
        val page = column()
        scroll.addView(page, android.widget.FrameLayout.LayoutParams(-1, -2))
        body.addView(scroll, lp(-1, 0).apply { weight = 1f })
        if (phone) body.setPadding(0, 0, 0, 0)
        // 详情页入场：轻轻上浮淡入，点开卡片不会"硬切"。
        page.alpha = 0f
        page.translationY = dp(14).toFloat()
        page
            .animate()
            .alpha(1f)
            .translationY(0f)
            .setDuration(220)
            .setInterpolator(android.view.animation.DecelerateInterpolator())
            .start()
        val image = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = TvStyle.shape(this@MainActivity, TvStyle.surface, radius = if (phone) 0 else 7)
            clipToOutline = true
        }
        loadCover(image, series.cover)
        // loadCover 会先清空 ImageView 再异步取图，所以种子海报要在它之后再铺：
        // 用户眼前所见即所得，真正的封面回来后再替换，中间不会出现黑底空页。
        tapPoster?.let { seed ->
            image.setImageDrawable(seed)
            image.alpha = 1f
            tapPoster = null
        }
        if (phone) {
            val coverFrame = FrameLayout(this)
            val coverHeight = minOf(dp(360), (resources.displayMetrics.heightPixels * 0.40f).toInt())
            coverFrame.addView(image, FrameLayout.LayoutParams(-1, -1))
            val shade = View(this).apply {
                val bg = TvStyle.background
                val mid = Color.argb(150, Color.red(bg), Color.green(bg), Color.blue(bg))
                background = GradientDrawable(
                    GradientDrawable.Orientation.BOTTOM_TOP,
                    intArrayOf(bg, mid, Color.argb(0, Color.red(bg), Color.green(bg), Color.blue(bg))),
                )
            }
            coverFrame.addView(shade, FrameLayout.LayoutParams(-1, dp(170)).apply { gravity = Gravity.BOTTOM })
            coverFrame.addView(
                TvTextView(this).apply {
                    text = "‹"
                    textSize = UiType.snap(20f)
                    setTextColor(TvStyle.text)
                    gravity = Gravity.CENTER
                    background = TvStyle.glass(this@MainActivity, radius = 20)
                    isClickable = true
                    contentDescription = "返回"
                    setOnClickListener { goBack() }
                },
                FrameLayout.LayoutParams(dp(40), dp(40)).apply {
                    gravity = Gravity.TOP or Gravity.START
                    leftMargin = dp(14)
                    topMargin = statusBarInset() + dp(8)
                },
            )
            page.addView(coverFrame, lp(-1, coverHeight))
        } else {
            val hero = row().apply { gravity = Gravity.TOP; setPadding(0, dp(12), 0, dp(12)) }
            hero.addView(image, lp(dp(300), dp(400)).apply { rightMargin = dp(28) })
            hero.addView(
                column().apply {
                    addView(text(series.title, 26f, TvStyle.text).apply { typeface = TvType.strong })
                    addView(text("正在加载剧集…", 14f, muted).apply { setPadding(0, dp(14), 0, 0) })
                },
                lp(0, -2).apply { weight = 1f },
            )
            page.addView(hero, lp(-1, -2))
        }
        if (phone) {
            val info = column().apply { setPadding(dp(16), dp(8), dp(16), 0) }
            info.addView(text(series.title, 24f, TvStyle.text).apply { typeface = TvType.strong })
            if (series.tags.isNotBlank()) {
                info.addView(text(series.tags, 13f, muted).apply {
                    setPadding(0, dp(6), 0, 0)
                    maxLines = 1
                })
            }
            if (series.description.isNotBlank()) {
                info.addView(text(series.description, 13f, muted).apply {
                    setPadding(0, dp(10), 0, 0)
                    maxLines = 2
                    ellipsize = android.text.TextUtils.TruncateAt.END
                })
            }
            info.addView(
                TvTextView(this).apply {
                    text = "▶ 立即播放"
                    textSize = UiType.snap(16f)
                    gravity = Gravity.CENTER
                    typeface = TvType.strong
                    setTextColor(TvStyle.onAccent)
                    background = TvStyle.shape(this@MainActivity, TvStyle.selection, radius = TvStyle.RADIUS_FULL)
                    isClickable = true
                    contentDescription = "剧集加载中"
                    setOnClickListener { android.widget.Toast.makeText(this@MainActivity, "剧集还在加载，稍等一下", android.widget.Toast.LENGTH_SHORT).show() }
                },
                lp(-1, dp(48)).apply { topMargin = dp(14) },
            )
            info.addView(phoneEpisodeSkeleton(badgeEpisodeCount(series.badge)), lp(-1, -2))
            page.addView(info, lp(-1, -2))
        }
        if (!phone) {
            val loading = text("正在加载剧集…", 15f, muted).apply { setPadding(dp(24), dp(12), 0, dp(12)) }
            page.addView(loading, lp(-1, -2))
        }
    }

    private fun openDetail(
        series: Series,
        resume: Boolean = false,
        autoplay: Boolean = true,
        cloudProgress: CloudProgress? = null,
        fromRelated: Boolean = false,
        fromHome: Boolean = false,
        fromPhone: Boolean = false,
        startAtBeginning: Boolean = false,
        offlineEpisodeId: String? = null,
    ) {
        // 用户已经主动进了详情页，冷启动那一次「返回只回发现」的保护就此失效。
        coldStartFirstBack = false
        syncEntryChip?.visibility = View.GONE
        val trial = if (fromHome && resume) homeFeed?.currentPlayback(series.id) else null
        val trialEpisodeId = trial?.episodeId
        val trialSource = trial?.video?.preparedSource()
        val trialCapturedAt = android.os.SystemClock.elapsedRealtime()
        val trialMaxQuality = trialSource?.let { library.maxQuality }
        if (!fromRelated) detailTrail.clear()
        relatedSection = null
        val accountScope = cloudAccount.historyScope
        detailCloudScope = accountScope
        detailCloudProgress =
            cloudProgress ?: if (!resume || fromHome) cloudAccount.progress(series.id) else null
        pendingDetail = series
        detailAutoplay = autoplay
        invalidatePage()
        releaseCatalogViews()
        screen = "detail"
        homePlayback = fromHome
        phonePlayback = fromPhone
        directPlayback = resume && !fromHome
        detail = null
        synopsisExpanded = false
        // 点海报就直接进详情页骨架：封面、标题、简介、播放按钮立刻在位，只有选集区在补。
        // 以前这里先甩一张“正在加载剧集…”的空白页，等网络回来再整页换成详情，看起来就是两页连跳。
        showDetailSkeleton(series)
        work(
            { repository.detail(series.id) },
            { result ->
                detail = result
                library.observeFavorite(
                    series.id,
                    result.episodes.size,
                    System.currentTimeMillis(),
                    acknowledge = true,
                )
                if (
                    cloudProgress != null &&
                        (accountScope != cloudAccount.historyScope || !cloudAccount.signedIn)
                ) {
                    showCatalog()
                    return@work
                }
                val progress = detailProgress(result, preferCloud = cloudProgress != null)
                val target =
                    ResumePlayback.target(
                        result.episodes,
                        progress?.episodeId,
                        progress?.position ?: 0,
                        progress?.completed == true,
                    )
                if (offlineEpisodeId != null) {
                    val localIndex = result.episodes.indexOf(offlineEpisodeId)
                    if (localIndex >= 0) {
                        episodeIndex = localIndex
                        group = localIndex / 20
                        playEpisode(localIndex, 0, autoplay = true)
                        return@work
                    }
                }
                episodeIndex = target.index
                group = episodeIndex / 20
                if (!resume) {
                    showDetail(false)
                    return@work
                }
                if (startAtBeginning && result.episodes.isNotEmpty()) {
                    episodeIndex = 0
                    group = 0
                    playEpisode(0, 0, autoplay = detailAutoplay)
                    return@work
                }
                val episodeId = result.episodes.getOrNull(target.index)
                if (trial != null && trialSource != null && episodeId != null && episodeId == trialEpisodeId &&
                    trialMaxQuality == library.maxQuality &&
                    android.os.SystemClock.elapsedRealtime() - trialCapturedAt in 0..15_000
                ) {
                    cancelPrefetch()
                    val key = "$episodeId:$trialMaxQuality"
                    val opened = OpenedStream(trialSource.open(repository.http), trial.rendition, trial.tiers, trial.track)
                    preparedNext.complete(preparedNext.begin(key), key, opened)
                }
                playEpisode(target.index, target.position, autoplay = detailAutoplay)
            },
            { problem ->
                val failBody = base(series.title)
                error(failBody, problem) {
                    if (cloudProgress != null && accountScope != cloudAccount.historyScope)
                        showCatalog()
                    else openDetail(series, resume, detailAutoplay, cloudProgress, fromRelated, fromHome, fromPhone)
                }
            },
        )
    }

    private fun detailProgress(data: Detail, preferCloud: Boolean = false): WatchProgress? =
        ResumePlayback.progress(
            data,
            library.progress(data.series.id),
            detailCloudProgress?.takeIf {
                cloudAccount.signedIn && detailCloudScope == cloudAccount.historyScope
            },
            preferCloud,
        )

    private fun showDetail(focusEpisode: Boolean) {
        // 先切回详情态，再决定方向；否则会沿用播放页的横屏锁定。
        screen = "detail"
        applyBrowseOrientation()
        invalidatePage()
        releaseCatalogViews()
        val data = detail ?: return showCatalog()
        val phone = phoneUi()
        val body = base(if (phone) null else "剧集详情")
        val scroll = ScrollView(this).apply { isVerticalScrollBarEnabled = false }
        val content =
            if (phone) column()
            else row().apply { gravity = Gravity.TOP }
        val infoPanel = if (phone) content else column()
        val episodePanel = if (phone) content else column()
        val footerPanel = if (phone) null else column()
        // ScrollView 只能有一个直接子 View；TV 详情把双栏和通栏“全部季”放进同一个纵向页容器。
        val page = if (phone) content else column()
        if (!phone) {
            content.addView(infoPanel, lp(0, -2).apply { weight = .44f; rightMargin = dp(28) })
            content.addView(episodePanel, lp(0, -2).apply { weight = .56f })
            page.addView(content, lp(-1, -2))
            footerPanel?.setPadding(dp(24), 0, dp(24), dp(8))
            footerPanel?.let { page.addView(it, lp(-1, -2)) }
        }
        scroll.addView(page, android.widget.FrameLayout.LayoutParams(-1, -2))
        // TV 详情双栏下方原本只有左栏有“全部季”，右栏整块留黑；改为占满整行。
        body.addView(scroll, lp(-1, 0).apply { weight = 1f })
        if (phone) body.setPadding(0, 0, 0, 0)
        val hero = if (phone) column() else row()
        if (!phone) {
            hero.gravity = Gravity.TOP
            hero.setPadding(0, dp(12), 0, dp(12))
        }
        val image = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = TvStyle.shape(this@MainActivity, TvStyle.surface, radius = if (phone) 0 else 7)
            clipToOutline = true
        }
        loadCover(image, data.series.cover)
        val info = column()
        if (phone) {
            // 手机详情：官方整图头部 + 底部渐隐 + 悬浮返回。
            val coverFrame = FrameLayout(this)
            // 小屏手机按屏幕高度收一点封面，保证播放按钮和三个圆钮不用滚动就能看到。
            val coverHeight =
                minOf(dp(360), (resources.displayMetrics.heightPixels * 0.40f).toInt())
            hero.addView(coverFrame, lp(-1, coverHeight))
            coverFrame.addView(image, FrameLayout.LayoutParams(-1, -1))
            val shade =
                View(this).apply {
                    val bg = TvStyle.background
                    val mid = Color.argb(150, Color.red(bg), Color.green(bg), Color.blue(bg))
                    background =
                        GradientDrawable(
                            GradientDrawable.Orientation.BOTTOM_TOP,
                            intArrayOf(bg, mid, Color.argb(0, Color.red(bg), Color.green(bg), Color.blue(bg))),
                        )
                }
            coverFrame.addView(shade, FrameLayout.LayoutParams(-1, dp(170)).apply { gravity = Gravity.BOTTOM })
            val back =
                TvTextView(this).apply {
                    text = "‹"
                    textSize = UiType.snap(20f)
                    setTextColor(TvStyle.text)
                    gravity = Gravity.CENTER
                    background = TvStyle.glass(this@MainActivity, radius = 20)
                    isClickable = true
                    contentDescription = "返回"
                    setOnClickListener { goBack() }
                }
            coverFrame.addView(
                back,
                FrameLayout.LayoutParams(dp(40), dp(40)).apply {
                    gravity = Gravity.TOP or Gravity.START
                    leftMargin = dp(14)
                    topMargin =
                        if (phoneUi()) statusBarInset() + dp(8) else dp(14)
                },
            )
            val more =
                TvTextView(this).apply {
                    text = "⋯"
                    textSize = UiType.snap(20f)
                    setTextColor(TvStyle.text)
                    gravity = Gravity.CENTER
                    background = TvStyle.glass(this@MainActivity, radius = 20)
                    isClickable = true
                    contentDescription = "更多操作"
                    setOnClickListener { quickActions(data.series, this) }
                }
            coverFrame.addView(
                more,
                FrameLayout.LayoutParams(dp(40), dp(40)).apply {
                    gravity = Gravity.TOP or Gravity.END
                    rightMargin = dp(14)
                    topMargin = if (phoneUi()) statusBarInset() + dp(8) else dp(14)
                },
            )
            hero.addView(info, lp(-1, -2))
            info.setPadding(dp(16), dp(TvStyle.GAP_BLOCK), dp(16), 0)
        } else {
            hero.addView(
                image,
                lp(dp(123), (dp(123) / TvStyle.POSTER_ASPECT).roundToInt()).apply { rightMargin = dp(24) },
            )
            hero.addView(info, lp(0, -2).apply { weight = 1f })
        }
        info.addView(
            text(data.series.title, if (phone) 24f else 26f).apply {
                typeface = TvType.strong
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
            }
        )
        info.addView(
            text(
                listOf(
                    data.series.tags,
                    "全 ${data.episodes.size} 集",
                    data.series.badge.takeIf { it.contains("完结") }.orEmpty(),
                    "红果",
                ).filter { it.isNotBlank() }.joinToString("  ·  "),
                13f,
                TvStyle.muted,
            ).apply {
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setPadding(0, dp(8), 0, dp(8))
            }
        )
        val description = data.series.description.ifBlank { "选择剧集开始观看" }
        val synopsis =
            text(description, 14f, muted).apply {
                setLineSpacing(dp(3).toFloat(), 1f)
                maxLines = if (synopsisExpanded) 20 else 2
                ellipsize = TextUtils.TruncateAt.END
            }
        info.addView(synopsis)
        var production: Producer? = null
        var retryProducer: () -> Unit = {}
        lateinit var producerButton: TextView
        producerButton = addButton(info, "制作方 · 正在读取…") {
            val producer = production
            if (producer == null) retryProducer()
            else {
                producerDialog?.close()
                producerDialog = ProducerWorksDialog(this, repository, producer, data.series, producerButton, ::loadCover) { target ->
                    if (target.id != data.series.id) {
                        if (detailTrail.size >= 10) detailTrail.removeFirst()
                        detailTrail.addLast(DetailVisit(data, episodeIndex, group, detailCloudProgress, detailCloudScope))
                        openDetail(target, fromRelated = true)
                    }
                }
            }
        }
        producerButton.textSize = UiType.snap(13f)
        // 公司名过长时允许折两行，「查看作品 ›」用不换行空格绑在一起，
        // 不会再出现「›」被单独挤到下一行。
        producerButton.maxLines = 2
        producerButton.ellipsize = TextUtils.TruncateAt.END
        producerButton.isEnabled = false
        if (phone) producerButton.visibility = View.GONE
        val actions = row()
        actions.setPadding(0, dp(TvStyle.GAP_BLOCK), 0, 0)
        info.addView(actions)
        val progress = detailProgress(data)
        val resumeIndex =
            progress?.let { data.episodes.indexOf(it.episodeId).takeIf { n -> n >= 0 } } ?: 0
        val watched = library.watched(data.series.id)
        val continueTarget =
            ResumePlayback.target(
                data.episodes,
                progress?.episodeId,
                progress?.position ?: 0,
                progress?.completed == true,
            )
        val play =
            addButton(
                actions,
                if (phone)
                    if (watched) "▶ 重新播放"
                    else if (progress != null) "▶ 继续第 ${continueTarget.index+1} 集" else "▶ 立即播放"
                else if (watched) "重新观看"
                else if (progress != null) "继续第 ${continueTarget.index+1} 集" else "开始观看",
            ) {
                // 点击时重新读取进度，避免账号切换后仍使用界面创建时捕获的旧账号记录。
                val current = detailProgress(data)
                val target =
                    ResumePlayback.target(
                        data.episodes,
                        current?.episodeId,
                        current?.position ?: 0,
                        current?.completed == true,
                    )
                playEpisode(if (watched) 0 else target.index, if (watched) 0 else target.position)
            }
        if (phone) {
            // 红黑单主题：主播放是全页唯一的实心正红，右侧下载保持玻璃圆钮。
            actions.gravity = Gravity.CENTER_VERTICAL
            play.background = TvStyle.shape(this@MainActivity, TvStyle.selection, radius = TvStyle.RADIUS_FULL)
            play.setTextColor(TvStyle.onAccent)
            play.typeface = TvType.strong
            play.textSize = UiType.snap(16f)
            play.gravity = Gravity.CENTER
            play.setPadding(dp(24), 0, dp(24), 0)
            play.minWidth = 0
            play.layoutParams = LinearLayout.LayoutParams(0, dp(52), 1f)
            val download =
                TvTextView(this).apply {
                    text = "↓"
                    textSize = UiType.snap(19f)
                    setTextColor(TvStyle.text)
                    gravity = Gravity.CENTER
                    background = TvStyle.glass(this@MainActivity, radius = TvStyle.RADIUS_FULL)
                    isClickable = true
                    contentDescription = "下载"
                    setOnClickListener { openDownloadPicker(data.series) }
                }
            actions.addView(download, lp(dp(52), dp(52)).apply { leftMargin = dp(10) })
            synopsis.setOnClickListener {
                val previousScroll = scroll.scrollY
                synopsisExpanded = !synopsisExpanded
                synopsis.maxLines = if (synopsisExpanded) 20 else 2
                scroll.post { scroll.scrollTo(0, previousScroll) }
            }
        }
        lateinit var detailComments: TextView
        detailComments =
            addButton(actions, "评论") { social.showComments(detailComments) }
        lateinit var synopsisButton: TextView
        var seasonAnchor: View? = null
        val secondaryActions: List<TextView>
        if (phone) {
            actions.removeView(detailComments)
            val actionGrid = row().apply {
                gravity = Gravity.CENTER
                setPadding(0, dp(TvStyle.GAP_SECTION), 0, 0)
            }
            info.addView(actionGrid, lp(-1, -2))
            fun actionButton(glyph: String, label: String, onClick: () -> Unit): TextView {
                val cell = column().apply {
                    gravity = Gravity.CENTER_HORIZONTAL
                    isClickable = true
                    setPadding(0, dp(2), 0, dp(2))
                    setOnClickListener { onClick() }
                    contentDescription = label
                }
                val button =
                    TvTextView(this@MainActivity).apply {
                        text = glyph
                        textSize = UiType.snap(21f)
                        gravity = Gravity.CENTER
                        includeFontPadding = false
                        setTextColor(TvStyle.text)
                        background = TvStyle.glass(this@MainActivity, radius = 25)
                        isClickable = false
                        isFocusable = false
                    }
                cell.addView(button, lp(dp(50), dp(50)))
                cell.addView(
                    text(label, 11f, muted).apply {
                        gravity = Gravity.CENTER
                        setPadding(0, dp(7), 0, 0)
                    }
                )
                actionGrid.addView(cell, lp(0, -2).apply { weight = 1f })
                return button
            }
            val followButton =
                actionButton(if (detailFollowActive(data.series.id)) "✓" else "＋", "追剧") {
                    toggleFollowEverywhere(data.series, accountFavoriteButton)
                }
            accountFavoriteButton = followButton
            val allSeasons = actionButton("☰", "查看全集") {
                seasonAnchor?.let { anchor ->
                    scroll.post { scroll.smoothScrollTo(0, anchor.top) }
                }
            }
            val comments =
                actionButton("▤", "剧评") {
                    social.showComments(detailComments, startInReviews = true)
                }
            val related =
                actionButton("◎", "相关") {
                    scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
                }
            val cloud =
                actionButton("☁", "云预约") {
                    openCloudReservation(data.series, actionGrid)
                }
            secondaryActions = listOf(followButton, allSeasons, comments, related, cloud)
        } else {
            val secondary = row().apply { setPadding(0, dp(8), 0, 0) }
            info.addView(secondary)
            accountFavoriteButton =
                addButton(secondary, detailFavoriteLabel(data.series.id)) {
                    toggleFollowEverywhere(data.series, accountFavoriteButton)
                }
            val download = addButton(secondary, "下载") { openDownloadPicker(data.series) }
            synopsisButton =
                addButton(secondary, if (synopsisExpanded) "收起简介" else "完整简介") {
                    val previousScroll = scroll.scrollY
                    synopsisExpanded = !synopsisExpanded
                    synopsis.maxLines = if (synopsisExpanded) 20 else 2
                    synopsisButton.text = if (synopsisExpanded) "收起简介" else "完整简介"
                    scroll.post { scroll.scrollTo(0, previousScroll) }
                }
            secondaryActions = listOf(accountFavoriteButton!!, download, synopsisButton)
        }
        infoPanel.addView(hero)
        val episodeHead = row().apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(if (phone) dp(16) else 0, dp(TvStyle.GAP_SECTION), if (phone) dp(16) else 0, dp(TvStyle.GAP_TIGHT))
        }
        episodeHead.addView(
            text("选集", 17f, TvStyle.text).apply {
                typeface = TvType.strong
                contentDescription = "选集，第 ${episodeIndex + 1} 集，共 ${data.episodes.size} 集"
            },
            lp(0, -2).apply { weight = 1f },
        )
        episodeHead.addView(text("第 ${episodeIndex + 1} 集  ·  共 ${data.episodes.size} 集", 13f, muted))
        episodePanel.addView(episodeHead, lp(-1, -2))
        group = group.coerceIn(0, data.episodes.lastIndex / 20)
        val selector = EpisodeSelectorView(
            this, data.episodes.size, episodeIndex, group, resumeIndex, progress?.completed == true,
            onGroup = { index ->
                group = index
                showDetail(true)
                root.findViewWithTag<View>("episode-group-$index")?.requestFocus()
            },
            onJump = { focused, anchor ->
                tvTools.episodePicker(data.episodes.size, focused, anchor, ::playSelectedEpisode)
            },
            onSelect = ::playSelectedEpisode,
        )
        val seasonBlock =
            column()
                .apply {
                    setPadding(if (phone) dp(16) else 0, 0, if (phone) dp(16) else 0, 0)
                    addView(selector)
                }
        episodePanel.addView(seasonBlock)
        seasonAnchor = seasonBlock
        val groupButtons = selector.groupButtons
        val jump = selector.jump
        val episodes = selector.episodes
        val primary = if (phone) listOf(play) else listOf(play, detailComments)
        play.setTextColor(if (phone) TvStyle.onAccent else accent)
        if (!phone) {
            // 静止时是描边胶囊，只有拿到遥控器焦点才填强调色，避免详情页一进来就被红块吸走视线。
            fun paintPrimary(v: View, focused: Boolean) {
                v.background =
                    TvStyle.shape(
                        this@MainActivity,
                        if (focused) accent else Color.argb(26, 255, 255, 255),
                        border = accent,
                        radius = TvStyle.RADIUS_FULL,
                    )
                (v as? TextView)?.setTextColor(if (focused) Color.rgb(13, 16, 22) else accent)
            }
            paintPrimary(play, false)
            play.setOnFocusChangeListener { v, focused -> paintPrimary(v, focused) }
        }
        if (!phone) {
            secondaryActions.forEach {
                it.textSize = UiType.snap(13f)
                it.setTextColor(muted)
            }
        }
        // 详情页焦点一条直线：主操作行 → 功能行 → 当前集。选集区不再把上键交给分页条，
        // 否则焦点卡在右栏网格里回不到左边的“继续第 N 集 / 评论 / 下载”。
        val currentCell = episodes.getOrNull(continueTarget.index - group * 20)
        val focusTarget: View = currentCell ?: (groupButtons.getOrNull(group) ?: play)
        producerButton.nextFocusDownId = play.id
        primary.forEachIndexed { i, v ->
            v.nextFocusUpId = producerButton.id
            v.nextFocusLeftId = primary.getOrNull(i - 1)?.id ?: v.id
            v.nextFocusRightId = primary.getOrNull(i + 1)?.id ?: v.id
            v.nextFocusDownId = secondaryActions.getOrNull(i)?.id ?: focusTarget.id
        }
        secondaryActions.forEachIndexed { i, v ->
            v.nextFocusUpId = primary[minOf(i, primary.lastIndex)].id
            v.nextFocusLeftId = secondaryActions.getOrNull(i - 1)?.id ?: v.id
            v.nextFocusRightId = secondaryActions.getOrNull(i + 1)?.id ?: v.id
            v.nextFocusDownId = focusTarget.id
        }
        groupButtons.forEachIndexed { index, item ->
            item.nextFocusLeftId = groupButtons.getOrNull(index - 1)?.id ?: item.id
            item.nextFocusRightId = groupButtons.getOrNull(index + 1)?.id ?: jump.id
            item.nextFocusUpId = play.id
            item.nextFocusDownId = episodes.firstOrNull()?.id ?: item.id
        }
        jump.nextFocusLeftId = groupButtons.last().id
        jump.nextFocusUpId = play.id
        jump.nextFocusDownId = episodes.firstOrNull()?.id ?: jump.id
        // 网格第一排按上直接回主按钮；其余行仍在本排上移。
        episodes.take(10).forEach { it.nextFocusUpId = play.id }
        currentCell?.let { cell ->
            // 当前集向上一层就能摸到“继续第 N 集”，不用绕过右侧分页条。
            val rowIndex = episodes.indexOf(cell)
            if (rowIndex >= 10) cell.nextFocusUpId = episodes[rowIndex - 10].id
        }
        lateinit var section: RelatedWorksView
        // 制作方只是附属信息，读不到不该在详情页摆一行红字报错。后台静默补两次，
        // 仍失败就把这一行收起；正片、选集、评论都不受影响。
        fun loadProducerOnly(remaining: Int) {
            Thread {
                val result = runCatching { repository.producer(data.series.id) }
                main.post {
                    if (isDestroyed || screen != "detail" || detail?.series?.id != data.series.id) return@post
                    result.fold(
                        { producer ->
                            production = producer
                            producerButton.text =
                                producer?.let { "制作方：${it.name} · 查看作品\u00A0›" } ?: "制作方：暂无资料"
                            producerButton.isEnabled = producer != null
                            producerButton.visibility = if (producer == null) View.GONE else View.VISIBLE
                        },
                        {
                            if (remaining > 0) {
                                main.postDelayed({ loadProducerOnly(remaining - 1) }, 1500)
                            } else {
                                producerButton.visibility = View.GONE
                            }
                        },
                    )
                }
            }.apply { isDaemon = true }.start()
        }
        fun loadRelated(force: Boolean = false) {
            section.loading()
            work(
                {
                    val related = runCatching { repository.related(data.series.id, force) }
                    if (Thread.currentThread().isInterrupted) throw java.io.InterruptedIOException()
                    related to runCatching { repository.producer(data.series.id) }
                },
                { (related, credit) ->
                    related.fold(
                        {
                            section.show(
                                RelatedWorks.allSeasons(data.series, it),
                                RelatedWorks.sameIp(data.series, it),
                            )
                        },
                        { section.failed() },
                    )
                    credit.fold({ producer ->
                        production = producer
                        producerButton.text = producer?.let { "制作方：${it.name} · 查看作品\u00A0›" } ?: "制作方：暂无资料"
                        producerButton.isEnabled = producer != null
                        producerButton.visibility = if (producer == null) View.GONE else View.VISIBLE
                    }, { loadProducerOnly(2) })
                },
                { section.failed(); producerButton.visibility = View.GONE },
            )
        }
        section =
            RelatedWorksView(
                this,
                episodes,
                ::loadCover,
                cloudAccount::reservationLabel,
                { related, anchor ->
                    if (related.upcoming) {
                        if (!cloudAccount.signedIn) cloudAccount.show()
                        else {
                            val scope = cloudAccount.historyScope
                            val toast = { message: String ->
                                if (screen == "detail" && detail?.series?.id == data.series.id &&
                                    scope == cloudAccount.historyScope)
                                    Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
                            }
                            if (cloudAccount.reservationLabel(related) == "已预约") {
                                tvTools.confirm(
                                    "取消预约",
                                    "取消《${related.series.title}》的红果预约？会尝试同步删除官方账号里的预约。",
                                    anchor,
                                ) { cloudAccount.cancelReservation(related.series.id, toast) }
                            } else {
                                cloudAccount.reserve(related, toast)
                            }
                        }
                    } else {
                        if (detailTrail.size >= 10) detailTrail.removeFirst()
                        detailTrail.addLast(
                            DetailVisit(
                                data,
                                episodeIndex,
                                group,
                                detailCloudProgress,
                                detailCloudScope,
                            )
                        )
                        openDetail(related.series, fromRelated = true)
                    }
                },
                { loadRelated(true) },
            )
        retryProducer = { loadRelated(true) }
        relatedSection = section
        val sectionHost =
            column().apply {
                setPadding(if (phone) dp(16) else 0, dp(TvStyle.GAP_SECTION), if (phone) dp(16) else 0, 0)
                addView(section)
            }
        if (phone) infoPanel.addView(sectionHost)
        else footerPanel?.addView(sectionHost, lp(-1, -2))
        if (cloudAccount.signedIn && cloudAccount.reservationState(false).message == "尚未读取预约记录")
            cloudAccount.refreshReservations()
        loadRelated()
        if (
            cloudAccount.signedIn &&
                !cloudAccount.favoriteState().loaded &&
                !cloudAccount.favoriteState().loading
        )
            cloudAccount.refreshFavorites()
        // 从播放页返回也把焦点交给“继续第 N 集”：主操作一眼可达，按一下下键就到当前集，
        // 不再一回来就落在选集网格里出不去。
        play.requestFocus()
    }

    /** 详情页云预约：只预约同剧下一季仍待上线的作品，不让用户先翻到账户页。 */
    private fun openCloudReservation(series: Series, anchor: View) {
        work(
            { repository.related(series.id) },
            { rows ->
                val next = RelatedWorks.seasonsAfter(series, rows).firstOrNull { it.upcoming }
                if (next == null) {
                    tvTools.info(
                        "云预约",
                        "《${series.title}》暂时没有待上线的下一季；已上线剧集可直接观看。",
                        anchor,
                    )
                } else if (reservations.isReserved(next.series.id)) {
                    tvTools.confirm(
                        "取消预约",
                        "《${next.series.title}》已预约，上线后会在这台设备上提醒你。确定取消？",
                        anchor,
                    ) {
                        reservations.cancel(next.series.id)
                        if (cloudAccount.signedIn)
                            cloudAccount.cancelReservation(next.series.id) { }
                        Toast.makeText(this, "已取消预约", Toast.LENGTH_SHORT).show()
                    }
                } else {
                    // 本机记一份，没登录也能提醒；登录了再顺手同步到官方账号。
                    reservations.reserve(next.series, note = "《${next.series.title}》上线提醒")
                    if (cloudAccount.signedIn) {
                        cloudAccount.reserve(next) { Toast.makeText(this, it, Toast.LENGTH_SHORT).show() }
                    } else {
                        Toast.makeText(this, "已预约，上线后本机提醒（无需登录）", Toast.LENGTH_SHORT).show()
                    }
                }
            },
            {
                tvTools.info("云预约", "下一季信息读取失败，请稍后重试。", anchor)
            },
        )
    }

    // 正式播放入口：准备指定剧集的播放资源与播放器状态。
    private fun playEpisode(
        index: Int,
        position: Long = 0,
        autoplay: Boolean = true,
        recovering: Boolean = false,
        autoDowngrade: Boolean = false,
        automaticNext: Boolean = false,
        recreateView: Boolean = false,
        vvcSkip: Boolean = false,
    ) {
        lastOpenedMpvUrl = null
        // 只有"用户自己点的这一集"才重置跳过记录；自动换集和 VVC 跳集沿用一轮。
        if (!vvcSkip && !automaticNext) {
            vvcSkipFrom = null
            vvcSkipCount = 0
        }
        val keepOverlayHidden = screen == "player" && !panel && hud.visibility != View.VISIBLE
        val seamlessNext = automaticNext && library.seamlessPlayback
        val restoreControls = automaticNext && !seamlessNext && panel && !playError
        val restoreControlTag = if (restoreControls) controls.findFocus()?.tag else null
        if (automaticNext) {
            if (pendingEpisodeTarget != null) return
            automaticEpisodeFrom = episodeIndex
            automaticEpisodeAt = android.os.SystemClock.uptimeMillis()
        } else {
            automaticEpisodeFrom = -1
            automaticEpisodeAt = -1L
        }
        cancelEpisodeSwitch()
        cancelNextSeason()
        seasonSuppressed = false
        updater.interrupt()
        social.reset()
        val data = detail ?: return
        var playbackStarted = android.os.SystemClock.elapsedRealtime()
        val keepRecoveryStatus = recovering || (screen == "player" && playError && index == episodeIndex)
        val reuse =
            screen == "player" && player != null && playerView != null && (!playError || recovering) && !recreateView
        library.setWatched(data.series.id, false)
        val selectedIndex = index.coerceIn(0, data.episodes.lastIndex)
        if (
            position == 0L &&
                autoplay &&
                !recovering &&
                !playError &&
                queuedEpisode == selectedIndex &&
                queuedNext != null &&
                player?.hasNextMediaItem() == true
        ) {
            requestedAutoplay = true
            pausedForLifecycle = false
            // 预加载换集是最容易被看见的一次“弹菜单”：这里直接清掉控制层，
            // 不让上一集的进度条、标题、按钮跟到下一集画面上。
            if (seamlessNext) {
                cancelPanelAutoHide()
                panel = false
                controls.visibility = View.GONE
                controls.clearFocus()
                hud.visibility = View.GONE
                hideAutoplayOverlay = true
            }
            player?.seekToNextMediaItem()
            player?.play()
            return
        }
        val requestedId = data.episodes[selectedIndex]
        // 降级状态跟着"这部剧"走：同一部剧换集沿用，换到别的剧就恢复全局清晰度。
        if (softwareQualityLimitedSeries != null && softwareQualityLimitedSeries != data.series.id)
            softwareQualityLimitedSeries = null
        val requestedQuality = library.maxQuality
        val maxQuality =
            if (softwareQualityLimitedSeries == null || qualityPinnedByUser) requestedQuality
            else minOf(requestedQuality, SoftwareVideoFallback.QUALITY_LIMIT)
        val prepareKey = "$requestedId:$maxQuality"
        // Retain a nearly completed prefetch while keeping most of the foreground deadline available.
        val pending =
            if (position == 0L && !recovering) claimPendingPreparation(prepareKey) else null
        // 预取是"短超时试探"（speculative，不打高清接口）做的，最高只有 720P 时不能直接拿来播：
        // 否则每集的第 2 集起都继承 720P，设置里的 1080P 形同虚设。这里只接受达标的那份，
        // 不达标就丢掉，让前台这次按正常超时重新谈一遍（能拿到 1080 就播 1080）。
        val speculativeStream =
            if (!recovering && pending == null) preparedNext.take(prepareKey) else null
        val prefetched = speculativeStream?.takeIf {
            (it.rendition?.quality ?: 0) >= maxQuality || maxQuality <= 720
        }
        if (speculativeStream != null && prefetched == null) {
            android.util.Log.i(
                "HongguoTV",
                "Discard speculative episode stream quality=${speculativeStream.rendition?.quality} target=$maxQuality",
            )
            speculativeStream.close()
        }
        val claimedHttp =
            if (prefetched != null) prefetchHttp.also { prefetchHttp = null }
            else {
                closeTransport(prefetchHttp)
                prefetchHttp = null
                null
            }
        android.util.Log.i(
            "HongguoTV",
            "Episode transition target=${selectedIndex+1} cached=${prefetched!=null} warmupAttempts=$prefetchAttempts warmupRunning=${prefetchJob?.isDone==false}",
        )
        saveProgress()
        library.flush()
        invalidatePage()
        relayStopAsync() // 换集即结束上一会话；伴机兜底会另起新会话
        favoriteMonitor.stop()
        releaseCatalogViews()
        if (reuse) {
            cancelRecovery()
            cancelPrefetchState(keepPrepared = pending != null)
            tvTools.close()
            episodePanel?.dismiss()
            episodePanel = null
            playerListener?.let { player?.removeListener(it) }
            playerListener = null
            player?.stop()
            player?.clearMediaItems()
            video?.close()
            video = null
            closeTransport(playbackHttp)
            playbackHttp = null
            hideSeekHint()
            main.removeCallbacks(hideHud)
            main.removeCallbacks(seekRunnable)
            pendingSeek = null
        } else releasePlayer(keepPrepared = pending != null)
        artwork.cancelPage(clearMemory = true)
        playbackHttp = claimedHttp
        video = prefetched?.video
        var firstReady = true
        var firstFrame = true
        if (!recovering) {
            recovery.reset()
            allowSlowRecovery = false
            waitForEmptyPlaybackModels = false
            playbackPreparationUntil = android.os.SystemClock.elapsedRealtime() + 20_000
            autoRecoveredPlay = false
        }
        autoRecovery = false
        readySince = 0
        startPosition = position.coerceAtLeast(0)
        requestedAutoplay = autoplay
        if (autoplay) sleepStopped = false
        syncEntryChip?.visibility = View.GONE
        screen = "player"
        episodeIndex = selectedIndex
        aiMemory.rememberViewing(data.series, selectedIndex + 1)
        group = episodeIndex / 20
        // 手机模式默认竖屏播放，横屏视频也先竖着看；点右上角「⛶ 全屏」才横过来。
        // 关闭“始终竖屏播放”后恢复原来的默认横屏。电视盒子始终横屏。
        if (phoneUi() && !reuse) {
            requestedOrientation =
                if (tabletUi()) ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                else if (library.alwaysPortrait) ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                else ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
            playbackLandscape =
                requestedOrientation == ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
            window.decorView.systemUiVisibility =
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                    View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                    View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or
                    View.SYSTEM_UI_FLAG_FULLSCREEN or
                    View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                    View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
        }
        panel = false
        playError = false
        waitingForFirstFrame = true
        hideAutoplayOverlay = (seamlessNext || keepOverlayHidden) && !keepRecoveryStatus
        recoveryDisplayActive = keepRecoveryStatus
        relayAttempted = false
        relaySlowHintShown = false
        stopRelaySpeedWatch()
        playbackReady = false
        episodeDuration = 0
        quality = ""
        attemptedQuality = 0
        currentTrack = null
        currentRendition = null
        currentTiers = emptyList()
        if (!autoDowngrade) autoDowngrades = 0
        pausedForLifecycle = !autoplay
        player?.playWhenReady = requestedAutoplay
        prefetchAttempts = 0
        prefetchAttemptAt = 0
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (!reuse) {
            root.removeAllViews()
            root.setBackgroundColor(Color.BLACK)
            // 画质增强走 GL 特效链，必须用 TextureView 输出；布局里已固定 texture_view。
            val view =
                (layoutInflater.inflate(R.layout.video_player, root, false) as PlayerView).apply {
                    useController = false
                    resizeMode = frameResizeMode()
                    isFocusable = false
                    setKeepContentOnPlayerReset(true)
                    setShutterBackgroundColor(Color.BLACK)
                    setShowBuffering(PlayerView.SHOW_BUFFERING_NEVER)
                }
            playerView = view
            applyVideoEnhance(player)
            root.addView(view, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER))
            view.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
                applyVideoRotation()
                syncDanmakuBand()
            }
            view.post {
                if (playerView === view) {
                    applyVideoRotation()
                    syncDanmakuBand()
                }
            }
            // 顶部渐隐层，保证返回/全屏胶囊在亮画面上也看得清。
            root.addView(
                View(this).apply {
                    background = GradientDrawable(
                        GradientDrawable.Orientation.TOP_BOTTOM,
                        intArrayOf(Color.argb(150, 0, 0, 0), Color.TRANSPARENT),
                    )
                },
                FrameLayout.LayoutParams(-1, dp(96), Gravity.TOP),
            )
            // 弹幕层必须先挂：之后加的返回键、剧集信息、清晰度角标都在它上面，
            // 否则密弹幕会直接盖住「1080P · 1920×1080」和「第 N 集 / 共 M 集」。
            social.attach(root)
            if (phoneUi()) {
                // 手机没有遥控器：手势层接管画面（单击开合、双击快进快退、长按倍速、侧滑亮度音量）。
                installPlayerGestures(view)
                // 手机顶部只保留「返回 + 第 N 集 / 共 M 集 + 小窗 + 选集」。
                // 倍速、弹幕开关、弹幕设置、全屏统一收进底部胶囊，单手可达。
                val header = row().apply {
                    isClickable = false
                    isFocusable = false
                    gravity = Gravity.CENTER_VERTICAL
                }
                phoneHeader = header
                root.addView(
                    header,
                    FrameLayout.LayoutParams(-1, -2, Gravity.TOP or Gravity.START).apply {
                        setMargins(
                            dp(14),
                            dp(if (resources.configuration.orientation ==
                                    android.content.res.Configuration.ORIENTATION_PORTRAIT) 30 else 12),
                            dp(14),
                            0,
                        )
                    },
                )
                val back =
                    text("‹", 25f, Color.WHITE).apply {
                        gravity = Gravity.CENTER
                        contentDescription = "返回"
                        isFocusable = false
                        setOnClickListener { returnToDetail(false) }
                    }
                header.addView(back, LinearLayout.LayoutParams(dp(44), dp(44)))
                playbackMeta =
                    text("", 17f, Color.WHITE).apply {
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                        typeface = TvType.strong
                        setPadding(dp(10), 0, dp(8), 0)
                        isFocusable = false
                    }
                header.addView(playbackMeta, LinearLayout.LayoutParams(0, -2, 1f))
                val pip =
                    text("▣", 22f, Color.WHITE).apply {
                        gravity = Gravity.CENTER
                        contentDescription = "小窗播放"
                        isFocusable = false
                        setOnClickListener { enterPlaybackPip() }
                    }
                header.addView(pip, LinearLayout.LayoutParams(dp(44), dp(44)))
                lateinit var episodes: TextView
                episodes =
                    text("选集 ›", 15f, Color.WHITE).apply {
                        gravity = Gravity.CENTER
                        setPadding(dp(10), 0, 0, 0)
                        isFocusable = false
                        contentDescription = "选集"
                        setOnClickListener { showEpisodePanel(this) }
                    }
                header.addView(episodes, LinearLayout.LayoutParams(-2, dp(44)))
                // 竖屏时底部胶囊够不到：横竖切换单独浮在画面正中，方块图标点一下转屏。
                val orient =
                    text("⛶", 24f, Color.WHITE).apply {
                        gravity = Gravity.CENTER
                        isFocusable = false
                        contentDescription = "横屏播放"
                        background = TvStyle.shape(
                            this@MainActivity,
                            Color.argb(120, 11, 15, 21),
                            Color.argb(70, 255, 255, 255),
                            radius = 28,
                        )
                        visibility = View.GONE
                        setOnClickListener { togglePlaybackOrientation() }
                    }
                phoneFullscreenChip = orient
                root.addView(orient, FrameLayout.LayoutParams(dp(56), dp(56), Gravity.CENTER))
            }
            // 控制条收起后仍然显示的信息条：设置里逐项开关，默认全关，保持画面干净。
            val infoBox =
                column().apply {
                    isClickable = false
                    isFocusable = false
                    setPadding(dp(14), dp(3), dp(14), dp(4))
                    visibility = View.GONE
                }
            infoTitle =
                text("", if (phoneUi()) 15f else 17f, Color.WHITE).apply {
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    typeface = TvType.strong
                    setShadowLayer(2f, 0f, 1f, Color.argb(190, 0, 0, 0))
                }
            infoEpisode =
                text("", if (phoneUi()) 13f else 15f, Color.argb(240, 255, 255, 255)).apply {
                    setPadding(0, dp(2), 0, 0)
                    setShadowLayer(2f, 0f, 1f, Color.argb(190, 0, 0, 0))
                }
            infoSpeed =
                text("", if (phoneUi()) 12f else 14f, Color.argb(215, 255, 255, 255)).apply {
                    setPadding(0, dp(2), 0, 0)
                    setShadowLayer(2f, 0f, 1f, Color.argb(190, 0, 0, 0))
                }
            infoClock =
                text("", if (phoneUi()) 12f else 14f, Color.argb(200, 255, 255, 255)).apply {
                    setPadding(0, dp(2), 0, 0)
                    setShadowLayer(2f, 0f, 1f, Color.argb(190, 0, 0, 0))
                }
            listOf(infoTitle, infoEpisode, infoSpeed, infoClock).forEach { infoBox.addView(it) }
            playbackInfo = infoBox
            root.addView(
                infoBox,
                FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.START).apply {
                    topMargin =
                        if (phoneUi()) statusBarInset() + dp(4)
                        else (resources.displayMetrics.heightPixels * .05f).toInt()
                    leftMargin = if (phoneUi()) dp(2) else dp(widthDp() * .05f)
                },
            )
            playerResolutionBadge =
                text("", 11.5f, Color.WHITE).apply {
                    setPadding(dp(8), dp(3), dp(8), dp(3))
                    background = TvStyle.shape(this@MainActivity, Color.argb(150, 11, 15, 21), radius = 7)
                    isFocusable = false
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    visibility = View.GONE
                }.also { badge ->
                    root.addView(
                        badge,
                        FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.START).apply {
                            topMargin =
                                if (phoneUi()) statusBarInset() + dp(52)
                                else (resources.displayMetrics.heightPixels * .05f).toInt() + dp(58)
                            leftMargin = if (phoneUi()) dp(12) else dp(widthDp() * .05f)
                        },
                    )
                }
            persistentBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
                max = 1000
                progressTintList = android.content.res.ColorStateList.valueOf(accent)
                isFocusable = false
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                visibility = View.GONE
            }
            root.addView(persistentBar, FrameLayout.LayoutParams(-1, dp(3), Gravity.BOTTOM))
            seekHint = text("", 18f, Color.WHITE).apply {
                setPadding(dp(10), dp(4), dp(10), dp(4))
                background = rounded(Color.argb(150, 11, 15, 21))
                visibility = View.GONE
            }
            root.addView(seekHint, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
            playbackClock = TextClock(this).apply {
                format12Hour = "HH:mm"
                format24Hour = "HH:mm"
                textSize = UiType.snap(18f)
                setTextColor(Color.WHITE)
                setPadding(dp(10), dp(5), dp(10), dp(5))
                background = rounded(Color.argb(150, 11, 15, 21))
                isFocusable = false
                visibility = if (phoneUi()) View.GONE else View.VISIBLE
            }.also { clock ->
                root.addView(clock, FrameLayout.LayoutParams(-2, -2,
                    if (phoneUi()) Gravity.TOP or Gravity.CENTER_HORIZONTAL
                    else Gravity.TOP or Gravity.END).apply {
                    topMargin = (resources.displayMetrics.heightPixels * .05f).toInt()
                    if (!phoneUi()) rightMargin = dp(widthDp() * .05f)
                })
            }
            hud =
                column().apply {
                    setPadding(
                        dp(widthDp() * .05f),
                        dp(12),
                        dp(widthDp() * .05f),
                        hudBottomPadding(),
                    )
                    background =
                        GradientDrawable(
                            GradientDrawable.Orientation.TOP_BOTTOM,
                             intArrayOf(
                                Color.TRANSPARENT,
                                Color.argb(0x90, 11, 15, 21),
                                Color.argb(0xD4, 11, 15, 21),
                            ),
                        )
                }
            playbackText =
                text("", if (phoneUi()) 12f else 15f,
                    if (phoneUi()) Color.argb(220, 230, 234, 240) else Color.LTGRAY).apply {
                    setPadding(0, if (phoneUi()) dp(2) else dp(10), 0, if (phoneUi()) dp(5) else dp(9))
                    maxLines = if (phoneUi()) 3 else Int.MAX_VALUE
                    ellipsize = TextUtils.TruncateAt.END
                }
            if (phoneUi()) {
                // 手机底部标题行：剧名、进详情；连播由播放/暂停状态决定，不再显示开关。
                val titleRow = row().apply {
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(0, dp(2), 0, dp(7))
                }
                playbackTitle =
                    text("", 16f, Color.WHITE).apply {
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                        typeface = TvType.strong
                        isFocusable = false
                        setOnClickListener { returnToDetail(false) }
                    }
                titleRow.addView(playbackTitle, LinearLayout.LayoutParams(0, -2, 1f))
                titleRow.addView(
                    text("›", 18f, Color.argb(210, 255, 255, 255)).apply {
                        setPadding(dp(5), 0, 0, 0)
                        isFocusable = false
                        setOnClickListener { returnToDetail(false) }
                    },
                )
                hud.addView(titleRow)
            } else {
                playbackTitle =
                    text("", 23f, Color.WHITE).apply {
                        maxLines = 2
                        ellipsize = TextUtils.TruncateAt.END
                        typeface = TvType.strong
                    }
                hud.addView(playbackTitle)
                hud.addView(playbackText)
            }
            progressBar =
                SeekBar(this).apply {
                    max = 1000
                    progressDrawable = getDrawable(R.drawable.player_seek)
                    thumb = getDrawable(R.drawable.player_seek_thumb)
                    splitTrack = false
                    background = null
                    setPadding(dp(2), dp(5), dp(2), dp(5))
                    minimumHeight = dp(if (phoneUi()) 24 else 32)
                    setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                        override fun onProgressChanged(seekBar: SeekBar?, value: Int, fromUser: Boolean) {
                            if (!fromUser) return
                            val duration = player?.duration?.coerceAtLeast(0) ?: 0
                            if (duration > 0) {
                                val target = duration * value / 1000
                                playbackText.text = "拖动到 ${formatTime(target)} / ${formatTime(duration)}"
                            }
                        }

                        override fun onStartTrackingTouch(seekBar: SeekBar?) {
                            userSeeking = true
                            main.removeCallbacks(hideHud)
                            if (hud.visibility != View.VISIBLE) showHud()
                        }

                        override fun onStopTrackingTouch(seekBar: SeekBar?) {
                            val duration = player?.duration?.coerceAtLeast(0) ?: 0
                            if (duration > 0) {
                                val target = duration * (seekBar?.progress ?: 0) / 1000
                                pendingSeek = null
                                player?.seekTo(target.coerceIn(0, duration))
                            }
                            userSeeking = false
                            updatePlaybackText()
                            showHud()
                        }
                    })
                }
            hud.addView(progressBar, lp(-1, dp(if (phoneUi()) 24 else 32)))
            if (!phoneUi()) {
                hud.addView(
                    text(
                        "观看时 ↑ 上一集  ↓ 下一集  ← → 快退/快进\n确认 暂停/继续并打开菜单 · 菜单键 打开菜单",
                        13f,
                        Color.LTGRAY,
                    ).apply {
                        setPadding(0, dp(12), 0, 0)
                    }
                )
            }
            controls =
                column().apply {
                    setPadding(0, if (phoneUi()) dp(8) else dp(12), 0, 0)
                    visibility = View.GONE
                }
            hud.addView(controls)
            // 控制层宿主：全屏透明、不拦截画面手势；竖屏只移动里面的 hud 到视频下沿。
            val hudHost = FrameLayout(this).apply {
                isClickable = false
                isFocusable = false
                clipChildren = false
            }
            root.addView(hudHost, FrameLayout.LayoutParams(-1, -1))
            hudHost.addView(hud, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
            // 播放页调试浮层：只在设置里打开「播放页调试信息」时出现，不拦手势。
            debugHud = TextView(this).apply {
                textSize = 11f
                setTextColor(0xFFB9F6CA.toInt())
                setPadding(dp(8), dp(6), dp(8), dp(6))
                typeface = android.graphics.Typeface.MONOSPACE
                background = GradientDrawable().apply {
                    cornerRadius = dp(8).toFloat()
                    setColor(0x99000000.toInt())
                }
                isClickable = false
                visibility = View.GONE
            }
            root.addView(
                debugHud,
                FrameLayout.LayoutParams(-2, -2).apply {
                    gravity = Gravity.TOP or Gravity.END
                    topMargin = dp(if (phoneUi()) 56 else 10)
                    rightMargin = dp(10)
                },
            )
        }
        updatePlayerHeading()
        playbackText.text = preparingPlaybackText(recoveryDisplayActive, lastPlaybackFailure, false)
        progressBar.progress = 0
        progressBar.visibility = View.VISIBLE
        main.removeCallbacks(hideHud)
        hud.visibility = if (hideAutoplayOverlay) View.GONE else View.VISIBLE
        updateClock()
        controls.removeAllViews()
        controls.visibility = if (recoveryDisplayActive) View.VISIBLE else View.GONE
        if (recoveryDisplayActive) {
            addButton(controls, "取消恢复") { stopPreparingPlayback() }
            addButton(controls, "返回选集") { returnToDetail(true) }
        }
        transportPlay = null
        sleepButton = null
        suppressControlsUntilFirstFrame = hideAutoplayOverlay || seamlessNext || keepOverlayHidden
        if (restoreControls || (phoneUi() && !hideAutoplayOverlay && !suppressControlsUntilFirstFrame)) {
            showPanel()
            if (restoreControls && restoreControlTag != null)
                controls.findViewWithTag<View>(restoreControlTag)?.requestFocus()
        }
        syncMediaSession()
        val ticket = generation
        var usedPending = false
        work(
            {
                val remaining = if (slowRecoveryAllowed) 20_000L else
                    playbackPreparationUntil - android.os.SystemClock.elapsedRealtime()
                if (remaining <= 0) throw java.net.SocketTimeoutException("播放准备超时")
                RequestScope.withDeadline(System.nanoTime() + java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(remaining)) {
                    val prepared =
                        prefetched
                            ?: pending?.let {
                                awaitPreparedEpisode(it, remaining).also { ready -> usedPending = ready != null }
                            }
                    prepared
                        ?: openStream(
                            repository.http,
                            repository,
                            requestedId,
                            maxQuality,
                            CodecCapabilities::supports,
                            recentPlaybackSources,
                            metadataAhead = data.episodes.drop(selectedIndex + 1).take(2),
                            localFirst = true,
                        ) {
                            it == null || CodecCapabilities.supports(it)
                        }
                        ?: throw java.io.IOException("没有当前设备可播放的清晰度，请稍后再试或选择其他剧集")
                }
            },
            { opened ->
                if (promotedPreparation === pending) promotedPreparation = null
                if (pending != null) {
                    if (usedPending) playbackHttp = pending.http else closeTransport(pending.http)
                }
                val remote = opened.video
                video = remote
                applyOpenedStream(opened, requestedQuality)
                val p =
                    ensurePlayer()
                p.setPlaybackSpeed(library.playbackSpeed)
                val listener =
                    object : Player.Listener {
                        private fun active() =
                            player === p &&
                                generation == ticket &&
                                p.currentMediaItem?.mediaId == data.episodes.getOrNull(episodeIndex)

                        override fun onPlaybackStateChanged(state: Int) {
                            if (!active()) return
                            if (state == Player.STATE_READY) {
                                if (!p.currentTracks.isTypeSelected(C.TRACK_TYPE_VIDEO)) {
                                    playerFailure(
                                        PlaybackException(
                                            "资源没有可解码的视频轨道",
                                            null,
                                            PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
                                        )
                                    )
                                    return
                                }
                                playbackReady = true
                                episodeDuration = p.duration.coerceAtLeast(0)
                                if (firstReady) {
                                    firstReady = false
                                    readySince = android.os.SystemClock.elapsedRealtime()
                                    android.util.Log.i(
                                        "HongguoTV",
                                        "Playback ready episode=${episodeIndex+1} preloaded=${prefetched!=null} reused=$reuse elapsedMs=${readySince-playbackStarted}",
                                    )
                                }
                                if (hud.visibility == View.VISIBLE || library.alwaysShowProgress) updatePlaybackText()
                            }
                            syncMediaSession()
                            if (state == Player.STATE_ENDED) {
                                saveProgress(true)
                                if (sleepTimer.episodeEnded()) stopForSleep()
                                else if (pendingEpisodeTarget != null) return
                                else if (
                                    foreground &&
                                        requestedAutoplay &&
                                        !pausedForLifecycle &&
                                        library.autoNext &&
                                        episodeIndex < data.episodes.lastIndex
                                )
                                    playEpisode(episodeIndex + 1, automaticNext = true)
                                else {
                                    val continueSeason = requestedAutoplay
                                    requestedAutoplay = false
                                    p.pause()
                                    playbackText.text = "本集已结束"
                                    showPanel()
                                    if (continueSeason && foreground && !pausedForLifecycle && !sleepStopped && library.autoNext &&
                                        episodeIndex == data.episodes.lastIndex) finishSeason(data)
                                }
                            }
                        }

                        override fun onRenderedFirstFrame() {
                            if (active() && firstFrame) {
                                firstFrame = false
                                playbackFirstFrame()
                                val firstFrameMs =
                                    android.os.SystemClock.elapsedRealtime() - playbackStarted
                                UpstreamRouteSync.recordFirstFrame(this@MainActivity, firstFrameMs)
                                android.util.Log.i(
                                    "HongguoTV",
                                    "Playback first frame episode=${episodeIndex+1} preloaded=${prefetched!=null} reused=$reuse elapsedMs=$firstFrameMs",
                                )
                            }
                        }

                        override fun onIsPlayingChanged(playing: Boolean) {
                            if (active()) {
                                if (hud.visibility == View.VISIBLE) showHud()
                                if (playing && panel && !playError) schedulePanelAutoHide()
                                syncMediaSession()
                            }
                        }

                        override fun onPlaybackParametersChanged(parameters: PlaybackParameters) {
                            if (active()) syncMediaSession()
                        }

                        override fun onPositionDiscontinuity(
                            oldPosition: Player.PositionInfo,
                            newPosition: Player.PositionInfo,
                            reason: Int,
                        ) {
                            if (
                                player === p &&
                                    generation == ticket &&
                                    newPosition.mediaItem?.mediaId ==
                                        queuedNext?.let {
                                            data.episodes.getOrNull(queuedEpisode)
                                        } &&
                                    reason in
                                        listOf(
                                            Player.DISCONTINUITY_REASON_AUTO_TRANSITION,
                                            Player.DISCONTINUITY_REASON_SEEK,
                                        )
                            ) {
                                if (
                                    advanceQueuedEpisode(
                                        oldPosition.positionMs,
                                        reason == Player.DISCONTINUITY_REASON_AUTO_TRANSITION,
                                    )
                                ) {
                                    playbackStarted = android.os.SystemClock.elapsedRealtime()
                                    firstReady = true
                                    firstFrame = true
                                }
                            }
                            if (active()) syncMediaSession()
                        }

                        override fun onPlayerError(error: PlaybackException) {
                            if (active()) playerFailure(error)
                        }

                        // 拿到真实视频宽高后重算一次铺满倍数：不补这一条，等比/拉伸铺满要等
                        // 下一次布局才生效，实际表现就是"选了没反应"。
                        override fun onVideoSizeChanged(size: androidx.media3.common.VideoSize) {
                            if (active()) main.post { syncDanmakuBand() }
                        }
                    }
                playerListener = listener
                p.addListener(listener)
                val source = episodeSource(remote, requestedId, opened.localFile)
                p.setMediaSource(source)
                p.seekTo(position.coerceAtLeast(0))
                p.prepare()
                p.playWhenReady =
                    foreground && requestedAutoplay && !pausedForLifecycle && episodePanel == null
            },
            { problem ->
                cancelPromotedPreparation()
                playerFailure(problem)
            },
        )
        // work() 会先取消上一项工作，因此在它建立新任务之后绑定本次接管资源。
        promotedPreparation = pending
    }

    private fun claimPendingPreparation(key: String): PendingEpisodePreparation? {
        if (prefetchedFor != key || preparedNext.isFresh(key)) return null
        val job = prefetchJob?.takeIf { !it.isDone } ?: return null
        val ticket = preparedNext.ticketFor(key) ?: return null
        val scope = prefetchScope ?: return null
        val http = prefetchHttp ?: return null
        prefetchJob = null
        prefetchScope = null
        prefetchHttp = null
        prefetchedFor = ""
        return PendingEpisodePreparation(key, ticket, job, scope, http)
    }

    private fun awaitPreparedEpisode(pending: PendingEpisodePreparation, remainingMillis: Long): OpenedStream? {
        try {
            pending.job.get(minOf(400L, remainingMillis), java.util.concurrent.TimeUnit.MILLISECONDS)
        } catch (_: java.util.concurrent.TimeoutException) {
            cancelPreparedWork(pending)
            return null
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            throw java.io.InterruptedIOException("播放准备已取消")
        } catch (_: java.util.concurrent.ExecutionException) {
            // A failed background request leaves the foreground path available.
        } catch (_: java.util.concurrent.CancellationException) {
            // Check the foreground scope below before using the network again.
        }
        RequestScope.ensureActive()
        return preparedNext.take(pending.key, pending.ticket)
    }

    private fun cancelPreparedWork(pending: PendingEpisodePreparation) {
        preparedNext.take(pending.key, pending.ticket)?.close()
        pending.scope.cancel()
        pending.job.cancel(true)
    }

    private fun cancelPromotedPreparation() {
        val pending = promotedPreparation ?: return
        promotedPreparation = null
        cancelPreparedWork(pending)
        closeTransport(pending.http)
    }

    private fun closeTransport(http: okhttp3.OkHttpClient?) {
        if (http == null) return
        // Closing an idle TLS connection can write close_notify; keep it off the UI thread.
        networkCleanup.execute {
            http.dispatcher.cancelAll()
            http.connectionPool.evictAll()
            http.dispatcher.executorService.shutdown()
        }
    }

    private fun cancelPrefetch() {
        cancelPrefetchState(keepPrepared = false)
    }

    private fun cancelPrefetchState(keepPrepared: Boolean) {
        clearQueuedEpisode()
        prefetchScope?.cancel()
        prefetchScope = null
        if (!keepPrepared) preparedNext.clear()
        prefetchJob?.cancel(true)
        prefetchJob = null
        closeTransport(prefetchHttp)
        prefetchHttp = null
        prefetchedFor = ""
    }

    private fun maybePrefetch() {
        val p = player ?: return
        val data = detail ?: return
        if (
            !foreground ||
                !p.isPlaying ||
                !library.preloadNext ||
                playError ||
                sleepStopped ||
                sleepTimer.episodesLeft == 1 ||
                queuedNext != null ||
                episodeIndex >= data.episodes.lastIndex
        )
            return
        val id = data.episodes[episodeIndex + 1]
        val metadataAhead = data.episodes.drop(episodeIndex + 2).take(2)
        val quality = library.maxQuality
        val key = "$id:$quality"
        if (preparedNext.isFresh(key) || prefetchJob?.isDone == false) return
        val now = android.os.SystemClock.elapsedRealtime()
        if (
            readySince == 0L ||
                !PrefetchPolicy.canStart(
                    p.currentPosition,
                    p.duration,
                    p.playbackParameters.speed,
                    now - readySince,
                    p.bufferedPosition - p.currentPosition,
                )
        )
            return
        if (
            prefetchAttempts >= 3 ||
                (prefetchAttempts > 0 && now - prefetchAttemptAt < 15_000) ||
                repository.shouldDeferPlaybackPrefetch() ||
                connectivity.isActiveNetworkMetered ||
                !networkAvailable()
        )
            return
        cancelPrefetch()
        prefetchedFor = key
        prefetchAttemptAt = now
        prefetchAttempts++
        val ticket = preparedNext.begin(key)
        val http = newPrefetchTransport()
        prefetchHttp = http
        val scope = RequestScope()
        prefetchScope = scope
        prefetchJob =
            prefetchWorker.submit {
                try {
                    val prepared =
                        scope.run {
                            RequestScope.withDeadline(System.nanoTime() + TimeUnit.SECONDS.toNanos(5)) {
                                openStream(
                                    http,
                                    repository,
                                    id,
                                    quality,
                                    CodecCapabilities::supports,
                                    recentPlaybackSources,
                                    initialBytes = 32 * 1024,
                                    metadataAhead = metadataAhead,
                                    speculative = true,
                                    localFirst = true,
                                ) {
                                    it == null || CodecCapabilities.supports(it)
                                } ?: throw java.io.IOException("没有当前设备可播放的清晰度")
                            }
                        }
                    if (preparedNext.complete(ticket, key, prepared)) {
                        android.util.Log.i(
                            "HongguoTV",
                            "Next episode header ready; handing media buffering to playback queue",
                        )
                        main.post { queuePreparedEpisode(key) }
                    }
                } catch (problem: Exception) {
                    android.util.Log.i(
                        "HongguoTV",
                        "Next episode preparation unavailable: ${problem.javaClass.simpleName}",
                    )
                }
            }
    }

    private fun newPrefetchTransport(): okhttp3.OkHttpClient =
        repository.http
            .newBuilder()
            .dispatcher(okhttp3.Dispatcher())
            .connectionPool(okhttp3.ConnectionPool())
            .build()

    private fun episodeSource(remote: RemoteVideo?, id: String, localFile: java.io.File? = null): MediaSource {
        val uri = if (localFile != null) Uri.fromFile(localFile) else Uri.parse("hongguotv://episode/$id")
        val streamUrl = remote?.info?.url.orEmpty()
        val hls = streamUrl.contains(".m3u8", ignoreCase = true)
        val sniff = localFile == null && sniffEpisodeId == id
        val item = MediaItem.Builder()
            .setMediaId(id)
            .setUri(uri)
            .apply {
                // 第一次按 MP4 走；解析失败后这一次不给 MIME，让解析器自己嗅探容器（TS/FLV/MP4 都能认）。
                if (hls) setMimeType(MimeTypes.APPLICATION_M3U8)
                else if (!sniff) setMimeType(MimeTypes.VIDEO_MP4)
            }
            .build()
        if (localFile != null) {
            return ProgressiveMediaSource.Factory(DefaultDataSource.Factory(this))
                .createMediaSource(item)
        }
        if (hls) {
            return androidx.media3.exoplayer.hls.HlsMediaSource.Factory(
                DefaultDataSource.Factory(this),
            ).createMediaSource(item)
        }
        return playbackSourceFactory { VideoDataSource(requireNotNull(remote) { "远程视频未打开" }) }
            .createMediaSource(item)
    }

    private fun queuePreparedEpisode(key: String) {
        val p = player ?: return
        val data = detail ?: return
        val next = episodeIndex + 1
        if (
            !foreground ||
                screen != "player" ||
                playError ||
                !library.autoNext ||
                sleepStopped ||
                sleepTimer.episodesLeft == 1 ||
                queuedNext != null ||
                next !in data.episodes.indices ||
                key != "${data.episodes[next]}:${library.maxQuality}" ||
                p.mediaItemCount != 1 ||
                p.currentMediaItem?.mediaId != data.episodes[episodeIndex]
        )
            return
        val prepared = preparedNext.take(key) ?: return
        // 预取只试探到 720P 时不要塞进播放队列，否则自动下一集直接继承 720P。
        // 不入队的话，这一集播完会走正常换集流程，前台按正常超时重新谈高清。
        val preparedQuality = prepared.rendition?.quality ?: 0
        if (preparedQuality < library.maxQuality && library.maxQuality > 720) {
            android.util.Log.i(
                "HongguoTV",
                "Skip queueing speculative episode quality=$preparedQuality target=${library.maxQuality}",
            )
            prepared.close()
            closeTransport(prefetchHttp)
            prefetchHttp = null
            return
        }
        queuedNext = prepared
        queuedHttp = prefetchHttp
        prefetchHttp = null
        queuedEpisode = next
        p.addMediaSource(episodeSource(prepared.video, data.episodes[next], prepared.localFile))
        android.util.Log.i("HongguoTV", "Next episode added to playback queue target=${next+1}")
    }

    private fun clearQueuedEpisode() {
        val p = player
        if (queuedNext != null && p != null && p.currentMediaItemIndex + 1 < p.mediaItemCount)
            p.removeMediaItems(p.currentMediaItemIndex + 1, p.mediaItemCount)
        queuedNext?.close()
        queuedNext = null
        queuedEpisode = -1
        closeTransport(queuedHttp)
        queuedHttp = null
    }

    /** Queue transition only: no stop, clearMediaItems, setMediaSource or prepare. */
    private fun advanceQueuedEpisode(oldPosition: Long, completed: Boolean): Boolean {
        val p = player ?: return false
        val data = detail ?: return false
        val next = queuedNext ?: return false
        if (
            queuedEpisode != episodeIndex + 1 ||
                p.currentMediaItem?.mediaId != data.episodes.getOrNull(queuedEpisode)
        )
            return false
        val old =
            WatchProgress(
                data.series,
                data.episodes[episodeIndex],
                episodeIndex,
                oldPosition.coerceAtLeast(0),
                maxOf(episodeDuration, oldPosition),
                completed,
                System.currentTimeMillis(),
            )
        library.save(old)
        val previous = video
        val previousHttp = playbackHttp
        social.reset()
        video = next.video
        playbackHttp = queuedHttp
        if (completed) {
            automaticEpisodeFrom = episodeIndex
            automaticEpisodeAt = android.os.SystemClock.uptimeMillis()
        }
        episodeIndex = queuedEpisode
        group = episodeIndex / 20
        queuedNext = null
        queuedHttp = null
        queuedEpisode = -1
        if (p.currentMediaItemIndex > 0) p.removeMediaItems(0, p.currentMediaItemIndex)
        previous?.close()
        closeTransport(previousHttp)
        hideSeekHint()
        applyOpenedStream(next, library.maxQuality)
        autoDowngrades = 0
        pendingSeek = null
        startPosition = 0
        playbackReady = p.playbackState == Player.STATE_READY
        episodeDuration = p.duration.coerceAtLeast(0)
        readySince = android.os.SystemClock.elapsedRealtime()
        prefetchAttempts = 0
        prefetchAttemptAt = 0
        cancelRecovery()
        recovery.reset()
        updatePlayerHeading()
        if (panel && completed) {
            if (pendingEpisodeTarget == null) showPanel()
        } else {
            controls.removeAllViews()
            controls.visibility = View.GONE
            panel = false
        }
        // Preserve a hidden overlay for both automatic and remote episode switches.
        hideAutoplayOverlay = completed || hud.visibility != View.VISIBLE
        if (hideAutoplayOverlay && !panel && !playerModalOpen()) hidePlaybackOverlay()
        if (!panel) transportPlay = null
        saveProgress()
        syncMediaSession()
        android.util.Log.i("HongguoTV", "Playback queue transition episode=${episodeIndex+1}")
        if (completed && sleepTimer.episodeEnded()) stopForSleep()
        return true
    }

    private fun networkAvailable(): Boolean = NetworkCompat.available(connectivity)

    private fun currentPosition(): Long =
        pendingSeek ?: player?.currentPosition?.takeIf { playbackReady } ?: startPosition

    private fun cancelRecovery() {
        main.removeCallbacks(retryRunnable)
        main.removeCallbacks(recoveryCountdown)
        retryPending = false
        autoRecovery = false
    }

    private fun showRecoveryStatus(remainingMillis: Long) {
        playbackText.text =
            recoveryStatusText(
                failure = lastPlaybackFailure,
                autoplay = retryAutoplay,
                slow = recovery.slow,
                attempt = recovery.attempts + 1,
                total = if (slowRecoveryAllowed) recovery.total else recovery.fastAttempts,
                remainingMillis = remainingMillis,
                positionText = formatTime(retryPosition),
            )
    }

    private fun scheduleRecovery() {
        if (!foreground || !playError || !autoRecovery || retryPending) return
        if (!recovery.remaining || (!slowRecoveryAllowed &&
            (recovery.slow || android.os.SystemClock.elapsedRealtime() >= playbackPreparationUntil))) {
            autoRecovery = false
            playbackText.text = (if (recovery.remaining)
                "$lastPlaybackFailure\n快速恢复暂未成功，可立即重试、换集或选择继续等待。"
                else recoveryExhaustedText(lastPlaybackFailure))
            recoveryAction?.apply {
                text = if (recovery.remaining) "继续等待恢复" else "恢复次数已用尽"
                isEnabled = recovery.remaining
            }
            return
        }
        if (!networkAvailable()) {
            playbackText.text =
                "$lastPlaybackFailure\n网络已断开，联网后自动续播 · 第 ${episodeIndex+1} 集 ${formatTime(retryPosition)}"
            return
        }
        val plannedDelay = recovery.delayMillis ?: return
        val delay = if (slowRecoveryAllowed) plannedDelay else minOf(plannedDelay,
            (playbackPreparationUntil - android.os.SystemClock.elapsedRealtime()).coerceAtLeast(0))
        recoveryScheduledAt = android.os.SystemClock.uptimeMillis()
        recoveryDelayMillis = delay
        showRecoveryStatus(delay)
        retryPending = true
        main.postDelayed(retryRunnable, delay)
        main.postDelayed(recoveryCountdown, 1000)
    }

    /** 按需展示的脱敏诊断详情（issue #38）：机型/系统/版本/失败阶段/恢复计数，便于截图定位。 */
    private fun playbackDiagnostics(): String =
        try {
            "\n" +
                diagnosticLine(
                    model = Build.MODEL,
                    androidVersion = Build.VERSION.RELEASE,
                    appVersion = BuildConfig.VERSION_NAME,
                    failure = lastPlaybackFailure,
                    recoveryAttempts = recovery.attempts,
                    total = recovery.total,
                    detail = lastPlaybackDetail,
                )
        } catch (_: Exception) {
            ""
        }

    /**
     * Requests recovery only for a batch of persistently late video frames. Media3 reports
     * processing offsets when its renderer stops, so this does not measure lip sync directly.
     */
    private fun playbackDriftListener(p: ExoPlayer): AnalyticsListener {
        val guard = PlaybackSyncGuard()
        return object : AnalyticsListener {
            private var bufferingStartedAt: Long? = null

            override fun onPlaybackStateChanged(eventTime: AnalyticsListener.EventTime, state: Int) {
                if (player !== p) return
                val now = android.os.SystemClock.elapsedRealtime()
                if (state == Player.STATE_BUFFERING && bufferingStartedAt == null) {
                    bufferingStartedAt = now
                    val runtime = Runtime.getRuntime()
                    // No media URLs or account data: retain enough evidence for long-session stalls.
                    android.util.Log.i("HGPlayback", "Buffering start episode=${episodeIndex + 1} positionMs=${p.currentPosition} bufferedMs=${p.totalBufferedDuration} queue=${p.mediaItemCount} heapMb=${(runtime.totalMemory() - runtime.freeMemory()) / (1024 * 1024)}")
                } else if (state != Player.STATE_BUFFERING) {
                    bufferingStartedAt?.let { started ->
                        android.util.Log.i("HGPlayback", "Buffering end state=$state elapsedMs=${now - started} bufferedMs=${p.totalBufferedDuration}")
                    }
                    bufferingStartedAt = null
                }
            }

            override fun onVideoFrameProcessingOffset(
                eventTime: AnalyticsListener.EventTime,
                totalProcessingOffsetUs: Long,
                frameCount: Int,
            ) {
                val window = guard.offer(totalProcessingOffsetUs, frameCount, p.isPlaying) ?: return
                android.util.Log.i("HongguoTV", "Video frame offset ${window.averageUs/1000}ms")
                if (window.resync)
                    main.post {
                        if (
                            player === p &&
                                playbackReady &&
                                p.isPlaying &&
                                pendingSeek == null &&
                                !playError
                        ) {
                            android.util.Log.w(
                                "HongguoTV",
                                "Resync after audio/video drift ${window.averageUs/1000}ms at ${formatTime(p.currentPosition)}",
                            )
                            p.seekTo(p.currentPosition)
                        }
                    }
            }
        }
    }

    private fun playedQualityLabel(opened: OpenedStream, maxQuality: Int): String {
        if (opened.localFile != null) return "本地"
        val rendition = opened.rendition ?: return opened.video?.info?.quality ?: "本地缓存"
        val label = if (rendition.quality > 0) "${rendition.quality}P" else "自动"
        if (rendition.quality > maxQuality) return label + "（兼容资源）"
        val ideal = opened.tiers.filter { it.quality in 1..maxQuality }.maxOfOrNull { it.quality }
        return if (ideal != null && rendition.quality < ideal) label + "（自动降清）" else label
    }

    private fun applyOpenedStream(opened: OpenedStream, maxQuality: Int) {
        quality = playedQualityLabel(opened, maxQuality)
        currentHdNote = opened.hdNote
        // 胶囊跟着“实际播的”走：选了 1080P 但这集只给到 720P 时，不再显示 1080P 骗人。
        playerQualityChip?.text = quality
        attemptedQuality = opened.rendition?.quality ?: 0
        // 本集没有设备能吃下的高档位（常见于 1080P 只有 HEVC、电视又没硬解）：
        // 每部剧只提示一次，免得用户以为设置不生效。
        if (attemptedQuality in 1 until maxQuality) {
            // 按“集”提示：换集后如果又掉档，仍然要说清楚是片源没有还是取流失败。
            val episodeKey = detail?.episodes?.getOrNull(episodeIndex) ?: detail?.series?.id
            if (qualityNoticeSeries != episodeKey) {
                qualityNoticeSeries = episodeKey
                val reason = when (currentHdNote) {
                    "SOURCE_MAX" -> "本集片源最高 ${attemptedQuality}P"
                    "FETCH_FAILED" -> "1080P 取流失败，已降到 ${attemptedQuality}P，可重开本集重试"
                    else -> "本机最高可播 ${attemptedQuality}P"
                }
                main.post {
                    if (screen == "player") showGestureHud("$reason，已按 ${attemptedQuality}P 播放")
                }
            }
        }
        currentTrack = opened.track
        currentRendition = opened.rendition
        currentTiers = opened.tiers
        paintResolutionBadge()
        // 本地文件无需二次解密，直接交给 MPV；在线档位只在没有独立 key 时可用，
        // 否则 MPV 拿到的会是加密流，硬塞进去只会得到黑屏。
        val mpvRendition = opened.rendition
        lastOpenedMpvUrl = opened.localFile?.absolutePath
            ?: mpvRendition?.url?.takeIf { mpvRendition.key == null }
    }

    private fun lowerSoftwareVideoQuality(p: ExoPlayer) {
        if (qualityPinnedByUser) return
        if (player !== p || !p.isPlaying || attemptedQuality <= SoftwareVideoFallback.QUALITY_LIMIT) return
        val id = p.currentMediaItem?.mediaId ?: return
        val ticket = generation
        main.post {
            if (player !== p || generation != ticket || !p.isPlaying || !foreground ||
                !playbackReady || playError || waitingForFirstFrame || pendingSeek != null || pendingEpisodeTarget != null ||
                playerModalOpen() || detail?.episodes?.getOrNull(episodeIndex) != id ||
                p.currentMediaItem?.mediaId != id ||
                softwareQualityLimitedSeries == detail?.series?.id
            ) return@post
            val hasLowerTier = currentTiers.any {
                it.quality in 1..SoftwareVideoFallback.QUALITY_LIMIT && CodecCapabilities.supports(it)
            }
            if (!hasLowerTier) return@post

            softwareQualityLimitedSeries = detail?.series?.id
            android.util.Log.i("HongguoTV", "Reducing software HEVC playback from ${attemptedQuality}P after sustained dropped frames")
            // 不能悄悄改：用户设了 1080P 却看到 720P 会当成 bug，这里明说一句。
            showGestureHud("${attemptedQuality}P 解码掉帧，本剧改用 ${SoftwareVideoFallback.QUALITY_LIMIT}P")
            playEpisode(episodeIndex, currentPosition(), p.playWhenReady)
        }
    }

    /** 懒建播放器（正式路径与伴机路径共用）；已存在则原样返回。 */
    private fun ensurePlayer(): ExoPlayer =
        player
            ?: run {
                // Older TVs recover poorly from starvation. Read ahead while bandwidth is
                // available, with the same startup thresholds and allocator byte target.
                val load =
                    DefaultLoadControl.Builder()
                        .setBufferDurationsMs(
                            if (Build.VERSION.SDK_INT <= 22) 50_000 else 15_000,
                            if (Build.VERSION.SDK_INT <= 22) 60_000 else 30_000,
                            1000,
                            2000,
                        )
                        .setTargetBufferBytes(12 * 1024 * 1024)
                        .build()
                val diagnostics = PlaybackDiagnostics("player")
                val renderers = playbackRenderers(this, diagnostics) { library.videoDecoderMode }
                val meter = DefaultBandwidthMeter.Builder(this).build()
                bandwidthMeter = meter
                ExoPlayer.Builder(this, renderers).setLoadControl(load).setBandwidthMeter(meter)
                    .build().also {
                    player = it
                    playerDiagnostics = diagnostics
                    // Buffer the start of the queued episode once current media loading settles.
                    it.preloadConfiguration = ExoPlayer.PreloadConfiguration(2_000_000L)
                    it.addListener(bufferingIndicator)
                    playerView?.player = it
                    applyVideoEnhance(it)
                    it.setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(C.USAGE_MEDIA)
                            .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                            .build(),
                        true,
                    )
                    it.setHandleAudioBecomingNoisy(true)
                    it.addAnalyticsListener(diagnostics)
                    it.addAnalyticsListener(playbackDriftListener(it))
                    if (Build.SUPPORTED_64_BIT_ABIS.isEmpty()) {
                        it.addAnalyticsListener(SoftwareVideoFallback(it, diagnostics, ::lowerSoftwareVideoQuality))
                    }
                }
            }

    /** 解析 bytevc2 档并让伴机起转码会话；失败抛 RelayException。 */
    private fun relayOpen(episodeId: String): RelayPlayback {
        val host = relayStore.host
        if (host.isBlank()) throw RelayException("伴机地址未配置，请在播放设置里填写")
        val client = RelayClient(relayHttp, host, relayStore.token)
        val health = client.health() ?: throw RelayException("伴机不可达（$host），请确认其电脑已启动伴机")
        if (!health.optBoolean("ffmpegOk", false))
            throw RelayException("伴机缺少 VVC 解码器，请在其电脑上安装 ffmpeg 7+")
        health.optJSONObject("session")?.takeIf { it.optString("state") == "RUNNING" }
            ?.let { throw RelayException("伴机正被其他播放占用") }
        val pick =
            repository.rawVideoModel(episodeId)
                .filter { it.codec in setOf("bytevc2", "bvc2") }
                .maxByOrNull { it.quality }
                ?: throw RelayException("本集没有 bytevc2 档位，伴机无用武之地")
        val keyB64 =
            pick.key?.let { android.util.Base64.encodeToString(it, android.util.Base64.NO_WRAP) }
        val (sessionId, hlsUrl) =
            client.createSession(
                pick.url,
                keyB64,
                if (pick.quality > 0) "${pick.quality}P" else "自动",
            ) ?: throw RelayException("伴机会话创建失败（可能正被占用）")
        val label =
            buildString {
                append(if (pick.quality > 0) "${pick.quality}P" else "自动")
                if ((pick.width ?: 0) > 0 && (pick.height ?: 0) > 0)
                    append(" · ${pick.width}×${pick.height}")
            }
        return RelayPlayback(sessionId, hlsUrl, label)
    }

    /** 把当前播放器切到伴机 HLS（复用既有进度/界面机制）；须在主线程调用。 */
    private fun startRelaySource(
        p: ExoPlayer,
        hlsUrl: String,
        id: String,
        position: Long,
        qualityLabel: String,
    ) {
        p.stop()
        p.clearMediaItems()
        playbackReady = false
        playError = false
        panel = false
        quality = "伴机转码 $qualityLabel"
        progressBar.visibility = View.VISIBLE
        playbackText.text = "正在由伴机转码…"
        controls.removeAllViews()
        controls.visibility = View.GONE
        val source =
            androidx.media3.exoplayer.hls.HlsMediaSource.Factory(
                androidx.media3.datasource.DefaultDataSource.Factory(this),
            )
                .createMediaSource(
                    MediaItem.Builder()
                        .setMediaId(id)
                        .setUri(hlsUrl)
                        .setMimeType(MimeTypes.APPLICATION_M3U8)
                        .build(),
                )
        p.setMediaSource(source)
        p.seekTo(position.coerceAtLeast(0))
        p.prepare()
        p.playWhenReady = foreground && requestedAutoplay && !pausedForLifecycle
    }

    /** 伴机兜底入口（playerFailure 面板前调用）：起会话成功则切 HLS，失败回落错误面板。 */
    private fun attemptRelayPlayback(position: Long, autoplay: Boolean) {
        val data = detail
        if (data == null) {
            playerFailure(RelayException("伴机不可用"))
            return
        }
        playbackText.text = "正在由伴机转码…"
        progressBar.visibility = View.VISIBLE
        val requestedId = data.episodes[episodeIndex]
        val ticket = generation
        work(
            { relayOpen(requestedId) },
            { result ->
                relaySessionId = result.sessionId
                // 正式路径监听器可能仍挂着（硬解失败路径），换上伴机专用监听避免双重处理。
                playerListener?.let { player?.removeListener(it) }
                playerListener = null
                val p = ensurePlayer()
                val relayListener =
                    object : Player.Listener {
                        private fun active() =
                            player === p &&
                                generation == ticket &&
                                p.currentMediaItem?.mediaId == requestedId

                        override fun onRenderedFirstFrame() {
                            if (active() && waitingForFirstFrame) playbackFirstFrame()
                            main.post { syncDanmakuBand() }
                        }

                        // 视频真实宽高出来（或切集/换源变了）就重算一次画面倍数，
                        // 否则等比铺满/拉伸铺满要等下一次布局才生效。
                        override fun onVideoSizeChanged(size: androidx.media3.common.VideoSize) {
                            main.post { syncDanmakuBand() }
                        }

                        override fun onPlaybackStateChanged(state: Int) {
                            if (!active()) return
                            if (state == Player.STATE_READY) {
                                playbackReady = true
                                episodeDuration = p.duration.coerceAtLeast(0)
                                if (hud.visibility == View.VISIBLE || library.alwaysShowProgress) updatePlaybackText()
                            }
                            syncMediaSession()
                            if (state == Player.STATE_ENDED) {
                                saveProgress(true)
                                if (sleepTimer.episodeEnded()) stopForSleep()
                                else if (pendingEpisodeTarget != null) return
                                else if (
                                    foreground && requestedAutoplay && !pausedForLifecycle && library.autoNext &&
                                        !sleepStopped &&
                                        episodeIndex + 1 < data.episodes.size
                                ) {
                                    playEpisode(episodeIndex + 1, automaticNext = true)
                                } else if (foreground && requestedAutoplay && !pausedForLifecycle &&
                                    !sleepStopped && library.autoNext && episodeIndex == data.episodes.lastIndex) {
                                    finishSeason(data)
                                }
                            }
                        }

                        override fun onPlayerError(error: PlaybackException) {
                            if (active()) playerFailure(error)
                        }
                    }
                playerListener = relayListener
                p.addListener(relayListener)
                startRelaySource(p, result.hlsUrl, requestedId, position, result.qualityLabel)
                startRelaySpeedWatch(ticket)
                android.util.Log.i(
                    "HongguoTV",
                    "Relay playback started episode=${episodeIndex + 1} position=$position quality=${result.qualityLabel}",
                )
            },
            { problem ->
                // 伴机失败：回落既有错误面板（relayAttempted 已置位，不会循环重试伴机）。
                playerFailure(problem)
            },
        )
    }

    /** 结束伴机会话（尽力而为，网络失败静默——伴机侧有空闲超时兜底）。 */
    private fun relayStopAsync() {
        val sessionId = relaySessionId ?: return
        relaySessionId = null
        val host = relayStore.host
        if (host.isBlank()) return
        Thread {
            runCatching { RelayClient(relayHttp, host, relayStore.token).stop(sessionId) }
        }.apply { isDaemon = true }.start()
    }

    /** 轻量性能监控：转码速度持续 <1x 实时提示一次（伴机 /health 的 speed 字段）。 */
    private fun startRelaySpeedWatch(ticket: Int) {
        stopRelaySpeedWatch()
        val poll =
            object : Runnable {
                override fun run() {
                    if (generation != ticket || relaySessionId == null) return
                    val host = relayStore.host
                    Thread {
                            val speed =
                                runCatching {
                                        RelayClient(relayHttp, host, relayStore.token)
                                            .health()
                                            ?.optJSONObject("session")
                                            ?.optDouble("speed")
                                            ?: Double.NaN
                                    }
                                    .getOrDefault(Double.NaN)
                            main.post {
                                if (generation != ticket || relaySessionId == null) return@post
                                if (!speed.isNaN() && speed < 1.0) {
                                    relaySlowCount++
                                    if (relaySlowCount >= 2 && !relaySlowHintShown) {
                                        relaySlowHintShown = true
                                        playbackText.text =
                                            "伴机性能不足（转码 ${"%.1f".format(speed)}x 实时），建议降低清晰度或稍后重试"
                                    }
                                } else relaySlowCount = 0
                                main.postDelayed(this, 10_000)
                            }
                        }.apply { isDaemon = true }.start()
                }
            }
        relaySpeedWatch = poll
        main.postDelayed(poll, 8_000)
    }

    private fun stopRelaySpeedWatch() {
        relaySpeedWatch?.let { main.removeCallbacks(it) }
        relaySpeedWatch = null
        relaySlowCount = 0
    }

    /** 伴机设置：开关 + 局域网地址 + 连接测试。 */
    private fun showRelaySettings(anchor: TextView, onBack: (() -> Unit)? = null) {
        if (relayDialog != null) return
        val container =
            LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(24), dp(16), dp(24), 0)
            }
        val toggle =
            Switch(this).apply {
                isChecked = relayStore.enabled
                text = "启用伴机代解码（仅 bytevc2 兜底）"
            }
        val hostInput =
            EditText(this).apply {
                hint = "伴机地址，如 192.168.1.100:46521"
                setText(relayStore.host)
                setSingleLine(true)
            }
        val tokenInput =
            EditText(this).apply {
                hint = "伴机令牌（伴机电脑启动日志可查）"
                setText(relayStore.token)
                setSingleLine(true)
            }
        container.addView(toggle)
        container.addView(hostInput)
        container.addView(tokenInput)
        val searchStatus =
            TvTextView(this).apply {
                setTextColor(muted)
                textSize = UiType.snap(13f)
                setPadding(0, dp(6), 0, 0)
            }
        val toolsRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val searchButton = Button(this).apply { text = "搜索伴机" }
        val qrButton = Button(this).apply { text = "扫码输入" }
        searchButton.setOnClickListener {
            it.isEnabled = false
            searchStatus.text = "正在搜索局域网伴机（约 5 秒）…"
            val started =
                RelayDiscovery.discover(this@MainActivity, 5_000) { hosts ->
                    searchButton.isEnabled = true
                    when {
                        hosts.isEmpty() ->
                            searchStatus.text = "未发现伴机：请确认其电脑已启动伴机，或改用扫码/手动输入"
                        hosts.size == 1 -> {
                            hostInput.setText(hosts.first())
                            searchStatus.text = "已找到伴机 ${hosts.first()}"
                        }
                        else -> {
                            searchStatus.text = "发现 ${hosts.size} 台伴机，请选择"
                            AlertDialog.Builder(this@MainActivity)
                                .setTitle("发现多台伴机")
                                .setItems(hosts.toTypedArray()) { _, picked ->
                                    hostInput.setText(hosts[picked])
                                    searchStatus.text = "已选用 ${hosts[picked]}"
                                }
                                .show()
                        }
                    }
                }
            if (!started) {
                searchButton.isEnabled = true
                searchStatus.text = "此设备不支持自动发现，请改用扫码或手动输入"
            }
        }
        qrButton.setOnClickListener {
            tvTools.phoneInput(
                anchor,
                inputTitle = "手机输入伴机地址",
                pageTitle = "在电视上输入",
                pagePrompt = "输入伴机的局域网地址与令牌（示例 192.168.1.100:46521）。",
                inputPlaceholder = "伴机地址",
                extraFieldLabel = "伴机令牌",
                extraFieldPlaceholder = "8 位，伴机电脑启动日志可查",
            ) { host, token ->
                // 手机上留空的字段保持电视上原值（地址已配置时只需补令牌，反之亦然）。
                val normalized = RelayClient.normalizeHost(host ?: hostInput.text.toString())
                val trimmedToken = token?.trim().takeUnless { it.isNullOrEmpty() } ?: tokenInput.text.toString()
                when {
                    normalized == null ->
                        Toast.makeText(this@MainActivity, "无法确定伴机地址，请检查手机输入或地址栏", Toast.LENGTH_SHORT).show()
                    trimmedToken.isBlank() ->
                        Toast.makeText(this@MainActivity, "令牌不能为空（伴机电脑启动日志可查）", Toast.LENGTH_SHORT).show()
                    else -> {
                        hostInput.setText(normalized)
                        tokenInput.setText(trimmedToken)
                        searchStatus.text = "已填入 $normalized"
                    }
                }
            }
        }
        toolsRow.addView(searchButton, LinearLayout.LayoutParams(0, -2, 1f))
        toolsRow.addView(qrButton, LinearLayout.LayoutParams(0, -2, 1f))
        container.addView(toolsRow, LinearLayout.LayoutParams(-1, -2))
        container.addView(searchStatus)
        val dialog =
            AlertDialog.Builder(this)
                .setTitle("伴机代解码")
                .setView(container)
                .setPositiveButton("保存", null)
                .setNeutralButton("测试连接", null)
                .setNegativeButton("取消", null)
                .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val normalized = RelayClient.normalizeHost(hostInput.text.toString())
                if (toggle.isChecked && (normalized == null || tokenInput.text.toString().isBlank())) {
                    val reason = if (normalized == null) "地址格式不对（示例 192.168.1.100:46521）" else "启用伴机需填写令牌（见伴机电脑启动日志）"
                    Toast.makeText(this, reason, Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                relayStore.enabled = toggle.isChecked
                if (normalized != null) relayStore.host = normalized
                relayStore.token = tokenInput.text.toString().trim()
                relayDialog?.dismiss()
            }
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                val normalized = RelayClient.normalizeHost(hostInput.text.toString())
                if (normalized == null) {
                    Toast.makeText(this, "地址格式不对（示例 192.168.1.100:46521）", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                Toast.makeText(this, "正在连接 $normalized …", Toast.LENGTH_SHORT).show()
                val token = tokenInput.text.toString().trim()
                Thread {
                    val health = RelayClient(relayHttp, normalized, token).health()
                    val message =
                        when {
                            health == null -> "伴机不可达，请确认其电脑已启动伴机"
                            !health.optBoolean("ffmpegOk", false) -> "已连接，但伴机缺少 VVC 解码器（需 ffmpeg 7+）"
                            else -> "连接成功：果映伴机 ${health.optString("version")}"
                        }
                    runOnUiThread {
                        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
                    }
                }.apply { isDaemon = true }.start()
            }
        }
        dialog.setOnDismissListener {
            relayDialog = null
            if (anchor.isAttachedToWindow) anchor.requestFocus()
        }
        relayDialog = dialog
        if (onBack != null) dialog.setOnKeyListener { _, key, event ->
            if (key == KeyEvent.KEYCODE_BACK) {
                if (event.action == KeyEvent.ACTION_UP) {
                    dialog.dismiss()
                    main.post { if (screen == "player" && anchor.isAttachedToWindow) onBack() }
                }
                true
            } else false
        }
        dialog.show()
    }

    /** 把当前片源交给可选 MPV 内核；弹幕、下载等仍回主播放器处理。 */
    private fun launchMpvFallback(url: String) {
        val title = detail?.series?.title.orEmpty().ifBlank { "MPV 播放" }
        val episode = (episodeIndex + 1).takeIf { it > 0 } ?: 1
        startActivity(
            android.content.Intent(this, com.hongguotv.nativeapp.mpv.MpvPlayerActivity::class.java)
                .putExtra(com.hongguotv.nativeapp.mpv.MpvPlayerActivity.EXTRA_URL, url)
                .putExtra(com.hongguotv.nativeapp.mpv.MpvPlayerActivity.EXTRA_TITLE, "$title · 第${episode}集")
                .putExtra(com.hongguotv.nativeapp.mpv.MpvPlayerActivity.EXTRA_EPISODE, episode)
                .putExtra(com.hongguotv.nativeapp.mpv.MpvPlayerActivity.EXTRA_POSITION, retryPosition.coerceAtLeast(0))
                .putExtra(com.hongguotv.nativeapp.mpv.MpvPlayerActivity.EXTRA_PHONE, phoneUi()),
        )
    }

    private fun playerFailure(problem: Throwable) {
        // 已稳定出画面后的新故障开启新的快速恢复窗口，不能沿用几分钟前的启动截止时间。
        if (!waitingForFirstFrame && !playError) {
            playbackPreparationUntil = android.os.SystemClock.elapsedRealtime() + 20_000
            allowSlowRecovery = false
            recovery.reset()
        }
        waitForEmptyPlaybackModels = hasEmptyPlaybackModels(problem)
        lastPlaybackFailure =
            listOfNotNull(playbackFailureSummary(problem), hevcSoftwareHint(problem, this)).joinToString("\n")
        lastPlaybackDetail = diagnosticDetail(problem)
        val routeRelatedFailure =
            waitForEmptyPlaybackModels ||
                generateSequence(problem) { it.cause }.take(8).any {
                    it is com.hongguotv.core.EmptyPlaybackResponseException ||
                        (it is com.hongguotv.core.PlaybackSourceException &&
                            (it.reason == com.hongguotv.core.PlaybackSourceException.Reason.INVALID_RESPONSE ||
                                it.reason == com.hongguotv.core.PlaybackSourceException.Reason.NO_PLAYABLE_SOURCE))
                }
        if (routeRelatedFailure) UpstreamRouteSync.onPlaybackFailure(this)
        retryPosition = currentPosition().coerceAtLeast(0)
        retryAutoplay = requestedAutoplay && !sleepStopped
        saveProgress()
        cancelRecovery()
        cancelPrefetch()
        // 确定性失败（本集无任何可解码档，bytevc2 锁定集）：重试与降档都只会得到同一结果，
        // 不再进入自动恢复预算，不给降档按钮；手动重试保留（供给可能随服务端转码翻转）。
        val noPlayableQuality =
            generateSequence(problem) { it.cause }.take(8).any { it is NoPlayableQualityException }
        // The device claimed support it doesn't have (MediaCodecList over-reporting): learn the
        // runtime verdict and retry one tier lower automatically instead of surfacing the panel.
        if (
            !noPlayableQuality &&
                problem is PlaybackException &&
                problem.errorCode in
                    PlaybackException.ERROR_CODE_DECODER_INIT_FAILED..PlaybackException
                            .ERROR_CODE_DECODING_FORMAT_UNSUPPORTED
        ) {
            val track = currentTrack
            val rendition = currentRendition
            when {
                track != null ->
                    CodecCapabilities.learnFailure(track.fourcc, track.width, track.height)
                rendition != null ->
                    CodecCapabilities.learnFailure(
                        rendition.codec,
                        rendition.width,
                        rendition.height,
                    )
            }
            if (shouldAutoDowngrade(autoDowngrades, 2, currentTiers, attemptedQuality)) {
                autoDowngrades++
                android.util.Log.w(
                    "HongguoTV",
                    "Auto downgrading after decoder failure (attempt $autoDowngrades, was ${attemptedQuality}P)",
                )
                playEpisode(episodeIndex, retryPosition, retryAutoplay, autoDowngrade = true)
                return
            }
        }
        // 解析失败（容器/轨道认不出）时先按容器嗅探重试一次：有些 TS/FLV 流写成 MP4
        // 会让解析器直接放弃，去掉 MIME 交给 sniff 反而能播。
        if (!noPlayableQuality && problem is PlaybackException &&
            problem.errorCode in 2000..2999
        ) {
            val current = detail?.episodes?.getOrNull(episodeIndex)
            if (current != null && sniffEpisodeId != current) {
                sniffEpisodeId = current
                android.util.Log.w("HongguoTV", "Parsing failed; retrying with container sniffing")
                playEpisode(episodeIndex, retryPosition, retryAutoplay)
                return
            }
        }
        // 伴机兜底：bytevc2 锁定集（阶梯耗尽）或硬解失败时，面板展示前先试一次局域网伴机
        // 转码；成功则把当前播放器切到伴机 HLS，失败原样落入下方错误面板，行为向后兼容。
        val relayEligible =
            noPlayableQuality ||
                (problem is PlaybackException && problem.errorCode in 3000..4999)
        if (!relayAttempted && relayStore.enabled && relayEligible) {
            relayAttempted = true
            attemptRelayPlayback(retryPosition, retryAutoplay)
            return
        }
        // VVC 锁定集：本机不可能解出来，别把用户丢在错误页。自动往后找能播的集
        // （最多跳过 3 集），首帧成功后明确告诉他跳过了哪几集。
        if (noPlayableQuality) {
            val data = detail
            val nextIndex = episodeIndex + 1
            if (data != null && nextIndex < data.episodes.size && vvcSkipCount < 3) {
                if (vvcSkipFrom == null) vvcSkipFrom = episodeIndex
                vvcSkipCount++
                android.util.Log.i("HongguoTV", "Skipping VVC-only episode ${episodeIndex + 1}")
                playEpisode(nextIndex, 0, retryAutoplay, vvcSkip = true)
                return
            }
        }
        playError = true
        player?.pause()
        progressBar.visibility = View.GONE
        hud.visibility = View.VISIBLE
        controls.removeAllViews()
        controls.visibility = View.VISIBLE
        panel = true
        val decoding = problem is PlaybackException && problem.errorCode in 3000..4999
        val retryable =
            if (problem is PlaybackException)
                problem.errorCode in 2000..2999 ||
                    problem.errorCode == PlaybackException.ERROR_CODE_TIMEOUT
            else problem is java.io.IOException && !noPlayableQuality
        // 按钮直接指向阶梯里真实存在的更低档：没有就明说，不再让用户循环点一个必然重放
        // 同一流（如本集仅剩电视解不了的 1080P）的按钮。
        val lowerTier =
            if (noPlayableQuality) null else nextLowerQuality(attemptedQuality, currentTiers)
        playbackText.text =
            when {
                noPlayableQuality -> lastPlaybackFailure
                decoding && lowerTier != null -> "当前设备无法解码这段视频，可尝试更低清晰度。"
                decoding -> "当前设备无法解码这段视频，本集没有更低清晰度可用。"
                else -> "$lastPlaybackFailure · 可手动重试"
            }
        val actions = row()
        controls.addView(actions)
        val retryButton = addButton(actions, "立即重试") { playEpisode(episodeIndex, retryPosition, retryAutoplay) }
        if (decoding) {
            // 解码类失败直接给一键软解，不再让用户去设置里翻两级；观看进度原样带回。
            addButton(actions, "软解重试") {
                library.videoDecoderMode = VideoDecoderMode.SOFTWARE_ONLY
                softwareQualityLimitedSeries = null
                qualityPinnedByUser = true
                playEpisode(episodeIndex, retryPosition, retryAutoplay, recreateView = true)
            }
        }
        if (noPlayableQuality) {
            // VVC 没有软解可退，按钮只留真正有用的：往后跳、走伴机转码。
            val data = detail
            if (data != null && episodeIndex + 1 < data.episodes.size) {
                addButton(actions, "跳到下一集") {
                    playEpisode(episodeIndex + 1, 0, retryAutoplay, vvcSkip = true)
                }
            }
            addButton(
                actions,
                if (relayStore.enabled) "伴机转码播放" else "设置伴机转码",
            ) {
                if (relayStore.enabled) {
                    relayAttempted = false
                    attemptRelayPlayback(retryPosition, retryAutoplay)
                } else {
                    showRelaySettings(retryButton)
                }
            }
        }
        if (recovery.attempts == 0) retryButton.requestFocus()
        lowerTier?.let { lower ->
            addButton(actions, "尝试 ${lower}P") {
                library.maxQuality = lower
                playEpisode(episodeIndex, retryPosition, retryAutoplay)
            }
        }
        lastOpenedMpvUrl?.takeIf { it.isNotBlank() }?.let { mpvUrl ->
            addButton(actions, "MPV 内核播放") { launchMpvFallback(mpvUrl) }
        }
        addButton(actions, "返回选集") { returnToDetail(true) }
        addButton(actions, "查看错误详情") { tvTools.info("播放诊断", playbackDiagnostics().trim(), currentFocus) }
        if (retryable && !sleepStopped) {
            recoveryAction = addButton(controls, "停止自动重试") {
                if (autoRecovery) {
                    cancelRecovery()
                    playbackText.text = "$lastPlaybackFailure\n自动恢复已停止，观看位置已保留。"
                    recoveryAction?.text = "继续等待恢复"
                } else {
                    allowSlowRecovery = true
                    autoRecovery = true
                    recoveryAction?.text = "停止自动重试"
                    scheduleRecovery()
                }
            }
            autoRecovery = true
            scheduleRecovery()
        }
        android.util.Log.w(
            "HongguoTV",
            "Playback failure: ${problem.javaClass.simpleName}; reason=$lastPlaybackFailure" +
                (if (problem is PlaybackException) " code=${problem.errorCodeName}" else ""),
        )
    }

    private fun inPip(): Boolean =
        pipRequested || pipActive || (Build.VERSION.SDK_INT >= 24 && isInPictureInPictureMode)

    /** 小窗里只留视频和弹幕，标题、选集、进度条、手势提示全部收起。 */
    private fun hidePipChrome() {
        cancelPanelAutoHide()
        panel = false
        controls.visibility = View.GONE
        controls.clearFocus()
        hud.visibility = View.GONE
        phoneHeader?.visibility = View.GONE
        playbackInfo?.visibility = View.GONE
        persistentBar?.visibility = View.GONE
        playbackClock?.visibility = View.GONE
        seekHint?.visibility = View.GONE
        gestureHud?.visibility = View.GONE
    }

    private fun hidePlaybackOverlay() {
        main.removeCallbacks(hideHud)
        if (!inPip() && waitingForFirstFrame && !playError && !hideAutoplayOverlay) {
            hud.visibility = View.VISIBLE
            updatePlaybackInfo()
            return
        }
        panel = false
        controls.visibility = View.GONE
        controls.clearFocus()
        hud.visibility = View.GONE
        phoneHeader?.visibility = View.GONE
        updatePersistentProgress()
        updateClock()
        updatePlaybackInfo()
        if (inPip()) {
            persistentBar?.visibility = View.GONE
            playbackClock?.visibility = View.GONE
            gestureHud?.visibility = View.GONE
        }
        applyPlayerImmersive()
    }

    // 只有真正输出首帧才清除恢复原因，READY 不代表屏幕已经出画面。
    private fun playbackFirstFrame() {
        waitingForFirstFrame = false
        vvcSkipFrom?.let { from ->
            val skipped = episodeIndex - from
            if (skipped > 0) {
                val range = if (skipped == 1) "第 ${from + 1} 集" else "第 ${from + 1}–${episodeIndex} 集"
                showGestureHud("$range 用 VVC 编码本机解不了，已跳到第 ${episodeIndex + 1} 集")
            }
            vvcSkipFrom = null
            vvcSkipCount = 0
        }
        recoveryDisplayActive = false
        allowSlowRecovery = false
        waitForEmptyPlaybackModels = false
        if (!panel) {
            controls.removeAllViews()
            controls.visibility = View.GONE
        }
        if (autoRecoveredPlay) {
            autoRecoveredPlay = false
            Toast.makeText(this, "已恢复播放", Toast.LENGTH_SHORT).show()
        }
        if (hideAutoplayOverlay && !panel && !playerModalOpen()) {
            hideAutoplayOverlay = false
            hidePlaybackOverlay()
        } else if (!panel && suppressControlsUntilFirstFrame) {
            // 自动换集：首帧后保持干净画面，不要弹出进度条。
            suppressControlsUntilFirstFrame = false
            hidePlaybackOverlay()
        } else if (!panel) showPanel() else showHud()
    }

    private fun stopPreparingPlayback() {
        invalidatePage()
        cancelRecovery()
        player?.stop()
        video?.close()
        video = null
        waitingForFirstFrame = false
        recoveryDisplayActive = false
        playError = true
        progressBar.visibility = View.GONE
        playbackText.text = "$lastPlaybackFailure\n恢复已取消，观看位置已保留。"
        controls.removeAllViews()
        addButton(controls, "立即重试") { playEpisode(episodeIndex, retryPosition, retryAutoplay) }
        addButton(controls, "返回选集") { returnToDetail(true) }
    }

    private fun updateClock() {
        // 手机上系统状态栏已经显示时间，播放器内的时钟只会和剧名抢位置，因此不再重复。
        playbackClock?.visibility = if (!phoneUi() && screen == "player" && library.clockMode != 0 &&
            (library.clockMode == 2 || hud.visibility == View.VISIBLE)) View.VISIBLE else View.GONE
    }

    private fun showHud() {
        if (screen != "player") return
        if (inPip()) {
            updateClock()
            updatePlaybackText()
            return
        }
        phoneHeader?.visibility = View.VISIBLE
        hideSeekHint()
        hideAutoplayOverlay = false
        hud.visibility = View.VISIBLE
        updateClock()
        updatePlaybackInfo()
        updatePlaybackText()
        main.removeCallbacks(hideHud)
        ensurePlayerUiWatchdog()
        markPlayerUiInteraction()
        if (library.autoHideControls && !playerControlsOpen() && !playerModalOpen() && !playError)
            main.postDelayed(hideHud, library.playerAutoHideSeconds * 1000L)
    }

    /**
     * 按视频真正的渲染矩形算上下黑边，而不是按整个屏幕算。
     *
     * PlayerView 的 SurfaceView/TextureView 会被 AspectRatioFrameLayout 缩放到画面实际大小，
     * 它在窗口里的位置就是画面顶部；直接取这个矩形，横屏、竖屏、旋转和 FIT 模式都不会把
     * 弹幕算到上方黑边上。旧的 videoSize 算法在横屏/竖屏切换或宽高比异常时会把整屏当成画面。
     */
    private fun syncDanmakuBand() {
        applyFrameScale()
        val view = playerView
        val surface = view?.videoSurfaceView
        if (surface != null && surface.width > 0 && surface.height > 0) {
            val rootLoc = IntArray(2)
            val surfaceLoc = IntArray(2)
            root.getLocationInWindow(rootLoc)
            surface.getLocationInWindow(surfaceLoc)
            val top = (surfaceLoc[1] - rootLoc[1]).coerceAtLeast(0)
            val bottom = (root.height - top - surface.height).coerceAtLeast(0)
            val portraitPhone = phoneUi() &&
                resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_PORTRAIT
            val topBandStart = dp(94)
            val area = social.areaPreference()
            if (area == "auto" && portraitPhone && top > topBandStart + dp(48)) {
                // 竖屏横版视频：顶部标题下方到画面上沿都是黑边，弹幕放这里，避开画面和字幕。
                social.setTopBand(topBandStart, top - dp(10))
            } else {
                // 用户选了上/中/下，或不是竖屏：把整块画面带交给弹幕层，由它按三分之一分块。
                social.setBand(top, bottom)
            }
            // 竖屏时把控制面板贴到画面下沿，避免屏幕底部留下整块空黑；横屏仍贴屏幕底部。
            val hudLp = hud.layoutParams as? FrameLayout.LayoutParams
            if (hudLp != null) {
                if (portraitPhone && bottom > dp(132)) {
                    hudLp.gravity = Gravity.TOP
                    hudLp.topMargin = top + surface.height
                } else {
                    hudLp.gravity = Gravity.BOTTOM
                    hudLp.topMargin = 0
                }
                hud.layoutParams = hudLp
            }
            return
        }
        val size = player?.videoSize
        val w = root.width
        val h = root.height
        if (size == null || size.width <= 0 || size.height <= 0 || w <= 0 || h <= 0) {
            social.setBand(0, 0)
            return
        }
        if (library.frameMode == VideoFrameMode.FILL) {
            social.setBand(0, 0)
            return
        }
        val videoW = size.width
        val videoH = size.height
        val scale = minOf(w.toFloat() / videoW, h.toFloat() / videoH)
        val shownH = (videoH * scale).toInt().coerceAtMost(h)
        val band = ((h - shownH) / 2).coerceAtLeast(0)
        social.setBand(band, band)
    }

    /** 播放器标题只在顶部出现一次：手机是「剧名 + 第 N 集」，电视沿用原来的双行标题。 */
    private fun updatePlayerHeading() {
        if (!::playbackTitle.isInitialized) return
        val title = detail?.series?.title ?: playbackTitle.text.toString().substringBefore("  ·  ")
        playbackTitle.text =
            if (phoneUi()) title else "$title  ·  第 ${episodeIndex + 1} 集"
        if (::playbackMeta.isInitialized)
            playbackMeta.text =
                if (phoneUi())
                    "第 ${episodeIndex + 1} 集 / 共 ${detail?.episodes?.size ?: 0} 集"
                else "第 ${episodeIndex + 1} 集"
        updatePlaybackInfo()
    }

    /** 时间只在手机、或电视没开常驻时钟时由信息条接管，避免同一画面两个时间。 */
    private fun infoClockEnabled(): Boolean =
        library.showPlayerClock && (phoneUi() || library.clockMode == 0)

    private fun formatBitrate(bitsPerSecond: Long): String {
        if (bitsPerSecond <= 0) return ""
        val bytes = bitsPerSecond / 8
        return when {
            bytes >= 1024 * 1024 -> String.format(Locale.US, "%.1f MB/s", bytes / 1024f / 1024f)
            bytes >= 1024 -> "${bytes / 1024} KB/s"
            else -> "$bytes B/s"
        }
    }

    /** 控制条收起时，在左上角保留设置里勾选的播放信息；控制条展开时交给原来的标题和面板。 */
    private fun debugHudEnabled(): Boolean =
        runCatching { getSharedPreferences("diag", 0).getBoolean("hudinfo", false) }.getOrDefault(false)

    /** 播放页叠码率/帧率/丢帧，仅调试开关打开时显示。 */
    private fun updateDebugHud() {
        if (!::debugHud.isInitialized) return
        val p = player
        if (screen != "player" || p == null || inPip() || !debugHudEnabled() || playError) {
            debugHud.visibility = View.GONE
            return
        }
        val format = p.videoFormat
        val counters = p.videoDecoderCounters?.also { it.ensureUpdated() }
        val width = format?.width?.takeIf { it > 0 } ?: p.videoSize.width
        val height = format?.height?.takeIf { it > 0 } ?: p.videoSize.height
        val fps = format?.frameRate?.takeIf { it > 0f } ?: 0f
        val mbps = (format?.bitrate?.takeIf { it > 0 } ?: 0) / 1_000_000.0
        debugHud.text =
            String.format(Locale.US, "%d×%d  %.0ffps  %.2fMbps\n", width, height, fps, mbps) +
                "缓冲 ${p.totalBufferedDuration / 1000}s  丢帧 ${counters?.droppedBufferCount ?: 0}\n" +
                "网速 ${formatBitrate(bandwidthMeter?.bitrateEstimate ?: 0L)}  ${if (p.isPlaying) "播放中" else "暂停"}"
        debugHud.visibility = View.VISIBLE
    }

    private fun updatePlaybackInfo() {
        val box = playbackInfo ?: return
        val controlsUp =
            (::hud.isInitialized && hud.visibility == View.VISIBLE) ||
                (phoneHeader?.visibility == View.VISIBLE)
        val anyOn = library.showPlayerTitle || library.showPlayerEpisode ||
            library.showPlayerSpeed || infoClockEnabled()
        val show = screen == "player" && !inPip() && !playError && !waitingForFirstFrame &&
            !panel && episodePanel == null && !playerModalOpen() && !controlsUp && anyOn
        if (!show) {
            box.visibility = View.GONE
            return
        }
        box.visibility = View.VISIBLE
        val title = detail?.series?.title.orEmpty()
        infoTitle?.apply {
            text = title
            visibility = if (library.showPlayerTitle && title.isNotBlank()) View.VISIBLE else View.GONE
        }
        val total = detail?.episodes?.size ?: 0
        infoEpisode?.apply {
            text = if (total > 0) "第 ${episodeIndex + 1} 集 / 共 $total 集" else "第 ${episodeIndex + 1} 集"
            visibility = if (library.showPlayerEpisode) View.VISIBLE else View.GONE
        }
        infoSpeed?.apply {
            val rate = if (player?.isPlaying == true) bandwidthMeter?.bitrateEstimate ?: 0L else 0L
            text = formatBitrate(rate)
            visibility = if (library.showPlayerSpeed && text.isNotEmpty()) View.VISIBLE else View.GONE
        }
        infoClock?.apply {
            text = infoClockFormat.format(Date())
            visibility = if (infoClockEnabled()) View.VISIBLE else View.GONE
        }
    }

    private fun updatePlaybackText() {
        syncDanmakuBand()
        updatePersistentProgress()
        transportPlay?.text = if (player?.playWhenReady == true) "暂停" else "播放"
        sleepButton?.text = "定时 ${sleepTimer.label()}"
        speedChip?.text = PlaybackSpeed.label(player?.playbackParameters?.speed ?: library.playbackSpeed)
        if (screen != "player" || playError) return
        if (waitingForFirstFrame && !sleepStopped) {
            playbackText.text = if (!requestedAutoplay && playbackReady)
                (if (recoveryDisplayActive) "$lastPlaybackFailure\n" else "") + "已准备好 · 保持暂停，按播放开始"
                else preparingPlaybackText(recoveryDisplayActive, lastPlaybackFailure, video != null)
            return
        }
        if (sleepStopped) {
            playbackText.text = "定时停止已生效 · 观看位置已保存 · 按播放可继续"
            return
        }
        if (!playbackReady) {
            playbackText.text =
                (if (!requestedAutoplay) "准备后保持暂停 · " else "") +
                    if (video == null) "正在获取播放地址…" else "正在缓冲…"
            return
        }
        val p = player ?: return
        // 用户正在拖进度条时，别让 250ms 的播放刷新把手指按住的位置顶回去。
        if (userSeeking) return
        val duration = p.duration.coerceAtLeast(0)
        val position = pendingSeek ?: p.currentPosition
        playbackText.text =
            if (phoneUi())
                "${formatTime(position)} / ${formatTime(duration)}" +
                    (if (sleepTimer.active) "  ·  定时 ${sleepTimer.label()}" else "")
            else
                "${formatTime(position)} / ${formatTime(duration)}  ·  $quality  ·  ${PlaybackSpeed.label(p.playbackParameters.speed)}" +
                    (if (sleepTimer.active) "  ·  定时 ${sleepTimer.label()}" else "")
        progressBar.progress =
            if (duration > 0) (position * 1000 / duration).toInt().coerceIn(0, 1000) else 0
    }

    private fun requestPlayback(play: Boolean) {
        if (play && Build.VERSION.SDK_INT >= 33 && !notificationPermissionAsked &&
            !PermissionGate.granted(this, PermissionGate.Kind.NOTIFY)
        ) {
            notificationPermissionAsked = true
            ensurePermission(PermissionGate.Kind.NOTIFY) {}
        }
        requestedAutoplay = play
        pausedForLifecycle = !play
        playIntentBeforePip = play
        if (play) sleepStopped = false
        if (!play) {
            player?.pause()
            retryAutoplay = false
            saveProgress()
        } else if (playError) {
            playEpisode(episodeIndex, retryPosition, true)
            return
        } else {
            // 小窗的系统播放键不能被选集抽屉挡住，也不应把标题/选集重新显示出来。
            if (episodePanel != null) {
                episodePanel?.dismiss()
                episodePanel = null
            }
            val p = player
            if (p == null) {
                playEpisode(episodeIndex, startPosition, true)
            } else {
                if (p.playbackState == Player.STATE_ENDED) p.seekTo(0)
                p.play()
            }
            if (inPip()) hidePipChrome()
        }
        if (!play) window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        showHud()
        updatePlaybackText()
        syncMediaSession()
        // Updating the label is sufficient; rebuilding here loses the focused control.
    }

    private fun togglePlayback() =
        requestPlayback(
            !(if (playbackReady) player?.playWhenReady ?: requestedAutoplay else requestedAutoplay)
        )

    private fun seekTo(position: Long) {
        val p = player ?: return
        if (!playbackReady || p.duration <= 0) return
        main.removeCallbacks(seekRunnable)
        pendingSeek = null
        p.seekTo(position.coerceIn(0, (p.duration - 500).coerceAtLeast(0)))
        updatePlaybackText()
        syncMediaSession()
        showHud()
    }

    private fun skipEpisode(
        direction: Int,
        pressedAt: Long = android.os.SystemClock.uptimeMillis(),
        allowBackground: Boolean = false,
    ) {
        if ((!foreground && !allowBackground) || screen != "player" || playerModalOpen() || episodePanel != null) return
        val data = detail ?: return
        // A queued key may predate the automatic transition already delivered on the main thread.
        val base = pendingEpisodeTarget ?: if (
            automaticEpisodeFrom >= 0 && pressedAt <= automaticEpisodeAt &&
            automaticEpisodeAt - pressedAt < 500
        ) automaticEpisodeFrom else episodeIndex
        val target = base + direction
        if (target !in data.episodes.indices) {
            Toast.makeText(this, if (direction < 0) "已经是第一集" else "已经是最后一集", Toast.LENGTH_SHORT).show()
            return
        }
        pendingEpisodeSwitch?.let(main::removeCallbacks)
        pendingEpisodeTarget = target
        val ticket = generation
        if (hud.visibility == View.VISIBLE) playbackText.text = "即将播放第 ${target + 1} 集"
        val switch = Runnable {
            pendingEpisodeSwitch = null
            pendingEpisodeTarget = null
            if ((foreground || allowBackground) && screen == "player" && generation == ticket && detail === data) {
                if (target != episodeIndex) playEpisode(target)
                else {
                    if (panel) showPanel() else updatePlaybackText()
                }
            }
        }
        pendingEpisodeSwitch = switch
        // Coalesce taps before starting network/decoder work, not after starting each episode.
        main.postDelayed(switch, 160)
    }

    private fun syncMediaSession() {
        if (screen != "player") {
            if (foreground || inPip()) mediaSession.deactivate()
            return
        }
        val data = detail ?: return
        val p = player
        val state =
            when {
                playError -> android.media.session.PlaybackState.STATE_ERROR
                sleepStopped || !requestedAutoplay || (p != null && !p.playWhenReady) ->
                    android.media.session.PlaybackState.STATE_PAUSED
                p == null || !playbackReady || p.playbackState == Player.STATE_BUFFERING ->
                    android.media.session.PlaybackState.STATE_BUFFERING
                p.playbackState == Player.STATE_ENDED ->
                    android.media.session.PlaybackState.STATE_STOPPED
                p.isPlaying -> android.media.session.PlaybackState.STATE_PLAYING
                else -> android.media.session.PlaybackState.STATE_PAUSED
            }
        if (foreground || inPip()) mediaSession.update(
            data.series.title,
            episodeIndex,
            p?.duration?.coerceAtLeast(0) ?: 0,
            currentPosition(),
            library.playbackSpeed,
            state,
            episodeIndex > 0,
            episodeIndex < data.episodes.lastIndex,
        )
        if (!playError && p != null) {
            PlaybackKeepAliveService.start(this)
            PlaybackKeepAliveService.update(
                data.series.title,
                episodeIndex,
                p.duration.coerceAtLeast(0),
                currentPosition(),
                state == android.media.session.PlaybackState.STATE_PLAYING ||
                    state == android.media.session.PlaybackState.STATE_BUFFERING,
                episodeIndex > 0,
                episodeIndex < data.episodes.lastIndex,
            )
        }
    }

    private fun stopForSleep() {
        cancelEpisodeSwitch()
        cancelNextSeason()
        sleepStopped = true
        requestedAutoplay = false
        retryAutoplay = false
        pausedForLifecycle = true
        cancelRecovery()
        cancelPrefetch()
        player?.pause()
        saveProgress()
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        playbackText.text = "定时停止已生效 · 观看位置已保存 · 按播放可继续"
        showHud()
        if (!playError && episodePanel == null) showPanel()
        syncMediaSession()
        Toast.makeText(this, "定时停止已生效", Toast.LENGTH_LONG).show()
    }

    private fun showSleepPicker(anchor: TextView) {
        val labels =
            listOf("关闭定时停止", "15 分钟后", "30 分钟后", "60 分钟后", "90 分钟后", "本集播完", "再播完 3 集", "再播完 5 集")
        tvTools.choose(
            "定时停止 · ${sleepTimer.label()}",
            labels,
            anchor,
            { choice ->
                when (choice) {
                    0 -> sleepTimer.cancel()
                    in 1..4 -> sleepTimer.afterMinutes(listOf(15, 30, 60, 90)[choice - 1])
                    else -> sleepTimer.afterEpisodes(listOf(1, 3, 5)[choice - 5])
                }
                if (sleepTimer.episodesLeft == 1) cancelPrefetch()
                if (anchor.tag != "playback-settings") anchor.text = "定时 ${sleepTimer.label()}"
                updatePlaybackText()
                showHud()
            },
            onBack = if (anchor.tag == "playback-settings") ({ showPlaybackSettings(anchor) }) else null,
        )
    }

    /** 竖屏播放时底部黑区本身就有留白，控制层不必再垫 5% 屏高，否则标题会顶到画面上。 */
    private fun hudBottomPadding(): Int =
        if (resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_PORTRAIT)
            dp(18)
        else
            dp(22)

    private fun applyVideoRotation() {
        val view = playerView ?: return
        if (root.width <= 0 || root.height <= 0) return
        if (::hud.isInitialized) {
            hud.setPadding(dp(widthDp() * .05f), dp(12), dp(widthDp() * .05f), hudBottomPadding())
        }
        // 尺寸交给 applyFrameScale 统一算：等比铺满要放大到画布之外，这里不能再压回整屏。
        applyFrameScale()
        view.rotation = 0f
    }
    private fun updatePersistentProgress() {
        val bar = persistentBar ?: return
        if (!library.isLoaded) return
        val visible = PlaybackProgressDisplay.visible(library.alwaysShowProgress, screen == "player", hud.visibility == View.VISIBLE, playError)
        bar.visibility = if (visible) View.VISIBLE else View.GONE
        if (visible) bar.progress = PlaybackProgressDisplay.value(currentPosition(), player?.duration ?: 0L)
    }

    private fun hideSeekHint() {
        seekHint?.apply {
            animate().cancel()
            visibility = View.GONE
        }
    }

    /**
     * 画面模式全部由我们自己算，不再交给 PlayerView 的 resizeMode。
     *
     * 背景：换成 TextureView + 画质增强特效链、以及后面加的解码内核之后，
     * AspectRatioFrameLayout 那套"按模式改子视图尺寸"的逻辑已经不生效了——
     * 选了等比铺满、拉伸铺满都还是原比例，上下两条大黑边。
     *
     * 现在的做法：控件永远按"完整画面"把视频摆成真实大小的矩形，
     * 再对这个矩形做一次线性变换：等比铺满按 cover/fit 放大，拉伸铺满直接拉满容器。
     * 只要拿得到视频真实宽高，任何内核都成立。
     */
    private fun frameResizeMode() = androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FIT

    /**
     * 画面铺满：改的是"输出帧的宽高比"，不是 View。
     *
     * 播放器开了画质增强，画面走 GL 特效链输出，跟 View 的 resizeMode / scaleX / 布局尺寸
     * 都不是一回事，所以前三版改这些一律没反应。这里把容器宽高比塞进特效链
     * （Presentation），由渲染端自己裁或拉：等比铺满裁掉多余，拉伸铺满直接拉变形。
     */
    private fun applyFrameScale() {
        val pv = playerView ?: return
        // 播放器本身永远铺满画布，缩放交给特效链，避免和前面几版的 View 变换叠加。
        val params = pv.layoutParams
        if (params != null && (params.width != -1 || params.height != -1)) {
            params.width = -1
            params.height = -1
            pv.layoutParams = params
        }
        pv.videoSurfaceView?.let { it.scaleX = 1f; it.scaleY = 1f }
        val boxW = root.width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
        val boxH = root.height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels
        val aspect = if (boxW > 0 && boxH > 0) boxW.toFloat() / boxH.toFloat() else 0f
        val key = library.frameMode to aspect
        if (key == lastFrameFitKey) return
        val p = player ?: return
        applyVideoEnhance(p)
        lastFrameFitKey = key
    }
    private var lastFrameFitKey: Pair<VideoFrameMode, Float>? = null

    private fun showFramePicker(anchor: TextView, inPlayer: Boolean) {
        tvTools.choose(
            "全局画面模式",
            listOf("完整画面 · 保留比例与全部内容", "等比铺满 · 会裁掉部分画面与字幕", "拉伸铺满 · 画面比例会改变"),
            anchor,
            { index ->
                library.frameMode = VideoFrameMode.entries[index]
                playerView?.resizeMode = frameResizeMode()
                // 只在播放器里切换时才需要立刻重挂特效；在设置页里选完，进入播放时会自动带上。
                if (inPlayer) {
                    lastFrameFitKey = null
                    playerView?.post { applyFrameScale() }
                }
                if (anchor.tag != "playback-settings")
                    anchor.text = (if (inPlayer) "画面 " else "画面模式  ·  ") + library.frameMode.label
            },
            selected = library.frameMode.ordinal,
            onBack = if (inPlayer && anchor.tag == "playback-settings") ({ showPlaybackSettings(anchor) }) else null,
        )
    }

    private fun seek(direction: Int, repeat: Int) {
        val p = player ?: return
        if (!playbackReady) return
        val duration = p.duration
        if (duration <= 0) return
        val step = if (repeat > 4) 30000 else 10000
        val target =
            ((pendingSeek ?: p.currentPosition) + direction * step).coerceIn(
                0,
                (duration - 500).coerceAtLeast(0),
            )
        main.removeCallbacks(seekRunnable)
        pendingSeek = target
        main.postDelayed(seekRunnable, 250)
        if (hud.visibility == View.VISIBLE) {
            updatePlaybackText()
            return
        }
        updatePersistentProgress()
        seekHint?.apply {
            animate().cancel()
            alpha = 1f
            text = formatTime(target)
            visibility = View.VISIBLE
            animate().alpha(0f).setStartDelay(900).setDuration(180)
                .withEndAction { visibility = View.GONE }.start()
        }
    }

    /**
     * 电视播放控制：左侧播控、右侧功能胶囊，参考大屏客户端的底部结构。
     * 只保留 5 个播控 + 5 个功能入口，评论/弹幕/解码等收进右侧面板。
     */
    private fun showTvControlBar(focusedTag: Any?) {
        val bar =
            row().apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(28), dp(4), dp(28), dp(4))
            }
        fun transport(title: String, key: String, size: Int = 44, action: () -> Unit): PlaybackIconButton =
            PlaybackIconButton(this, key).apply {
                text = title
                tag = key
                isFocusable = true
                setOnClickListener { action() }
                bar.addView(
                    this,
                    LinearLayout.LayoutParams(dp(size), dp(size)).apply { rightMargin = dp(6) },
                )
            }
        transport("上一集", "prev") { playSelectedEpisode(episodeIndex - 1) }
        transport("快退 10 秒", "seek-back") { seekTo(currentPosition() - 10_000) }
        val play =
            transport(if (requestedAutoplay) "暂停" else "播放", "transport-play", 54) {
                val next = !(player?.playWhenReady ?: requestedAutoplay)
                episodePanel?.dismiss()
                requestPlayback(next)
                hidePanel()
            }.apply {
                transportPlay = this
                // 播放键用强调色实心，和其余深色胶囊拉开层级；米黄主题下也依然是唯一的彩色按钮。
                plateColor = Color.WHITE
                iconInk = Color.rgb(13, 16, 22)
                background = TvStyle.shape(this@MainActivity, accent, radius = 27)
            }
        transport("快进 10 秒", "seek-forward") { seekTo(currentPosition() + 10_000) }
        transport("下一集", "next") { playSelectedEpisode(episodeIndex + 1) }
        bar.addView(Space(this), LinearLayout.LayoutParams(0, 1, 1f))
        fun chip(label: String, key: String, action: () -> Unit): TextView =
            TvTextView(this).apply {
                text = label
                tag = key
                textSize = UiType.snap(14f)
                gravity = Gravity.CENTER
                isFocusable = true
                isClickable = true
                setPadding(dp(16), dp(9), dp(16), dp(9))
                // 播放页固定深色底座：无论浏览页用深色还是米黄，控制条都不能出现白底白字。
                background = TvStyle.shape(
                    this@MainActivity,
                    Color.argb(208, 32, 30, 30),
                    border = Color.argb(50, 255, 255, 255),
                    radius = TvStyle.RADIUS_FULL,
                )
                setTextColor(Color.WHITE)
                setOnFocusChangeListener { view, focused ->
                    view.background = TvStyle.shape(
                        this@MainActivity,
                        if (focused) Color.WHITE else Color.argb(208, 32, 30, 30),
                        border = if (focused) Color.WHITE else Color.argb(50, 255, 255, 255),
                        radius = TvStyle.RADIUS_FULL,
                    )
                    setTextColor(if (focused) Color.rgb(13, 16, 22) else Color.WHITE)
                }
                setOnClickListener { action() }
                bar.addView(this, LinearLayout.LayoutParams(-2, dp(UiSize.CONTROL)).apply { leftMargin = dp(8) })
            }
        lateinit var follow: TextView
        follow = chip("＋ 追", "player-favorite-tv") { togglePlayerFavorite(follow) }
        playerFavoriteChip = follow
        paintPlayerFavoriteChip()
        lateinit var speed: TextView
        speed = chip(PlaybackSpeed.label(player?.playbackParameters?.speed ?: library.playbackSpeed), "speed") {
            showSpeedPicker(speed, true)
        }
        lateinit var picture: TextView
        picture = chip(quality.ifBlank { "${library.maxQuality}P" }, "quality") {
            showQualityPicker(picture, true)
        }
        playerQualityChip = picture
        lateinit var danmaku: TextView
        fun paintDanmakuChip() {
            val on = social.isEnabled()
            danmaku.text = if (on) "弹幕·开" else "弹幕·关"
            danmaku.alpha = if (on) 1f else 0.6f
        }
        danmaku = chip("弹幕·开", "danmaku") {
            // 一键开关，不弹菜单；设置入口收进长按和“设置”面板。
            social.setEnabled(!social.isEnabled())
            paintDanmakuChip()
            Toast.makeText(
                this@MainActivity,
                if (social.isEnabled()) "弹幕已开启" else "弹幕已关闭",
                Toast.LENGTH_SHORT,
            ).show()
        }
        danmaku.setOnLongClickListener {
            social.settings(danmaku)
            true
        }
        paintDanmakuChip()
        lateinit var episodes: TextView
        episodes = chip("选集", "episodes") { showEpisodePanel(episodes) }
        lateinit var settings: TextView
        settings = chip("设置", "playback-settings") { showPlaybackSettings(settings) }
        controls.addView(bar, LinearLayout.LayoutParams(-1, -2))
        if (nextSeasonWork != null) {
            val seasonal = row()
            addButton(seasonal, "取消本次跨季连播") {
                seasonSuppressed = true
                cancelNextSeason()
                showPanel()
            }
            controls.addView(seasonal)
        }
        val focusables =
            (0 until bar.childCount).map { bar.getChildAt(it) }.filter { it.isFocusable }
        focusables.forEachIndexed { index, view ->
            view.nextFocusLeftId = focusables[maxOf(0, index - 1)].id
            view.nextFocusRightId = focusables[minOf(focusables.lastIndex, index + 1)].id
            view.nextFocusUpId = view.id
            view.nextFocusDownId = view.id
        }
        val initial =
            (0 until bar.childCount)
                .map { bar.getChildAt(it) }
                .firstOrNull { focusedTag != null && it.tag == focusedTag }
                ?: focusables.getOrNull(2) ?: play
        initial.post { if (initial.isAttachedToWindow) initial.requestFocus() }
    }

    private fun showPanel() {
        suppressControlsUntilFirstFrame = false
        hideAutoplayOverlay = false
        cancelPanelAutoHide()
        ensurePlayerUiWatchdog()
        markPlayerUiInteraction()
        seasonBanner?.visibility = View.GONE
        if (playError || recoveryDisplayActive) return
        if (episodePanel != null) { showHud(); return }
        cancelEpisodeSwitch()
        val focusedTag = controls.findFocus()?.tag as? String
        panel = true
        showHud()
        if (phoneUi()) phoneFullscreenChip?.visibility = View.VISIBLE
        controls.visibility = View.VISIBLE
        controls.removeAllViews()
        if (!phoneUi()) {
            showTvControlBar(focusedTag)
            return
        }
        showPhoneControlBar(focusedTag)
        return
        val portrait =
            resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_PORTRAIT
        // 横竖屏共用同一条半透明胶囊控制条：上一集、快退、播放、快进、下一集、选集、评论、更多。
        // 不再把「快退 10 秒 / 上一集」做成第二排文字按钮，避免横屏和竖屏各用一套视觉语言。
        val bar = row().apply {
            gravity = Gravity.CENTER
            background = TvStyle.shape(this@MainActivity, Color.argb(204, 24, 30, 38),
                Color.argb(46, 255, 255, 255), radius = TvStyle.RADIUS_FULL)
            setPadding(dp(if (portrait) 4 else 8), dp(5), dp(if (portrait) 4 else 8), dp(5))
        }
        // 电视模式在窄屏（手机切电视 UI、小屏盒子）上按钮会超出屏幕，
        // 用横向滚动兜住，遥控器焦点移到右侧按钮时自动滚出来，不再出现“弹幕设置点不到”。
        val barHost =
            FrameLayout(this).apply {
                minimumWidth = resources.displayMetrics.widthPixels
                addView(bar, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
            }
        val barScroll =
            HorizontalScrollView(this).apply {
                isHorizontalScrollBarEnabled = false
                overScrollMode = View.OVER_SCROLL_NEVER
                clipToPadding = false
                addView(barHost, ViewGroup.LayoutParams(-2, -2))
            }
        controls.addView(
            barScroll,
            LinearLayout.LayoutParams(-1, -2).apply { gravity = Gravity.CENTER_HORIZONTAL },
        )
        val slot = if (portrait) 36 else 44
        val playSlot = if (portrait) 44 else 52
        val gap = if (portrait) 2 else 8
        fun item(title: String, key: String, width: Int = slot, action: () -> Unit): PlaybackIconButton =
            PlaybackIconButton(this, key).apply {
                text = title
                tag = key
                isFocusable = !phoneUi()
                setOnClickListener { action() }
                bar.addView(this, LinearLayout.LayoutParams(dp(width), dp(width)).apply {
                    rightMargin = dp(gap)
                })
            }
        item("上一集", "prev") { playSelectedEpisode(episodeIndex - 1) }
        item("快退 10 秒", "seek-back") { seekTo(currentPosition() - 10_000) }
        val play =
            item(if (requestedAutoplay) "暂停" else "播放", "transport-play", playSlot) {
                val play = !(player?.playWhenReady ?: requestedAutoplay)
                episodePanel?.dismiss()
                requestPlayback(play)
                hidePanel()
            }.also {
                transportPlay = it
                it.plateColor = Color.WHITE
                it.iconInk = Color.rgb(13, 16, 22)
                it.background = TvStyle.shape(this@MainActivity, accent, radius = 24)
            }
        item("快进 10 秒", "seek-forward") { seekTo(currentPosition() + 10_000) }
        item("下一集", "next") { playSelectedEpisode(episodeIndex + 1) }
        lateinit var episodes: TextView
        episodes = item("选集", "episodes") { showEpisodePanel(episodes) }
        lateinit var comments: TextView
        comments = item("本集评论", "comments") { social.showComments(comments) }
        // 电视没有手机顶部那排图标，必须把弹幕设置放进遥控器可达的控制条，不能只藏在“更多设置”里。
        if (!phoneUi()) {
            lateinit var danmaku: TextView
            danmaku = item("弹幕设置", "danmaku") { social.settings(danmaku) }
        }
        lateinit var more: TextView
        more = item("更多设置", "playback-settings") { showPlaybackSettings(more) }
        // 去掉最后一个按钮的右侧空白，让胶囊左右对称。
        (bar.getChildAt(bar.childCount - 1)?.layoutParams as? LinearLayout.LayoutParams)?.rightMargin = 0
        val rows = mutableListOf(bar)
        if (nextSeasonWork != null) {
            val seasonal = row()
            controls.addView(seasonal)
            rows += seasonal
            addButton(seasonal, "取消本次跨季连播") {
                seasonSuppressed = true
                cancelNextSeason()
                showPanel()
            }
        }
        // Explicit paths keep focus inside the menu; episode shortcuts belong to fullscreen playback.
        // 触屏界面下按钮不可聚焦，某一行可能没有任何可聚焦子项，必须跳过，避免索引 -1 崩溃。
        val buttons = rows.map { row -> (0 until row.childCount).map { row.getChildAt(it) }.filter { it.isFocusable } }
        buttons.forEachIndexed { r, cells ->
            if (cells.isEmpty()) return@forEachIndexed
            val above = buttons.getOrNull(r - 1)?.takeIf { it.isNotEmpty() }
            val below = buttons.getOrNull(r + 1)?.takeIf { it.isNotEmpty() }
            cells.forEachIndexed { c, view ->
                view.nextFocusLeftId = cells[maxOf(0, c - 1)].id
                view.nextFocusRightId = cells[minOf(cells.lastIndex, c + 1)].id
                view.nextFocusUpId = above?.let { it[minOf(c, it.lastIndex)].id } ?: view.id
                view.nextFocusDownId = below?.let { it[minOf(c, it.lastIndex)].id } ?: view.id
            }
        }
        (buttons.flatten().firstOrNull { it.tag == focusedTag } ?: play).requestFocus()
        // 控制条是 showPanel 时才加进来的，必须让 hud 重新量高，否则按钮会画在父容器外、收不到点击。
        hud.requestLayout()
        (hud.parent as? View)?.requestLayout()
        showHud()
        schedulePanelAutoHide()
    }

    /** 手机播放器底部：左边时间，右边一条胶囊装下播放、倍速、弹幕开关、弹幕设置和全屏。 */
    private fun showPhoneControlBar(focusedTag: String?) {
        val footer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(2), 0, 0)
        }
        controls.addView(footer, LinearLayout.LayoutParams(-1, -2))
        (playbackText.parent as? ViewGroup)?.removeView(playbackText)
        playbackText.apply {
            textSize = UiType.snap(11.5f)
            setTextColor(Color.argb(220, 230, 234, 240))
            setPadding(dp(4), 0, dp(4), dp(2))
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        footer.addView(playbackText, LinearLayout.LayoutParams(-1, -2))
        val capsule = row().apply {
            gravity = Gravity.CENTER
            background = TvStyle.shape(
                this@MainActivity,
                Color.argb(230, 16, 22, 30),
                Color.argb(76, 255, 255, 255),
                radius = 26,
            )
            setPadding(dp(4), dp(4), dp(4), dp(4))
        }
        footer.addView(capsule, LinearLayout.LayoutParams(-2, dp(48)).apply {
            gravity = Gravity.CENTER
            topMargin = dp(2)
        })

        // 胶囊里一共 9 个按钮，以前写死 40dp：360dp 宽的机器（1080p/3x）算下来 386dp，
        // 末尾的全屏直接顶出屏幕，上一集也被挤掉。这里按屏幕宽度反算单个按钮尺寸，
        // 保证「上一集 … 全屏」一整个胶囊一定放得下。
        val gap = dp(2)
        val capsuleCount = if (phoneUi()) 8 else 9
        val available = resources.displayMetrics.widthPixels - dp(20)
        val itemSize =
            ((available - dp(8) - gap * capsuleCount) / capsuleCount).coerceIn(dp(30), dp(42))

        fun icon(key: String, title: String, width: Int, action: () -> Unit): PlaybackIconButton =
            PlaybackIconButton(this, key).apply {
                text = title
                tag = key
                isFocusable = false
                setOnClickListener { action() }
                // width 已经是像素（见 itemSize 的换算），这里不能再 dp() 一次，否则按钮会被放大三倍。
                capsule.addView(this, LinearLayout.LayoutParams(width, width).apply {
                    rightMargin = gap
                })
            }

        icon("prev", "上一集", itemSize) { playSelectedEpisode(episodeIndex - 1) }
        val play =
            icon("transport-play", if (requestedAutoplay) "暂停" else "播放", itemSize) {
                val next = !(player?.playWhenReady ?: requestedAutoplay)
                episodePanel?.dismiss()
                requestPlayback(next)
                hidePanel()
            }.also {
                transportPlay = it
                it.plateColor = Color.WHITE
                it.iconInk = Color.rgb(13, 16, 22)
                it.background = TvStyle.shape(this@MainActivity, accent, radius = TvStyle.RADIUS_FULL)
            }
        icon("next", "下一集", itemSize) { playSelectedEpisode(episodeIndex + 1) }
        lateinit var speed: TextView
        speed =
            text(PlaybackSpeed.label(player?.playbackParameters?.speed ?: library.playbackSpeed), 12f, Color.WHITE).apply {
                contentDescription = "倍速 ${PlaybackSpeed.label(player?.playbackParameters?.speed ?: library.playbackSpeed)}"
                gravity = Gravity.CENTER
                tag = "speed"
                isFocusable = false
                setPadding(dp(3), 0, dp(3), 0)
                setOnClickListener { showSpeedPicker(this) }
            }
        speedChip = speed
        capsule.addView(speed, LinearLayout.LayoutParams(itemSize, itemSize).apply { rightMargin = gap })

        lateinit var favorite: TextView
        favorite =
            text("追", UiType.CAPTION, Color.WHITE).apply {
                gravity = Gravity.CENTER
                tag = "player-favorite-phone"
                isFocusable = false
                setPadding(0, 0, 0, 0)
                setOnClickListener { togglePlayerFavorite(this) }
            }
        playerFavoriteChip = favorite
        paintPlayerFavoriteChip()
        capsule.addView(favorite, LinearLayout.LayoutParams(itemSize, itemSize).apply { rightMargin = gap })

        val socialPrefs = getSharedPreferences("social", 0)
        lateinit var danmakuToggle: TextView
        fun paintDanmakuToggle() {
            val on = socialPrefs.getBoolean("enabled", true)
            danmakuToggle.text = "弹"
            danmakuToggle.setTextColor(if (on) Color.WHITE else Color.argb(190, 255, 255, 255))
            danmakuToggle.background = TvStyle.shape(
                this@MainActivity,
                if (on) TvStyle.selection else Color.argb(58, 255, 255, 255),
                if (on) TvStyle.selection else Color.argb(76, 255, 255, 255),
                radius = TvStyle.RADIUS_FULL,
            )
            danmakuToggle.contentDescription = if (on) "弹幕已开启，点按关闭" else "弹幕已关闭，点按开启"
        }
        danmakuToggle =
            text("弹", 13f, Color.WHITE).apply {
                gravity = Gravity.CENTER
                tag = "danmaku-toggle"
                isFocusable = false
                setOnClickListener {
                    social.setEnabled(!social.isEnabled())
                    paintDanmakuToggle()
                }
            }
        paintDanmakuToggle()
        capsule.addView(danmakuToggle, LinearLayout.LayoutParams(itemSize, itemSize).apply { rightMargin = gap })
        lateinit var danmakuSettings: TextView
        // 沿用老位置：弹 = 弹幕开关，齿轮 = 弹幕设置。
        danmakuSettings =
            icon("playback-settings", "弹幕设置", itemSize) { social.settings(danmakuSettings) }
        danmakuSettings.background = TvStyle.shape(this@MainActivity, Color.TRANSPARENT, radius = 12)
        // 齿轮右边补一个三点：「更多设置」，清晰度/解码方式/画面模式/画质增强都在里面。
        // 以前这三样没有入口，用户在播放器里根本切不到画面模式。
        val playbackMore =
            icon("playback-more", "更多设置", itemSize) { showPlaybackSettings(danmakuSettings) }
        playbackMore.background = TvStyle.shape(this@MainActivity, Color.TRANSPARENT, radius = 12)
        val fullscreen: TextView =
            if (phoneUi()) {
                phoneFullscreenChip ?: text("⛶", 20f, Color.WHITE).apply {
                    gravity = Gravity.CENTER
                    isFocusable = false
                    setOnClickListener { togglePlaybackOrientation() }
                }
            } else {
                icon("fullscreen", fullscreenLabel(), itemSize) { togglePlaybackOrientation() }
            }
        playerFullscreenChip = fullscreen
        (capsule.getChildAt(capsule.childCount - 1)?.layoutParams as? LinearLayout.LayoutParams)?.rightMargin = 0

        if (nextSeasonWork != null) {
            val seasonal = row()
            controls.addView(seasonal)
            addButton(seasonal, "取消本次跨季连播") {
                seasonSuppressed = true
                cancelNextSeason()
                showPanel()
            }
        }
        hud.requestLayout()
        (hud.parent as? View)?.requestLayout()
        showHud()
        schedulePanelAutoHide()
    }

    /** 控制层 5 秒无操作自动收起；电视只在播放中用，暂停时保留控制条。 */
    private fun schedulePanelAutoHide() {
        cancelPanelAutoHide()
        if (!library.autoHideControls) return
        val runnable = Runnable {
            // 暂停 / 播放任意状态都收：手离开遥控器或屏幕就不再留一层半透明菜单。
            if (screen == "player" && panel && episodePanel == null && !playError && !playerModalOpen()) {
                hidePanel()
                // 超时后连标题/进度一起收掉，避免只剩半层界面。
                hidePlaybackOverlay()
            }
        }
        panelAutoHide = runnable
        main.postDelayed(runnable, library.playerAutoHideSeconds * 1000L)
    }

    private fun cancelPanelAutoHide() {
        panelAutoHide?.let { main.removeCallbacks(it) }
        panelAutoHide = null
    }

    private fun fullscreenLabel(): String =
        if (phoneUi()) "⛶"
        else if (resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_PORTRAIT)
            "⛶ 全屏"
        else "⛶ 退出全屏"

    private fun togglePlaybackOrientation() {
        // 用显式状态翻，不再拿 configuration 当真相：真实手机上转屏有几百毫秒延迟，
        // 之前横屏后点中心按钮还是被判成「竖屏 → 请横屏」，于是永远退不出全屏。
        val target = !playbackLandscape
        playbackLandscape = target
        // 明确锁定横/竖屏，避免系统「自动旋转」关闭时 SENSOR_* 不生效。
        requestedOrientation =
            if (target) ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
            else ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        // 等系统转完再按新宽度重建控制层，避免按钮溢出。
        main.postDelayed({
            playerFullscreenChip?.text = fullscreenLabel()
            if (phoneUi()) {
                playerFullscreenChip?.contentDescription = if (target) "竖屏播放" else "横屏播放"
            }
            if (screen == "player" && panel) {
                panel = false
                showPanel()
            }
        }, 700)
        // 兜底：部分机型 / 模拟器会忽略固定方向请求，1.2s 后确认没转过去就换 SENSOR_* 再推一次。
        main.postDelayed({
            if (screen == "player") {
                val actual = resources.configuration.orientation !=
                    android.content.res.Configuration.ORIENTATION_PORTRAIT
                playbackLandscape = actual
                if (actual != target) {
                    requestedOrientation =
                        if (target) ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                        else ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
                }
            }
        }, 1200)
    }

    /** 左上角角标：档位 + 实际像素尺寸，开着就一直显示，不用点开设置才能确认。 */
    private fun paintResolutionBadge() {
        val badge = playerResolutionBadge ?: return
        if (!library.showResolution) {
            badge.visibility = View.GONE
            return
        }
        val rendition = currentRendition
        val width = currentTrack?.width?.takeIf { it > 0 } ?: rendition?.width ?: 0
        val height = currentTrack?.height?.takeIf { it > 0 } ?: rendition?.height ?: 0
        val label = when {
            currentRendition == null && quality.contains("本地") -> "本地"
            (rendition?.quality ?: 0) > 0 -> "${rendition!!.quality}P"
            else -> quality.trim()
        }
        if (label.isBlank()) {
            badge.visibility = View.GONE
            return
        }
        badge.text = if (width > 0 && height > 0) "$label · ${width}×${height}" else label
        badge.visibility = if (screen == "player") View.VISIBLE else View.GONE
    }

    /** 设置里同时给出“目标”和“实际”，避免两个数字对不上被当成 bug。 */
    private fun qualitySettingLabel(): String {
        val actual = quality.trim()
        val target = "${library.maxQuality}P"
        if (actual.isBlank() || actual == target || actual.contains(target)) return "清晰度 $target"
        val reason = when (currentHdNote) {
            "SOURCE_MAX" -> "片源最高"
            "FETCH_FAILED" -> "取流失败"
            else -> "设备最高"
        }
        return "清晰度 $target · 本集 $actual（$reason）"
    }

    private fun showPlaybackSettings(anchor: TextView) {
        val options = mutableListOf(
            qualitySettingLabel(), "解码方式 ${library.videoDecoderMode.label}",
            "画面 ${library.frameMode.label}",
            "画质增强 ${library.videoEnhance.label}",
            "后台继续 ${library.backgroundPlayback.label}",
            "定时 ${sleepTimer.label()}", "从头播放", "高级设置",
            "常驻播放进度 ${if (library.alwaysShowProgress) "开启" else "关闭"}",
        )
        val resolutionEntry = options.size.also {
            options += "分辨率显示 ${if (library.showResolution) "开启" else "关闭"}"
        }
        options += "播放信息"
        val audioCount = supportedAudioGroupCount()
        val audioEntry = if (audioCount > 1) options.size.also { options += "音轨（$audioCount 条可选）" } else -1
        val pipSupported =
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_PICTURE_IN_PICTURE)
        val pipEntry = if (pipSupported) options.size.also { options += "画中画" } else -1
        val danmakuEntry = options.size
        options += "弹幕设置"
        val aiEntry = options.size
        options += "小智找片"
        tvTools.choose("更多设置", options, anchor, { choice ->
            main.post {
                if (screen == "player" && anchor.isAttachedToWindow) when (choice) {
                    0 -> showQualityPicker(anchor, true)
                    resolutionEntry -> {
                        library.showResolution = !library.showResolution
                        paintResolutionBadge()
                        Toast.makeText(
                            this@MainActivity,
                            if (library.showResolution) "已显示分辨率" else "已隐藏分辨率",
                            Toast.LENGTH_SHORT,
                        ).show()
                    }
                    1 -> showVideoDecoderPicker(anchor, true)
                    2 -> showFramePicker(anchor, true)
                    3 -> showVideoEnhancePicker(anchor)
                    4 -> showBackgroundPlaybackPicker(anchor)
                    5 -> showSleepPicker(anchor)
                    6 -> { seekTo(0); hidePanel() }
                    7 -> showAdvancedPlaybackSettings(anchor)
                    8 -> { library.alwaysShowProgress = !library.alwaysShowProgress; updatePersistentProgress(); showPlaybackSettings(anchor) }
                    9 -> {
                        val format = if (playbackReady) player?.videoFormat else null
                        val decoder = if (playbackReady) playerDiagnostics?.videoDecoder else null
                        tvTools.info("播放信息", playbackVideoInfo(quality, format, decoder, currentTiers), anchor)
                    }
                    audioEntry -> showAudioTrackPicker(anchor)
                    pipEntry -> enterPlaybackPip()
                    danmakuEntry -> social.settings(anchor)
                    aiEntry -> showAiFinder()
                }
            }
        }, columns = if (
            phoneUi() &&
            resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
        ) 2 else 1)
    }

    /** 当前集可切换的音频轨组数量（中配/原声/多语种）。 */
    private fun supportedAudioGroupCount(): Int =
        player?.currentTracks?.groups?.count { it.type == C.TRACK_TYPE_AUDIO && it.isSupported } ?: 0

    private fun showAudioTrackPicker(anchor: TextView) {
        val groups = player?.currentTracks?.groups
            ?.filter { it.type == C.TRACK_TYPE_AUDIO && it.isSupported }
            ?: emptyList()
        if (groups.size <= 1) {
            showGestureHud("本集只有一条音轨")
            return
        }
        val labels = groups.mapIndexed { index, group ->
            val format = group.mediaTrackGroup.getFormat(0)
            val name = format.label?.takeIf { it.isNotBlank() }
                ?: format.language?.takeIf { it.isNotBlank() }?.let { languageName(it) }
                ?: "音轨 ${index + 1}"
            (if (group.isSelected) "✓ " else "") + name
        }
        tvTools.choose("音轨", labels, anchor, { index ->
            main.post {
                val target = groups.getOrNull(index) ?: return@post
                val player = player ?: return@post
                val parameters = player.trackSelectionParameters.buildUpon()
                    .setOverrideForType(TrackSelectionOverride(target.mediaTrackGroup, 0))
                    .build()
                player.trackSelectionParameters = parameters
                anchor.text = "音轨 ${index + 1}"
                showGestureHud("已切换音轨")
            }
        }, selected = groups.indexOfFirst { it.isSelected }, onBack = { showPlaybackSettings(anchor) })
    }

    private fun languageName(code: String): String = when (code.lowercase()) {
        "zh", "zh-cn", "zh-hans", "cmn" -> "中文"
        "zh-tw", "zh-hant" -> "繁体中文"
        "en" -> "英语"
        "ja" -> "日语"
        "ko" -> "韩语"
        else -> code
    }

    /**
     * 退出应用时继续播放的方式。
     * 以前只有一条路：退到后台就用前台服务继续放声音（等于"听书"），没有画面，
     * 再回到 App 也就回不到小窗。现在给一个明确开关，默认画中画。
     */
    private fun showBackgroundPlaybackPicker(anchor: TextView) {
        val modes = BackgroundPlaybackMode.entries
        val supported =
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_PICTURE_IN_PICTURE)
        tvTools.choose(
            "后台继续播放",
            modes.map { mode ->
                val note = if (mode == BackgroundPlaybackMode.PICTURE_IN_PICTURE && !supported) "（本机不支持）" else ""
                mode.label + note
            },
            anchor,
            { choice ->
                library.backgroundPlayback = modes[choice]
                main.post {
                    if (screen == "player" && anchor.isAttachedToWindow) {
                        applyPipAutoEnter()
                        showGestureHud("退出应用后${modes[choice].label}")
                        showPlaybackSettings(anchor)
                    }
                }
            },
            selected = modes.indexOf(library.backgroundPlayback),
            onBack = { showPlaybackSettings(anchor) },
        )
    }

    /** 按当前设置打开/关闭系统"回桌面自动进小窗"，免得两种模式互相抢。 */
    private fun applyPipAutoEnter() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        if (pipActive) return
        runCatching {
            val builder = android.app.PictureInPictureParams.Builder()
                .setAspectRatio(android.util.Rational(16, 9))
                .setAutoEnterEnabled(
                    library.backgroundPlayback == BackgroundPlaybackMode.PICTURE_IN_PICTURE &&
                        screen == "player" && (player?.playWhenReady == true) && !playError,
                )
            setPictureInPictureParams(builder.build())
        }
    }

    /**
     * 按 Home 离开：选了画中画就顺手进小窗（Android 12 起系统也会按 autoEnter 自己进，
     * 这里兜住 8–11 和部分定制 ROM）。选听书则什么都不做，保持原来的后台续播。
     */
    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (screen != "player" || playError || player == null) return
        if (library.backgroundPlayback != BackgroundPlaybackMode.PICTURE_IN_PICTURE) return
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        if (!packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_PICTURE_IN_PICTURE)) return
        if (pipRequested || pipActive || (Build.VERSION.SDK_INT >= 24 && isInPictureInPictureMode)) return
        if (player?.playWhenReady != true) return
        enterPlaybackPip()
    }

    /** 画中画：播放中缩成小窗，可继续边看边用其它应用。 */
    private fun enterPlaybackPip() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            showGestureHud("当前系统不支持画中画")
            return
        }
        val builder =
            android.app.PictureInPictureParams.Builder()
                .setAspectRatio(android.util.Rational(16, 9))
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            // 小窗可无缝缩放，并在回到桌面时自动进入，保持悬浮在最上层。
            builder.setSeamlessResizeEnabled(true)
            builder.setAutoEnterEnabled(library.backgroundPlayback == BackgroundPlaybackMode.PICTURE_IN_PICTURE)
        }
        // 小窗不显示应用标题条，只保留视频和弹幕。
        playIntentBeforePip = player?.isPlaying == true || requestedAutoplay
        pipRequested = true
        val entered = runCatching { enterPictureInPictureMode(builder.build()) }.getOrDefault(false)
        if (!entered) {
            pipRequested = false
            showGestureHud("画中画启动失败")
        }
    }

    private fun showAdvancedPlaybackSettings(anchor: TextView) {
        // 伴机代解码要先在局域网里跑一台伴机程序，普通用户填不出地址，只会当成坏掉的开关。
        // 只有已经配置过（填过地址或已开启）才显示，其余情况藏起来。
        val relayConfigured = relayStore.enabled || relayStore.host.isNotBlank()
        val options = mutableListOf<String>()
        if (relayConfigured) options += "伴机代解码 ${if (relayStore.enabled) "开" else "关"}"
        val resetIndex = options.size.also { options += "重置设备能力记录" }
        val relayIndex = if (relayConfigured) 0 else -1
        tvTools.choose("高级设置", options, anchor, { choice ->
            main.post {
                if (screen != "player" || !anchor.isAttachedToWindow) return@post
                when {
                    choice == relayIndex -> showRelaySettings(anchor) { showAdvancedPlaybackSettings(anchor) }
                    choice == resetIndex -> {
                        val count = CodecCapabilities.learnedCount()
                        CodecCapabilities.resetLearned()
                        playbackText.text = if (count > 0) "已清除 $count 条设备能力记录" else "暂无设备能力记录"
                    }
                }
            }
        }, onBack = { showPlaybackSettings(anchor) })
    }

    private fun showVideoDecoderPicker(anchor: TextView, inPlayer: Boolean) {
        val modes = VideoDecoderMode.entries
        tvTools.choose("解码方式", modes.map { it.label }, anchor, { choice ->
            val mode = modes[choice]
            if (mode != library.videoDecoderMode) {
                library.videoDecoderMode = mode
                if (!inPlayer) {
                    anchor.text = "解码方式  ·  ${mode.label}"
                } else if (screen == "player" && anchor.isAttachedToWindow) {
                    softwareQualityLimitedSeries = null
                    playEpisode(episodeIndex, currentPosition(), player?.playWhenReady ?: requestedAutoplay, recreateView = true)
                }
            }
        }, selected = library.videoDecoderMode.ordinal,
            onBack = if (inPlayer) ({ showPlaybackSettings(anchor) }) else null)
    }

    private fun showVideoEnhancePicker(anchor: TextView) {
        val modes = VideoEnhanceMode.entries
        tvTools.choose("画质增强", modes.map { it.label }, anchor, { choice ->
            val mode = modes[choice]
            if (mode != library.videoEnhance) {
                library.videoEnhance = mode
                val ok = VideoEnhanceEffect.apply(player, mode)
                if (screen == "player") {
                    showGestureHud(
                        when {
                            mode == VideoEnhanceMode.OFF -> "画质增强已关闭"
                            ok -> "画质增强 · ${mode.label}"
                            else -> "当前设备不支持 GL 特效，已保持原画"
                        },
                    )
                }
            }
            if (screen == "player" && anchor.isAttachedToWindow) showPlaybackSettings(anchor)
        }, selected = library.videoEnhance.ordinal, onBack = { showPlaybackSettings(anchor) })
    }

    private fun applyVideoEnhance(target: ExoPlayer?) {
        val boxW = root.width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
        val boxH = root.height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels
        val aspect = if (boxW > 0 && boxH > 0) boxW.toFloat() / boxH.toFloat() else 0f
        VideoEnhanceEffect.fitEffect = FrameFitEffect.of(library.frameMode, aspect)
        VideoEnhanceEffect.apply(target, library.videoEnhance)
    }

    private fun showSpeedPicker(anchor: TextView, inPlayer: Boolean = true) {
        val speeds = PlaybackSpeed.options
        tvTools.choose("全局默认倍速", speeds.map(PlaybackSpeed::label), anchor, { index ->
            library.playbackSpeed = speeds[index]
            if (inPlayer) player?.setPlaybackSpeed(library.playbackSpeed)
            if (anchor.tag == "speed-chip") {
                anchor.text = PlaybackSpeed.label(library.playbackSpeed)
            } else if (anchor.tag != "playback-settings") {
                anchor.text = (if (inPlayer) "倍速 " else "默认倍速  ·  ") + PlaybackSpeed.label(library.playbackSpeed)
            }
            if (inPlayer) { updatePlaybackText(); showHud() }
        }, selected = speeds.indexOf(library.playbackSpeed))
    }

    private fun showQualityPicker(anchor: TextView, inPlayer: Boolean) {
        val options = PlaybackQuality.options
        // 本集服务端到底给了哪些档；没有的档直接标出来，别让用户选了 1080P 结果播的是 720P。
        val available = currentTiers.map { it.quality }.filter { it > 0 }.toSet()
        val labels = options.map { q ->
            if (inPlayer && available.isNotEmpty() && q !in available) "${q}P（本集无）" else "${q}P"
        }
        tvTools.choose("全局默认清晰度", labels, anchor, { index ->
            val target = options[index]
            val changed = library.maxQuality != target || (inPlayer && softwareQualityLimitedSeries != null)
            if (inPlayer) {
                // 用户自己选了清晰度，就按他选的来，别再自作主张往下调。
                softwareQualityLimitedSeries = null
                qualityPinnedByUser = true
            }
            library.maxQuality = target
            // 播放中不在这里写死档位文案：等真正取到流，胶囊按实际档位刷新。
            if (!inPlayer && anchor.tag != "playback-settings")
                anchor.text = "默认清晰度  ·  ${target}P"
            if (inPlayer && available.isNotEmpty() && target !in available) {
                showGestureHud("本集没有 ${target}P 档，按本集最高 ${available.max()}P 播放")
            }
            if (inPlayer && changed)
                playEpisode(episodeIndex, currentPosition(), player?.playWhenReady ?: requestedAutoplay)
        }, selected = options.indexOf(library.maxQuality),
            onBack = if (inPlayer && anchor.tag == "playback-settings") ({ showPlaybackSettings(anchor) }) else null)
    }

    private fun playSelectedEpisode(index: Int) {
        val data = detail ?: return
        if (index !in data.episodes.indices) return
        val saved = detailProgress(data)
        // 播放器内手动上一集/下一集也按无缝处理：不在新一集画面上再弹一次菜单。
        val seamless = screen == "player" && library.seamlessPlayback
        playEpisode(
            index,
            if (saved?.episodeId == data.episodes[index] && !saved.completed) saved.position else 0,
            automaticNext = seamless,
        )
    }

    private fun showEpisodePanel(anchor: View) {
        val data = detail ?: return
        if (episodePanel != null) { episodePanel?.dismiss(); return }
        val ticket = generation
        val overlayWasVisible = hud.visibility == View.VISIBLE
        requestedAutoplay = player?.playWhenReady ?: requestedAutoplay
        player?.pause()
        saveProgress()
        var resumeOnClose = true
        val next =
            EpisodePanel(
                this,
                data.episodes.size,
                episodeIndex,
                { current, view, located ->
                    tvTools.episodePicker(data.episodes.size, current, view, located)
                },
                { selected ->
                    if (selected == episodeIndex) episodePanel?.dismiss()
                    else {
                        resumeOnClose = false
                        episodePanel?.dismiss()
                        playSelectedEpisode(selected)
                    }
                },
                {
                    restorePanelChrome()
                    episodePanel = null
                    if (resumeOnClose && foreground && generation == ticket && screen == "player") {
                        if (requestedAutoplay && !sleepStopped && !pausedForLifecycle)
                            player?.play()
                        if (anchor.isAttachedToWindow) anchor.requestFocus()
                        if (overlayWasVisible) showHud() else hidePlaybackOverlay()
                    }
                },
                lastWatched =
                    library.progress(data.series.id)?.let {
                        data.episodes.indexOf(it.episodeId).takeIf { n -> n >= 0 }
                    },
                lastCompleted = library.progress(data.series.id)?.completed == true,
                detail = data,
                openDownloads = {
                    startActivity(
                        Intent(this@MainActivity, DownloadManagerActivity::class.java)
                            .putExtra(DownloadManagerActivity.EXTRA_TV_MODE, !phoneUi()),
                    )
                },
                playLocal = { index ->
                    resumeOnClose = false
                    episodePanel?.dismiss()
                    if (index in data.episodes.indices) playSelectedEpisode(index)
                },
            )
        episodePanel = next
        next.show(controls, anchor)
        collapsePanelChrome(next)
    }

    /** 选集面板占满画面时收起标题、进度、遥控提示与按钮行，避免与面板文字重叠。 */
    private fun collapsePanelChrome(panel: EpisodePanel) {
        restorePanelChrome()
        for (i in 0 until hud.childCount) {
            val child = hud.getChildAt(i)
            if (child !== controls && child.visibility == View.VISIBLE) {
                child.visibility = View.GONE
                panelHiddenViews += child
            }
        }
        for (i in 0 until controls.childCount) {
            val child = controls.getChildAt(i)
            if (child !== panel.contentView && child.visibility == View.VISIBLE) {
                child.visibility = View.GONE
                panelHiddenViews += child
            }
        }
        hud.visibility = View.VISIBLE
        updateClock()
        main.removeCallbacks(hideHud)
    }

    /** 选集面板关闭后还原被收起的 HUD 元素。 */
    private fun restorePanelChrome() {
        panelHiddenViews.forEach { it.visibility = View.VISIBLE }
        panelHiddenViews.clear()
    }

    private fun hidePanel() {
        if (playError) return
        cancelPanelAutoHide()
        episodePanel?.dismiss()
        panel = false
        phoneFullscreenChip?.visibility = View.GONE
        controls.visibility = View.GONE
        controls.clearFocus()
        showHud()
    }

    /** 手机播放页：点画面开合控制层。 */
    private fun togglePhonePanel() {
        if (screen != "player") return
        if (panel) {
            hidePanel()
            hidePlaybackOverlay()
        } else {
            showPanel()
        }
    }

    /** 装手势层：单击开合、双击快进快退、长按倍速、左右侧滑亮度音量、双指画面切换。 */
    private fun installPlayerGestures(view: PlayerView) {
        view.isClickable = true
        val actions = PlayerTouchController.Actions(
            onTap = { togglePhonePanel() },
            onSeekBy = { delta ->
                val duration = player?.duration?.takeIf { it > 0 } ?: 0L
                val target = (currentPosition() + delta).coerceAtLeast(0L)
                seekTo(if (duration > 0) target.coerceAtMost(duration) else target)
            },
            onTogglePlay = {
                val playing = player?.playWhenReady ?: requestedAutoplay
                requestPlayback(!playing)
                showGestureHud(if (playing) "已暂停" else "继续播放")
            },
            onFullscreen = {
                if (phoneUi()) {
                    val portrait =
                        resources.configuration.orientation ==
                            android.content.res.Configuration.ORIENTATION_PORTRAIT
                    showGestureHud(if (portrait) "全屏播放" else "退出全屏")
                    togglePlaybackOrientation()
                }
            },
            onSpeedHold = { held ->
                player?.setPlaybackSpeed(if (held) 2f else PlaybackSpeed.normalize(library.playbackSpeed))
                if (held) showGestureHud("2× 倍速播放中，松手还原")
            },
            onBrightness = { value -> applyScreenBrightness(value) },
            onVolumeStep = { step ->
                val audio = getSystemService(Context.AUDIO_SERVICE) as android.media.AudioManager
                audio.adjustStreamVolume(
                    android.media.AudioManager.STREAM_MUSIC,
                    if (step > 0) android.media.AudioManager.ADJUST_RAISE else android.media.AudioManager.ADJUST_LOWER,
                    0,
                )
            },
            onFrameToggle = {
                library.frameMode =
                    if (library.frameMode == VideoFrameMode.FIT) VideoFrameMode.FILL else VideoFrameMode.FIT
                playerView?.resizeMode = frameResizeMode()
                playerView?.post { applyFrameScale() }
                showGestureHud("画面 " + library.frameMode.label)
            },
            onHud = { showGestureHud(it) },
            onBack = { handleBackRequest() },
        )
        touchController = PlayerTouchController(this, actions)
        view.setOnTouchListener(touchController)
    }

    /** 手势调亮度：只改本窗口，退出播放时还原系统亮度。 */
    private fun applyScreenBrightness(value: Float) {
        if (savedScreenBrightness < 0f) savedScreenBrightness = window.attributes.screenBrightness
        window.attributes = window.attributes.apply { screenBrightness = value.coerceIn(0.02f, 1f) }
    }

    private fun restoreScreenBrightness() {
        if (savedScreenBrightness < 0f) return
        window.attributes = window.attributes.apply { screenBrightness = savedScreenBrightness }
        savedScreenBrightness = -1f
    }

    /** 手势/快捷操作的轻提示，1.2 秒后淡出。 */
    private fun showGestureHud(message: String) {
        val host = root as? FrameLayout ?: return
        if (host.childCount == 0) return
        val label = gestureHud ?: text("", 14f, Color.WHITE).apply {
            setPadding(dp(16), dp(9), dp(16), dp(9))
            background = rounded(Color.argb(210, 18, 18, 18), Color.argb(60, 255, 255, 255))
            isFocusable = false
            visibility = View.GONE
            host.addView(
                this,
                FrameLayout.LayoutParams(-2, -2, Gravity.CENTER or Gravity.BOTTOM).apply {
                    bottomMargin = dp(96)
                },
            )
            gestureHud = this
        }
        label.animate().cancel()
        label.text = message
        label.alpha = 1f
        label.visibility = View.VISIBLE
        label.animate().alpha(0f).setStartDelay(1200).setDuration(200)
            .withEndAction { if (label === gestureHud) label.visibility = View.GONE }.start()
    }

    private fun formatTime(millis: Long): String {
        val seconds = (millis.coerceAtLeast(0) / 1000)
        return "%02d:%02d".format(seconds / 60, seconds % 60)
    }

    // 正式播放器与首页均写入同一本机片库，并复用账户上传节流。
    private fun saveProgress(completed: Boolean = false, forceUpload: Boolean = false) {
        val p = player ?: return
        val data = detail ?: return
        if (!playbackReady || episodeIndex !in data.episodes.indices) return
        val progress =
            WatchProgress(
                data.series,
                data.episodes[episodeIndex],
                episodeIndex,
                p.currentPosition.coerceAtLeast(0),
                p.duration.coerceAtLeast(0),
                completed || p.playbackState == Player.STATE_ENDED,
                System.currentTimeMillis(),
            )
        library.save(progress)
        // 红果云端记录只手动上传，播放和退出时不再自动写入。
    }

    private fun cancelNextSeason() {
        seasonGeneration++
        seasonPending = false
        seasonBanner?.let { (it.parent as? ViewGroup)?.removeView(it) }
        seasonBanner = null
        nextSeasonWork = null
    }

    private fun maybePrepareSeason() {
        val current = detail ?: return
        val p = player ?: return
        if (episodeIndex == current.episodes.lastIndex && p.duration > 0 &&
            p.currentPosition >= p.duration / 2 && p.isPlaying && !playError) offerNextSeason(current)
    }

    private fun updateSeasonBanner() {
        seasonBanner?.visibility = if (screen == "player" && !panel && !library.seamlessPlayback &&
            episodePanel == null && !tvTools.showing && !playError && !sleepStopped) View.VISIBLE else View.GONE
    }

    private fun offerNextSeason(current: Detail) {
        if (!library.seasonAutoplay || seasonSuppressed || seasonPending || !foreground) return
        seasonPending = true
        val token = ++seasonGeneration
        work({ RelatedWorks.nextSeason(current.series, repository.related(current.series.id)) }, { next ->
            if (token != seasonGeneration || !foreground || detail?.series?.id != current.series.id) return@work
            nextSeasonWork = next
            if (next != null && !library.seamlessPlayback) {
                val banner = text("本季结束后播放《${next.series.title}》 · 取消请按菜单键，或确认打开菜单", 13f).apply {
                    setPadding(dp(14), dp(9), dp(14), dp(9))
                    setSingleLine(true)
                    ellipsize = TextUtils.TruncateAt.END
                    background = TvStyle.shape(this@MainActivity, Color.argb(175, 12, 18, 28))
                }
                seasonBanner = banner
                root.addView(banner, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply {
                    setMargins(dp(24), 0, dp(24), dp(20))
                })
                updateSeasonBanner()
            }
        }, { if (token == seasonGeneration) nextSeasonWork = null })
    }

    private fun finishSeason(current: Detail) {
        val next = nextSeasonWork
        if (next == null) {
            if (!foreground || sleepStopped || pausedForLifecycle || detail?.series?.id != current.series.id) return
            showSeriesEndPanel(current)
            return
        }
        if (!foreground || seasonSuppressed || !library.seasonAutoplay ||
            sleepStopped || pausedForLifecycle || detail?.series?.id != current.series.id) return
        val token = seasonGeneration
        playbackText.text = "正在加载下一季…"
        work({ repository.detail(next.series.id) }, { result ->
            if (token == seasonGeneration && foreground && !seasonSuppressed) {
                detailCloudProgress = null
                detail = result
                episodeIndex = 0
                group = 0
                // 跨季也按“自动换集”处理：不弹控制条，不打断观看。
                playEpisode(0, 0, true, automaticNext = true)
            }
        }, { if (token == seasonGeneration) {
            cancelNextSeason()
            playbackText.text = "下一季暂时无法加载，请稍后手动选择"
            showPanel()
        } })
    }

    // 一季真正播完且没有下一季时，给相似短剧而不是停在黑屏。
    private fun showSeriesEndPanel(current: Detail) {
        val dialog = Dialog(this)
        val sheet = column().apply {
            setPadding(dp(18), dp(16), dp(18), dp(14))
            background = TvStyle.shape(this@MainActivity, TvStyle.surface, TvStyle.outline, 20)
        }
        val endHeader = row().apply { gravity = Gravity.CENTER_VERTICAL }
        endHeader.addView(
            text("本剧已播完", 18f, white).apply { typeface = TvType.strong },
            lp(0, -2).apply { weight = 1f },
        )
        endHeader.addView(
            text("✕", 18f, muted).apply {
                gravity = Gravity.CENTER
                setPadding(dp(12), dp(2), dp(2), dp(2))
                isClickable = true
                contentDescription = "关闭"
                setOnClickListener { dialog.dismiss() }
            },
        )
        sheet.addView(endHeader)
        sheet.addView(
            text("《${current.series.title}》没有更多集了，下面是同一部剧的后续季：", 12.5f, muted)
                .apply { setPadding(0, dp(4), 0, dp(12)) }
        )
        val list = column()
        val scroll = ScrollView(this).apply { addView(list); isFillViewport = false }
        val landscape =
            resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
        sheet.addView(scroll, lp(-1, if (landscape) dp(250) else dp(330)))
        val footer = text("换一批", 13f, white).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(10), 0, dp(10))
            background = TvStyle.shape(this@MainActivity, TvStyle.raised, TvStyle.outline, 12)
            isClickable = true
        }
        sheet.addView(footer, lp(-1, -2).apply { topMargin = dp(10) })
        val autoButton = text("", 12.5f, accent).apply {
            gravity = Gravity.CENTER
            setPadding(dp(8), dp(9), dp(8), dp(9))
            background = TvStyle.shape(this@MainActivity, Color.argb(26, 255, 90, 68), Color.argb(70, 255, 90, 68), 12)
            isClickable = true
            visibility = View.GONE
        }
        sheet.addView(autoButton, lp(-1, -2).apply { topMargin = dp(6) })

        var autoRun: Runnable? = null
        fun cancelAuto() {
            autoRun?.let { main.removeCallbacks(it) }
            autoRun = null
            autoButton.visibility = View.GONE
        }

        fun startAuto(series: Series) {
            cancelAuto()
            var remain = 5
            lateinit var tick: Runnable
            tick = Runnable {
                if (!dialog.isShowing) {
                    cancelAuto()
                    return@Runnable
                }
                if (remain <= 0) {
                    autoRun = null
                    dialog.dismiss()
                    // 季末不中断：直接续播推荐作品第一集（若该剧有历史进度则从进度续播）。
                    openDetail(series, resume = true, fromPhone = phoneUi())
                    return@Runnable
                }
                autoButton.visibility = View.VISIBLE
                autoButton.text = "自动播放《${series.title}》 · ${remain} 秒后 · 点此取消"
                remain--
                autoRun = tick
                main.postDelayed(tick, 1000)
            }
            autoButton.setOnClickListener { cancelAuto() }
            autoButton.visibility = View.VISIBLE
            autoButton.text = "自动播放《${series.title}》 · 5 秒后 · 点此取消"
            autoRun = tick
            main.postDelayed(tick, 1000)
        }

        lateinit var load: () -> Unit
        var round = 0
        load = {
            cancelAuto()
            list.removeAllViews()
            list.addView(text("正在查找下一季…", 13f, muted).apply { setPadding(0, dp(14), 0, dp(14)) })
            Thread {
                val items = mutableListOf<Pair<Series, String>>()
                var autoSeries: Series? = null
                val related = runCatching { repository.related(current.series.id) }.getOrDefault(emptyList())
                val nextSeason = RelatedWorks.nextSeason(current.series, related)
                if (nextSeason != null) {
                    items += nextSeason.series to "下一季"
                    autoSeries = nextSeason.series
                }
                // 只列同一部剧的正式后续季；不再混入“相似短剧/同题材”，避免季末跳错 IP。
                RelatedWorks.seasonsAfter(current.series, related)
                    .filter { it.series.id != nextSeason?.series?.id }
                    .take(5 - items.size)
                    .forEach { work ->
                        items += work.series to if (work.upcoming) "下一季 · 待上线" else "下一季"
                        if (!work.upcoming && autoSeries == null) autoSeries = work.series
                    }
                runOnUiThread {
                    if (!dialog.isShowing) return@runOnUiThread
                    list.removeAllViews()
                    if (items.isEmpty()) {
                        list.addView(text("没有更多季了，回首页看看别的剧吧", 13f, muted).apply { setPadding(0, dp(14), 0, dp(14)) })
                        return@runOnUiThread
                    }
                    if (round > 0 && items.size > 3) {
                        java.util.Collections.rotate(items, -(3 * (round % items.size)))
                    }
                    round++
                    items.forEach { (series, reason) ->
                        val item = row().apply {
                            setPadding(dp(8), dp(8), dp(8), dp(8))
                            background = TvStyle.shape(this@MainActivity, TvStyle.raised, TvStyle.outline, 12)
                            isClickable = true
                            setOnClickListener {
                                dialog.dismiss()
                                openDetail(series, fromPhone = phoneUi())
                            }
                        }
                        val cover = ImageView(this@MainActivity).apply {
                            scaleType = ImageView.ScaleType.CENTER_CROP
                            clipToOutline = true
                        }
                        if (series.cover.isNotBlank()) loadCover(cover, series.cover)
                        item.addView(cover, lp(dp(50), dp(68)))
                        val label = column().apply { setPadding(dp(10), 0, 0, 0) }
                        label.addView(text(series.title, 14f, white).apply {
                            maxLines = 1
                            ellipsize = TextUtils.TruncateAt.END
                        })
                        label.addView(text(reason + if (series.badge.isNotBlank()) " · ${series.badge}" else "", 11.5f, muted)
                            .apply { setPadding(0, dp(3), 0, 0); maxLines = 1; ellipsize = TextUtils.TruncateAt.END })
                        item.addView(label, lp(0, -2).apply { weight = 1f })
                        item.addView(text("›", 18f, muted))
                        list.addView(item, lp(-1, -2).apply { bottomMargin = dp(6) })
                    }
                    if (library.seasonAutoplay) autoSeries?.let(::startAuto)
                }
            }.start()
        }
        footer.setOnClickListener { load() }

        dialog.setContentView(sheet)
        dialog.setOnDismissListener { cancelAuto() }
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setGravity(Gravity.BOTTOM)
            setLayout(if (landscape) dp(620) else -1, -2)
        }
        dialog.show()
        load()
    }

    private fun releasePlayer(keepPrepared: Boolean = false) {
        cancelNextSeason()
        social.reset()
        cancelRecovery()
        cancelPrefetchState(keepPrepared)
        relayStopAsync()
        cancelEpisodeSwitch()
        mediaSession.deactivate()
        PlaybackKeepAliveService.stop(this)
        tvTools.close()
        val wasForeground = foreground
        foreground = false
        val oldPanel = episodePanel
        episodePanel = null
        oldPanel?.dismiss()
        foreground = wasForeground
        hideSeekHint()
        main.removeCallbacks(hideHud)
        main.removeCallbacks(seekRunnable)
        pendingSeek = null
        playerListener?.let { player?.removeListener(it) }
        playerListener = null
        video?.close()
        video = null
        player?.removeListener(bufferingIndicator)
        bufferingIndicator.clear()
        playerView?.player = null
        playerView = null
        touchController = null
        gestureHud = null
        savedScreenBrightness.let { if (it >= 0f) restoreScreenBrightness() }
        cancelPanelAutoHide()
        seekHint = null
        persistentBar = null
        player?.release()
        player = null
        playerDiagnostics = null
        playbackReady = false
        transportPlay = null
        sleepButton = null
        closeTransport(playbackHttp)
        playbackHttp = null
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    private fun returnToDetail(forceDetail: Boolean = false) {
        homePlayback = false
        sleepTimer.cancel()
        sleepStopped = false
        // 退出播放必须强制上报一次，否则 30 秒节流会把最后这段进度丢掉。
        saveProgress(forceUpload = true)
        library.flush()
        // 播放页方向是传感器横竖屏；退出前先离开 player 状态，才能回到竖屏。
        screen = "detail"
        applyBrowseOrientation()
        invalidatePage()
        releasePlayer()
        directPlayback = false
        phonePlayback = false
        // 从详情进入的播放一律回到详情；只有首页直接起播才回首页。
        if (forceDetail || detail != null) showDetail(true) else showCatalog()
    }

    private fun goBack() {
        if (startupVeilPending) {
            // 首帧还没画出来：屏幕上多半还是任务快照，这时按返回不处理，避免「详情页直接退到桌面」。
            android.widget.Toast.makeText(this, "正在打开，稍等一下", android.widget.Toast.LENGTH_SHORT).show()
            return
        }
        if (!library.isLoaded) {
            // 冷启动/杀进程重进时，数据要几秒才读完。这时按返回如果直接 finish，
            // 用户看到的就是「退到桌面」，与「任意页返回先回发现」不符。
            // 记下这次返回，等加载完再按层级处理（详情/选集 → 发现）。
            if (libraryLoadError != null) finish() else backWhileLoading = true
            return
        }
        if (screen == "catalog" && collection != null) {
            leaveCollection()
            showCatalog()
            return
        }
        // 手机与电视统一层级：设置子页 → 设置首页；任一顶层主页面
        // （找剧/排行榜/追剧/最近观看/预约/设置）→ 发现；在发现再按返回才退出。
        if (screen == "catalog" && collection == null) {
            if (tab == 6) {
                if (phoneUi() && phoneSettingsDetail != null) {
                    phoneSettingsDetail = null
                    showCatalog()
                    return
                }
                if (!phoneUi()) {
                    // 电视：先收内容区的焦点，再回设置分类首页，最后才离开设置页。
                    if (settingsRows.any { it.hasFocus() }) {
                        settingsSidebar.getOrNull(settingsGroup)?.requestFocus()
                        return
                    }
                    if (settingsGroup != 0) {
                        settingsGroup = 0
                        showCatalog()
                        return
                    }
                }
            }
            val rootTab = tab in 0..6
            if (rootTab) {
                if (tab != 0) {
                    switchTab(0)
                    nav.getOrNull(0)?.requestFocus()
                    return
                }
                if (phoneUi()) {
                    if (coldStartFirstBack) {
                        // 刚冷启动就按返回：先稳稳落在发现页，再按一次才提示退出。
                        coldStartFirstBack = false
                        return
                    }
                    // 手机：第一次提示「再按一次返回退出」，2 秒内第二次直接真退出（结束进程、移出最近任务），
                    // 不再缩到后台，避免用户以为软件没关掉。
                    val now = android.os.SystemClock.elapsedRealtime()
                    if (exitBackAt > 0L && now - exitBackAt <= exitBackWindowMs) {
                        exitBackAt = 0L
                        exitApp()
                    } else {
                        exitBackAt = now
                        android.widget.Toast.makeText(this, "再按一次返回退出", android.widget.Toast.LENGTH_SHORT).show()
                    }
                    return
                }
                // 电视：遥控器没有最近任务入口，弹确认框，默认焦点在「取消」。
                showExitConfirm()
                return
            }
        }
        if (screen == "catalog" && tab == 8) {
            if (!nav[8].hasFocus() && homeFeed?.back() == true) return
            switchTab(0)
            return
        }
        if (screen == "catalog" && tab == 7 && tvSearchPanel != null && !nav[7].hasFocus()) {
            if (tvSearchPanel?.back() == true) return
            nav[7].requestFocus()
            return
        }
        if (screen == "catalog" && tab == 1 && !nav[1].hasFocus()) {
            nav[1].requestFocus()
            return
        }
        if (screen == "catalog" && tab == 2 && phoneUi()) {
            switchTab(0)
            return
        }
        if (screen == "catalog" && tab == 2 && !nav[2].hasFocus()) {
            rankingScreen?.backToTop()
            nav[2].requestFocus()
            return
        }
        when (screen) {
            "player" ->
                if (episodePanel != null) episodePanel?.dismiss()
                else if (panel && !playError) hidePanel()
                else if (homePlayback || phonePlayback) returnToDetail(forceDetail = true)
                else if (waitingForFirstFrame) returnToDetail()
                else returnToDetail()
            "detail" -> {
                val previous = detailTrail.pollLast()
                if (previous == null) showCatalog()
                else {
                    detail = previous.detail
                    detailCloudProgress = previous.cloudProgress
                    detailCloudScope = previous.cloudScope
                    episodeIndex = previous.episode
                    group = previous.group
                    showDetail(false)
                }
            }
            else ->
                if (tab == 7 && query.isNotBlank()) clearSearch()
                else if (collection != null) {
                    leaveCollection()
                    showCatalog()
                } else nav.getOrNull(tab)?.requestFocus()
        }
    }

    /** 统一返回入口：手势返回、遥控器返回、系统返回都走这里。
     *  返回键只负责页面内后退；界面模式不匹配时由右上角提示按钮手动切换，
     *  避免电视模式误按一次返回就掉回手机布局。 */
    private fun handleBackRequest() {
        // 新剧榜 / 观看统计是页内覆盖层，返回先关它，再走原来的页面返回。
        if (closeTopSheet()) return
        goBack()
    }

    /** 根页面退出：停掉后台播放保活，结束 Activity 并移出最近任务，确保真的关掉。 */
    private fun exitApp() {
        runCatching { PlaybackKeepAliveService.stop(this) }
        finishAndRemoveTask()
    }

    /** 电视端退出确认：遥控器一次误按不会直接关掉，默认焦点在「取消」。 */
    private fun showExitConfirm() {
        if (exitConfirmDialog?.isShowing == true) return
        val d = Dialog(this, android.R.style.Theme_Translucent_NoTitleBar_Fullscreen)
        exitConfirmDialog = d
        val scrim =
            FrameLayout(this).apply {
                setBackgroundColor(0xC8000000.toInt())
                isClickable = true
                setOnClickListener { d.dismiss() }
            }
        val panel =
            LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = TvStyle.glass(this@MainActivity, radius = 26)
                setPadding(dp(34), dp(26), dp(34), dp(24))
                isClickable = true
            }
        panel.addView(
            text("退出唐三果？", 21f, TvStyle.text).apply {
                typeface = TvType.strong
                gravity = Gravity.CENTER
            },
            LinearLayout.LayoutParams(-1, -2),
        )
        panel.addView(
            text("退出后将停止当前播放", 13f, TvStyle.muted).apply {
                gravity = Gravity.CENTER
                setPadding(0, dp(10), 0, 0)
            },
            LinearLayout.LayoutParams(-1, -2),
        )
        val buttons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        fun actionButton(label: String, primary: Boolean, action: () -> Unit) =
            TextView(this).apply {
                text = label
                textSize = UiType.snap(16f)
                gravity = Gravity.CENTER
                isFocusable = true
                isFocusableInTouchMode = true
                isClickable = true
                setTextColor(if (primary) Color.WHITE else TvStyle.text)
                fun paint(focused: Boolean) {
                    background =
                        TvStyle.shape(
                            this@MainActivity,
                            if (focused || primary) TvStyle.accent else Color.TRANSPARENT,
                            border = if (focused || primary) Color.TRANSPARENT else TvStyle.outline,
                            radius = TvStyle.RADIUS_FULL,
                        )
                    setTextColor(if (focused || primary) Color.WHITE else TvStyle.text)
                }
                paint(primary)
                onFocusChangeListener = View.OnFocusChangeListener { _, has -> paint(has) }
                setOnClickListener {
                    d.dismiss()
                    action()
                }
            }
        val cancel = actionButton("取消", true) {}
        val quit = actionButton("退出", false) { exitApp() }
        buttons.addView(cancel, LinearLayout.LayoutParams(0, dp(46), 1f))
        buttons.addView(View(this), LinearLayout.LayoutParams(dp(12), 1))
        buttons.addView(quit, LinearLayout.LayoutParams(0, dp(46), 1f))
        panel.addView(buttons, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(20) })
        val panelLp =
            FrameLayout.LayoutParams(dp(320), -2).apply { gravity = Gravity.CENTER }
        scrim.addView(panel, panelLp)
        d.setContentView(scrim)
        d.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setDimAmount(0f)
            setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT)
        }
        d.setOnDismissListener { exitConfirmDialog = null }
        d.show()
        cancel.requestFocus()
    }

    @Deprecated("TV remote back is handled through the activity")
    override fun onBackPressed() {
        handleBackRequest()
    }

    override fun onUserInteraction() {
        super.onUserInteraction()
        gradualPreloader?.yieldToUser()
        // 遥控器/触屏每有一下操作，5 秒自动收起重新计时。
        if (screen == "player") {
            markPlayerUiInteraction()
            ensurePlayerUiWatchdog()
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val key = event.keyCode
        // 返回键只做页面后退，并且在这里直接吃掉：不交给系统、焦点控件或
        // 任何“模式救援”分支，确保电视模式下按返回永远不会掉回手机布局。
        if (key == KeyEvent.KEYCODE_BACK) {
            // 长按返回：仅在电视根页面、且设置里明确打开时才直接退出；默认关闭避免误触。
            if (library.longBackExit && !phoneUi() && screen == "catalog" && tab == 0) {
                if (event.action == KeyEvent.ACTION_DOWN) {
                    if (event.repeatCount == 0) {
                        main.removeCallbacks(longBackExitRunnable)
                        main.postDelayed(longBackExitRunnable, 900)
                    }
                } else if (event.action == KeyEvent.ACTION_UP) {
                    main.removeCallbacks(longBackExitRunnable)
                }
            }
            if (event.action == KeyEvent.ACTION_UP) handleBackRequest()
            return true
        }
        // 返回键不再因界面模式与设备能力不匹配而强制切回手机模式；
        // 模式切换只保留右上角提示按钮这一个显式入口。
        if (key in playerShortcutKeys) {
            if (event.action == KeyEvent.ACTION_UP) playerShortcutKeys.remove(key)
            // A fresh non-repeat down also handles remotes that lost an earlier up event.
            if (event.action != KeyEvent.ACTION_DOWN || event.repeatCount > 0) return true
            playerShortcutKeys.remove(key)
        }
        if (event.action == KeyEvent.ACTION_DOWN) {
            gradualPreloader?.yieldToUser()
            if (screen == "player") markPlayerUiInteraction()
        }
        if (screen == "player") {
            if (key == KeyEvent.KEYCODE_MENU) {
                // 菜单键动作可在 设置 → 播放设置 → 遥控与按键 里改，默认弹剧集面板。
                if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0 &&
                    !playerModalOpen() && !playerControlsOpen()
                ) {
                    when (library.menuKeyAction) {
                        1 -> {
                            val next = !social.isEnabled()
                            social.setEnabled(next)
                            Toast.makeText(this, if (next) "弹幕已开启" else "弹幕已关闭", Toast.LENGTH_SHORT).show()
                            showHud()
                        }
                        2 -> Unit
                        else -> showPanel()
                    }
                }
                return true
            }
            if (playerModalOpen()) {
                return super.dispatchKeyEvent(event)
            }
            if (panel && !playError && event.action == KeyEvent.ACTION_DOWN) showHud()
            if (
                key in
                    listOf(
                        KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
                        KeyEvent.KEYCODE_MEDIA_PLAY,
                        KeyEvent.KEYCODE_MEDIA_PAUSE,
                        KeyEvent.KEYCODE_MEDIA_NEXT,
                        KeyEvent.KEYCODE_MEDIA_PREVIOUS,
                        KeyEvent.KEYCODE_MEDIA_STOP,
                        KeyEvent.KEYCODE_MEDIA_FAST_FORWARD,
                        KeyEvent.KEYCODE_MEDIA_REWIND,
                    )
            ) {
                if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0)
                    when (key) {
                        KeyEvent.KEYCODE_MEDIA_PLAY -> requestPlayback(true)
                        KeyEvent.KEYCODE_MEDIA_PAUSE -> requestPlayback(false)
                        KeyEvent.KEYCODE_MEDIA_NEXT -> skipEpisode(1, event.downTime)
                        KeyEvent.KEYCODE_MEDIA_PREVIOUS -> skipEpisode(-1, event.downTime)
                        KeyEvent.KEYCODE_MEDIA_STOP -> returnToDetail()
                        KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> seek(1, 0)
                        KeyEvent.KEYCODE_MEDIA_REWIND -> seek(-1, 0)
                        else -> togglePlayback()
                    }
                return true
            }
            if (!playerControlsOpen()) {
                if (
                    key in
                        listOf(
                            KeyEvent.KEYCODE_DPAD_LEFT,
                            KeyEvent.KEYCODE_DPAD_RIGHT,
                            KeyEvent.KEYCODE_DPAD_CENTER,
                            KeyEvent.KEYCODE_ENTER,
                            KeyEvent.KEYCODE_DPAD_UP,
                            KeyEvent.KEYCODE_DPAD_DOWN,
                        )
                ) {
                    if (event.action == KeyEvent.ACTION_DOWN) {
                        if (key !in listOf(KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT))
                            playerShortcutKeys.add(key)
                        when (key) {
                            KeyEvent.KEYCODE_DPAD_LEFT -> seek(-1, event.repeatCount)
                            KeyEvent.KEYCODE_DPAD_RIGHT -> seek(1, event.repeatCount)
                            KeyEvent.KEYCODE_DPAD_CENTER,
                            KeyEvent.KEYCODE_ENTER -> if (event.repeatCount == 0) {
                                togglePlayback()
                                showPanel()
                            }
                            KeyEvent.KEYCODE_DPAD_DOWN -> if (event.repeatCount == 0) skipEpisode(1, event.downTime)
                            KeyEvent.KEYCODE_DPAD_UP -> if (event.repeatCount == 0) skipEpisode(-1, event.downTime)
                            else -> showHud()
                        }
                    }
                    return true
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onPictureInPictureModeChanged(
        isInPictureInPictureMode: Boolean,
        newConfig: android.content.res.Configuration,
    ) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        pipActive = isInPictureInPictureMode
        pipRequested = false
        if (isInPictureInPictureMode) {
            // 先 onPause 的机型会把播放暂停；小窗已经可见时恢复用户原本的播放意图。
            foreground = true
            episodePanel?.dismiss()
            episodePanel = null
            playIntentBeforePip = playIntentBeforePip || wasPlayingBeforeLifecyclePause
            if (wasPlayingBeforeLifecyclePause || playIntentBeforePip) {
                requestedAutoplay = true
                pausedForLifecycle = false
                sleepStopped = false
                player?.play()
            }
            hidePipChrome()
            social.foreground(true)
            // onPause 停掉了 tick；小窗仍要更新进度与媒体会话状态。
            main.removeCallbacks(tick)
            main.post(tick)
            syncMediaSession()
        } else if (screen == "player") {
            phoneHeader?.visibility = View.VISIBLE
            // 点小窗右上角「全屏」后，回到播放器全屏态，并延续用户在小窗里的播放意图。
            applyPlayerImmersive()
            if (playIntentBeforePip) {
                requestedAutoplay = true
                pausedForLifecycle = false
                player?.play()
            }
            showHud()
        }
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        // 系统深/浅色切换时 Activity 因 configChanges 不会重建；这里主动重建一次，
        // 保证底栏、详情、设置、弹层所有控件同时换色。
        val themeBefore = TvStyle.current.id
        TvStyle.load(this)
        if (themeBefore != TvStyle.current.id) {
            applySystemBars()
            catalogShell = null
            recreate()
            return
        }
        if (!library.isLoaded) return
        when (screen) {
            "player" -> {
                // 横竖屏切换时播放器实例仍在：只重算画面位置，不能带 autoplay=false 重启播放。
                playbackLandscape =
                    newConfig.orientation != android.content.res.Configuration.ORIENTATION_PORTRAIT
                if (player != null) {
                    applyVideoRotation()
                    applyPlayerImmersive()
                    playerFullscreenChip?.text = fullscreenLabel()
                    if (hud.visibility == View.VISIBLE) updatePlaybackText()
                    showHud()
                } else {
                    playEpisode(episodeIndex, startPosition, requestedAutoplay && !pausedForLifecycle)
                }
            }
            "detail" -> if (detail != null) showDetail(false)
            else -> showCatalog()
        }
    }

    override fun onResume() {
        super.onResume()
        // 从系统设置回来：权限补上了就继续刚才被打断的操作。
        awaitingSettingsPermission?.let { kind ->
            if (PermissionGate.granted(this, kind)) {
                awaitingSettingsPermission = null
                val action = pendingPermissionAction
                pendingPermissionAction = null
                Toast.makeText(this, "${kind.title}权限已开启", Toast.LENGTH_SHORT).show()
                action?.invoke()
            }
        }
        promptPermissionsOnce()
        noticeCenter.start()
        if (!noticeStarted) {
            noticeStarted = true
            NoticeCenter(this, repository.http).start()
        }
        UpstreamRouteSync.refreshIfStale(this)
        phoneConsole.resume()
        deviceConsole.onForeground()
        if (!phoneUi()) phoneConsole.startSilently()
        updateSyncEntryChip()
        foreground = true
        // 下载管理点「播放」时，播放器可能在 Activity 回到前台之前就完成准备，
        // 导致 playWhenReady 被写成 false；这里按显式播放意图补一次播放。
        if (
            screen == "player" &&
                directPlayback &&
                requestedAutoplay &&
                !pausedForLifecycle &&
                player?.playWhenReady != true
        ) {
            player?.play()
        }
        startGradualPreloading()
        gradualPreloader?.resume()
        social.foreground(true)
        main.removeCallbacks(tick)
        main.post(tick)
        updater.resume()
        if (library.isLoaded) {
            if (initialCatalogPending) showCatalog(load = true)
            else if (restoreStoppedPage) {
                restoreStoppedPage = false
                when (screen) {
                    "player" -> playEpisode(episodeIndex, startPosition, autoplay = false)
                    "detail" ->
                        if (detail != null) showDetail(false)
                        else
                            pendingDetail?.let {
                                // 后台期间详情请求可能被取消；重试时保留显式云端续播来源。
                                val cloud = detailCloudProgress
                                if (
                                    directPlayback &&
                                        cloud != null &&
                                        (!cloudAccount.signedIn ||
                                            detailCloudScope != cloudAccount.historyScope)
                                ) {
                                    showCatalog()
                                } else {
                                    openDetail(
                                        it,
                                        directPlayback,
                                        autoplay = false,
                                        cloudProgress = cloud.takeIf { directPlayback },
                                        fromPhone = phonePlayback,
                                    )
                                }
                            } ?: showCatalog()
                    else ->
                        showCatalog(
                            load =
                                !localCatalog() &&
                                    catalog.isEmpty() &&
                                    (tab == 0 || tab == 2 || tab == 7 && query.isNotBlank())
                        )
                }
            } else {
                val waiting = deferredWork
                deferredWork = null
                waiting?.apply?.invoke()
            }
            homeFeed?.resume()
            if (screen == "catalog" && tab != 0 && tab != 8) favoriteMonitor.check()
            if (screen == "player") syncMediaSession()
        } else libraryLoadError?.let(::showLibraryError)
    }

    override fun onPause() {
        wasPlayingBeforeLifecyclePause = player?.isPlaying == true
        cancelEpisodeSwitch()
        playerShortcutKeys.clear()
        playerBackDownTime = null
        gradualPreloader?.pause()
        stallGuard.suspendObservation()
        cancelNextSeason()
        searchSuggestions?.cancel()
        val pip = pipRequested || pipActive || (Build.VERSION.SDK_INT >= 24 && isInPictureInPictureMode)
        val keepPlaying =
            !pip && screen == "player" && player != null &&
                (player?.playWhenReady == true) && !playError && !sleepStopped
        social.foreground(pip)
        updater.pause()
        homeFeed?.pause()
        // 小窗仍可见：保持 foreground，系统媒体键和自动连播才能继续工作。
        foreground = pip
        main.removeCallbacks(tick)
        cancelRecovery()
        cancelPrefetch()
        if (!pip) mediaSession.deactivate()
        if (!pip && !keepPlaying) sleepTimer.cancel()
        favoriteMonitor.stop()
        detailAutoplay = false
        if (!pip) {
            if (keepPlaying) {
                // 锁屏 / 息屏 / 退到后台：播放器继续跑，交给前台服务保活并展示锁屏控制。
                pausedForLifecycle = false
                PlaybackKeepAliveService.start(this)
            } else {
                requestedAutoplay = false
                pausedForLifecycle = true
                player?.pause()
                PlaybackKeepAliveService.stop(this)
            }
        }
        saveProgress()
        library.flush()
        super.onPause()
    }

    // 应用离开前台时暂停播放及后台活动，防止页面不可见时继续消耗资源。
    override fun onStop() {
        if (pipRequested || pipActive || (Build.VERSION.SDK_INT >= 24 && isInPictureInPictureMode)) {
            // 小窗还在屏幕上时 Activity 可能收到 onStop，不能在这里释放解码器。
            if (screen == "player") {
                startPosition = currentPosition()
                saveProgress()
            }
            library.flush()
            super.onStop()
            return
        }
        if (screen == "player" && player != null && player?.playWhenReady == true && !pausedForLifecycle && !sleepStopped) {
            // 后台播放由前台服务保活：不释放解码器、不切换页面，回到前台可无缝继续。
            startPosition = currentPosition()
            saveProgress()
            library.flush()
            super.onStop()
            return
        }
        deviceConsole.onBackground()
        phoneConsole.stop()
        homeFeed?.close()
        homeFeed = null
        restoreStoppedPage = true
        generation++
        cancelWork()
        tvTools.close()
        if (screen == "player") {
            startPosition = currentPosition()
            saveProgress()
            releasePlayer()
        }
        artwork.cancelPage(clearMemory = true)
        library.flush()
        super.onStop()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) gradualPreloader?.pause()
        if (::artwork.isInitialized) artwork.trimMemory(level)
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) cancelPrefetch()
    }

    // 页面销毁时释放播放器、请求和工作线程，避免资源继续持有旧 Activity。
    override fun onDestroy() {
        if (Build.VERSION.SDK_INT >= 33) {
            (backInvokedCallback as? android.window.OnBackInvokedCallback)?.let {
                runCatching { onBackInvokedDispatcher.unregisterOnBackInvokedCallback(it) }
            }
        }
        backInvokedCallback = null
        main.removeCallbacks(syncChipTicker)
        deviceConsole.destroy()
        phoneConsole.stop()
        aiAgent?.close()
        aiAgent = null
        runCatching { ttsEngine?.shutdown() }
        ttsEngine = null
        gradualPreloader?.close()
        generation++
        cancelWork()
        if (networkRegistered) connectivity.unregisterNetworkCallback(networkCallback)
        social.destroy()
        favoriteMonitor.destroy()
        tvTools.destroy()
        updater.destroy()
        saveProgress()
        cloudAccount.destroy()
        PlaybackControlBus.onPlay = null
        PlaybackControlBus.onPause = null
        PlaybackControlBus.onToggle = null
        PlaybackControlBus.onNext = null
        PlaybackControlBus.onPrevious = null
        PlaybackControlBus.onStop = null
        releasePlayer()
        library.close()
        artwork.close()
        releaseCatalogViews()
        mediaSession.release()
        main.removeCallbacksAndMessages(null)
        io.shutdownNow()
        rankWorker.shutdownNow()
        prefetchWorker.shutdownNow()
        networkCleanup.shutdown()
        Thread(
                {
                    repository.http.dispatcher.cancelAll()
                    repository.http.connectionPool.evictAll()
                    repository.http.dispatcher.executorService.shutdown()
                },
                "hongguotv-network-cleanup",
            )
            .start()
        super.onDestroy()
    }
}






