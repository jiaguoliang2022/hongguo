// SPDX-License-Identifier: GPL-3.0-only
package com.hongguotv.nativeapp

// 排行榜界面组件：展示榜单，转发作品点击和加载请求。

import android.app.Activity
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.*
import com.hongguotv.core.*

/** Recycled poster grid: one focus target per work, stable source ranks after filtering. */
internal class RankingScreen(
    private val activity: Activity,
    private val phone: Boolean,
    private val state: RankBrowserState,
    private val nav: List<View>,
    private val tools: TvTools,
    private val cover: (ImageView, String) -> Unit,
    private val open: (Series) -> Unit,
    private val more: (Series, View) -> Unit,
    private val load: (RankBoard, ((RankSnapshot?, String?) -> Unit)) -> Unit,
    private val openStats: () -> Unit = {},
    private val openSettings: () -> Unit = {},
    private val exit: () -> Unit = {},
) : LinearLayout(activity) {
    private val controls = mutableListOf<TextView>()
    // 颜色一律跟随主题；暗夜主题下这页不再是一张白纸。
    private val paper get() = TvStyle.background
    private val ink get() = TvStyle.text
    private val soft get() = TvStyle.muted
    private val hairline get() = TvStyle.outline
    private var phoneReady = false
    private lateinit var phoneTabs: LinearLayout
    private lateinit var phoneList: LinearLayout
    private lateinit var phoneScroll: ScrollView
    private lateinit var phoneNotice: TextView
    private val heading = label("榜单", 30f)
    private val subtitle = label("", 12f, TvStyle.muted)
    private val body = LinearLayout(activity).apply { orientation = VERTICAL }
    private lateinit var filterButton: TextView
    private lateinit var refreshButton: TextView
    private var browser: ContinuousCatalogView? = null
    private var headerOffset = 0
    private var browseStep = 0
    private var resetting = false
    private var closed = false

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    private fun label(value: String, size: Float = 16f, color: Int = TvStyle.text) =
        TvTextView(activity).apply {
            text = value
            textSize = UiType.snap(size)
            setTextColor(color)
            includeFontPadding = false
        }

    private fun params(w: Int = -1, h: Int = -2) = LayoutParams(w, h)

    private fun row() = LinearLayout(activity).apply { gravity = Gravity.CENTER_VERTICAL }

    private fun button(value: String, action: () -> Unit) =
        label(value, 14f).apply {
            id = View.generateViewId()
            isFocusable = true
            isClickable = true
            gravity = Gravity.CENTER
            setPadding(dp(14), dp(7), dp(14), dp(7))
            minHeight = dp(36)
            fun paint() {
                setTextColor(if (isSelected) TvStyle.accent else TvStyle.text)
                background = TvStyle.card(activity, hasFocus(), isSelected)
            }
            setOnFocusChangeListener { _, _ -> paint() }
            setOnClickListener { action() }
            paint()
        }

    init {
        orientation = VERTICAL
        if (phone) buildPhone()
        if (!phone) {
        val title = row().apply { setPadding(0, dp(2), 0, dp(4)) }
        heading.typeface = TvType.strong
        title.addView(heading, params(0).apply { weight = 1f })
        title.addView(label("方向键选剧  ·  确定看详情  ·  长按更多", 12f, TvStyle.muted))
        addView(title)
        val bar = row()
        RankBoard.entries.forEach { board ->
            val control =
                button(board.label) {
                        // 每榜独立异步：TTL 内的缓存直接渲染零请求；未缓存或过期则后台
                        // 拉取该榜，其他榜单的在途请求不受影响，切换不会让任何读取重来。
                        if (state.board == board) return@button
                        state.select(board)
                        markControls()
                        render()
                        maybeRefresh(board)
                    }
                    .apply {
                        isSelected = state.board == board
                        textSize = UiType.snap(14f)
                        setPadding(dp(20), dp(9), dp(20), dp(9))
                        nextFocusUpId = id
                    }
            bar.addView(
                control,
                params(-2).apply {
                    rightMargin = dp(7)
                },
            )
            controls += control
        }
        bar.addView(Space(activity), params(0).apply { weight = 1f })
        filterButton = button("筛选") { chooseTopic() }.apply {
            textSize = UiType.snap(12.5f)
            setPadding(dp(9), dp(7), dp(9), dp(7))
            nextFocusUpId = id
        }
        refreshButton = button("刷新") { maybeRefresh(state.board, force = true) }
            .apply {
                textSize = UiType.snap(12.5f)
                setPadding(dp(9), dp(7), dp(9), dp(7))
                nextFocusUpId = id
            }
        bar.addView(filterButton, params(-2).apply { leftMargin = dp(4) })
        bar.addView(refreshButton, params(-2).apply { leftMargin = dp(4) })
        controls += filterButton
        controls += refreshButton
        controls.forEachIndexed { i, v ->
            v.nextFocusLeftId = controls.getOrNull(i - 1)?.id ?: v.id
            v.nextFocusRightId = controls.getOrNull(i + 1)?.id ?: v.id
        }
        nav.forEach { it.nextFocusDownId = controls[state.board.ordinal].id }
        addView(bar)
        subtitle.setPadding(0, dp(4), 0, dp(5))
        subtitle.maxLines = 2
        addView(subtitle)
        addView(body, params(-1, 0).apply { weight = 1f })
        markControls()
        render()
        }
    }

    private fun phoneBack(action: () -> Unit) =
        ImageView(activity).apply {
            id = View.generateViewId()
            setImageDrawable(TvGlyph(30, dp(24), TvStyle.text))
            scaleType = ImageView.ScaleType.CENTER
            background = TvStyle.glass(activity, radius = TvStyle.RADIUS_FULL)
            isClickable = true
            contentDescription = "返回"
            setOnClickListener { action() }
        }

    /** 右上角三点：画三个实心圆点，和官方头部一致（文字省略号会带基线偏移）。 */
    private fun phoneDots(action: () -> Unit) =
        object : View(activity) {
            private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ink }

            override fun onDraw(canvas: Canvas) {
                val d = resources.displayMetrics.density
                val r = 1.9f * d
                val gap = 5.8f * d
                val cx = width / 2f
                val cy = height / 2f
                for (i in -1..1) canvas.drawCircle(cx + i * gap, cy, r, paint)
            }
        }.apply {
            id = View.generateViewId()
            background = TvStyle.glass(activity, radius = TvStyle.RADIUS_FULL)
            isClickable = true
            contentDescription = "更多"
            setOnClickListener { action() }
        }

    private fun phoneMenuGlyph(kind: Int) =
        object : View(activity) {
            private val paint =
                Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = TvStyle.muted
                    style = Paint.Style.STROKE
                }

            override fun onDraw(canvas: Canvas) {
                val d = resources.displayMetrics.density
                paint.strokeWidth = 1.7f * d
                val w = width.toFloat()
                val h = height.toFloat()
                if (kind == 0) {
                    val path =
                        Path().apply {
                            moveTo(w * 0.10f, h * 0.72f)
                            lineTo(w * 0.34f, h * 0.45f)
                            lineTo(w * 0.52f, h * 0.56f)
                            lineTo(w * 0.86f, h * 0.20f)
                        }
                    canvas.drawPath(path, paint)
                    paint.style = Paint.Style.FILL
                    listOf(
                        0.10f to 0.72f,
                        0.34f to 0.45f,
                        0.52f to 0.56f,
                        0.86f to 0.20f,
                    ).forEach { (x, y) -> canvas.drawCircle(w * x, h * y, 1.7f * d, paint) }
                    paint.strokeWidth = 1.2f * d
                    paint.style = Paint.Style.STROKE
                    canvas.drawLine(w * 0.74f, h * 0.02f, w * 0.74f, h * 0.16f, paint)
                    canvas.drawLine(w * 0.67f, h * 0.09f, w * 0.81f, h * 0.09f, paint)
                    canvas.drawLine(w * 0.92f, h * 0.06f, w * 0.92f, h * 0.15f, paint)
                    canvas.drawLine(w * 0.875f, h * 0.105f, w * 0.965f, h * 0.105f, paint)
                } else {
                    val cx = w * 0.5f
                    val cy = h * 0.52f
                    val outer = w * 0.28f
                    val inner = w * 0.12f
                    canvas.drawCircle(cx, cy, inner, paint)
                    paint.style = Paint.Style.FILL
                    for (i in 0 until 8) {
                        val a = Math.toRadians(i * 45.0)
                        canvas.drawCircle(
                            cx + kotlin.math.cos(a).toFloat() * outer,
                            cy + kotlin.math.sin(a).toFloat() * outer,
                            w * 0.045f,
                            paint,
                        )
                    }
                }
            }
        }

    private fun showPhoneMenu(anchor: View) {
        val popup = PopupWindow(activity)
        val menu =
            LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(8), dp(6), dp(8), dp(6))
                background = TvStyle.shape(activity, TvStyle.surface, TvStyle.outline, TvStyle.RADIUS_L)
            }
        fun entry(text: String, kind: Int, action: () -> Unit) {
            val item = row().apply {
                setPadding(dp(8), 0, dp(8), 0)
                isClickable = true
                setOnClickListener {
                    popup.dismiss()
                    action()
                }
            }
            item.addView(phoneMenuGlyph(kind), params(dp(20), dp(20)))
            item.addView(
                label(text, 14f, TvStyle.text).apply { setPadding(dp(8), 0, 0, 0) },
                params(0, -2).apply { weight = 1f },
            )
            menu.addView(item, params(-1, dp(44)))
        }
        entry("观看统计", 0, openStats)
        menu.addView(View(activity).apply { setBackgroundColor(TvStyle.outline) }, params(-1, dp(1)))
        entry("设置", 1, openSettings)
        popup.contentView = menu
        popup.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        popup.width = dp(116)
        popup.height = -2
        popup.isOutsideTouchable = true
        popup.isFocusable = true
        popup.elevation = dp(9).toFloat()
        popup.isClippingEnabled = false
        popup.showAsDropDown(anchor, dp(6), -dp(38), Gravity.END)
    }

    private fun buildPhone() {
        setBackgroundColor(paper)
        val header = row().apply { setPadding(dp(16), dp(26), dp(16), dp(4)) }
        header.addView(phoneBack { exit() }, params(dp(44), dp(44)))
        header.addView(label("排行榜", 24f, ink).apply { typeface = TvType.strong }, params(0, -2).apply { weight = 1f; leftMargin = dp(12) })
        lateinit var moreButton: View
        moreButton = phoneDots { showPhoneMenu(moreButton) }
        header.addView(moreButton, params(dp(44), dp(44)))
        addView(header)

        phoneTabs = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(16), dp(6), dp(16), dp(8))
        }
        val tabScroll = HorizontalScrollView(activity).apply {
            isHorizontalScrollBarEnabled = false
            addView(phoneTabs)
        }
        addView(tabScroll, params(-1, dp(54)))
        RankBoard.entries.forEach { board ->
            val tab = label(phoneBoardName(board), 14f, ink).apply {
                gravity = Gravity.CENTER
                setPadding(dp(16), dp(8), dp(16), dp(8))
                isClickable = true
                setOnClickListener {
                    if (state.board == board) return@setOnClickListener
                    state.select(board)
                    markPhoneTabs()
                    render()
                    maybeRefresh(board)
                }
            }
            phoneTabs.addView(tab, params(-2, dp(38)).apply { rightMargin = dp(8) })
        }
        phoneNotice = label("正在读取榜单…", 12f, TvStyle.muted).apply {
            setPadding(dp(18), dp(2), dp(18), dp(6))
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        addView(phoneNotice)
        phoneScroll = ScrollView(activity).apply { isVerticalScrollBarEnabled = false }
        phoneList = LinearLayout(activity).apply {
            orientation = VERTICAL
            setPadding(dp(16), 0, dp(16), dp(92))
        }
        phoneScroll.addView(phoneList)
        addView(phoneScroll, params(-1, 0).apply { weight = 1f })
        phoneReady = true
        markPhoneTabs()
    }

    private fun phoneBoardName(board: RankBoard) =
        when (board) {
            RankBoard.ALL -> "热播榜"
            RankBoard.REAL -> "真人剧"
            RankBoard.COMIC -> "漫剧"
            RankBoard.AI -> "AI剧"
            RankBoard.NEW -> "新剧榜"
        }

    private fun markPhoneTabs() {
        if (!phoneReady) return
        RankBoard.entries.forEachIndexed { index, board ->
            val tab = phoneTabs.getChildAt(index) as? TextView ?: return@forEachIndexed
            val selected = state.board == board
            tab.isSelected = selected
            tab.setTextColor(if (selected) TvStyle.onAccent else TvStyle.text)
            tab.background =
                TvStyle.shape(
                    activity,
                    if (selected) TvStyle.selection else TvStyle.surface,
                    if (selected) Color.TRANSPARENT else TvStyle.outline,
                    TvStyle.RADIUS_FULL,
                )
            tab.text = phoneBoardName(board) + if (state.isRefreshing(board)) " …" else ""
        }
    }

    private fun renderPhone() {
        if (!phoneReady) return
        markPhoneTabs()
        phoneList.removeAllViews()
        val snapshot = state.snapshots[state.board]
        phoneNotice.text =
            snapshot?.let {
                val day = Regex("[0-9]+月[0-9]+日").find(it.ranking.updatedText)?.value
                listOfNotNull(day, "共 ${it.items.size} 部").joinToString(" · ")
            } ?: "正在读取榜单…"
        val all = snapshot?.filtered(state.topic).orEmpty()
        if (all.isEmpty()) {
            phoneList.addView(
                label(if (snapshot == null) "正在准备榜单，请稍候…" else "本榜暂无作品", 15f, TvStyle.muted).apply {
                    setPadding(dp(8), dp(24), dp(8), dp(24))
                },
            )
            return
        }
        all.forEachIndexed { index, item ->
            val rank = snapshot?.ranking?.positions?.get(item.id)?.rank ?: (index + 1)
            phoneList.addView(phoneRankRow(item, rank))
        }
    }

    private fun phoneRankRow(item: Series, rank: Int): View {
        val line = row().apply {
            setPadding(dp(2), dp(8), dp(2), dp(8))
            isClickable = true
            setOnClickListener { open(item) }
        }
        val rankColor =
            when (rank) {
                1 -> Color.rgb(214, 162, 75)
                2 -> Color.rgb(143, 143, 143)
                3 -> Color.rgb(184, 122, 75)
                else -> Color.rgb(182, 174, 162)
            }
        line.addView(
            label("$rank", 21f, rankColor).apply {
                gravity = Gravity.CENTER
                typeface = TvType.strong
            },
            params(dp(38), -1),
        )
        val coverBox = FrameLayout(activity).apply {
            clipToOutline = true
            background = TvStyle.shape(activity, TvStyle.raised, TvStyle.outline, TvStyle.RADIUS_S)
        }
        coverBox.addView(label(item.title.take(1), 18f, TvStyle.muted).apply { gravity = Gravity.CENTER }, FrameLayout.LayoutParams(-1, -1))
        val image = ImageView(activity).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        if (item.cover.isNotBlank()) cover(image, item.cover)
        coverBox.addView(image, FrameLayout.LayoutParams(-1, -1))
        line.addView(coverBox, params(dp(78), dp(104)))
        val info = LinearLayout(activity).apply {
            orientation = VERTICAL
            setPadding(dp(12), dp(2), 0, dp(2))
        }
        info.addView(
            label(item.title, 16f, TvStyle.text).apply {
                typeface = TvType.strong
                maxLines = 2
                ellipsize = android.text.TextUtils.TruncateAt.END
            },
        )
        val tags = item.tags.split(" · ").filter(String::isNotBlank).take(2).joinToString(" · ")
        if (tags.isNotBlank()) info.addView(label(tags, 11f, soft).apply { setPadding(0, dp(4), 0, 0); maxLines = 1 })
        val heat = item.id.let { state.snapshots[state.board]?.ranking?.positions?.get(it)?.heat }.orEmpty()
        info.addView(
            label(heat.ifBlank { item.badge.ifBlank { "红果短剧" } }, 13f, TvStyle.accent).apply {
                setPadding(0, dp(7), 0, 0)
            },
        )
        line.addView(info, params(0, -2).apply { weight = 1f })
        return line
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.UNSPECIFIED) {
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            return
        }
        val viewport = MeasureSpec.getSize(heightMeasureSpec)
        super.onMeasure(
            widthMeasureSpec,
            MeasureSpec.makeMeasureSpec(viewport + headerOffset, MeasureSpec.EXACTLY),
        )
        setMeasuredDimension(measuredWidth, viewport)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b + headerOffset)
        scrollTo(0, headerOffset)
    }

    private fun resetHeaderOffset() {
        val changed = headerOffset != 0
        headerOffset = 0
        if (scrollY != 0) scrollTo(0, 0)
        if (changed) requestLayout()
    }

    private fun updateHeaderOffset(
        position: Int = browser?.grid?.selectedItemPosition?.coerceAtLeast(0) ?: 0
    ) {
        val list = browser ?: return
        if (resetting) {
            if (position > 0) resetting = false else return
        }
        val header = getChildAt(0).height + getChildAt(1).height + subtitle.height
        if (header <= 0) return
        val cardHeight = list.grid.getChildAt(0)?.height ?: 0
        if (browseStep == 0 && cardHeight > 0) browseStep = cardHeight + dp(10)
        val step = if (browseStep > 0) browseStep else dp(180) + dp(10)
        val row = position / 6
        val offset =
            if (row > 0) minOf(header, row * step)
            else if (list.grid.hasFocus() && cardHeight > 0 && height > 0) {
                val nonGrid = (list.height - list.grid.height).coerceAtLeast(0)
                val baseGrid = height - header - nonGrid
                (cardHeight + dp(6) - baseGrid).coerceIn(0, header)
            } else 0
        if (headerOffset != offset) {
            headerOffset = offset
            if (offset == 0 && scrollY != 0) scrollTo(0, 0)
            requestLayout()
        }
    }

    override fun requestChildFocus(child: View, focused: View) {
        if (child !== body) resetHeaderOffset()
        super.requestChildFocus(child, focused)
    }

    private fun markControls() {
        if (phone) {
            markPhoneTabs()
            return
        }
        RankBoard.entries.forEachIndexed { i, b ->
            controls[i].isSelected = state.board == b
            controls[i].text = b.label + if (state.isRefreshing(b)) " …" else ""
            controls[i].setTextColor(if (state.board == b) TvStyle.accent else TvStyle.text)
            controls[i].background = TvStyle.card(activity, controls[i].hasFocus(), state.board == b)
        }
        refreshButton.text = if (state.isRefreshing(state.board)) "读取中…" else "刷新"
        heading.text = if (state.board == RankBoard.NEW) "新剧榜" else "${state.board.label}热播榜"
    }

    fun start(force: Boolean, focusNav: Boolean) {
        if (phone) {
            if (focusNav) nav[2].requestFocus()
            render()
            maybeRefresh(state.board, force = force && !state.isFresh(state.board))
            phoneScroll.scrollTo(0, 0)
            return
        }
        if (focusNav) nav[2].requestFocus() else controls[state.board.ordinal].requestFocus()
        // 进入页面时 TTL 内的缓存直接展示；是否续期由状态机判断，不做模态等待。
        maybeRefresh(state.board, force = force && !state.isFresh(state.board))
        if (!state.isRefreshing(state.board) && !focusNav && state.selectedId.isNotEmpty()) {
            browser?.enter()
            post { if (!closed) updateHeaderOffset() }
        } else {
            resetHeaderOffset()
        }
    }

    fun backToTop() {
        if (phone) {
            phoneScroll.scrollTo(0, 0)
            return
        }
        resetting = true
        headerOffset = 0
        scrollTo(0, 0)
        browser?.resetToTop()
        state.selectedId =
            state.snapshots[state.board]?.filtered(state.topic)?.firstOrNull()?.id.orEmpty()
        requestLayout()
        post {
            if (!closed && browser?.grid?.hasFocus() != true) {
                resetting = false
                resetHeaderOffset()
            }
        }
    }

    fun close() {
        if (closed) return
        closed = true
        browser?.close()
        browser = null
    }

    /** 单一入口：按 TTL 决定是否拉取当前/目标榜单；同榜在途自动去重，跨榜并行。 */
    private fun maybeRefresh(target: RankBoard, force: Boolean = false) {
        if (!force && state.isFresh(target)) return
        if (!state.beginRefresh(target)) {
            markControls()
            return
        }
        markControls()
        if (target == state.board) {
            if (!phone) refreshButton.text = "读取中…"
            // 旧榜单继续展示（若有），render 会为静默续期补上状态提示。
            render()
            if (state.snapshots[target] == null)
                subtitle.text = "正在读取完整榜单，题材筛选将覆盖全部已返回作品…"
        }
        load(target) { snapshot, error ->
            state.endRefresh(target, snapshot)
            markControls()
            if (target != state.board) return@load // 其他榜的后台完成只更新按钮状态
            if (!phone) refreshButton.text = "刷新"
            if (snapshot != null) {
                if (state.topic !in snapshot.topics) state.topic = ""
                render()
            } else {
                render()
                if (state.snapshots[target] == null) {
                    body.removeAllViews()
                    body.addView(
                        label("暂时无法读取榜单，请按右上方刷新重试", 17f, TvStyle.muted).apply {
                            setPadding(dp(16), dp(30), 0, 0)
                        }
                    )
                }
                subtitle.text =
                    if (state.snapshots[target] != null) "本次更新失败，保留上次榜单 · ${error.orEmpty()}"
                    else "读取失败 · ${error.orEmpty()} · 按右上方刷新重试"
            }
        }
    }

    private fun chooseTopic() {
        val snapshot = state.snapshots[state.board] ?: return
        val values = listOf("") + snapshot.topics
        val labels =
            values.map {
                if (it.isEmpty()) "全部题材 · ${snapshot.items.size} 部"
                else "$it · ${snapshot.filtered(it).size} 部"
            }
        tools.chooseGrid(
            "${state.board.label}热播榜 · 选择题材",
            labels,
            values.indexOf(state.topic),
            filterButton,
        ) { i ->
            state.filter(values[i])
            render()
        }
    }

    private fun render() {
        if (phone) {
            renderPhone()
            return
        }
        val enterRows = browser?.grid?.hasFocus() == true
        browser?.close()
        body.removeAllViews()
        if (!enterRows) resetHeaderOffset()
        val snapshot = state.snapshots[state.board]
        filterButton.text = if (state.topic.isBlank()) "筛选题材" else "题材：${state.topic}"
        filterButton.isEnabled = snapshot != null
        val all = snapshot?.filtered(state.topic).orEmpty()
        subtitle.text =
            snapshot?.let {
                "${it.ranking.updatedText.ifBlank { "来源：红果官网热播榜" }}  ·  ${it.items.size} 部${if(state.topic.isNotEmpty()) "  ·  ${state.topic} ${all.size} 部（保留原榜名次）" else "  ·  筛选覆盖本榜全部作品"}"
            } ?: "选择榜单，发现下一部好剧"
        // 静默续期：旧榜单继续展示，只在状态行末尾提示后台更新。
        if (snapshot != null && state.isRefreshing(state.board))
            subtitle.text = subtitle.text.toString() + "  ·  正在后台更新…"
        if (all.isEmpty()) {
            browser = null
            resetHeaderOffset()
            body.addView(
                label(
                    if (snapshot == null) "正在准备榜单，请稍候…" else "本榜暂无符合条件的作品，可切换题材",
                    17f,
                    TvStyle.muted,
                )
            )
            controls.forEach { it.nextFocusDownId = it.id }
            return
        }
        val saved = state.selectedId
        lateinit var list: ContinuousCatalogView
        list =
            ContinuousCatalogView(
                activity,
                if (activity.touchUi()) UiScale.phoneColumns(activity)
                else UiScale.tvColumns(activity),
                controls[state.board.ordinal],
                { item, recycled ->
                    val card = recycled as? CatalogPosterCard ?: CatalogPosterCard(activity)
                    card.show(item, snapshot?.ranking?.positions?.get(item.id))
                    cover(card.image, item.cover)
                    card
                },
                { state.selectedId = it.id },
                {
                    state.selectedId = it.id
                    open(it)
                },
                { item, anchor ->
                    state.selectedId = item.id
                    more(item, anchor)
                },
                {},
            )
        list.onBrowsePosition = { position -> updateHeaderOffset(position) }
        list.onGridFocus = { focused ->
            if (focused) {
                resetting = false
                updateHeaderOffset()
            } else if (resetting || list.grid.selectedItemPosition < 6 || !hasFocus()) {
                resetHeaderOffset()
            }
        }
        list.setSideEntry(nav[2])
        browser = list
        body.addView(list, params(-1, 0).apply { weight = 1f })
        list.show(
            all,
            false,
            saved.takeIf { it.isNotBlank() }?.let { ContinuousCatalogView.Position(it, 0) },
        )
        controls.forEach { it.nextFocusDownId = list.grid.id }
        if (enterRows) {
            list.enter()
            post { if (!closed) updateHeaderOffset() }
        }
    }
}
