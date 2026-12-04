// SPDX-License-Identifier: GPL-3.0-only
package com.hongguotv.nativeapp

import android.app.Activity
import android.app.Dialog
import android.graphics.*
import android.os.Handler
import android.os.Looper
import android.view.*
import android.widget.*
import androidx.media3.common.Player
import com.hongguotv.core.*
import java.util.concurrent.Executors
import org.json.JSONObject

/** Owns only anonymous social reads. Playback and account writes are independent. */
class TvSocial(
    private val activity: Activity,
    private val player: () -> Player?,
    private val identity: () -> Pair<String, String>?,
    private val readComments: (String, String, String) -> JSONObject = AppCommentPages()::read,
    private val readReviews: (String, String) -> JSONObject =
        PublicComments(okhttp3.OkHttpClient())::read,
) {
    private companion object {
        const val DEFAULT_FONT_DP = 24
        const val DEFAULT_TRAVEL_MS = 7000
        const val DEFAULT_OPACITY = 100
        const val DEFAULT_STROKE_DP = 3
        const val DEFAULT_LINE_HEIGHT_TENTHS = 16
        const val MAX_LANES = 12
    }

    private val emoji = CommentEmoji(activity)
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newFixedThreadPool(2)
    private val timed = TimedComments()
    private val prefs = activity.getSharedPreferences("social", 0)
    private var active = false
    private var key: Pair<String, String>? = null
    private var scope: RequestScope? = null
    private var commentScope: RequestScope? = null
    private var generation = 0
    private var dialog: Dialog? = null
    val showing: Boolean get() = dialog?.isShowing == true

    /** 切换上/中/下时通知播放页重算弹幕带。 */
    var onAreaChanged: (() -> Unit)? = null

    /** 弹幕位置偏好：auto（竖屏优先上方黑边）/ top / middle / bottom。 */
    fun areaPreference(): String = prefs.getString("area", "auto") ?: "auto"
    private var overlay: BulletView? = null
    private var loading = false
    private var failedAt = 0L
    private var timedStatus = "尚未读取"
    private val pages = linkedMapOf<Long, JSONObject>()

    private fun dp(n: Int) = (n * activity.resources.displayMetrics.density).toInt()

    private val tick =
        object : Runnable {
            override fun run() {
                if (!active) return
                val next = identity()
                if (next != key) {
                    reset()
                    key = next
                }
                val p = player()
                overlay?.running = p?.isPlaying == true
                overlay?.invalidate()
                if (
                    p != null &&
                        next != null &&
                        prefs.getBoolean("enabled", true) &&
                        !loading &&
                        p.duration in 1..86400000 &&
                        p.currentPosition < p.duration &&
                        (failedAt == 0L ||
                            android.os.SystemClock.elapsedRealtime() - failedAt > 15000)
                ) {
                    TimedCommentWindows.next(pages.values.toList(), p.currentPosition, p.duration)
                        ?.let { loadTimed(next, it, p.duration) }
                }
                main.postDelayed(this, 500)
            }
        }

    fun attach(root: android.widget.FrameLayout) {
        overlay?.let { (it.parent as? android.view.ViewGroup)?.removeView(it) }
        overlay = BulletView().also { root.addView(it, FrameLayout.LayoutParams(-1, -1)) }
        updateOverlayRows()
    }

    /** 开关必须立刻作用到已经挂上的弹幕层，否则只改 SharedPreferences 要等下一次换集才生效。 */
    fun setEnabled(enabled: Boolean) {
        prefs.edit().putBoolean("enabled", enabled).apply()
        overlay?.applyEnabled(enabled)
        if (enabled) {
            failedAt = 0
            overlay?.running = player()?.isPlaying == true
            overlay?.invalidate()
        }
    }

    fun isEnabled(): Boolean = prefs.getBoolean("enabled", true)

    private fun refreshAppearance() {
        overlay?.updateLayout()
        overlay?.invalidate()
    }

    /** top/bottom 为画面上下黑边高度（px），弹幕只在中间画面带内滚动。 */
    fun setBand(top: Int, bottom: Int) {
        overlay?.setBand(top, bottom)
    }

    /** 手机竖屏横版视频：把弹幕放进画面上方的黑色留白区，不覆盖画面。 */
    fun setTopBand(top: Int, bottom: Int) {
        overlay?.setTopBand(top, bottom)
    }

    fun foreground(value: Boolean) {
        active = value
        main.removeCallbacks(tick)
        if (value) main.post(tick)
        else {
            reset()
            overlay?.running = false
            overlay?.invalidate()
        }
    }

    fun reset(keepDialog: Boolean = false) {
        generation++
        scope?.cancel()
        scope = null
        commentScope?.cancel()
        commentScope = null
        loading = false
        failedAt = 0
        pages.clear()
        timedStatus = "尚未读取"
        overlay?.setRows(emptyList())
        if (!keepDialog) {
            dialog?.dismiss()
            dialog = null
        }
        key = if (keepDialog) identity() else null
    }

    fun destroy() {
        foreground(false)
        worker.shutdownNow()
    }

    private fun updateOverlayRows() {
        val view = overlay ?: return
        view.setRows(pages.values.flatMap { page ->
            val rows = page.getJSONArray("items")
            (0 until rows.length()).map { rows.getJSONObject(it) }
        })
    }

    private fun loadTimed(ids: Pair<String, String>, start: Long, duration: Long) {
        loading = true
        val ticket = generation
        val request = RequestScope()
        scope = request
        // 在主线程取相邻区间游标，工作线程不读取正在变化的页面缓存。
        val cursor = pages.values.filter { it.optLong("nextMS") == start }
            .maxByOrNull { it.optLong("startMS") }?.optString("nextCursor").orEmpty()
        worker.submit {
            try {
                val page = request.run { timed.read(ids.first, ids.second, start, duration, cursor) }
                main.post {
                    if (ticket != generation || !active) return@post
                    loading = false
                    pages[start] = page
                    timedStatus = "最近区间 ${start / 1000}–${page.getLong("nextMS") / 1000} 秒：接口 ${page.optInt("rawCount", -1)} 条，有效 ${page.getJSONArray("items").length()} 条"
                    while (pages.size > 128) pages.remove(
                        pages.keys.maxBy { kotlin.math.abs(it - start) }
                    )
                    updateOverlayRows()
                }
            } catch (_: Exception) {
                main.post {
                    if (ticket == generation) {
                        loading = false
                        failedAt = android.os.SystemClock.elapsedRealtime()
                        timedStatus = "读取失败，等待重试"
                    }
                }
            }
        }
    }

    private fun label(text: String, size: Float = 18f) =
        TvTextView(activity).apply {
            this.text = text
            textSize = UiType.snap(size)
            setTextColor(TvStyle.text)
            setPadding(dp(12), dp(9), dp(12), dp(9))
        }

    private fun button(text: String, action: () -> Unit) =
        label(text).apply {
            isFocusable = true
            isFocusableInTouchMode = true
            minHeight = dp(48)
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), 0, dp(12), 0)
            background = TvStyle.card(activity, false)
            setOnFocusChangeListener { _, focus -> background = TvStyle.card(activity, focus) }
            setOnClickListener { action() }
        }

    fun settings(anchor: View) {
        try {
            settingsDrawer(anchor)
        } catch (error: Throwable) {
            // 抽屉里的毛玻璃、动画或某个自定义控件在个别机型上会抛异常直接杀进程；
            // 这里兜住并落盘，改成系统弹窗，用户至少还能改弹幕。
            CrashLog.record(activity, "danmaku-settings", error)
            runCatching { dialog?.dismiss() }
            dialog = null
            fallbackSettings()
        }
    }

    /** 抽屉构建失败时的保底面板：纯系统控件，只留最常用的几项。 */
    private fun fallbackSettings() {
        val items =
            arrayOf(
                "弹幕：${if (isEnabled()) "开" else "关"}",
                "显示行数：${prefs.getInt("rows", 4)} 行",
                "弹幕位置：" + when (areaPreference()) {
                    "top" -> "上部"
                    "middle" -> "中部"
                    "bottom" -> "下部"
                    else -> "智能"
                },
                "字号：${prefs.getInt("font", DEFAULT_FONT_DP)}（点一次加 2）",
                "不透明度：${prefs.getInt("alpha", DEFAULT_OPACITY)}%（点一次减 10）",
                "查看崩溃记录",
            )
        runCatching {
            android.app.AlertDialog.Builder(activity)
                .setTitle("弹幕设置")
                .setItems(items) { _, which ->
                    when (which) {
                        0 -> setEnabled(!isEnabled())
                        1 -> prefs.edit().putInt("rows", (prefs.getInt("rows", 4) % 8) + 1).apply()
                        2 -> {
                            val next =
                                when (areaPreference()) {
                                    "auto" -> "top"
                                    "top" -> "middle"
                                    "middle" -> "bottom"
                                    else -> "auto"
                                }
                            prefs.edit().putString("area", next).apply()
                            onAreaChanged?.invoke()
                        }
                        3 -> prefs.edit().putInt("font", (prefs.getInt("font", DEFAULT_FONT_DP) + 2).takeIf { it <= 40 } ?: 16).apply()
                        4 -> prefs.edit().putInt("alpha", (prefs.getInt("alpha", DEFAULT_OPACITY) - 10).takeIf { it >= 20 } ?: 100).apply()
                        else -> showCrashLog()
                    }
                    refreshAppearance()
                    fallbackSettings()
                }
                .setNegativeButton("关闭", null)
                .show()
        }
    }

    private fun showCrashLog() {
        val report = CrashLog.latest(activity) ?: "没有崩溃记录。"
        runCatching {
            android.app.AlertDialog.Builder(activity)
                .setTitle("最近一次崩溃")
                .setMessage(report)
                .setPositiveButton("关闭", null)
                .setNeutralButton("清空") { _, _ -> CrashLog.clear(activity) }
                .show()
        }
    }

    private fun settingsDrawer(anchor: View) {
        dialog?.dismiss()
        val narrow = activity.touchUi()
        val metrics = activity.resources.displayMetrics
        val d = Dialog(activity)
        dialog = d
        d.requestWindowFeature(Window.FEATURE_NO_TITLE)
        d.window?.setBackgroundDrawable(TvGlass.backdrop(activity, dim = 0x66000000)
            ?: android.graphics.drawable.ColorDrawable(Color.TRANSPARENT))
        // 播放页没有抓屏（会撞硬件图层），抽屉自己带渐变玻璃底，视觉上不掉档。
        val drawerGlass = TvGlass.frost(activity, radius = 22)
        d.setOnShowListener {
            dialog?.window?.decorView?.let { v ->
                if (v.background == null) v.background = drawerGlass
            }
        }
        // 右侧抽屉：从屏幕右边贴边抽出，不再居中弹；竖屏、横屏、电视横屏都是同一套。
        d.window?.setGravity(Gravity.END or Gravity.CENTER_VERTICAL)
        d.window?.setDimAmount(.38f)
        d.window?.attributes?.windowAnimations = R.style.DanmakuDrawerAnimation
        val body =
            LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(16), dp(12), dp(16), dp(12))
                background = TvStyle.shape(
                    activity,
                    Color.argb(206, 18, 22, 28),
                    Color.argb(56, 255, 255, 255),
                    radius = 22,
                )
            }
        val titleRow =
            LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
        titleRow.addView(
            label("弹幕设置", if (narrow) 20f else 22f),
            LinearLayout.LayoutParams(0, -2, 1f),
        )
        val close =
            label("×", 22f).apply {
                gravity = Gravity.CENTER
                setPadding(0, 0, 0, 0)
                setTextColor(TvStyle.text)
                background = TvStyle.glass(activity, radius = TvStyle.RADIUS_FULL)
                isClickable = true
                isFocusable = true
                contentDescription = "关闭"
                setOnClickListener { d.dismiss() }
            }
        titleRow.addView(close, LinearLayout.LayoutParams(dp(36), dp(36)))
        body.addView(titleRow)
        val refreshers = mutableListOf<() -> Unit>()
        fun refreshOptions() {
            refreshers.forEach { it() }
            overlay?.updateLayout()
        }
        fun option(title: () -> String, parent: LinearLayout = body, action: () -> Unit): TextView {
            val row = button(title()) {
                action()
                refreshOptions()
            }
            refreshers += { row.text = title() }
            parent.addView(row)
            return row
        }
        fun <T> cycle(
            steps: List<T>,
            current: () -> T,
            title: (T) -> String,
            parent: LinearLayout = body,
            save: (T) -> Unit,
        ) {
            fun step(direction: Int) {
                val index = steps.indexOf(current())
                val next = if (index >= 0) (index + direction + steps.size) % steps.size
                    else if (direction > 0) 0 else steps.lastIndex
                save(steps[next])
            }
            option({ title(current()) }, parent) { step(1) }.setOnKeyListener { _, key, event ->
                val direction = when (key) {
                    KeyEvent.KEYCODE_DPAD_LEFT -> -1
                    KeyEvent.KEYCODE_DPAD_RIGHT -> 1
                    else -> return@setOnKeyListener false
                }
                if (event.action == KeyEvent.ACTION_DOWN) {
                    step(direction)
                    refreshOptions()
                }
                true
            }
        }
        fun numberOption(
            key: String,
            default: Int,
            steps: Iterable<Int>,
            title: (Int) -> String,
            parent: LinearLayout = body,
        ) {
            cycle(steps.toList(), { prefs.getInt(key, default) }, title, parent) {
                prefs.edit().putInt(key, it).apply()
                refreshAppearance()
            }
        }
        fun section(title: String): LinearLayout {
            val content = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                visibility = View.GONE
                setPadding(dp(10), 0, 0, 0)
            }
            lateinit var opener: TextView
            opener = button("$title ▸") {
                val expanded = content.visibility != View.VISIBLE
                content.visibility = if (expanded) View.VISIBLE else View.GONE
                opener.text = "$title ${if (expanded) "▾" else "▸"}"
            }
            body.addView(opener)
            body.addView(content)
            return content
        }
        option({ "弹幕：${if (isEnabled()) "开" else "关"}" }) {
            setEnabled(!isEnabled())
        }
        numberOption("rows", 4, 1..8, { "显示行数：$it 行" })
        cycle(
            listOf("auto", "top", "middle", "bottom"),
            { areaPreference() },
            {
                "弹幕位置：" + when (it) {
                    "top" -> "上部（竖屏优先黑边）"
                    "middle" -> "画面中部"
                    "bottom" -> "画面下部"
                    else -> "智能（竖屏上方黑边）"
                }
            },
        ) { prefs.edit().putString("area", it).apply(); onAreaChanged?.invoke() }
        cycle(DanmakuEffect.entries, { DanmakuEffect.fromPreference(prefs.getString("effect", null)) },
            { "文字特效：${it.label}" }) {
            prefs.edit().putString("effect", it.preference).apply()
            refreshAppearance()
        }
        numberOption(
            "font",
            if (narrow) 12 else DEFAULT_FONT_DP,
            if (narrow) 10..18 step 2 else 16..40 step 4,
            { "字号：$it" },
        )
        numberOption("alpha", DEFAULT_OPACITY, 20..100 step 5, { "不透明度：$it%" })
        numberOption(
            "travel",
            DEFAULT_TRAVEL_MS,
            listOf(4000, 5000, 6000, 7000, 9000, 12000, 15000),
            {
                val level = when (it) {
                    4000 -> "很快"
                    5000 -> "快"
                    6000 -> "偏快"
                    7000 -> "标准"
                    9000 -> "慢"
                    12000 -> "很慢"
                    else -> "极慢"
                }
                "弹幕速度：$level（${it / 1000} 秒滚完）"
            },
        )
        option({ "防重叠：${if (prefs.getBoolean("avoidOverlap", true)) "开" else "关"}" }) {
            prefs.edit().putBoolean("avoidOverlap", !prefs.getBoolean("avoidOverlap", true)).apply()
        }
        val advanced = section("更多设置")
        numberOption("lineHeight", DEFAULT_LINE_HEIGHT_TENTHS, 12..20 step 2,
            { "弹幕行高：${it / 10f}×" }, advanced)
        numberOption("stroke", DEFAULT_STROKE_DP, 0..3, { "描边粗细：${if (it == 0) "关" else it}" }, advanced)
        option({ "相同弹幕合并：${if (prefs.getBoolean("merge", true)) "开" else "关"}" }, advanced) {
            prefs.edit().putBoolean("merge", !prefs.getBoolean("merge", true)).apply()
        }
        val troubleshooting = section("弹幕排查")
        troubleshooting.addView(
            button("重新读取弹幕") {
                timed.clearCache()
                reset(keepDialog = true)
            }
        )
        troubleshooting.addView(
            button("查看崩溃记录") { showCrashLog() }
        )
        troubleshooting.addView(button("查看读取诊断") {
            val counts = pages.values.flatMap { page ->
                val rows = page.getJSONArray("items")
                (0 until rows.length()).map { rows.getJSONObject(it).optString("id") }
            }.distinct().size
            val report = "弹幕诊断 D3\n$timedStatus\n缓存 ${pages.size} 段，去重 $counts 条\n" +
                (overlay?.diagnostics() ?: "画布尚未创建")
            android.app.AlertDialog.Builder(activity).setTitle("弹幕读取诊断")
                .setMessage(report).setPositiveButton("关闭", null).show()
        })
        // 关闭入口固定在右上角的小叉，底部不再放说明和关闭按钮。
        val panel =
            LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(12), dp(10), dp(8), dp(10))
                background = TvVisual.panel(activity)
            }
        panel.addView(titleRow, LinearLayout.LayoutParams(-1, -2))
        panel.addView(
            ScrollView(activity).apply {
                isFillViewport = true
                overScrollMode = View.OVER_SCROLL_NEVER
                addView(body)
            },
            LinearLayout.LayoutParams(-1, 0, 1f),
        )
        d.setContentView(panel)
        d.setOnDismissListener {
            if (dialog === d) dialog = null
            if (anchor.isAttachedToWindow) anchor.requestFocus()
        }
        d.show()
        val screenW = metrics.widthPixels
        val screenH = metrics.heightPixels
        val portrait = screenH >= screenW
        val drawerWidth =
            when {
                !narrow -> minOf(dp(480), (screenW * .52f).toInt())
                portrait -> minOf(dp(342), (screenW * .9f).toInt())
                else -> minOf(dp(390), (screenW * .46f).toInt())
            }.coerceAtLeast(dp(280))
        // 高度铺满，内容自己滚动；横屏被系统切掉状态栏也不会出现半截菜单。
        d.window?.setLayout(drawerWidth, ViewGroup.LayoutParams.MATCH_PARENT)
        if (!narrow) body.getChildAt(0)?.requestFocus()
    }

    fun showComments(
        anchor: View,
        target: Pair<String, String>? = null,
        startInReviews: Boolean = false,
    ) {
        val ids = target ?: identity() ?: return
        dialog?.dismiss()
        commentScope?.cancel()
        key = ids
        val ticket = ++generation
        // The timed read belongs to the old generation as well.
        scope?.cancel()
        loading = false
        val d = Dialog(activity)
        dialog = d
        d.requestWindowFeature(Window.FEATURE_NO_TITLE)
        var cursor = ""
        var more = true
        var busy = false
        var reviewMode = false
        var disposed = false
        var pageGeneration = 0
        val seen = mutableSetOf<String>()
        val cursors = mutableSetOf<String>()
        val body =
            LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(16), dp(12), dp(16), dp(12))
                background = TvVisual.panel(activity)
            }
        val titleRow =
            LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
        titleRow.addView(label("评论与剧评", 22f), LinearLayout.LayoutParams(0, -2, 1f))
        val close =
            label("×", 22f).apply {
                gravity = Gravity.CENTER
                setPadding(0, 0, 0, 0)
                setTextColor(TvStyle.text)
                background = TvStyle.glass(activity, radius = TvStyle.RADIUS_FULL)
                isClickable = true
                isFocusable = true
                contentDescription = "关闭"
                setOnClickListener { d.dismiss() }
            }
        titleRow.addView(close, LinearLayout.LayoutParams(dp(36), dp(36)))
        body.addView(titleRow)
        val tabs = LinearLayout(activity)
        body.addView(tabs)
        val status = label("匿名读取 · 点赞数量只读", 14f)
        body.addView(status)
        val reviewSummary =
            LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(12), dp(10), dp(12), dp(10))
                background = TvStyle.card(activity, false)
                visibility = View.GONE
            }
        val scoreText = label("", 30f).apply { setTextColor(Color.rgb(245, 180, 50)) }
        val scoreCount = label("", 13f).apply { setTextColor(TvStyle.muted) }
        reviewSummary.addView(
            LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                addView(scoreText)
                addView(scoreCount, LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = dp(10) })
            },
        )
        reviewSummary.addView(label("剧评取自官网公开页，只有节选；完整的在本集评论里看。", 12f).apply {
            setTextColor(TvStyle.muted)
            setPadding(0, dp(6), 0, 0)
        })
        body.addView(reviewSummary)
        val scroll = ScrollView(activity)
        val list = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        scroll.addView(list)
        body.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        lateinit var load: TextView
        lateinit var read: () -> Unit
        fun addRow(row: JSONObject) {
            val created = row.optLong("created")
            val date =
                if (created > 0)
                    java.text
                        .SimpleDateFormat("yyyy-MM-dd", java.util.Locale.CHINA)
                        .format(java.util.Date(created * 1000))
                else ""
            val author = row.optString("author").ifBlank { "红果用户" }
            val content = row.optString("content")
            val card =
                LinearLayout(activity).apply {
                    orientation = LinearLayout.VERTICAL
                    isFocusable = true
                    isFocusableInTouchMode = true
                    setPadding(dp(12), dp(10), dp(12), dp(12))
                    background = TvStyle.card(activity, false)
                    contentDescription = "$author，$content"
                    setOnFocusChangeListener { _, focused ->
                        background = TvStyle.card(activity, focused)
                    }
                }
            val rating = row.optDouble("rating", 0.0).takeIf { it.isFinite() && it > 0 } ?: 0.0
            val score = if (rating > 0) "  ·  ${"%.1f".format(rating)} 分" else ""
            card.addView(
                label("$author$score  ·  赞 ${row.optLong("likes")}  ·  $date", 13f).apply {
                    setTextColor(TvStyle.muted)
                    setPadding(0, 0, 0, dp(8))
                }
            )
            card.addView(
                label("", 20f).apply {
                    text = emoji.render(content, textSize * 1.2f)
                    setPadding(0, 0, 0, 0)
                    setLineSpacing(dp(6).toFloat(), 1f)
                }
            )
            card.setOnClickListener {
                val expanded =
                    android.app.AlertDialog.Builder(activity)
                        .setTitle(author)
                        .setMessage(emoji.render(content, dp(24).toFloat()))
                        .setPositiveButton("关闭", null)
                        .create()
                expanded.setOnDismissListener { if (card.isAttachedToWindow) card.requestFocus() }
                expanded.show()
            }
            list.addView(card, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) })
        }
        read = {
            if (!busy && more && !disposed) {
                busy = true
                load.text = "正在读取…"
                val sent = cursor
                val mode = reviewMode
                val batch = pageGeneration
                val request = RequestScope()
                commentScope = request
                worker.submit {
                    try {
                        var rating = 0.0
                        var ratingCount = 0L
                        val page =
                            request.run {
                                if (mode) {
                                    val review = readReviews(ids.first, ids.second)
                                    rating = review.optDouble("rating", 0.0).takeIf { it.isFinite() } ?: 0.0
                                    ratingCount = review.optLong("ratingCount", 0).coerceAtLeast(0)
                                    review.getJSONObject("reviews")
                                } else readComments(ids.first, ids.second, sent)
                            }
                        main.post {
                            if (
                                disposed ||
                                    ticket != generation ||
                                    batch != pageGeneration ||
                                    mode != reviewMode
                            )
                                return@post
                            busy = false
                            val previousScroll = scroll.scrollY
                            val rows = page.getJSONArray("items")
                            for (i in 0 until rows.length()) {
                                val row = rows.getJSONObject(i)
                                if (seen.add(row.getString("id"))) addRow(row)
                            }
                            scroll.post { if (!disposed) scroll.scrollTo(0, previousScroll) }
                            more = !mode && page.getBoolean("hasMore")
                            if (more) {
                                val next = page.getString("nextCursor")
                                if (!cursors.add(next)) {
                                    more = false
                                    status.text = "游标重复，停止自动加载；可重新打开重试。"
                                }
                                cursor = next
                            }
                            status.text =
                                if (mode) "官网节选 ${seen.size} 条 / 共 ${page.optLong("total")} 条"
                                else "已加载 ${seen.size} 条 / 共 ${page.optLong("total")} 条"
                            if (mode) {
                                reviewSummary.visibility = View.VISIBLE
                                scoreText.text = if (rating > 0) "%.1f".format(rating) else "—"
                                scoreCount.text =
                                    if (ratingCount > 0) "${ratingCount} 人评价" else "官网暂无公开评分"
                            }
                            load.text = "加载更多评论"
                            load.visibility = if (more && !mode) View.VISIBLE else View.GONE
                        }
                    } catch (_: Exception) {
                        main.post {
                            if (
                                !disposed &&
                                    ticket == generation &&
                                    batch == pageGeneration &&
                                    mode == reviewMode
                            ) {
                                busy = false
                                if (mode) {
                                    load.visibility = View.GONE
                                    status.text = "加载失败，请重新打开剧评重试"
                                } else {
                                    load.text = "加载失败，点击重试"
                                    load.visibility = View.VISIBLE
                                    status.text = "保留已有评论，重试使用原游标"
                                }
                            }
                        }
                    }
                }
            }
        }
        fun select(mode: Boolean) {
            pageGeneration++
            commentScope?.cancel()
            reviewMode = mode
            busy = false
            cursor = ""
            more = true
            seen.clear()
            cursors.clear()
            list.removeAllViews()
            reviewSummary.visibility = if (mode) View.VISIBLE else View.GONE
            scoreText.text = ""
            scoreCount.text = ""
            load.visibility = if (mode) View.GONE else View.VISIBLE
            read()
        }
        tabs.addView(button("本集评论") { select(false) }, LinearLayout.LayoutParams(0, -2, 1f))
        tabs.addView(button("剧评") { select(true) }, LinearLayout.LayoutParams(0, -2, 1f))
        load = button("加载更多评论") { read() }
        body.addView(load)
        scroll.viewTreeObserver.addOnScrollChangedListener {
            val y = scroll.scrollY
            if (!reviewMode && y > 0 && y + scroll.height >= list.height - dp(80)) read()
        }
        d.setContentView(body)
        d.setOnDismissListener {
            disposed = true
            commentScope?.cancel()
            if (dialog === d) dialog = null
            if (anchor.isAttachedToWindow) anchor.requestFocus()
        }
        d.show()
        val touch = (activity as? MainActivity)?.isTouchUi() == true
        d.window?.apply {
            setBackgroundDrawableResource(android.R.color.transparent)
            if (touch) {
                setGravity(Gravity.BOTTOM)
                setDimAmount(.42f)
                setLayout(
                    -1,
                    (activity.resources.displayMetrics.heightPixels * .86f).toInt(),
                )
            } else {
                setGravity(Gravity.END)
                setDimAmount(0f)
                setLayout(
                    minOf(dp(720), (activity.resources.displayMetrics.widthPixels * .58f).toInt()),
                    -1,
                )
            }
        }
        tabs.getChildAt(if (startInReviews) 1 else 0).requestFocus()
        select(startInReviews)
    }

    private inner class BulletView : View(activity) {
        var running = false
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
            typeface = TvType.strong
            color = Color.WHITE
        }
        private val outline = Paint(fill).apply {
            style = Paint.Style.STROKE
            strokeJoin = Paint.Join.ROUND
            color = Color.BLACK
        }
        private var items: List<DanmakuItem> = emptyList()
        private var scheduled: List<ScheduledDanmaku> = emptyList()
        private var region = DanmakuRegion(0, 0)
        private var travelMs = DEFAULT_TRAVEL_MS
        private var firstBaseline = 0f
        private var lineHeightPx = 0
        private var textAlpha = 255
        private var effectStroke = 0f
        private var currentEffect = DanmakuEffect.PLAIN
        private var danmakuEnabled = true
        private var outlineOn = false
        private val gradientCache = HashMap<Long, LinearGradient>()
        private val effectColors =
            intArrayOf(
                Color.rgb(255, 99, 132),
                Color.rgb(255, 205, 86),
                Color.rgb(75, 192, 192),
                Color.rgb(54, 162, 235),
                Color.rgb(153, 102, 255),
                Color.rgb(255, 159, 64),
            )
        var bandTop = 0
            private set
        var bandBottom = 0
            private set
        private var topBand = false
        private var topBandTop = 0
        private var topBandEnd = 0

        fun applyEnabled(value: Boolean) {
            danmakuEnabled = value
            if (!value) {
                scheduled = emptyList()
            } else if (items.isNotEmpty()) {
                // 重新打开时按当前页面缓存重建排程，不必等下一次换集。
                updateLayout()
            }
            invalidate()
        }

        /** 由播放页按视频画面矩形（letterbox 黑边）设置弹幕可用带。 */
        fun setBand(top: Int, bottom: Int) {
            val t = top.coerceAtLeast(0)
            val b = bottom.coerceAtLeast(0)
            if (!topBand && t == bandTop && b == bandBottom) return
            topBand = false
            bandTop = t
            bandBottom = b
            updateLayout()
            invalidate()
        }

        /** 手机竖屏时只使用画面上方的黑边：top 为标题下方，bottom 为画面顶部。 */
        fun setTopBand(top: Int, bottom: Int) {
            val t = top.coerceAtLeast(0)
            val b = bottom.coerceAtLeast(0)
            if (topBand && t == topBandTop && b == topBandEnd) return
            topBand = true
            topBandTop = t
            topBandEnd = b
            updateLayout()
            invalidate()
        }

        fun setRows(values: List<JSONObject>) {
            items = values.mapNotNull {
                val text = emoji.decorate(it.optString("text").trim())
                val at = it.optLong("timeMS", -1)
                if (text.isEmpty() || at < 0) null
                else DanmakuItem(it.optString("id"), text, at)
            }
            updateLayout()
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            updateLayout()
        }

        fun updateLayout() {
            val narrow = activity.touchUi()
            val fontDp = prefs.getInt("font", if (narrow) 15 else DEFAULT_FONT_DP)
            val textSizePx = dp(fontDp.coerceIn(if (narrow) 10 else 16, if (narrow) 18 else 40))
            val strokePx = dp(prefs.getInt("stroke", DEFAULT_STROKE_DP).coerceIn(0, 3))
            val alpha = prefs.getInt("alpha", DEFAULT_OPACITY).coerceIn(20, 100) * 255 / 100
            fill.textSize = textSizePx.toFloat()
            fill.isFakeBoldText = true
            fill.alpha = alpha
            fill.shader = null
            fill.color = Color.WHITE
            outline.textSize = fill.textSize
            outline.isFakeBoldText = true
            outline.alpha = alpha
            outline.shader = null
            outline.color = Color.BLACK
            textAlpha = alpha
            danmakuEnabled = prefs.getBoolean("enabled", true)
            currentEffect = DanmakuEffect.fromPreference(prefs.getString("effect", null))
            gradientCache.clear()
            effectStroke =
                when (currentEffect) {
                    DanmakuEffect.PLAIN -> strokePx.toFloat()
                    DanmakuEffect.NEON -> maxOf(strokePx, dp(2)).toFloat()
                    DanmakuEffect.RAINBOW, DanmakuEffect.CANDY -> maxOf(strokePx, dp(3)).toFloat()
                    DanmakuEffect.GOLD -> maxOf(strokePx, dp(3)).toFloat()
                    DanmakuEffect.RANDOM -> maxOf(strokePx, dp(2)).toFloat()
                }
            // STROKE 描边以中线为界，填充会盖掉内侧一半；乘 2 才能得到代码里设定的外描边宽度。
            outline.strokeWidth = effectStroke * 2f
            // 手机保留轻微投影；电视盒子去掉逐字模糊投影，这是低端盒子掉帧的主要来源之一。
            if (activity.touchUi()) {
                fill.setShadowLayer(dp(2).toFloat(), 0f, dp(1).toFloat(), Color.argb(72, 0, 0, 0))
            } else {
                fill.clearShadowLayer()
            }
            outlineOn = effectStroke > 0f

            val metrics = fill.fontMetricsInt
            val textHeightPx = (metrics.bottom - metrics.top + strokePx * 2).coerceAtLeast(1)
            val lineHeightTenths = prefs.getInt("lineHeight", DEFAULT_LINE_HEIGHT_TENTHS).coerceIn(12, 20)
            lineHeightPx = maxOf(textHeightPx, (textSizePx * lineHeightTenths + 9) / 10)
            // 横屏/电视：弹幕限制在画面带内。手机竖屏横版视频：默认把弹幕放进画面上方黑边。
            // 用户可在抽屉里选上/中/下三块：中部/下部会真正压到画面上，适合不喜欢顶部黑边的人。
            val area = prefs.getString("area", "auto") ?: "auto"
            val fullTop = if (topBand) topBandTop.coerceAtLeast(0) else bandTop
            val fullEnd =
                if (topBand) topBandEnd.coerceAtLeast(fullTop + 1)
                else (height - bandBottom).coerceIn(fullTop + 1, height.coerceAtLeast(1))
            val useTopBand = topBand && (area == "auto" || area == "top")
            val third = ((fullEnd - fullTop) / 3).coerceAtLeast(1)
            val bandStart =
                if (useTopBand) fullTop
                else when (area) {
                    "middle" -> fullTop + third
                    "bottom" -> fullTop + third * 2
                    else -> fullTop
                }
            val bandEnd =
                if (useTopBand) fullEnd
                else when (area) {
                    "top" -> fullTop + third
                    "middle" -> fullTop + third * 2
                    else -> fullEnd
                }
            val bandTopPx = bandStart
            val bandHeight = (bandEnd - bandStart).coerceAtLeast(1)
            val topInset = if (useTopBand) 0 else minOf(dp(20), bandHeight / 10)
            val bottomInset = if (useTopBand) 0 else minOf(dp(16), bandHeight / 10)
            val available = (bandHeight - topInset - bottomInset).coerceAtLeast(1)
            val rowCount = prefs.getInt("rows", 4).coerceIn(1, 8)
            val neededHeight = (rowCount - 1) * lineHeightPx + textHeightPx
            region = DanmakuRegion(bandTopPx + topInset, neededHeight.coerceAtMost(available))
            firstBaseline = (region.topPx - metrics.top + strokePx).toFloat()
            travelMs = prefs.getInt("travel", DEFAULT_TRAVEL_MS).coerceIn(1000, 30000)
            val lanes = minOf(rowCount, region.laneCount(textHeightPx, lineHeightPx, 8))
            scheduled = DanmakuLayout.assign(
                items = items,
                lanes = lanes,
                travelMs = travelMs,
                viewportWidthPx = width,
                gapPx = dp(8) + strokePx * 2,
                merge = prefs.getBoolean("merge", true),
                allowOverlap = !prefs.getBoolean("avoidOverlap", true),
                measureText = fill::measureText,
            )
            invalidate()
        }

        fun diagnostics(): String {
            val now = player()?.currentPosition ?: 0
            val visible = DanmakuLayout.firstStartingAfter(scheduled, now) -
                DanmakuLayout.firstStartingAfter(scheduled, now - travelMs)
            return "合并排程 ${scheduled.size} 条，当前时间范围内 $visible 条\n播放 ${now / 1000} 秒，画布 ${width}×${height}"
        }

        /** 渐变按「特效 + 宽度」缓存，避免每帧、每条弹幕都新建 Shader。 */
        private fun gradientFor(effect: DanmakuEffect, widthPx: Float): LinearGradient? {
            if (effect != DanmakuEffect.GOLD && effect != DanmakuEffect.CANDY && effect != DanmakuEffect.RAINBOW) {
                return null
            }
            val w = widthPx.coerceAtLeast(1f)
            val key = (effect.ordinal.toLong() shl 32) or w.toInt().toLong()
            return gradientCache.getOrPut(key) {
                val colors =
                    when (effect) {
                        DanmakuEffect.GOLD -> intArrayOf(
                            Color.rgb(255, 250, 190),
                            Color.rgb(255, 210, 92),
                            Color.rgb(255, 155, 24),
                            Color.rgb(255, 224, 130),
                        )
                        DanmakuEffect.CANDY -> intArrayOf(
                            Color.rgb(255, 159, 225),
                            Color.rgb(255, 214, 247),
                            Color.rgb(155, 231, 255),
                            Color.rgb(198, 255, 221),
                        )
                        else -> intArrayOf(
                            Color.rgb(255, 95, 109),
                            Color.rgb(255, 195, 113),
                            Color.rgb(71, 229, 188),
                            Color.rgb(91, 140, 255),
                            Color.rgb(196, 113, 245),
                        )
                    }
                // 坐标用文字自身的 0..width，绘制时整体 translate，Shader 不再随 x 每帧变化。
                LinearGradient(0f, -fill.textSize, w, 0f, colors, null, Shader.TileMode.CLAMP)
            }
        }

        private fun paintEffect(
            effect: DanmakuEffect,
            item: ScheduledDanmaku,
        ) {
            fill.shader = null
            fill.color = Color.WHITE
            fill.alpha = textAlpha
            outline.color = Color.BLACK
            outline.alpha = textAlpha
            when (effect) {
                DanmakuEffect.PLAIN -> Unit
                DanmakuEffect.NEON -> {
                    fill.color = Color.rgb(236, 255, 255)
                    outline.color = Color.rgb(3, 45, 55)
                }
                DanmakuEffect.GOLD -> {
                    fill.shader = gradientFor(effect, item.widthPx)
                    outline.color = Color.rgb(72, 42, 0)
                }
                DanmakuEffect.CANDY -> {
                    fill.shader = gradientFor(effect, item.widthPx)
                    outline.color = Color.rgb(42, 20, 52)
                }
                DanmakuEffect.RAINBOW -> {
                    fill.shader = gradientFor(effect, item.widthPx)
                    outline.color = Color.rgb(10, 10, 24)
                }
                DanmakuEffect.RANDOM -> {
                    fill.color =
                        effectColors[(item.text.hashCode() and Int.MAX_VALUE) % effectColors.size]
                    outline.color = Color.rgb(12, 12, 18)
                }
            }
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val p = player() ?: return
            if (!active || scheduled.isEmpty() || !danmakuEnabled) return
            val now = p.currentPosition
            val first = DanmakuLayout.firstStartingAfter(scheduled, now - travelMs)
            val end = DanmakuLayout.firstStartingAfter(scheduled, now)
            if (first < end) {
                val saveCount = canvas.save()
                canvas.clipRect(0, region.topPx, width, region.topPx + region.heightPx)
                for (index in first until end) {
                    val item = scheduled[index]
                    val x = item.xAt(now, width)
                    val y = firstBaseline + item.lane * lineHeightPx
                    val itemSave = canvas.save()
                    canvas.translate(x, y)
                    paintEffect(currentEffect, item)
                    if (outlineOn) canvas.drawText(item.text, 0f, 0f, outline)
                    canvas.drawText(item.text, 0f, 0f, fill)
                    canvas.restoreToCount(itemSave)
                }
                canvas.restoreToCount(saveCount)
            }
            if (running && isAttachedToWindow) postInvalidateOnAnimation()
        }
    }
}
