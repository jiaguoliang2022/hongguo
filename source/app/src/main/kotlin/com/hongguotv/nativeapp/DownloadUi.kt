// SPDX-License-Identifier: GPL-3.0-only
package com.hongguotv.nativeapp

import android.app.Activity
import android.app.AlertDialog
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.Space
import android.widget.TextView
import android.widget.Toast
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import com.hongguotv.core.ContentRepository
import com.hongguotv.core.Detail
import com.hongguotv.core.PlaybackDeviceSession
import com.hongguotv.core.RelatedWork
import com.hongguotv.core.Series
import kotlin.math.roundToInt

internal val downloadAccent: Int get() = TvStyle.accent
internal fun accentAlpha(alpha: Int): Int =
    Color.argb(alpha, Color.red(TvStyle.accent), Color.green(TvStyle.accent), Color.blue(TvStyle.accent))

internal fun Context.downloadDp(value: Int): Int = (value * resources.displayMetrics.density).roundToInt()

internal fun Context.downloadText(value: String, size: Float, color: Int = TvStyle.text): TextView =
    TvTextView(this).apply {
        text = value
        textSize = UiType.snap(size)
        setTextColor(color)
        includeFontPadding = false
        gravity = Gravity.CENTER_VERTICAL
    }

internal fun Context.downloadRound(color: Int, radius: Int, stroke: Int = Color.TRANSPARENT): GradientDrawable =
    GradientDrawable().apply {
        setColor(color)
        cornerRadius = downloadDp(radius).toFloat()
        if (stroke != Color.TRANSPARENT) setStroke(downloadDp(1), stroke)
    }

internal fun Context.downloadCircle(color: Int, stroke: Int = Color.TRANSPARENT): GradientDrawable =
    downloadRound(color, 100, stroke)

internal fun Activity.downloadRoot(): FrameLayout {
    TvStyle.load(this)
    WindowCompat.setDecorFitsSystemWindows(window, false)
    val root = FrameLayout(this).apply { background = TvVisual.backdrop(this@downloadRoot) }
    root.fitsSystemWindows = false
    ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
        val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
        view.setPadding(0, bars.top, 0, bars.bottom)
        insets
    }
    setContentView(root)
    return root
}

/** 系统深/浅色切换时，下载相关 Activity 也跟随重建，避免留下旧主题控件。 */
internal fun Activity.downloadThemeChanged(): Boolean {
    if (!TvStyle.followsSystem) return false
    val before = TvStyle.current.id
    TvStyle.load(this)
    return before != TvStyle.current.id
}

internal fun Activity.downloadHeader(title: String, onBack: () -> Unit): LinearLayout {
    val bar = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(downloadDp(14), downloadDp(8), downloadDp(14), downloadDp(8))
    }
    val back = downloadText("‹", 25f).apply {
        gravity = Gravity.CENTER
        background = TvStyle.glass(this@downloadHeader, radius = TvStyle.RADIUS_FULL)
        isClickable = true
        isFocusable = true
        contentDescription = "返回"
        setOnClickListener { onBack() }
    }
    bar.addView(back, LinearLayout.LayoutParams(downloadDp(44), downloadDp(44)))
    val label = downloadText(title, 22f).apply {
        typeface = TvType.strong
        setPadding(downloadDp(12), 0, 0, 0)
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }
    bar.addView(label, LinearLayout.LayoutParams(0, downloadDp(44), 1f))
    return bar
}

internal fun Context.downloadDivider(): View = View(this).apply { setBackgroundColor(TvStyle.outline) }

internal class DownloadSettingsActivity : Activity() {
    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(UiScale.wrap(newBase))
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        if (downloadThemeChanged()) recreate()
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        OfflineDownloads.init(applicationContext)
        val tvMode = intent.getBooleanExtra(DownloadManagerActivity.EXTRA_TV_MODE, DisplayModeSupport.isTv(this))
        requestedOrientation =
            if (tvMode) ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            else ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        val root = downloadRoot()
        val scroll = ScrollView(this).apply { isVerticalScrollBarEnabled = false }
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(downloadDp(16), 0, downloadDp(16), downloadDp(16))
        }
        scroll.addView(body, FrameLayout.LayoutParams(-1, -2))
        root.addView(
            scroll,
            if (tvMode) FrameLayout.LayoutParams(downloadDp(760), -1, Gravity.CENTER_HORIZONTAL)
            else FrameLayout.LayoutParams(-1, -1),
        )
        body.addView(downloadHeader("下载设置") { finish() })
        body.addView(
            downloadText("下载画质、同时下载数量和网络策略即时生效。", 13f, TvStyle.muted).apply {
                setPadding(downloadDp(4), downloadDp(4), downloadDp(4), downloadDp(14))
            }
        )
        card(body, "下载策略") {
            it.addView(settingLine("默认下载画质", OfflineDownloads.qualityLabel(OfflineDownloads.settingsQuality())) {
                choose("默认下载画质", listOf("自动 · 优先高清", "1080P", "720P", "480P")) { which ->
                    val quality = listOf(0, 1080, 720, 480)[which]
                    OfflineDownloads.setSettingsQuality(quality)
                    refreshSettings()
                }
            }, LinearLayout.LayoutParams(-1, -2))
            it.addView(settingLine("同时下载数量", "${OfflineDownloads.settingsConcurrency()} 集") {
                choose("同时下载数量", (1..8).map { "$it 集" }) { which ->
                    OfflineDownloads.setSettingsConcurrency(which + 1)
                    refreshSettings()
                }
            }, LinearLayout.LayoutParams(-1, -2))
        }
        body.addView(
            downloadText("下载会保存源站原始视频；指定画质不可用时自动使用可用版本。下载时保持应用运行即可，退到后台会继续。", 13f, TvStyle.muted)
                .apply { setPadding(downloadDp(4), downloadDp(14), downloadDp(4), downloadDp(8)) }
        )
        body.addView(downloadText("存储", 17f).apply {
            typeface = TvType.strong
            setPadding(downloadDp(4), downloadDp(16), 0, downloadDp(4))
        })
        body.addView(
            downloadText("已下载 ${OfflineDownloads.completedCount()} 集 · 约 ${OfflineDownloads.formatBytes(OfflineDownloads.totalBytes())}", 14f, TvStyle.muted)
                .apply { setPadding(downloadDp(4), 0, 0, downloadDp(4)) }
        )
        body.addView(
            downloadText("视频保存在 App 私有目录，不会出现在系统相册；卸载 App 会一起清除。已下载的集可在「下载合集 → 已下载」点「播放」离线观看。", 12.5f, TvStyle.muted)
                .apply { setPadding(downloadDp(4), 0, downloadDp(4), downloadDp(12)) }
        )
        val open = downloadText("打开下载合集 ›", 15f, downloadAccent).apply {
            gravity = Gravity.CENTER
            background = downloadRound(TvStyle.tint(22), 12, TvStyle.outline)
            isClickable = true
            isFocusable = true
            setOnClickListener {
                startActivity(
                    Intent(this@DownloadSettingsActivity, DownloadManagerActivity::class.java)
                        .putExtra(DownloadManagerActivity.EXTRA_TV_MODE, tvMode),
                )
            }
        }
        body.addView(open, LinearLayout.LayoutParams(-1, downloadDp(44)))
    }

    private fun refreshSettings() {
        recreate()
    }

    private fun choose(title: String, options: List<String>, onPick: (Int) -> Unit) {
        AlertDialog.Builder(this)
            .setTitle(title)
            .setItems(options.toTypedArray()) { _, which -> onPick(which) }
            .show()
    }

    private fun card(parent: LinearLayout, title: String, fill: (LinearLayout) -> Unit) {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(downloadDp(12), downloadDp(8), downloadDp(12), downloadDp(8))
            background = TvStyle.shape(this@DownloadSettingsActivity, TvStyle.surface, TvStyle.outline, 14)
        }
        card.addView(downloadText(title, 17f).apply {
            typeface = TvType.strong
            setPadding(downloadDp(6), downloadDp(8), 0, downloadDp(6))
        })
        fill(card)
        parent.addView(card, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = downloadDp(12) })
    }

    private fun settingLine(label: String, value: String, action: () -> Unit): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = downloadDp(48)
            isClickable = true
            isFocusable = true
            setPadding(downloadDp(6), 0, downloadDp(6), 0)
            background = TvVisual.row(this@DownloadSettingsActivity, false)
            setOnFocusChangeListener { _, focused -> background = TvVisual.row(this@DownloadSettingsActivity, focused) }
            setOnClickListener { action() }
        }
        row.addView(downloadText(label, 15f), LinearLayout.LayoutParams(0, -2, 1f))
        row.addView(downloadText("$value ›", 14f, TvStyle.muted))
        return row
    }
}

