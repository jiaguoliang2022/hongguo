// SPDX-License-Identifier: GPL-3.0-only
package com.hongguotv.nativeapp

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Color
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.hongguotv.core.Detail

/**
 * 播放页底部「下载」页签：选集、画质、加入下载、已下载播放入口都在这里完成。
 * 不跳独立页面，避免用户下载到一半找不到回来的路。
 */
internal class PlaybackDownloadPane(
    private val activity: Activity,
    private val detail: Detail,
    private val currentEpisode: Int,
    private val playLocal: (Int) -> Unit,
    private val openManager: () -> Unit,
) {
    private var selected = mutableSetOf(currentEpisode.coerceAtLeast(0))
    private var quality = OfflineDownloads.settingsQuality()
    private var host: LinearLayout? = null
    private var gridHost: LinearLayout? = null
    private var selectedLabel: TextView? = null
    private var action: TextView? = null
    private var summary: TextView? = null
    private var playButton: TextView? = null

    private fun downloadDp(value: Int): Int = activity.downloadDp(value)
    private fun downloadText(value: String, size: Float, color: Int = Color.WHITE): TextView =
        activity.downloadText(value, size, color)
    private fun downloadRound(color: Int, radius: Int, stroke: Int = Color.TRANSPARENT) =
        activity.downloadRound(color, radius, stroke)
    private fun downloadCircle(color: Int, stroke: Int = Color.TRANSPARENT) =
        activity.downloadCircle(color, stroke)

    fun render(parent: LinearLayout) {
        host = parent
        parent.removeAllViews()

        val top = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        top.addView(
            downloadText("下载选集", 17f).apply { setTypeface(null, Typeface.BOLD) },
            LinearLayout.LayoutParams(0, -2, 1f)
        )
        selectedLabel = downloadText("", 13f, downloadAccent).apply {
            gravity = Gravity.CENTER
            background = downloadRound(accentAlpha(22), 14, accentAlpha(90))
            setPadding(downloadDp(10), downloadDp(5), downloadDp(10), downloadDp(5))
        }
        top.addView(selectedLabel, LinearLayout.LayoutParams(-2, -2))
        parent.addView(top, LinearLayout.LayoutParams(-1, -2))

        summary = downloadText("", 12f, Color.argb(210, 255, 255, 255)).apply {
            setPadding(0, downloadDp(5), 0, downloadDp(7))
            maxLines = 2
        }
        parent.addView(summary, LinearLayout.LayoutParams(-1, -2))

        val tools = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        tools.addView(chip("全选") {
            selected = detail.episodes.indices.toMutableSet()
            refreshGrid()
        })
        tools.addView(chip("清空") {
            selected.clear()
            refreshGrid()
        })
        tools.addView(chip("反选") {
            selected = detail.episodes.indices.filterNot { selected.contains(it) }.toMutableSet()
            refreshGrid()
        })
        val qualityChip = chip(OfflineDownloads.qualityLabel(quality) + " ▾") { chooseQuality() }
        tools.addView(qualityChip, LinearLayout.LayoutParams(-2, downloadDp(44)).apply {
            leftMargin = downloadDp(6)
        })
        parent.addView(tools, LinearLayout.LayoutParams(-1, -2).apply {
            topMargin = downloadDp(2)
            bottomMargin = downloadDp(6)
        })

        val frame = FrameLayout(activity)
        val scroll = ScrollView(activity).apply {
            isVerticalScrollBarEnabled = false
            clipToPadding = false
        }
        gridHost = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 0, 0, downloadDp(2))
        }
        scroll.addView(gridHost, FrameLayout.LayoutParams(-1, -2))
        frame.addView(scroll, FrameLayout.LayoutParams(-1, -1))
        parent.addView(frame, LinearLayout.LayoutParams(-1, downloadDp(214)))

        playButton = downloadText("▶ 播放已下载", 13f, Color.WHITE).apply {
            contentDescription = "播放已下载"
            gravity = Gravity.CENTER
            setTypeface(null, Typeface.BOLD)
            background = downloadRound(Color.rgb(46, 160, 96), 18)
            isClickable = true
            isFocusable = true
            setOnClickListener { playLatestDownloaded() }
        }
        parent.addView(playButton, LinearLayout.LayoutParams(-1, downloadDp(44)).apply {
            topMargin = downloadDp(6)
        })

        action = downloadText("", 15f).apply {
            gravity = Gravity.CENTER
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
            background = downloadRound(downloadAccent, 24)
            isClickable = true
            isFocusable = true
            setOnClickListener { enqueue() }
        }
        parent.addView(action, LinearLayout.LayoutParams(-1, downloadDp(48)).apply {
            topMargin = downloadDp(8)
        })

        val manage = downloadText("下载合集 ›", 13f, Color.argb(210, 255, 255, 255)).apply {
            gravity = Gravity.CENTER
            setPadding(0, downloadDp(7), 0, 0)
            isClickable = true
            isFocusable = true
            setOnClickListener { openManager() }
        }
        parent.addView(manage, LinearLayout.LayoutParams(-1, downloadDp(44)))

        refreshGrid()
    }

    fun refreshIfVisible() {
        if (host?.isAttachedToWindow == true && host?.visibility == View.VISIBLE) refreshGrid()
    }

    private fun chip(label: String, action: () -> Unit): TextView =
        downloadText(label, 13f, Color.WHITE).apply {
            gravity = Gravity.CENTER
            minHeight = downloadDp(44)
            setPadding(downloadDp(10), downloadDp(6), downloadDp(10), downloadDp(6))
            background = downloadRound(Color.argb(20, 255, 255, 255), 15, Color.argb(70, 255, 255, 255))
            isClickable = true
            isFocusable = true
            setOnClickListener { action() }
        }

    private fun chooseQuality() {
        AlertDialog.Builder(activity).setTitle("下载画质")
            .setItems(arrayOf("自动 · 优先高清", "1080P", "720P", "480P")) { _, which ->
                quality = listOf(0, 1080, 720, 480)[which]
                OfflineDownloads.setSettingsQuality(quality)
                render(host ?: return@setItems)
            }.show()
    }

    private fun refreshGrid() {
        val grid = gridHost ?: return
        val count = detail.episodes.size
        selected.retainAll(detail.episodes.indices)
        selectedLabel?.text = "已选 ${selected.size} 集"
        val group = OfflineDownloads.groups().firstOrNull { it.seriesId == detail.series.id }
        val done = group?.completed ?: 0
        val bytes = group?.bytes ?: 0L
        summary?.text = if (group == null) {
            "本剧还没有下载任务；选好集数后点下方按钮，下载完成即可离线播放。"
        } else {
            "本剧已下载 $done/$count 集 · ${OfflineDownloads.formatBytes(bytes)}；带 ✓ 的集可直接点开本地播放。"
        }
        playButton?.visibility = if (done > 0) View.VISIBLE else View.GONE

        val columns = 6
        val gap = downloadDp(6)
        grid.removeAllViews()
        var row: LinearLayout? = null
        detail.episodes.forEachIndexed { index, episodeId ->
            if (index % columns == 0) {
                row = LinearLayout(activity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    setPadding(0, 0, 0, gap)
                }
                grid.addView(row, LinearLayout.LayoutParams(-1, -2))
            }
            val cell = FrameLayout(activity).apply {
                isClickable = true
                isFocusable = true
                minimumHeight = downloadDp(44)
            }
            val number = downloadText("${index + 1}", 14f, Color.WHITE).apply {
                gravity = Gravity.CENTER
                setTypeface(null, Typeface.BOLD)
            }
            cell.addView(number, FrameLayout.LayoutParams(-1, -1))
            val check = downloadText("✓", 9.5f, Color.WHITE).apply {
                gravity = Gravity.TOP or Gravity.END
                setTypeface(null, Typeface.BOLD)
                setPadding(0, downloadDp(1), downloadDp(3), 0)
                visibility = View.GONE
            }
            cell.addView(check, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.END))
            val task = OfflineDownloads.task("${detail.series.id}:$episodeId")
            val completed = task?.state == OfflineDownloads.STATE_COMPLETED
            val busy = task?.state == OfflineDownloads.STATE_DOWNLOADING || task?.state == OfflineDownloads.STATE_QUEUED
            val on = selected.contains(index)
            cell.background = when {
                completed -> downloadRound(Color.argb(18, 46, 160, 96), 8, Color.argb(160, 70, 200, 130))
                on -> downloadRound(accentAlpha(34), 8, downloadAccent)
                busy -> downloadRound(Color.argb(18, 255, 255, 255), 8, Color.argb(120, 255, 180, 90))
                else -> downloadRound(Color.argb(16, 255, 255, 255), 8, Color.argb(70, 255, 255, 255))
            }
            number.setTextColor(when {
                completed -> Color.rgb(120, 230, 170)
                on -> Color.WHITE
                else -> Color.WHITE
            })
            check.visibility = if (on || completed) View.VISIBLE else View.GONE
            check.background = if (completed) downloadCircle(Color.rgb(52, 199, 123)) else null
            cell.contentDescription = when {
                completed -> "第 ${index + 1} 集已下载，点按本地播放"
                else -> "第 ${index + 1} 集" + if (on) "已选择" else "未选择"
            }
            cell.setOnClickListener {
                if (completed) {
                    playLocal(index)
                } else {
                    if (!selected.add(index)) selected.remove(index)
                    refreshGrid()
                }
            }
            row?.addView(cell, LinearLayout.LayoutParams(0, downloadDp(44), 1f).apply {
                if (index % columns != columns - 1) rightMargin = gap
            })
        }

        action?.apply {
            text = if (selected.isEmpty()) "请选择要下载的集数" else "↓ 加入下载 · ${selected.size} 集"
            isEnabled = selected.isNotEmpty()
            alpha = if (isEnabled) 1f else .45f
        }
    }

    private fun enqueue() {
        if (selected.isEmpty()) return
        val indices = selected.toList()
        val added = OfflineDownloads.enqueue(
            detail.series,
            detail.episodes,
            detail.episodes.size,
            quality,
            detail.series.title,
            indices,
        )
        if (added > 0) {
            Toast.makeText(activity, "已加入 $added 集，下载完成后可离线播放", Toast.LENGTH_SHORT).show()
        } else {
            Toast.makeText(activity, "选中的剧集已在下载列表", Toast.LENGTH_SHORT).show()
        }
        selected = mutableSetOf(currentEpisode.coerceAtLeast(0))
        refreshGrid()
    }

    private fun playLatestDownloaded() {
        val group = OfflineDownloads.groups().firstOrNull { it.seriesId == detail.series.id } ?: return
        val task = group.tasks.filter { it.state == OfflineDownloads.STATE_COMPLETED }
            .maxByOrNull { it.episodeNumber } ?: return
        val index = detail.episodes.indexOf(task.episodeId)
        if (index >= 0) playLocal(index)
    }
}
