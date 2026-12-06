// SPDX-License-Identifier: GPL-3.0-only
package com.hongguotv.nativeapp

// 找剧页面的界面辅助组件；与遥控器三栏搜索入口配合使用。

import android.app.AlertDialog
import android.content.Context
import android.view.View
import android.widget.*
import com.hongguotv.core.*

/** Server-defined filter groups; each row selects one condition and rows combine on the server. */
internal class DiscoveryScreen(
    context: Context,
    private val state: DiscoveryBrowserState,
    private val upper: View,
    private val cover: (ImageView, String) -> Unit,
    private val open: (Series) -> Unit,
    private val more: (Series, View) -> Unit,
    private val fetch:
        (DiscoverySelection, DiscoveryCursor?, (FilteredDiscoveryPage?, Throwable?) -> Unit) -> Unit,
    /** 手机从发现页分区进来时用的返回：回到发现页。电视端传 null。 */
    private val exit: (() -> Unit)? = null,
    /** 手机状态栏避让高度；0 表示由外层负责。 */
    private val topInset: Int = 0,
) : LinearLayout(context) {
    private val types = LinearLayout(context)
    private val title = TvTextView(context)
    private lateinit var header: LinearLayout
    private val groups = LinearLayout(context).apply { orientation = VERTICAL }
    private val scroll =
        ScrollView(context).apply {
            isFillViewport = false
            isVerticalScrollBarEnabled = false
            addView(groups)
        }
    private val summary =
        TvTextView(context).apply {
            textSize = UiType.snap(12f)
            setTextColor(TvStyle.muted)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
    private val controls = linkedMapOf<Pair<String, String>, TextView>()
    private val strips = linkedMapOf<String, HorizontalScrollView>()
    private val toggle =
        button("收起筛选") {
            expand(!state.expanded)
            toggleFocus()
        }
    private val reset =
        button("重置") {
            // 分区是从发现页带进来的，不算"筛选条件"；重置只清主题/设定/年份这些。
            val genre = state.selection.values["genre"].orEmpty()
            change(if (genre.isEmpty()) DiscoverySelection() else DiscoverySelection(mapOf("genre" to genre)))
        }
    private val refresh = button("刷新") { request(null) }
    private val emptyState = TvEmptyState(context, "正在加载剧目", "稍候，即可按类型浏览")
    private val browser: ContinuousCatalogView
    private var filterDialog: AlertDialog? = null
    private var loading = false
    private var closed = false
    private var headerOffset = 0
    private var browseStep = state.browseStep
    private var restoring = true
    private var resetting = false
    private var serial = 0
    var navigationChanged: (() -> Unit)? = null

    /** 分区（真人剧/漫剧/AI 剧）变了就通知外面改标题；重置成"全部类型"时传空。 */
    var genreChanged: ((String?) -> Unit)? = null

    private fun dp(n: Int) = (n * resources.displayMetrics.density).toInt()

    /**
     * 从发现页某个分区点「查看全部 / 分区标题」进来时，标题就是那个分区名（真人剧/漫剧/AI 剧），
     * 不能再写死成"找剧"——那样点进去一头雾水，不知道自己在看哪一类。
     */
    fun setTitle(text: String?) {
        title.text = text?.takeIf { it.isNotBlank() } ?: "找剧"
    }

    init {
        val restoredOffset = state.headerOffset
        orientation = VERTICAL
        val phone = context.touchUi()
        // 电视首屏默认收起筛选，先把六列海报多露几行；需要精细筛选时按“展开筛选”。
        // 筛选默认收起：进来先看海报，要筛再展开。手机和电视一致。
        state.expanded = false
        if (phone) setPadding(dp(16), topInset + dp(4), dp(16), 0)
        val bar = LinearLayout(context).apply { gravity = android.view.Gravity.CENTER_VERTICAL }
        header = LinearLayout(context).apply {
            orientation = VERTICAL
            setBackgroundColor(TvStyle.background)
            setPadding(0, 0, 0, dp(8))
        }
        title.apply {
            text = "找剧"; textSize = UiType.snap(if (phone) 22f else 28f); setTextColor(TvStyle.text)
            typeface = TvType.strong
            setPadding(if (phone) dp(2) else 0, 0, 0, dp(8))
            gravity = android.view.Gravity.CENTER_VERTICAL
        }
        if (phone) {
            // 手机是从发现页分区（真人剧/漫剧/AI 剧）点进来的二级页：必须自带返回，
            // 不能只留一个孤立标题，用户会找不到回发现页的路。
            val top = LinearLayout(context).apply {
                orientation = HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL
            }
            val back =
                ImageView(context).apply {
                    id = View.generateViewId()
                    setImageDrawable(TvGlyph(30, dp(20), TvStyle.text))
                    scaleType = ImageView.ScaleType.CENTER
                    background = TvStyle.glass(context, radius = TvStyle.RADIUS_FULL)
                    isFocusable = true
                    isClickable = true
                    contentDescription = "返回发现页"
                    setOnClickListener {
                        val action = exit
                        if (action != null) action() else (context as? android.app.Activity)?.onBackPressed()
                    }
                }
            top.addView(back, LayoutParams(dp(36), dp(36)).apply { rightMargin = dp(10) })
            top.addView(title, LayoutParams(0, -2, 1f))
            header.addView(top, LayoutParams(-1, -2))
        } else {
            header.addView(title)
        }
        if (phone) {
            // 手机上不再摆"全部类型 / 真人剧 / 漫剧 / AI 剧"那一行：分区在发现页选，
            // 进来只做筛选。"展开筛选 / 重置"左对齐贴在标题下，和分区名同一条竖线。
            val quick = LinearLayout(context).apply {
                gravity = android.view.Gravity.START or android.view.Gravity.CENTER_VERTICAL
            }
            listOf(toggle, reset).forEach { quick.addView(it) }
            header.addView(quick, LayoutParams(-1, -2))
        } else {
            // 电视上"真人剧 / 漫剧 / AI 剧"是选剧的第一层入口，必须自己占一行、做大，
            // 不能跟主题、设定这些筛选条件挤成一排小胶囊——遥控器根本点不准。
            types.setPadding(0, dp(4), 0, dp(6))
            header.addView(types, LayoutParams(-1, -2))
            bar.gravity = android.view.Gravity.END or android.view.Gravity.CENTER_VERTICAL
            bar.addView(toggle)
            bar.addView(reset)
            bar.addView(refresh)
            header.addView(bar)
        }
        addView(header)
        addView(scroll, LayoutParams(-1, dp(200)))
        summary.setPadding(0, dp(8), 0, dp(8))
        addView(summary)
        browser =
            ContinuousCatalogView(
                context,
                if (context.touchUi()) UiScale.phoneColumns(context)
                else UiScale.tvColumns(context),
                toggle,
                { item, recycled ->
                    (recycled as? CatalogPosterCard ?: CatalogPosterCard(context)).apply {
                        show(item)
                        cover(image, item.cover)
                    }
                },
                { item -> state.position = item.id to 0 },
                open,
                more,
                { if (!loading) request(state.next) },
            )
        browser.onBrowsePosition = { position -> updateHeaderOffset(position) }
        browser.onGridFocus = { focused ->
            if (focused) {
                resetting = false
                updateHeaderOffset()
            } else if (resetting || browser.grid.selectedItemPosition < 5 || !hasFocus()) {
                resetHeaderOffset()
            }
        }
        browser.useRemoteNavigation()
        // 手机是触屏：底部「已加载 N 部 · 向下浏览继续加载」会压在最后一排海报上，
        // 且这一页本来就靠滑动续页，直接把统计行收起来，只保留滚动加载。
        if (phone) browser.useTouchPresentation()
        addView(browser, LayoutParams(-1, 0, 1f))
        addView(emptyState, LayoutParams(-1, 0, 1f))
        renderFilters()
        showItems()
        expand(state.expanded)
        headerOffset = restoredOffset
        post {
            if (!closed) {
                scroll.scrollTo(0, state.filterVerticalOffset)
                restoring = false
                requestLayout()
            }
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        groups.measure(
            widthMeasureSpec,
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        val height =
            minOf(
                groups.measuredHeight,
                minOf(dp(260), (View.MeasureSpec.getSize(heightMeasureSpec) * .48f).toInt()),
            )
        if (scroll.layoutParams.height != height)
            scroll.layoutParams = scroll.layoutParams.apply { this.height = height }
        val viewport = View.MeasureSpec.getSize(heightMeasureSpec)
        super.onMeasure(
            widthMeasureSpec,
            View.MeasureSpec.makeMeasureSpec(viewport + headerOffset, View.MeasureSpec.EXACTLY),
        )
        setMeasuredDimension(measuredWidth, viewport)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b + headerOffset)
        scrollTo(0, headerOffset)
        // 整页被向上滚动后，把筛选头钉回原位，避免上一排卡片从透明区域下面透出来。
        if (::header.isInitialized) header.translationY = headerOffset.toFloat()
    }

    private fun resetHeaderOffset() {
        val changed = headerOffset != 0
        headerOffset = 0
        state.headerOffset = 0
        if (scrollY != 0) scrollTo(0, 0)
        if (changed) requestLayout()
    }

    private fun updateHeaderOffset(
        position: Int = browser.grid.selectedItemPosition.coerceAtLeast(0)
    ) {
        if (restoring) return
        if (resetting) {
            if (position > 0) resetting = false else return
        }
        val header = getChildAt(0).height + scroll.height + summary.height
        if (header <= 0) return
        val cardHeight = browser.grid.getChildAt(0)?.height ?: 0
        if (browseStep == 0 && cardHeight > 0) browseStep = cardHeight + dp(10)
        val step = if (browseStep > 0) browseStep else dp(180) + dp(10)
        val row = position / browser.grid.numColumns.coerceAtLeast(1)
        val offset =
            if (!state.expanded) 0
            else if (row > 0) minOf(header, row * step)
            else if (browser.grid.hasFocus() && cardHeight > 0 && height > 0) {
                val nonGrid = (browser.height - browser.grid.height).coerceAtLeast(0)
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
        if (child !== browser) resetHeaderOffset()
        super.requestChildFocus(child, focused)
    }

    private fun button(label: String, chosen: () -> Boolean = { false }, action: () -> Unit) =
        TvTextView(context).apply {
            id = View.generateViewId()
            text = label
            textSize = UiType.CAPTION
            includeFontPadding = false
            maxLines = 1
            isFocusable = !context.touchUi()
            isClickable = true
            setPadding(dp(10), dp(6), dp(10), dp(6))
            minHeight = dp(if (context.touchUi()) PhoneKit.CHIP_HEIGHT else 32)
            fun paint() {
                val selected = chosen()
                isSelected = selected
                // 手机与排行榜、首页共用同一套胶囊：选中实心强调色 + 白字。
                if (context.touchUi()) {
                    PhoneKit.paintChip(this, selected, focused = hasFocus())
                } else {
                    setTextColor(if (selected) TvStyle.accent else TvStyle.text)
                    background = TvStyle.card(context, hasFocus(), selected)
                }
            }
            setOnFocusChangeListener { _, _ -> paint() }
            setOnClickListener { action() }
            paint()
        }

    private fun toggleFocus() {
        toggle.requestFocus()
    }

    private fun expand(value: Boolean) {
        headerOffset = 0
        scrollTo(0, 0)
        requestLayout()
        state.expanded = value
        scroll.visibility = if (value) VISIBLE else GONE
        toggle.text = if (value) "收起筛选" else "展开筛选"
        val target =
            if (value)
                controls.entries.firstOrNull { it.key.first != "genre" }?.value?.id
                    ?: browser.grid.id
            else browser.grid.id
        (types.getChildAt(0) as? LinearLayout)?.let { row ->
            for (i in 0 until row.childCount) row.getChildAt(i).nextFocusDownId = target
        }
        controls.filterKeys { it.first == "genre" }.values.forEach { it.nextFocusDownId = target }
        listOf(toggle, reset, refresh).forEach { it.nextFocusDownId = target }
    }

    private fun renderFilters() {
        val focused = controls.entries.firstOrNull { it.value.hasFocus() }?.key
        controls.clear()
        strips.clear()
        types.removeAllViews()
        groups.removeAllViews()
        val available = canonicalGroups(state.groups)
        available.forEach { group ->
            val row = LinearLayout(context).apply { gravity = android.view.Gravity.CENTER_VERTICAL }
            // 电视上「类型」是选剧的第一层入口（真人剧 / 漫剧 / AI 剧），单独给个
            // "分类"标题，别和主题/设定这些细分条件混成一片，遥控器才找得到。
            val genreRow = group.type == "genre" && !context.touchUi()
            if (group.type != "genre" || genreRow)
                row.addView(
                    TvTextView(context).apply {
                        text = if (genreRow) "分类" else group.label
                        textSize = UiType.snap(if (genreRow) 15f else 12f)
                        setTextColor(if (genreRow) TvStyle.text else TvStyle.muted)
                        if (genreRow) typeface = TvType.strong
                    },
                    LayoutParams(dp(if (genreRow) 54 else 40), -2),
                )
            val choices = LinearLayout(context)
            val all = DiscoveryFilter("", "全部")
            val options = listOf(all) + group.options
            // 手机没有横向遥控焦点，条件全部铺在可横向滑动的条里，不再折叠成“全部·N项”。
            val phone = context.touchUi()
            val budget =
                if (phone) Int.MAX_VALUE / 2
                else (resources.displayMetrics.widthPixels - dp(320)).coerceAtLeast(dp(180))
            var used = 0
            val visibleOptions = options.takeWhile { option ->
                val probe = button(option.label) {}
                probe.measure(MeasureSpec.UNSPECIFIED, MeasureSpec.UNSPECIFIED)
                used += probe.measuredWidth + dp(8)
                used <= budget
            }.toMutableList()
            val overflow = visibleOptions.size < options.size && group.type != "genre"
            if (!overflow) { visibleOptions.clear(); visibleOptions.addAll(options) }
            val current = state.selection.values[group.type].orEmpty()
            options.firstOrNull { it.id == current }?.let { selected ->
                if (overflow && selected !in visibleOptions) {
                    if (visibleOptions.size > 1) visibleOptions.removeAt(visibleOptions.lastIndex)
                    visibleOptions.add(selected)
                }
            }
            visibleOptions.forEach { option ->
                val chip =
                    button(
                            if (group.type == "genre" && option.id.isEmpty()) "全部类型"
                            else option.label,
                            { state.selection.values[group.type].orEmpty() == option.id },
                        ) {
                            if (state.selection.values[group.type].orEmpty() != option.id)
                                change(
                                    state.selection.choose(group.type, option.id),
                                    group.type to option.id,
                                )
                        }
                        .apply {
                            if (group.type != "genre" && !context.touchUi()) {
                                minHeight = dp(32)
                                setPadding(dp(8), dp(4), dp(8), dp(4))
                            }
                            if (group.type == "genre" && !context.touchUi()) {
                                // 大分类：字号和热区都放大，遥控器一眼看到、一按就中。
                                textSize = UiType.snap(17f)
                                minHeight = dp(42)
                                minWidth = dp(96)
                                gravity = android.view.Gravity.CENTER
                                setPadding(dp(20), dp(8), dp(20), dp(8))
                                typeface = TvType.strong
                            }
                        }
                controls[group.type to option.id] = chip
                choices.addView(chip, LayoutParams(-2, -2).apply { rightMargin = dp(6) })
            }
            val strip =
                HorizontalScrollView(context).apply {
                    isHorizontalScrollBarEnabled = false
                    isFocusable = false
                    addView(choices)
                }
            strips[group.type] = strip
            strip.post {
                if (!closed) {
                    val selected =
                        controls[group.type to state.selection.values[group.type].orEmpty()]
                    var offset = state.filterOffsets[group.type] ?: 0
                    if (
                        selected != null &&
                            (selected.left < offset || selected.right > offset + strip.width)
                    )
                        offset = (selected.left - strip.width / 3).coerceAtLeast(0)
                    strip.scrollTo(offset, 0)
                }
            }
            row.addView(strip, LayoutParams(0, -2, 1f))
            if (overflow) {
                val expand = button("全部 · ${group.options.size} 项 ›") { showAllFilters(group) }
                controls[group.type to "__all_options__"] = expand
                row.addView(expand, LayoutParams(-2, -2).apply { leftMargin = dp(8) })
            }
            if (group.type == "genre") {
                // 手机不显示类型这条（已在发现页分区里选过）；电视单独一整行给遥控器切类型。
                if (!context.touchUi())
                    types.addView(row, LayoutParams(-1, -2).apply { bottomMargin = dp(10) })
            } else groups.addView(row, LayoutParams(-1, -2).apply { bottomMargin = dp(3) })
        }
        val rows =
            available.map { group ->
                controls.filterKeys { it.first == group.type }.values.toList()
            }
        rows.forEachIndexed { rowIndex, row ->
            row.forEachIndexed { index, chip ->
                chip.nextFocusLeftId = row.getOrNull(index - 1)?.id ?: chip.id
                chip.nextFocusRightId =
                    row.getOrNull(index + 1)?.id ?: if (rowIndex == 0) toggle.id else chip.id
                chip.nextFocusUpId =
                    rows
                        .getOrNull(rowIndex - 1)
                        ?.let { previous ->
                            previous.getOrElse(index.coerceAtMost(previous.lastIndex)) { entry() }
                        }
                        ?.id ?: chip.id
                chip.nextFocusDownId =
                    rows
                        .getOrNull(rowIndex + 1)
                        ?.let { next ->
                            next.getOrElse(index.coerceAtMost(next.lastIndex)) { toggle }
                        }
                        ?.id ?: browser.grid.id
            }
        }
        listOf(toggle, reset, refresh).forEach { it.nextFocusUpId = it.id }
        toggle.nextFocusLeftId = rows.firstOrNull()?.lastOrNull()?.id ?: upper.id
        toggle.nextFocusRightId = reset.id
        reset.nextFocusLeftId = toggle.id
        reset.nextFocusRightId = refresh.id
        refresh.nextFocusLeftId = reset.id
        expand(state.expanded)
        focused?.let { controls[it]?.requestFocus() }
        navigationChanged?.invoke()
    }

    /** TV/盒子筛选接口只回“漫剧/短剧”两项时，补齐真人剧和 AI 剧，避免发现页只剩两类。 */
    private fun canonicalGroups(groups: List<DiscoveryGroup>): List<DiscoveryGroup> {
        val canonicalTypes =
            listOf(
                DiscoveryFilter("short_play", "真人剧"),
                DiscoveryFilter("comic_series", "漫剧"),
                DiscoveryFilter("ai_series", "AI剧"),
            )
        if (groups.isEmpty()) return listOf(DiscoveryGroup("genre", "类型", canonicalTypes))
        val genre = groups.firstOrNull { it.type == "genre" } ?: return groups
        val known = listOf(
            "short_play" to "真人剧",
            "comic_series" to "漫剧",
            "ai_series" to "AI剧",
        )
        val byId = genre.options.associateBy { it.id }.toMutableMap()
        // 官方接口把 short_play 叫“短剧”，TV 上统一成“真人剧”，与找剧/榜单一致。
        known.forEach { (id, label) -> byId[id] = DiscoveryFilter(id, label) }
        val ordered = known.mapNotNull { (id, _) -> byId.remove(id) }.toMutableList() + byId.values
        return groups.map { group ->
            if (group.type == "genre") group.copy(options = ordered) else group
        }
    }

    private fun showAllFilters(group: DiscoveryGroup) {
        filterDialog?.dismiss()
        val options = listOf(DiscoveryFilter("", "全部")) + group.options
        val panel = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(dp(20), dp(18), dp(20), dp(18))
            background = TvVisual.panel(context, modal = true)
        }
        panel.addView(TvTextView(context).apply {
            text = "${group.label} · 全部选项"
            textSize = UiType.snap(20f)
            setTextColor(TvStyle.text)
            setPadding(0, 0, 0, dp(16))
        })
        val grid = GridLayout(context).apply { columnCount = 4 }
        val cells = options.map { option ->
            button(option.label, { state.selection.values[group.type].orEmpty() == option.id }) {
                filterDialog?.dismiss()
                if (!closed && state.selection.values[group.type].orEmpty() != option.id)
                    change(state.selection.choose(group.type, option.id), group.type to option.id)
            }.also { cell ->
                cell.gravity = android.view.Gravity.CENTER
                grid.addView(cell, GridLayout.LayoutParams().apply {
                    width = dp(140)
                    height = dp(42)
                    setMargins(dp(4), dp(4), dp(4), dp(4))
                })
            }
        }
        cells.forEachIndexed { index, cell ->
            cell.nextFocusLeftId = cells.getOrNull(index - 1)?.takeIf { index % 4 != 0 }?.id ?: cell.id
            cell.nextFocusRightId = cells.getOrNull(index + 1)?.takeIf { index % 4 != 3 }?.id ?: cell.id
            cell.nextFocusUpId = cells.getOrNull(index - 4)?.id ?: cell.id
            cell.nextFocusDownId = cells.getOrNull(index + 4)?.id ?: cell.id
        }
        panel.addView(ScrollView(context).apply { addView(grid) }, LayoutParams(-1, -2))
        val dialog = AlertDialog.Builder(context).setView(panel).create()
        filterDialog = dialog
        dialog.setOnDismissListener {
            if (filterDialog === dialog) filterDialog = null
            if (!closed) controls[group.type to "__all_options__"]?.requestFocus()
        }
        dialog.show()
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
        dialog.window?.setLayout(minOf(dp(640), resources.displayMetrics.widthPixels - dp(24)), minOf(dp(420), (resources.displayMetrics.heightPixels * .85f).toInt()))
        cells[options.indexOfFirst { it.id == state.selection.values[group.type].orEmpty() }.coerceAtLeast(0)].requestFocus()
    }

    private fun showItems() {
        browser.show(
            state.items,
            state.next != null,
            state.position?.let { ContinuousCatalogView.Position(it.first, it.second) },
        )
        browser.visibility = if (state.loaded) VISIBLE else GONE
        emptyState.visibility = if (state.loaded) GONE else VISIBLE
        val line = selectionSummary()
        summary.text = line
        summary.visibility = if (line.isBlank()) GONE else VISIBLE
    }

    private fun selectionSummary(): String {
        val entries =
            if (context.touchUi()) state.selection.values.filterKeys { it != "genre" }
            else state.selection.values
        val selected =
            entries
                .map { (type, id) ->
                    val group = state.groups.firstOrNull { it.type == type }
                    "${group?.label ?: DiscoverySelection.labels[type]}：${group?.options?.firstOrNull { it.id==id }?.label ?: id}"
                }
                .joinToString(" · ")
        // 手机上没有任何筛选条件时不再写"全部类型 · 全部条件"：标题已经说明分区，
        // 这句话只是噪音，占掉一行还让海报往下掉。
        if (context.touchUi()) return selected
        return selected.ifEmpty { "全部类型 · 全部条件" }
    }

    private fun change(selection: DiscoverySelection, focus: Pair<String, String>? = null) {
        browseStep = 0
        state.browseStep = 0
        if (focus?.first == "genre" || selection.values.isEmpty()) {
            state.filterOffsets.clear()
            state.filterVerticalOffset = 0
        } else focus?.let { state.filterOffsets.remove(it.first) }
        state.selection = selection
        state.items = emptyList()
        state.next = null
        state.loaded = false
        state.position = null
        state.expanded = true
        if (focus?.first == "genre" || selection.values.isEmpty()) {
            genreChanged?.invoke(selection.values["genre"])
            state.groups = state.groups.filter { it.type == "genre" }
        }
        showItems()
        renderFilters()
        focus?.let { controls[it]?.requestFocus() }
        request(null)
    }

    private fun request(cursor: DiscoveryCursor?) {
        val ticket = ++serial
        loading = true
        emptyState.heading.text = "正在加载剧目"
        emptyState.description.text = "稍候，即可按类型浏览"
        refresh.text = "读取中…"
        summary.text = if (cursor == null) "正在按当前条件加载…" else "正在继续加载…"
        fetch(state.selection, cursor) { result, error ->
            if (closed || ticket != serial) return@fetch
            loading = false
            refresh.text = "刷新"
            if (result != null) {
                if (cursor == null) {
                    state.items = result.items
                    state.groups = result.groups
                    state.loaded = true
                    state.next = result.next
                    renderFilters()
                    showItems()
                } else {
                    val seen = state.items.mapTo(HashSet()) { it.id }
                    state.items = state.items + result.items.filter { seen.add(it.id) }
                    state.next = result.next
                    browser.append(result.items, result.next != null)
                    summary.text = selectionSummary()
                }
            } else if (cursor != null) {
                browser.fail(error)
                summary.text = "加载失败，已保留列表 · ${selectionSummary()}"
            } else {
                summary.text = "分类读取失败，请按刷新重试"
                if (!state.loaded) {
                    emptyState.heading.text = "暂时无法加载剧目"
                    emptyState.description.text = "请检查网络连接，再选择右上角刷新"
                }
            }
        }
    }

    fun entry(): View = controls["genre" to state.selection.values["genre"].orEmpty()] ?: toggle

    fun setSideEntry(view: View) { browser.setSideEntry(view) }

    fun backToTop() {
        resetting = true
        headerOffset = 0
        state.headerOffset = 0
        state.filterVerticalOffset = 0
        scroll.scrollTo(0, 0)
        scrollTo(0, 0)
        browser.resetToTop()
        state.position = state.items.firstOrNull()?.let { it.id to 0 }
        requestLayout()
        post {
            if (!closed && !browser.grid.hasFocus()) {
                resetting = false
                resetHeaderOffset()
            }
        }
    }

    fun start(focus: Boolean) {
        if (focus) {
            if (state.position != null && state.items.isNotEmpty()) browser.enter()
            else entry().requestFocus()
        }
        if (!state.loaded) request(null)
    }

    fun close() {
        if (closed) return
        state.headerOffset = headerOffset
        state.browseStep = browseStep
        state.filterVerticalOffset = scroll.scrollY
        strips.forEach { (type, strip) -> state.filterOffsets[type] = strip.scrollX }
        closed = true
        filterDialog?.dismiss()
        filterDialog = null
        serial++
        browser.capture()?.let { state.position = it.id to it.top }
        browser.close()
    }
}
