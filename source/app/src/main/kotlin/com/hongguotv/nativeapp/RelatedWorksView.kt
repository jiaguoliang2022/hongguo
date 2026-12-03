// SPDX-License-Identifier: GPL-3.0-only
package com.hongguotv.nativeapp

import android.app.AlertDialog
import android.content.Context
import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.widget.*
import com.hongguotv.core.RelatedWork
import kotlin.math.roundToInt

/** A remote-friendly, independently loaded strip below the episode grid. */
internal class RelatedWorksView(
    context: Context,
    private val upper: List<View>,
    private val loadCover: (ImageView, String) -> Unit,
    private val reserveLabel: (RelatedWork) -> String,
    private val open: (RelatedWork, View) -> Unit,
    private val reload: () -> Unit,
) : LinearLayout(context) {
    private var allDialog: AlertDialog? = null
    private var refreshButton: TextView? = null
    private val labels = mutableListOf<Pair<RelatedWork, TextView>>()

    private fun dp(n: Int) = (n * resources.displayMetrics.density).toInt()

    private fun label(value: String, size: Float = 15f) =
        TextView(context).apply {
            text = value
            textSize = UiType.snap(size)
            setTextColor(Color.WHITE)
            includeFontPadding = false
        }

    init {
        orientation = VERTICAL
        setPadding(0, dp(14), 0, dp(12))
        loading()
    }

    private fun reset(status: String, title: String = "全部季") {
        removeAllViews()
        labels.clear()
        val heading =
            LinearLayout(context).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
        heading.addView(label(title, 22f), LayoutParams(0, -2, 1f))
        val refresh =
            label("刷新", 15f).apply {
                id = View.generateViewId()
                isFocusable = true
                isFocusableInTouchMode = true
                setPadding(dp(14), dp(10), dp(14), dp(10))
                background = TvStyle.card(context, false)
                setOnFocusChangeListener { view, focused ->
                    view.background = TvStyle.card(context, focused)
                }
                setOnClickListener { reload() }
                nextFocusUpId = upper.lastOrNull()?.id ?: id
            }
        refreshButton = refresh
        heading.addView(refresh)
        addView(heading)
        if (status.isNotBlank())
            addView(
                label(status, 13f).apply {
                    setTextColor(Color.LTGRAY)
                    setPadding(0, dp(8), 0, dp(8))
                }
            )
        upper.takeLast(10).forEach { it.nextFocusDownId = refresh.id }
    }

    fun loading() {
        reset("正在加载相关作品…")
    }

    fun failed() {
        reset("相关作品暂时无法加载，可按刷新重试；当前剧集仍可正常观看。")
    }

    fun show(seasons: List<RelatedWork>, related: List<RelatedWork> = emptyList()) {
        val hasAny = seasons.isNotEmpty() || related.isNotEmpty()
        reset(
            if (!hasAny) "暂无同剧分季或相关作品" else "左右选择其他季；待上线作品可预约",
            if (seasons.isNotEmpty()) "全部季" else "相关作品",
        )
        var firstAll: TextView? = null
        var lastSeasonCard: View? = null
        var firstRelatedAll: TextView? = null
        if (seasons.isNotEmpty()) {
            val all = label("全部季 / 共 ${seasons.size} 季 ›").apply {
                id = View.generateViewId()
                isFocusable = true
                setPadding(dp(12), dp(10), dp(12), dp(10))
                background = TvStyle.card(context, false)
                setOnFocusChangeListener { v, focused -> v.background = TvStyle.card(context, focused) }
                setOnClickListener { showAll(seasons, this, "全部季") }
                nextFocusUpId = refreshButton?.id ?: id
            }
            addView(all)
            firstAll = all
            val cards = addStrip(seasons, all, all.nextFocusUpId)
            lastSeasonCard = cards.lastOrNull()
        }
        if (related.isNotEmpty()) {
            addView(label("相关作品 · 同 IP · 不同作者", 16f).apply {
                setTextColor(Color.LTGRAY)
                setPadding(0, dp(12), 0, dp(4))
            })
            val all = label("全部相关作品 / ${related.size} 项 ›").apply {
                id = View.generateViewId()
                isFocusable = true
                setPadding(dp(12), dp(10), dp(12), dp(10))
                background = TvStyle.card(context, false)
                setOnFocusChangeListener { v, focused -> v.background = TvStyle.card(context, focused) }
                setOnClickListener { showAll(related, this, "相关作品") }
                nextFocusUpId = lastSeasonCard?.id ?: refreshButton?.id ?: id
            }
            addView(all)
            if (firstAll == null) firstAll = all
            firstRelatedAll = all
            addStrip(related, all, all.nextFocusUpId)
        }
        lastSeasonCard?.nextFocusDownId = firstRelatedAll?.id ?: lastSeasonCard?.id ?: 0
        firstRelatedAll?.nextFocusDownId = firstRelatedAll?.id ?: 0
        refreshButton?.nextFocusDownId = firstAll?.id ?: refreshButton?.id ?: 0
        upper.takeLast(10).forEach { it.nextFocusDownId = firstAll?.id ?: it.id }
    }

    private fun addStrip(rows: List<RelatedWork>, allButton: TextView, focusUpId: Int): List<View> {
        allButton.nextFocusUpId = focusUpId
        val columns = if (context.touchUi()) UiScale.phoneColumns(context) else UiScale.tvColumns(context)
        val gap = dp(10)
        val cardWidth =
            ((resources.displayMetrics.widthPixels - dp(28) - gap * (columns - 1)) / columns)
                .coerceAtLeast(dp(80))
        val lines =
            LinearLayout(context).apply {
                orientation = VERTICAL
                setPadding(dp(2), dp(2), dp(2), dp(2))
            }
        addView(lines)
        val cards =
            rows.map { work ->
                val card =
                    LinearLayout(context).apply {
                        orientation = VERTICAL
                        id = View.generateViewId()
                        tag = work.series.id
                        isFocusable = true
                        isFocusableInTouchMode = true
                        contentDescription = work.series.title + "，" + work.label
                        setPadding(dp(5), dp(5), dp(5), dp(9))
                        background = TvStyle.card(context, false)
                    }
                val image =
                    ImageView(context).apply {
                        scaleType = ImageView.ScaleType.CENTER_CROP
                        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
                    }
                val posterHeight = ((cardWidth - dp(10)) / TvStyle.POSTER_ASPECT).roundToInt()
                card.addView(image, LayoutParams(-1, posterHeight))
                loadCover(image, work.series.cover)
                card.addView(
                    label(work.series.title, 14f).apply {
                        maxLines = 2
                        minLines = 2
                        ellipsize = android.text.TextUtils.TruncateAt.END
                    },
                    LayoutParams(-1, -2),
                )
                card.addView(label(work.season, 12f))
                val status = label(if (work.upcoming) reserveLabel(work) else "已上线 · 查看剧集", 12f)
                card.addView(status)
                labels += work to status
                card.setOnClickListener { open(work, card) }
                card.setOnFocusChangeListener { view, focused ->
                    view.background = TvStyle.card(context, focused)
                    if (focused) {
                        loadCover(image, work.series.cover)
                        view.requestRectangleOnScreen(
                            android.graphics.Rect(0, 0, view.width, view.height),
                            false,
                        )
                    }
                }
                card
            }
        val chunks = cards.chunked(columns)
        chunks.forEachIndexed { rowIndex, chunk ->
            val line =
                LinearLayout(context).apply {
                    orientation = HORIZONTAL
                    gravity = Gravity.TOP
                }
            chunk.forEachIndexed { columnIndex, card ->
                line.addView(
                    card,
                    LayoutParams(cardWidth, -2).apply {
                        rightMargin = if (columnIndex == chunk.lastIndex) 0 else gap
                    },
                )
            }
            lines.addView(line, LayoutParams(-1, -2))
        }
        chunks.forEachIndexed { rowIndex, chunk ->
            chunk.forEachIndexed { columnIndex, card ->
                card.nextFocusLeftId = chunk.getOrNull(columnIndex - 1)?.id ?: card.id
                card.nextFocusRightId = chunk.getOrNull(columnIndex + 1)?.id ?: card.id
                card.nextFocusUpId = chunks.getOrNull(rowIndex - 1)?.getOrNull(columnIndex)?.id ?: allButton.id
                card.nextFocusDownId =
                    chunks.getOrNull(rowIndex + 1)?.getOrNull(columnIndex)?.id
                        ?: chunks.getOrNull(rowIndex)?.getOrNull(columnIndex + 1)?.id
                        ?: card.id
            }
        }
        allButton.nextFocusDownId = cards.first().id
        return cards
    }

    private fun showAll(rows: List<RelatedWork>, anchor: View, title: String) {
        allDialog?.dismiss()
        val panel = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(dp(18), dp(18), dp(18), dp(18))
            background = TvVisual.panel(context, modal = true)
        }
        panel.addView(label("$title · ${rows.size} 项", 20f))
        val columns = if (context.touchUi()) UiScale.phoneColumns(context) else UiScale.tvColumns(context)
        val dialogWidth = minOf(dp(680), resources.displayMetrics.widthPixels - dp(24))
        val cellWidth =
            ((dialogWidth - dp(36) - dp(8) * columns) / columns).coerceAtLeast(dp(76))
        val grid = GridLayout(context).apply { columnCount = columns }
        val cells = rows.map { work ->
            LinearLayout(context).apply {
                orientation = VERTICAL
                id = View.generateViewId()
                isFocusable = true
                setPadding(dp(6), dp(6), dp(6), dp(6))
                background = TvStyle.card(context, false)
                contentDescription = work.series.title + "，" + work.label
                tag = "all-${work.series.id}"
                val poster = ImageView(context).apply {
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
                }
                addView(poster, LayoutParams(-1, (cellWidth / TvStyle.POSTER_ASPECT).roundToInt()))
                loadCover(poster, work.series.cover)
                addView(label(work.series.title, 13f).apply {
                    maxLines = 2
                    minLines = 2
                    ellipsize = android.text.TextUtils.TruncateAt.END
                })
                addView(label(if (work.upcoming) reserveLabel(work) else work.label, 12f))
                setOnFocusChangeListener { v, focused ->
                    v.background = TvStyle.card(context, focused)
                    if (focused) loadCover(poster, work.series.cover)
                }
                setOnClickListener { allDialog?.dismiss(); open(work, anchor) }
            }.also { cell -> grid.addView(cell, GridLayout.LayoutParams().apply {
                width = cellWidth; height = -2
                setMargins(dp(4), dp(4), dp(4), dp(4))
            }) }
        }
        cells.forEachIndexed { i, cell ->
            cell.nextFocusLeftId = if (i % columns > 0) cells[i - 1].id else cell.id
            cell.nextFocusRightId = if (i % columns < columns - 1) cells.getOrNull(i + 1)?.id ?: cell.id else cell.id
            cell.nextFocusUpId = cells.getOrNull(i - columns)?.id ?: cell.id
            cell.nextFocusDownId = cells.getOrNull(i + columns)?.id ?: cell.id
        }
        panel.addView(ScrollView(context).apply { addView(grid) }, LayoutParams(-1, 0, 1f))
        val dialog = AlertDialog.Builder(context).setView(panel).create()
        allDialog = dialog
        dialog.setOnDismissListener {
            if (allDialog === dialog) allDialog = null
            if (anchor.isAttachedToWindow) anchor.requestFocus()
        }
        dialog.show()
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
        dialog.window?.setLayout(minOf(dp(680), resources.displayMetrics.widthPixels - dp(24)), minOf(dp(420), (resources.displayMetrics.heightPixels * .85f).toInt()))
        cells.firstOrNull()?.requestFocus()
    }

    override fun onDetachedFromWindow() {
        allDialog?.dismiss()
        allDialog = null
        super.onDetachedFromWindow()
    }

    fun refreshLabels() {
        labels.forEach { (work, view) -> if (work.upcoming) view.text = reserveLabel(work) }
    }
}