internal class DownloadPickerActivity : Activity() {
    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(UiScale.wrap(newBase))
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        if (downloadThemeChanged()) recreate()
    }

    private val repository = ContentRepository(playbackSession = PlaybackDeviceSession.shared)
    private val main = Handler(Looper.getMainLooper())
    private lateinit var root: FrameLayout
    private lateinit var body: LinearLayout
    private lateinit var grid: LinearLayout
    private lateinit var episodeHeading: TextView
    private lateinit var bottom: TextView
    private lateinit var titleView: TextView
    private lateinit var qualityView: TextView
    private lateinit var seasonView: TextView
    private lateinit var selectAllChip: TextView
    private var series: Series? = null
    private var detail: Detail? = null
    private var seasons: List<RelatedWork> = emptyList()
    private var selected = mutableSetOf<Int>()
    private var quality = 0
    private var loading = false
    private var snackbar: LinearLayout? = null

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        OfflineDownloads.init(applicationContext)
        val tvMode = intent.getBooleanExtra(EXTRA_TV_MODE, DisplayModeSupport.isTv(this))
        requestedOrientation =
            if (tvMode) ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            else ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        quality = OfflineDownloads.settingsQuality()
        root = downloadRoot()
        body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        val scroll = ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            setPadding(0, 0, 0, downloadDp(86))
            clipToPadding = false
        }
        scroll.addView(body, FrameLayout.LayoutParams(-1, -2))
        root.addView(scroll, FrameLayout.LayoutParams(-1, -1))

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(downloadDp(14), downloadDp(8), downloadDp(14), downloadDp(8))
        }
        val back = downloadText("‹", 25f).apply {
            gravity = Gravity.CENTER
            background = downloadCircle(TvStyle.tint(24), TvStyle.outline)
            isClickable = true
            isFocusable = true
            contentDescription = "返回"
            setOnClickListener { finish() }
        }
        header.addView(back, LinearLayout.LayoutParams(downloadDp(44), downloadDp(44)))
        header.addView(downloadText("下载选集", 22f).apply {
            typeface = TvType.strong
            setPadding(downloadDp(12), 0, 0, 0)
        }, LinearLayout.LayoutParams(0, downloadDp(44), 1f))
        selectAllChip = actionChip("全选") {
            val count = detail?.episodes?.size ?: 0
            selectAll(selected.size != count)
        }
        header.addView(selectAllChip)
        header.addView(actionChip("清空") { selectAll(false) })
        body.addView(header)

        titleView = downloadText("", 24f).apply {
            typeface = TvType.strong
            setPadding(downloadDp(18), downloadDp(6), downloadDp(18), downloadDp(2))
        }
        body.addView(titleView)
        seasonView = downloadText("", 13f, TvStyle.muted).apply {
            minHeight = downloadDp(44)
            gravity = Gravity.CENTER_VERTICAL
            setPadding(downloadDp(18), 0, downloadDp(18), downloadDp(8))
            isClickable = true
            isFocusable = true
            setOnClickListener { showSeasons() }
        }
        body.addView(seasonView)

        val qualityRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(downloadDp(18), downloadDp(9), downloadDp(18), downloadDp(9))
            background = TvStyle.shape(this@DownloadPickerActivity, TvStyle.tint(20), TvStyle.outline, 12)
            minimumHeight = downloadDp(44)
            isClickable = true
            isFocusable = true
            setOnClickListener { showQuality() }
            setOnFocusChangeListener { _, focused -> background = TvStyle.shape(this@DownloadPickerActivity, if (focused) TvStyle.raised else TvStyle.tint(20), TvStyle.outline, 12) }
        }
        qualityRow.addView(downloadText("画质", 14f), LinearLayout.LayoutParams(0, -2, 1f))
        qualityView = downloadText("", 14f, downloadAccent).apply { text = OfflineDownloads.qualityLabel(quality) + "  ▾" }
        qualityRow.addView(qualityView)
        body.addView(qualityRow, LinearLayout.LayoutParams(-1, -2).apply {
            leftMargin = downloadDp(16)
            rightMargin = downloadDp(16)
            topMargin = downloadDp(4)
        })
        body.addView(downloadText("保存源站原始视频；指定画质不可用时使用可用版本。下载时请保持应用运行。", 12.5f, TvStyle.muted)
            .apply { setPadding(downloadDp(18), downloadDp(10), downloadDp(18), downloadDp(10)) })
        episodeHeading = downloadText("", 16f).apply {
            typeface = TvType.strong
            setPadding(downloadDp(18), downloadDp(2), downloadDp(18), downloadDp(6))
        }
        body.addView(episodeHeading)
        grid = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(downloadDp(16), 0, downloadDp(16), downloadDp(10))
        }
        body.addView(grid)

        bottom = downloadText("", 16f).apply {
            gravity = Gravity.CENTER
            typeface = TvType.strong
            setTextColor(Color.WHITE)
            background = downloadRound(downloadAccent, 28)
            isClickable = true
            isFocusable = true
            minimumHeight = downloadDp(48)
            setOnClickListener { enqueueSelected() }
        }
        root.addView(bottom, FrameLayout.LayoutParams(-1, downloadDp(48), Gravity.BOTTOM).apply {
            leftMargin = downloadDp(16)
            rightMargin = downloadDp(16)
            bottomMargin = downloadDp(16)
        })
        val seriesId = intent.getStringExtra(EXTRA_SERIES_ID).orEmpty()
        val incomingTitle = intent.getStringExtra(EXTRA_SERIES_TITLE).orEmpty()
        if (seriesId.isNotBlank()) loadSeries(Series(seriesId, incomingTitle)) else finish()
    }

    private fun actionChip(label: String, action: () -> Unit): TextView =
        downloadText(label, 14f, downloadAccent).apply {
            gravity = Gravity.CENTER
            minHeight = downloadDp(44)
            setPadding(downloadDp(10), downloadDp(8), downloadDp(10), downloadDp(8))
            isClickable = true
            isFocusable = true
            setOnClickListener { action() }
        }

    private fun loadSeries(input: Series) {
        loading = true
        series = input
        titleView.text = input.title.ifBlank { "下载选集" }
        seasonView.text = "正在读取季信息…"
        episodeHeading.text = "正在加载剧集…"
        grid.removeAllViews()
        bottom.text = "加载中…"
        bottom.isEnabled = false
        body.invalidate()
        Thread({
            val result = runCatching { repository.detail(input.id) }
            val related = runCatching { repository.related(input.id) }.getOrDefault(emptyList())
            main.post {
                if (isDestroyed) return@post
                val data = result.getOrNull()
                if (data == null) {
                    loading = false
                    titleView.text = input.title
                    seasonView.text = "剧集读取失败，点此重试"
                    seasonView.setOnClickListener { loadSeries(input) }
                    episodeHeading.text = "暂无剧集"
                    bottom.text = "重试"
                    bottom.isEnabled = true
                    bottom.setOnClickListener { loadSeries(input) }
                    return@post
                }
                series = data.series
                detail = data
                seasons = related
                selected = data.episodes.indices.toMutableSet()
                loading = false
                titleView.text = data.series.title.ifBlank { input.title }
                renderSeasonHint()
                renderEpisodes()
            }
        }, "offline-picker-load").start()
    }

    private fun renderSeasonHint() {
        val data = detail ?: return
        val others = seasons.filter { !it.upcoming && it.series.id != data.series.id }
        seasonView.text = if (others.isEmpty()) "本季 · 共 ${data.episodes.size} 集"
        else "全 ${others.size + 1} 季 · 点此切换季或下载全部季 ›"
        seasonView.setTextColor(if (others.isEmpty()) TvStyle.muted else downloadAccent)
        seasonView.setOnClickListener { showSeasons() }
    }

    private fun renderEpisodes() {
        val data = detail ?: return
        episodeHeading.text = "选集 · 共 ${data.episodes.size} 集"
        grid.removeAllViews()
        val columns = if (resources.configuration.screenWidthDp >= 600) 8 else 6
        val gap = downloadDp(8)
        var row: LinearLayout? = null
        data.episodes.forEachIndexed { index, _ ->
            if (index % columns == 0) {
                row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    setPadding(0, 0, 0, gap)
                }
                grid.addView(row, LinearLayout.LayoutParams(-1, -2))
            }
            val cell = FrameLayout(this).apply {
                isClickable = true
                isFocusable = true
                minimumHeight = downloadDp(44)
            }
            val number = downloadText("${index + 1}", 15f, TvStyle.text).apply {
                gravity = Gravity.CENTER
                typeface = TvType.strong
            }
            cell.addView(number, FrameLayout.LayoutParams(-1, -1))
            val check = downloadText("✓", 11f, Color.rgb(70, 200, 130)).apply {
                gravity = Gravity.TOP or Gravity.END
                typeface = TvType.strong
                setPadding(0, downloadDp(2), downloadDp(5), 0)
                visibility = View.GONE
            }
            cell.addView(check, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.END))
            cell.setOnClickListener {
                if (!selected.add(index)) selected.remove(index)
                paintCell(cell, number, check, selected.contains(index), false)
                updateBottom()
            }
            cell.setOnFocusChangeListener { _, focused ->
                paintCell(cell, number, check, selected.contains(index), focused)
            }
            paintCell(cell, number, check, selected.contains(index), false)
            row?.addView(cell, LinearLayout.LayoutParams(0, downloadDp(44), 1f).apply {
                if (index % columns != columns - 1) rightMargin = gap
            })
        }
        updateBottom()
    }

    private fun paintCell(cell: FrameLayout, number: TextView, check: TextView, on: Boolean, focused: Boolean) {
        cell.background = when {
            on && focused -> downloadRound(accentAlpha(46), 9, TvStyle.text)
            on -> downloadRound(accentAlpha(38), 9, downloadAccent)
            focused -> downloadRound(TvStyle.raised, 9, TvStyle.text)
            else -> downloadRound(TvStyle.tint(18), 9, TvStyle.outline)
        }
        number.setTextColor(if (on) Color.WHITE else TvStyle.text)
        check.visibility = if (on) View.VISIBLE else View.GONE
        cell.contentDescription = if (on) "${number.text} 已选择" else "${number.text} 未选择"
    }

    private fun updateBottom() {
        val count = detail?.episodes?.size ?: 0
        if (::selectAllChip.isInitialized) selectAllChip.text = if (count > 0 && selected.size == count) "全不选" else "全选"
        bottom.text = if (selected.isEmpty()) "请选择要下载的集数" else "↓ 加入下载 · ${selected.size} 集"
        bottom.isEnabled = selected.isNotEmpty() && !loading
        bottom.alpha = if (bottom.isEnabled) 1f else .45f
    }

    private fun selectAll(on: Boolean) {
        val data = detail ?: return
        selected = if (on) data.episodes.indices.toMutableSet() else mutableSetOf()
        renderEpisodes()
    }

    private fun invert() {
        val data = detail ?: return
        selected = data.episodes.indices.filterNot { selected.contains(it) }.toMutableSet()
        renderEpisodes()
    }

    private fun showQuality() {
        AlertDialog.Builder(this).setTitle("下载画质")
            .setItems(arrayOf("自动 · 优先高清", "1080P", "720P", "480P")) { _, which ->
                quality = listOf(0, 1080, 720, 480)[which]
                OfflineDownloads.setSettingsQuality(quality)
                qualityView.text = OfflineDownloads.qualityLabel(quality) + "  ▾"
            }.show()
    }

    private fun showSeasons() {
        val data = detail ?: return
        val others = seasons.filter { !it.upcoming && it.series.id != data.series.id }
        if (others.isEmpty()) return
        val list = mutableListOf("全部 ${others.size + 1} 季（下载每一季）")
        list += others.map { it.label }
        AlertDialog.Builder(this).setTitle("选择要下载的季")
            .setItems(list.toTypedArray()) { _, which ->
                if (which == 0) downloadAllSeasons(others)
                else loadSeries(others[which - 1].series)
            }.show()
    }

    private fun downloadAllSeasons(others: List<RelatedWork>) {
        val current = series ?: return
        val all = listOf(current) + others.map { it.series }
        bottom.text = "正在加入全部季…"
        bottom.isEnabled = false
        Toast.makeText(this, "正在读取 ${all.size} 季剧集…", Toast.LENGTH_SHORT).show()
        Thread({
            var total = 0
            all.forEach { one ->
                runCatching { repository.detail(one.id) }.getOrNull()?.let { data ->
                    total += OfflineDownloads.enqueue(data.series, data.episodes, data.episodes.size, quality, one.title)
                }
            }
            main.post {
                if (isDestroyed) return@post
                Toast.makeText(this, "已加入 $total 集到下载队列", Toast.LENGTH_SHORT).show()
                finish()
            }
        }, "offline-picker-all").start()
    }

    private fun enqueueSelected() {
        val data = detail ?: return
        if (selected.isEmpty()) return
        val chosen = data.episodes.indices.filter { selected.contains(it) }.toList()
        val added = OfflineDownloads.enqueue(data.series, data.episodes, data.episodes.size, quality, data.series.title, chosen)
        if (added > 0) {
            showSnackbar("已加入 $added 集到下载列表")
        } else {
            Toast.makeText(this, "这些剧集已在下载列表中，可直接去播放或继续下载", Toast.LENGTH_SHORT).show()
        }
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 1201)
        }
    }

    private fun showSnackbar(message: String) {
        snackbar?.let { root.removeView(it) }
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(downloadDp(14), 0, downloadDp(6), 0)
            background = downloadRound(Color.argb(236, 24, 24, 26), 22, TvStyle.outline)
        }
        bar.addView(downloadText(message, 13.5f, Color.WHITE), LinearLayout.LayoutParams(0, downloadDp(44), 1f))
        val open = downloadText("查看 ›", 14f, downloadAccent).apply {
            gravity = Gravity.CENTER
            isClickable = true
            isFocusable = true
            setPadding(downloadDp(12), 0, downloadDp(12), 0)
            setOnClickListener {
                startActivity(
                    Intent(this@DownloadPickerActivity, DownloadManagerActivity::class.java)
                        .putExtra(DownloadManagerActivity.EXTRA_TV_MODE, DisplayModeSupport.isTv(this@DownloadPickerActivity)),
                )
                finish()
            }
        }
        bar.addView(open, LinearLayout.LayoutParams(-2, downloadDp(44)))
        root.addView(bar, FrameLayout.LayoutParams(-1, downloadDp(48), Gravity.BOTTOM).apply {
            leftMargin = downloadDp(16)
            rightMargin = downloadDp(16)
            bottomMargin = downloadDp(84)
        })
        snackbar = bar
        main.postDelayed({
            if (snackbar === bar) {
                root.removeView(bar)
                snackbar = null
            }
        }, 5000)
    }

    companion object {
        const val EXTRA_TV_MODE = "download_tv_mode"
        const val EXTRA_SERIES_ID = "download_series_id"
        const val EXTRA_SERIES_TITLE = "download_series_title"
    }
}

internal class DownloadManagerActivity : Activity() {
    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(UiScale.wrap(newBase))
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        if (downloadThemeChanged()) recreate()
    }

    companion object {
        const val EXTRA_TV_MODE = "download_tv_mode"
    }

    private val main = Handler(Looper.getMainLooper())
    private lateinit var list: LinearLayout
    private lateinit var summaryTitle: TextView
    private lateinit var summaryMeta: TextView
    private lateinit var summaryHint: TextView
    private lateinit var summaryProgress: ProgressBar
    private lateinit var empty: TextView
    private lateinit var search: EditText
    private lateinit var shelf: LinearLayout
    private lateinit var shelfScroll: HorizontalScrollView
    private lateinit var artwork: ArtworkLoader
    private lateinit var batchBar: LinearLayout
    private lateinit var batchCount: TextView
    private lateinit var batchAll: TextView
    private lateinit var batchToggle: TextView
    private lateinit var bulkPause: TextView
    private var selectMode = false
    private val selectedTasks = mutableSetOf<String>()
    private var filter = 0
    private var query = ""
    private var tvMode = false
    private var expanded = mutableSetOf<String>()
    private val tabs = mutableListOf<TextView>()
    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            render()
        }
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        OfflineDownloads.init(applicationContext)
        artwork = ArtworkLoader(this)
        tvMode = intent.getBooleanExtra(EXTRA_TV_MODE, DisplayModeSupport.isTv(this))
        requestedOrientation =
            if (tvMode) ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            else ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        val root = downloadRoot()
        val sidebar: LinearLayout?
        val column: LinearLayout
        if (tvMode) {
            val stage = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(downloadDp(18), downloadDp(12), downloadDp(18), downloadDp(12))
            }
            val side = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            val sideScroll = ScrollView(this).apply {
                isVerticalScrollBarEnabled = false
                addView(side, FrameLayout.LayoutParams(-1, -2))
            }
            val mainPane = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            val sideWidth = downloadDp((330 * UiScale.value(this)).roundToInt())
            stage.addView(sideScroll, LinearLayout.LayoutParams(sideWidth, -1).apply { rightMargin = downloadDp(18) })
            stage.addView(mainPane, LinearLayout.LayoutParams(0, -1, 1f))
            root.addView(stage, FrameLayout.LayoutParams(-1, -1))
            sidebar = side
            column = mainPane
        } else {
            column = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            root.addView(column, FrameLayout.LayoutParams(-1, -1))
            sidebar = null
        }
        val header = downloadHeader("下载合集") { finish() }
        if (sidebar == null) {
            batchToggle = headerAction(if (selectMode) "完成" else "批量管理") {
                selectMode = !selectMode
                selectedTasks.clear()
                render()
                if (tvMode) main.post { if (selectMode) batchAll.requestFocus() else batchToggle.requestFocus() }
            }
            header.addView(batchToggle)
            bulkPause = headerAction(if (OfflineDownloads.hasActive()) "全部暂停" else "全部继续") {
                if (OfflineDownloads.hasActive()) OfflineDownloads.pauseAll() else OfflineDownloads.resumeAll()
                render()
            }
            header.addView(bulkPause)
            header.addView(headerAction("设置") {
                startActivity(Intent(this, DownloadSettingsActivity::class.java).putExtra(EXTRA_TV_MODE, tvMode))
            })
            column.addView(header)
        } else {
            sidebar.addView(header)
            batchToggle = headerAction(if (selectMode) "完成" else "批量管理") {
                selectMode = !selectMode
                selectedTasks.clear()
                render()
                if (tvMode) main.post { if (selectMode) batchAll.requestFocus() else batchToggle.requestFocus() }
            }
            bulkPause = headerAction(if (OfflineDownloads.hasActive()) "全部暂停" else "全部继续") {
                if (OfflineDownloads.hasActive()) OfflineDownloads.pauseAll() else OfflineDownloads.resumeAll()
                render()
            }
            sidebar.addView(batchToggle, LinearLayout.LayoutParams(-1, downloadDp(44)).apply { topMargin = downloadDp(8) })
            sidebar.addView(bulkPause, LinearLayout.LayoutParams(-1, downloadDp(44)).apply { topMargin = downloadDp(6) })
            sidebar.addView(headerAction("下载设置") {
                startActivity(Intent(this, DownloadSettingsActivity::class.java).putExtra(EXTRA_TV_MODE, tvMode))
            }, LinearLayout.LayoutParams(-1, downloadDp(44)).apply { topMargin = downloadDp(6) })
        }

        val tabBar = LinearLayout(this).apply {
            orientation = if (tvMode) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
            setPadding(
                if (tvMode) 0 else downloadDp(14),
                if (tvMode) downloadDp(12) else 0,
                if (tvMode) 0 else downloadDp(14),
                downloadDp(8),
            )
        }
        listOf("全部", "进行中", "已下载").forEachIndexed { index, label ->
            val tab = downloadText(label, 14f).apply {
                gravity = Gravity.CENTER
                minHeight = downloadDp(44)
                setPadding(downloadDp(12), 0, downloadDp(12), 0)
                isClickable = true
                isFocusable = true
                setOnClickListener { filter = index; renderTabs(); render() }
            }
            tabs += tab
            if (tvMode) {
                tabBar.addView(tab, LinearLayout.LayoutParams(-1, downloadDp(44)).apply { bottomMargin = downloadDp(6) })
            } else {
                tabBar.addView(tab, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = downloadDp(8) })
            }
        }
        if (sidebar != null) sidebar.addView(tabBar) else column.addView(tabBar)
        renderTabs()

        if (tvMode) {
            sidebar?.addView(
                downloadText("遥控器：上下选择分类、剧集或单集，按确定进入；返回键回到上一层。", 12.5f, TvStyle.muted).apply {
                    setPadding(downloadDp(2), downloadDp(6), downloadDp(2), downloadDp(8))
                },
            )
        } else {
            search = EditText(this).apply {
                hint = "搜索已下载的剧名、集数"
                setSingleLine(true)
                textSize = UiType.BODY
                setTextColor(TvStyle.text)
                setHintTextColor(TvStyle.muted)
                setPadding(downloadDp(14), 0, downloadDp(14), 0)
                background = downloadRound(TvStyle.tint(18), 24, TvStyle.outline)
            }
            column.addView(search, LinearLayout.LayoutParams(-1, downloadDp(44)).apply {
                leftMargin = downloadDp(14)
                rightMargin = downloadDp(14)
                bottomMargin = downloadDp(8)
            })
            search.addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                    query = s?.toString()?.trim().orEmpty()
                    render()
                }
                override fun afterTextChanged(s: Editable?) = Unit
            })
        }

        val scroll = ScrollView(this).apply { isVerticalScrollBarEnabled = false }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(
                if (tvMode) 0 else downloadDp(14),
                0,
                if (tvMode) 0 else downloadDp(14),
                downloadDp(18),
            )
        }
        scroll.addView(content, FrameLayout.LayoutParams(-1, -2))
        column.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        batchBar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(downloadDp(14), downloadDp(8), downloadDp(14), downloadDp(10))
            background = TvStyle.glass(this@DownloadManagerActivity, strong = true, radius = 16)
            visibility = View.GONE
        }
        val batchTop = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        batchCount = downloadText("未选择任务", 13.5f, TvStyle.muted).apply {
            setPadding(0, 0, downloadDp(8), 0)
            gravity = Gravity.CENTER_VERTICAL
        }
        batchTop.addView(batchCount, LinearLayout.LayoutParams(0, -2, 1f))
        batchAll = downloadText("全选", 13.5f, downloadAccent).apply {
            isClickable = true
            isFocusable = true
            minHeight = downloadDp(44)
            gravity = Gravity.CENTER
            setPadding(downloadDp(10), 0, downloadDp(10), 0)
            setOnClickListener {
                val ids = visibleGroups().flatMap { it.tasks }.map { it.id }.toSet()
                if (selectedTasks.containsAll(ids) && ids.isNotEmpty()) selectedTasks.clear() else selectedTasks.addAll(ids)
                render()
            }
        }
        batchTop.addView(batchAll)
        batchBar.addView(batchTop, LinearLayout.LayoutParams(-1, -2))
        val batchActions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        batchBar.addView(batchActions, LinearLayout.LayoutParams(-1, downloadDp(44)))
        batchAction(batchActions, "暂停", TvStyle.text) {
            selectedTasks.mapNotNull { OfflineDownloads.task(it) }
                .filter { it.state == OfflineDownloads.STATE_DOWNLOADING || it.state == OfflineDownloads.STATE_QUEUED }
                .forEach { OfflineDownloads.pause(it.id) }
            render()
        }
        batchAction(batchActions, "继续", TvStyle.text) {
            selectedTasks.mapNotNull { OfflineDownloads.task(it) }
                .filter { it.state == OfflineDownloads.STATE_PAUSED || it.state == OfflineDownloads.STATE_FAILED }
                .forEach { OfflineDownloads.resume(it.id) }
            render()
        }
        batchAction(batchActions, "删除", Color.rgb(255, 110, 100)) { confirmBatchDelete() }
        if (sidebar != null) {
            sidebar.addView(batchBar, LinearLayout.LayoutParams(-1, -2).apply { topMargin = downloadDp(8) })
        } else {
            column.addView(batchBar, LinearLayout.LayoutParams(-1, -2))
        }
        val summary = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(downloadDp(14), downloadDp(14), downloadDp(14), downloadDp(12))
            background = TvStyle.shape(this@DownloadManagerActivity, TvStyle.surface, TvStyle.outline, 14)
        }
        summaryTitle = downloadText("", 18f).apply { typeface = TvType.strong }
        summary.addView(summaryTitle)
        summaryMeta = downloadText("", 13f, TvStyle.muted).apply { setPadding(0, downloadDp(4), 0, downloadDp(4)) }
        summary.addView(summaryMeta)
        summaryHint = downloadText("", 12.5f, downloadAccent).apply { setPadding(0, 0, 0, downloadDp(8)) }
        summary.addView(summaryHint)
        summaryProgress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progressTintList = android.content.res.ColorStateList.valueOf(downloadAccent)
        }
        summary.addView(summaryProgress, LinearLayout.LayoutParams(-1, downloadDp(6)))
        content.addView(summary, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = downloadDp(8) })
        shelfScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            visibility = View.GONE
        }
        shelf = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(downloadDp(2), 0, downloadDp(2), downloadDp(6))
        }
        shelfScroll.addView(shelf, FrameLayout.LayoutParams(-2, -2))
        content.addView(shelfScroll, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = downloadDp(8) })
        empty = downloadText("还没有下载任务\n在详情页或播放页底部「下载」选择要缓存的集数", 15f, TvStyle.muted).apply {
            gravity = Gravity.CENTER
            setPadding(0, downloadDp(70), 0, downloadDp(70))
            visibility = View.GONE
        }
        content.addView(empty)
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        content.addView(list)
        val changedFilter = IntentFilter(OfflineDownloads.ACTION_CHANGED)
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(receiver, changedFilter, Context.RECEIVER_NOT_EXPORTED)
        else @Suppress("DEPRECATION") registerReceiver(receiver, changedFilter)
        main.postDelayed(object : Runnable {
            override fun run() {
                if (isFinishing || isDestroyed) return
                if (OfflineDownloads.hasActive()) render()
                main.postDelayed(this, 1000)
            }
        }, 1000)
        render()
        if (tvMode) main.post { tabs.getOrNull(filter)?.requestFocus() }
    }

    override fun onResume() {
        super.onResume()
        render()
    }

    override fun onDestroy() {
        try { unregisterReceiver(receiver) } catch (_: Exception) {}
        if (::artwork.isInitialized) artwork.close()
        super.onDestroy()
    }

    private fun circleAction(glyph: String, action: () -> Unit): TextView =
        downloadText(glyph, 17f).apply {
            gravity = Gravity.CENTER
            background = downloadCircle(TvStyle.tint(22), TvStyle.outline)
            isClickable = true
            isFocusable = true
            setOnClickListener { action() }
            setPadding(downloadDp(8), 0, downloadDp(8), 0)
        }

    private fun headerAction(label: String, action: () -> Unit): TextView =
        downloadText(label, 13f, TvStyle.text).apply {
            gravity = Gravity.CENTER
            minHeight = downloadDp(44)
            setPadding(downloadDp(9), 0, downloadDp(9), 0)
            background = downloadRound(TvStyle.tint(18), 14, TvStyle.outline)
            isClickable = true
            isFocusable = true
            setOnClickListener { action() }
        }

    private fun renderTabs() {
        tabs.forEachIndexed { index, tab ->
            tab.background = if (filter == index) downloadRound(downloadAccent, 20) else downloadRound(TvStyle.tint(16), 20, TvStyle.outline)
            tab.setTextColor(if (filter == index) Color.WHITE else TvStyle.text)
        }
    }

    private fun visibleGroups(): List<OfflineDownloads.Group> {
        val needle = query.trim()
        val groups = OfflineDownloads.groups().map { group ->
            if (needle.isBlank() || group.title.contains(needle, ignoreCase = true)) group
            else group.copy(tasks = group.tasks.filter {
                it.title.contains(needle, ignoreCase = true) || it.label.contains(needle, ignoreCase = true)
            })
        }
        return when (filter) {
            1 -> groups.map { it.copy(tasks = it.tasks.filter { task -> task.state != OfflineDownloads.STATE_COMPLETED }) }
                .filter { it.tasks.isNotEmpty() }
            2 -> groups.map { it.copy(tasks = it.tasks.filter { task -> task.state == OfflineDownloads.STATE_COMPLETED }) }
                .filter { it.tasks.isNotEmpty() }
            else -> groups.filter { it.tasks.isNotEmpty() }
        }
    }

    private fun render() {
        if (isDestroyed) return
        val groups = visibleGroups()
        val all = OfflineDownloads.groups()
        val total = all.sumOf { it.tasks.size }
        val done = all.sumOf { it.completed }
        val bytes = all.sumOf { it.bytes }
        batchToggle.text = if (selectMode) "完成" else "批量管理"
        bulkPause.text = if (OfflineDownloads.hasActive()) "全部暂停" else "全部继续"
        summaryTitle.text = "${all.size} 部剧集 · 已下载 $done / $total 集"
        summaryMeta.text = "${OfflineDownloads.formatBytes(bytes)} · 保存在 App 私有目录 · ${if (OfflineDownloads.hasActive()) "下载进行中" else "队列空闲"}"
        summaryHint.text = if (done > 0) {
            "已下载 $done 集，点海报或「播放」即可离线观看；下载中的集需完成后才能播放"
        } else {
            "下载完成后才能在「已下载」里离线播放"
        }
        summaryProgress.progress = if (total > 0) (done * 100 / total) else 0
        val shelfGroups = groups.filter { it.completed > 0 }
        shelf.removeAllViews()
        shelfScroll.visibility = if (selectMode || filter == 1 || shelfGroups.isEmpty()) View.GONE else View.VISIBLE
        shelfGroups.forEach { group ->
            shelf.addView(posterTile(group), LinearLayout.LayoutParams(downloadDp(116), -2).apply {
                rightMargin = downloadDp(10)
            })
        }
        batchBar.visibility = if (selectMode) View.VISIBLE else View.GONE
        val visibleIds = groups.flatMap { it.tasks }.map { it.id }.toSet()
        batchCount.text = if (selectedTasks.isEmpty()) "未选择任务" else "已选 ${selectedTasks.size} 集"
        batchAll.text = if (visibleIds.isNotEmpty() && selectedTasks.containsAll(visibleIds)) "全不选" else "全选"
        empty.text = if (query.isNotBlank()) "没有匹配「$query」的下载任务" else "还没有下载任务\n在详情页或播放页底部「下载」选择要缓存的集数"
        empty.visibility = if (groups.isEmpty()) View.VISIBLE else View.GONE
        list.removeAllViews()
        groups.forEach { group -> list.addView(groupCard(group), LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = downloadDp(10) }) }
    }

    private fun batchAction(parent: LinearLayout, label: String, color: Int, action: () -> Unit) {
        val button = downloadText(label, 13.5f, color).apply {
            gravity = Gravity.CENTER
            typeface = TvType.strong
            background = downloadRound(TvStyle.tint(24), 18, TvStyle.outline)
            isClickable = true
            isFocusable = true
            setOnClickListener { action() }
        }
        parent.addView(button, LinearLayout.LayoutParams(0, downloadDp(44), 1f).apply {
            leftMargin = downloadDp(3)
            rightMargin = downloadDp(3)
        })
    }

    private fun confirmBatchDelete() {
        if (selectedTasks.isEmpty()) {
            Toast.makeText(this, "先选择要删除的任务", Toast.LENGTH_SHORT).show()
            return
        }
        val count = selectedTasks.size
        AlertDialog.Builder(this)
            .setTitle("删除 $count 个下载任务")
            .setMessage("会同时删除已下载的视频文件，删除后无法恢复。正在下载的任务也会停止并清理临时文件。")
            .setNegativeButton("取消", null)
            .setPositiveButton("删除") { _, _ ->
                val ids = selectedTasks.toList()
                selectedTasks.clear()
                selectMode = false
                ids.forEach { OfflineDownloads.remove(it) }
                Toast.makeText(this, "已删除 $count 个任务", Toast.LENGTH_SHORT).show()
                render()
            }
            .show()
    }

    private fun toggleSelection(id: String) {
        if (!selectedTasks.add(id)) selectedTasks.remove(id)
        render()
    }

    private fun posterTile(group: OfflineDownloads.Group): LinearLayout {
        val tile = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val frame = FrameLayout(this).apply {
            background = downloadRound(TvStyle.tint(22), 11, TvStyle.outline)
            isClickable = true
            isFocusable = true
        }
        val image = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            setBackgroundColor(TvStyle.tint(30))
        }
        frame.addView(image, FrameLayout.LayoutParams(-1, -1))
        if (group.cover.isNotBlank()) {
            artwork.load(image, group.cover, ArtworkLoader.PRIORITY_VISIBLE, downloadDp(116), downloadDp(150))
        }
        val count = downloadText("${group.completed}/${group.tasks.size} 集", 10.5f, Color.WHITE).apply {
            gravity = Gravity.CENTER
            background = downloadRound(Color.argb(210, 24, 24, 26), 10)
            setPadding(downloadDp(7), downloadDp(2), downloadDp(7), downloadDp(2))
        }
        frame.addView(count, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.START).apply {
            leftMargin = downloadDp(7)
            bottomMargin = downloadDp(7)
        })
        if (group.completed == group.tasks.size) {
            val done = downloadText("✓", 12f, Color.WHITE).apply {
                gravity = Gravity.CENTER
                typeface = TvType.strong
                background = downloadRound(Color.rgb(52, 199, 123), 18)
            }
            frame.addView(done, FrameLayout.LayoutParams(downloadDp(24), downloadDp(24), Gravity.TOP or Gravity.END).apply {
                topMargin = downloadDp(6)
                rightMargin = downloadDp(6)
            })
        }
        frame.setOnClickListener { playGroup(group) }
        tile.addView(frame, LinearLayout.LayoutParams(downloadDp(116), downloadDp(150)))
        tile.addView(downloadText(group.title, 12f).apply {
            setPadding(0, downloadDp(5), downloadDp(2), 0)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        }, LinearLayout.LayoutParams(downloadDp(116), -2))
        return tile
    }

    private fun playGroup(group: OfflineDownloads.Group) {
        group.tasks.filter { it.state == OfflineDownloads.STATE_COMPLETED }
            .maxByOrNull { it.episodeNumber }
            ?.let(::play)
    }

    private fun groupCard(group: OfflineDownloads.Group): LinearLayout {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(downloadDp(12), downloadDp(12), downloadDp(12), downloadDp(10))
            background = TvStyle.shape(this@DownloadManagerActivity, TvStyle.surface, TvStyle.outline, 16)
        }
        val head = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            isFocusable = true
            setOnClickListener {
                if (expanded.contains(group.seriesId)) expanded.remove(group.seriesId)
                else expanded.add(group.seriesId)
                render()
            }
        }
        head.addView(downloadText("📁", 18f).apply {
            gravity = Gravity.CENTER
            setPadding(0, 0, downloadDp(8), 0)
            contentDescription = "剧集文件夹"
        }, LinearLayout.LayoutParams(-2, -2))
        head.addView(downloadText(group.title, 16f).apply {
            typeface = TvType.strong
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        }, LinearLayout.LayoutParams(0, -2, 1f))
        head.addView(downloadText("${group.completed}/${group.tasks.size} 集", 13f, TvStyle.muted))
        card.addView(head)
        card.addView(downloadText("${OfflineDownloads.formatBytes(group.bytes)} · 并发 ${OfflineDownloads.settingsConcurrency()}", 12.5f, TvStyle.muted)
            .apply { setPadding(0, downloadDp(4), 0, downloadDp(8)) })
        val progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            this.progress = if (group.tasks.isNotEmpty()) group.completed * 100 / group.tasks.size else 0
            progressTintList = android.content.res.ColorStateList.valueOf(downloadAccent)
        }
        card.addView(progress, LinearLayout.LayoutParams(-1, downloadDp(5)))
        if (group.completed > 0 && !selectMode) {
            card.addView(downloadText("▶ 播放已下载", 13.5f, Color.WHITE).apply {
                contentDescription = "播放已下载"
                gravity = Gravity.CENTER
                typeface = TvType.strong
                background = downloadRound(Color.rgb(46, 160, 96), 20)
                isClickable = true
                isFocusable = true
                setOnClickListener { playGroup(group) }
            }, LinearLayout.LayoutParams(-1, downloadDp(44)).apply { topMargin = downloadDp(8) })
        }
        val sorted = group.tasks.sortedWith(compareBy<OfflineDownloads.Task> {
            when (it.state) {
                OfflineDownloads.STATE_DOWNLOADING -> 0
                OfflineDownloads.STATE_QUEUED -> 1
                OfflineDownloads.STATE_FAILED -> 2
                OfflineDownloads.STATE_PAUSED -> 3
                else -> 4
            }
        }.thenBy { it.episodeNumber })
        val showAll = expanded.contains(group.seriesId)
        val visible = if (showAll) sorted else sorted.take(3)
        visible.forEach { task -> card.addView(taskRow(task), LinearLayout.LayoutParams(-1, -2).apply { topMargin = downloadDp(2) }) }
        if (sorted.size > 3) {
            card.addView(downloadText(if (showAll) "收起单集" else "展开全部 ${sorted.size} 集 ›", 13f, downloadAccent).apply {
                gravity = Gravity.CENTER
                setPadding(0, downloadDp(8), 0, downloadDp(4))
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    if (showAll) expanded.remove(group.seriesId) else expanded.add(group.seriesId)
                    render()
                }
            }, LinearLayout.LayoutParams(-1, downloadDp(44)))
        }
        if (tvMode) {
            val ops = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, downloadDp(6), 0, 0)
            }
            fun op(label: String, color: Int, run: () -> Unit) {
                val button = downloadText(label, 13f, color).apply {
                    gravity = Gravity.CENTER
                    background = downloadRound(TvStyle.tint(18), 16, TvStyle.outline)
                    isClickable = true
                    isFocusable = true
                    setOnClickListener { run() }
                }
                ops.addView(button, LinearLayout.LayoutParams(0, downloadDp(44), 1f).apply {
                    leftMargin = downloadDp(3)
                    rightMargin = downloadDp(3)
                })
            }
            op("暂停本剧", TvStyle.text) { group.tasks.forEach { OfflineDownloads.pause(it.id) }; render() }
            op("继续本剧", TvStyle.text) { group.tasks.forEach { OfflineDownloads.resume(it.id) }; render() }
            op("删除本剧", Color.rgb(255, 110, 100)) {
                AlertDialog.Builder(this@DownloadManagerActivity)
                    .setTitle("删除本剧全部下载")
                    .setMessage("会删除「${group.title}」的全部视频文件和下载记录，无法恢复。")
                    .setNegativeButton("取消", null)
                    .setPositiveButton("删除") { _, _ ->
                        OfflineDownloads.removeGroup(group.seriesId)
                        selectedTasks.removeAll(group.tasks.map { it.id }.toSet())
                        render()
                    }.show()
            }
            card.addView(ops, LinearLayout.LayoutParams(-1, -2))
        } else {
            card.addView(downloadText("管理本剧", 12.5f, TvStyle.muted).apply {
                gravity = Gravity.CENTER
                setPadding(0, downloadDp(6), 0, downloadDp(2))
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    AlertDialog.Builder(this@DownloadManagerActivity)
                        .setTitle(group.title)
                        .setItems(arrayOf("删除本剧全部下载", "全部暂停", "全部继续")) { _, which ->
                            when (which) {
                                0 -> OfflineDownloads.removeGroup(group.seriesId)
                                1 -> group.tasks.forEach { OfflineDownloads.pause(it.id) }
                                2 -> group.tasks.forEach { OfflineDownloads.resume(it.id) }
                            }
                            render()
                        }.show()
                }
            }, LinearLayout.LayoutParams(-1, downloadDp(44)))
        }
        return card
    }

    private fun taskRow(task: OfflineDownloads.Task): LinearLayout {
        val checked = selectMode && selectedTasks.contains(task.id)
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = downloadDp(if (tvMode) 68 else 56)
            setPadding(downloadDp(6), downloadDp(5), downloadDp(6), downloadDp(5))
            background = if (checked) downloadRound(accentAlpha(34), 10, downloadAccent) else TvVisual.row(this@DownloadManagerActivity, false)
            setOnFocusChangeListener { _, focused ->
                background = if (checked) downloadRound(accentAlpha(34), 10, downloadAccent)
                else TvVisual.row(this@DownloadManagerActivity, focused)
            }
            if (selectMode) {
                isClickable = true
                isFocusable = true
                setOnClickListener { toggleSelection(task.id) }
            } else if (task.state == OfflineDownloads.STATE_COMPLETED) {
                isClickable = true
                isFocusable = true
            }
        }
        if (selectMode) {
            val mark = downloadText(if (checked) "✓" else "", 13f, Color.WHITE).apply {
                gravity = Gravity.CENTER
                typeface = TvType.strong
                background = if (checked) downloadRound(Color.rgb(52, 199, 123), 14) else downloadRound(TvStyle.tint(18), 14, TvStyle.outline)
            }
            row.addView(mark, LinearLayout.LayoutParams(downloadDp(28), downloadDp(28)).apply { rightMargin = downloadDp(8) })
        }
        val badge = downloadText("${task.episodeNumber}", 14f, Color.WHITE).apply {
            gravity = Gravity.CENTER
            typeface = TvType.strong
            background = downloadRound(if (task.state == OfflineDownloads.STATE_COMPLETED) Color.rgb(52, 199, 123) else TvStyle.tint(28), 8)
        }
        row.addView(
            badge,
            LinearLayout.LayoutParams(downloadDp(if (tvMode) 48 else 38), downloadDp(if (tvMode) 52 else 44))
                .apply { rightMargin = downloadDp(10) },
        )
        val info = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        info.addView(downloadText("${task.title} · ${task.label}", 14f).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        })
        val status = when (task.state) {
            OfflineDownloads.STATE_COMPLETED -> "已下载 · ${task.qualityLabel} · ${OfflineDownloads.formatBytes(task.totalBytes)} · 可离线播放"
            OfflineDownloads.STATE_DOWNLOADING -> "正在下载 · ${(task.progress * 100).toInt()}% · 完成后可离线播放"
            OfflineDownloads.STATE_QUEUED -> "排队中 · 完成后可离线播放"
            OfflineDownloads.STATE_PAUSED -> "已暂停"
            else -> "失败${if (task.error.isNotBlank()) " · ${task.error}" else ""}"
        }
        info.addView(downloadText(status, 12f, if (task.state == OfflineDownloads.STATE_FAILED) Color.rgb(255, 120, 100) else TvStyle.muted)
            .apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END })
        if (task.state == OfflineDownloads.STATE_DOWNLOADING || task.state == OfflineDownloads.STATE_QUEUED) {
            val progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
                max = 100
                this.progress = (task.progress * 100).toInt()
                progressTintList = android.content.res.ColorStateList.valueOf(downloadAccent)
            }
            info.addView(progress, LinearLayout.LayoutParams(-1, downloadDp(4)).apply { topMargin = downloadDp(5) })
        }
        row.addView(info, LinearLayout.LayoutParams(0, -2, 1f))
        if (!selectMode) {
            val action = downloadText(
                when (task.state) {
                    OfflineDownloads.STATE_COMPLETED -> "播放"
                    OfflineDownloads.STATE_DOWNLOADING, OfflineDownloads.STATE_QUEUED -> "Ⅱ"
                    OfflineDownloads.STATE_PAUSED -> "▶"
                    else -> "重试"
                },
                13f,
                if (task.state == OfflineDownloads.STATE_COMPLETED) Color.WHITE else TvStyle.text,
            ).apply {
                gravity = Gravity.CENTER
                setPadding(downloadDp(10), 0, downloadDp(10), 0)
                background = downloadRound(if (task.state == OfflineDownloads.STATE_COMPLETED) Color.rgb(46, 160, 96) else TvStyle.tint(20), 18, TvStyle.outline)
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    when (task.state) {
                        OfflineDownloads.STATE_COMPLETED -> play(task)
                        OfflineDownloads.STATE_DOWNLOADING, OfflineDownloads.STATE_QUEUED -> OfflineDownloads.pause(task.id)
                        OfflineDownloads.STATE_PAUSED, OfflineDownloads.STATE_FAILED -> OfflineDownloads.resume(task.id)
                    }
                    render()
                }
            }
            row.addView(
                action,
                LinearLayout.LayoutParams(if (tvMode) downloadDp(78) else -2, downloadDp(44))
                    .apply { leftMargin = downloadDp(8) },
            )
            val remove = downloadText(if (tvMode) "删除" else "×", if (tvMode) 12.5f else 16f, TvStyle.muted).apply {
                gravity = Gravity.CENTER
                isClickable = true
                isFocusable = true
                if (tvMode) {
                    background = downloadRound(TvStyle.tint(16), 14, TvStyle.outline)
                    setPadding(downloadDp(8), 0, downloadDp(8), 0)
                }
                setOnClickListener { confirmRemove(task) }
            }
            row.addView(
                remove,
                LinearLayout.LayoutParams(downloadDp(if (tvMode) 64 else 34), downloadDp(if (tvMode) 44 else 34)),
            )
            if (task.state == OfflineDownloads.STATE_COMPLETED) {
                row.setOnClickListener { play(task) }
            }
        }
        return row
    }

    private fun confirmRemove(task: OfflineDownloads.Task) {
        AlertDialog.Builder(this)
            .setTitle("删除 ${task.title} · ${task.label}")
            .setMessage("视频文件和下载记录会一起删除，无法恢复。")
            .setNegativeButton("取消", null)
            .setPositiveButton("删除") { _, _ ->
                OfflineDownloads.remove(task.id)
                selectedTasks.remove(task.id)
                render()
            }
            .show()
    }

    private fun play(task: OfflineDownloads.Task) {
        startActivity(
            Intent(this, MainActivity::class.java)
                .putExtra(MainActivity.EXTRA_OFFLINE_SERIES_ID, task.seriesId)
                .putExtra(MainActivity.EXTRA_OFFLINE_EPISODE_ID, task.episodeId)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        )
    }
}
