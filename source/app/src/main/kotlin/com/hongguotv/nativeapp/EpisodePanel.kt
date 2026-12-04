// SPDX-License-Identifier: GPL-3.0-only
package com.hongguotv.nativeapp

import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import com.hongguotv.core.Detail

/** Inline playback expansion using the detail page's episode selector. */
class EpisodePanel(
    private val activity: Activity,
    private val count: Int,
    private val current: Int,
    private val locate: (Int, View, (Int) -> Unit) -> Unit,
    private val select: (Int) -> Unit,
    private val closed: () -> Unit,
    private val lastWatched: Int? = null,
    private val lastCompleted: Boolean = false,
    private val detail: Detail? = null,
    private val openDownloads: () -> Unit = {},
    private val playLocal: (Int) -> Unit = {},
) {
    private val pageSize = EpisodePages.size(activity)
    private var group = current / pageSize
    private var host: LinearLayout? = null
    private lateinit var anchor: View
    private var tab = 0
    private var downloadPane: PlaybackDownloadPane? = null
    private val d = activity.resources.displayMetrics.density
    private val content = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        // 播放页面板需要一层深色底，否则集数文字会压在人像画面上看不清。
        background = TvStyle.shape(
            activity,
            Color.argb(0xF2, 0x0C, 0x0C, 0x0E),
            Color.TRANSPARENT,
            radius = (16 * d).toInt(),
        )
    }
    private val viewHost = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
    private val downPaths = mutableListOf<Pair<View, Int>>()

    private fun downloadText(value: String, size: Float, color: Int = Color.WHITE): TextView =
        activity.downloadText(value, size, color)
    private fun downloadRound(color: Int, radius: Int, stroke: Int = Color.TRANSPARENT) =
        activity.downloadRound(color, radius, stroke)

    fun show(host: LinearLayout, anchor: View) {
        if (this.host != null) return
        this.host = host
        this.anchor = anchor
        val menu = host.getChildAt(0) as? LinearLayout
        if (menu != null) for (i in 0 until menu.childCount) {
            val button = menu.getChildAt(i)
            downPaths += button to button.nextFocusDownId
        }
        host.addView(content, minOf(1, host.childCount))
        render()
    }

    /** 面板内容视图，宿主可据此判断哪些子视图属于面板本体。 */
    internal val contentView: View get() = content

    fun dismiss() {
        val parent = host ?: return
        host = null
        parent.removeView(content)
        downPaths.forEach { (view, id) -> view.nextFocusDownId = id }
        downPaths.clear()
        downloadPane = null
        if (anchor.isAttachedToWindow) anchor.requestFocus()
        closed()
    }

    private fun render(focusGroup: Boolean = false) {
        content.removeAllViews()
        viewHost.removeAllViews()
        content.addView(viewHost, LinearLayout.LayoutParams(-1, -2))
        if (tab == 0) renderEpisodes(focusGroup) else renderDownloads()
        content.addView(tabBar(), LinearLayout.LayoutParams(-1, (54 * d).toInt()))
    }

    private fun renderEpisodes(focusGroup: Boolean) {
        val page = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((16 * d).toInt(), (14 * d).toInt(), (16 * d).toInt(), (10 * d).toInt())
        }
        val head = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, (8 * d).toInt())
        }
        head.addView(
            downloadText("选集", 17f, Color.WHITE).apply {
                typeface = TvType.strong
                contentDescription = "选集，第 ${current + 1} 集，共 $count 集"
            },
            LinearLayout.LayoutParams(0, -2, 1f),
        )
        head.addView(
            downloadText("第 ${current + 1} 集  ·  共 $count 集", 13f, Color.argb(210, 255, 255, 255)),
            LinearLayout.LayoutParams(-2, -2),
        )
        page.addView(head, LinearLayout.LayoutParams(-1, (36 * d).toInt()))
        val selector = EpisodeSelectorView(
            activity, count, current, group, lastWatched, lastCompleted,
            onGroup = { next -> group = next; render(focusGroup = true) },
            onJump = { focusedEpisode, view -> locate(focusedEpisode, view) { target -> if (target in 0 until count) select(target) } },
            onSelect = select,
            transparent = true,
            showJump = false,
        )
        page.addView(selector)
        selector.groupButtons.forEach { it.nextFocusUpId = anchor.id }
        selector.jump.nextFocusUpId = anchor.id
        downPaths.forEach { (view, _) -> view.nextFocusDownId = selector.groupButtons[group].id }
        viewHost.addView(page, LinearLayout.LayoutParams(-1, -2))
        if (focusGroup) selector.groupButtons[group].requestFocus()
        else (selector.episodes.getOrNull(current - group * pageSize) ?: selector.jump).requestFocus()
    }

    private fun renderDownloads() {
        val page = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((16 * d).toInt(), (12 * d).toInt(), (16 * d).toInt(), (8 * d).toInt())
        }
        val data = detail
        if (data == null) {
            page.addView(downloadText("当前剧集信息还没准备好，稍后再试。", 14f, Color.argb(210, 255, 255, 255)).apply {
                gravity = Gravity.CENTER
                setPadding(0, (50 * d).toInt(), 0, (50 * d).toInt())
            })
        } else {
            val pane = downloadPane ?: PlaybackDownloadPane(
                activity,
                data,
                current,
                playLocal,
                openDownloads,
            ).also { downloadPane = it }
            pane.render(page)
        }
        viewHost.addView(page, LinearLayout.LayoutParams(-1, -2))
    }

    private fun tabBar(): LinearLayout {
        val bar = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding((14 * d).toInt(), (5 * d).toInt(), (14 * d).toInt(), (5 * d).toInt())
        }
        bar.addView(tabButton("选集", 0), LinearLayout.LayoutParams(0, (44 * d).toInt(), 1f).apply {
            rightMargin = (6 * d).toInt()
        })
        bar.addView(tabButton("下载", 1), LinearLayout.LayoutParams(0, (44 * d).toInt(), 1f))
        return bar
    }

    private fun tabButton(label: String, index: Int): TextView =
        downloadText(label, 14f, if (tab == index) Color.WHITE else Color.argb(220, 255, 255, 255)).apply {
            gravity = Gravity.CENTER
            typeface = TvType.strong
            background = if (tab == index) {
                downloadRound(accentAlpha(40), 16, downloadAccent)
            } else {
                downloadRound(Color.argb(18, 255, 255, 255), 16, Color.argb(72, 255, 255, 255))
            }
            setTextColor(if (tab == index) Color.WHITE else Color.argb(220, 255, 255, 255))
            isClickable = true
            isFocusable = true
            contentDescription = if (index == 0) "切换到选集" else "切换到下载"
            setOnClickListener {
                if (tab == index) return@setOnClickListener
                tab = index
                render()
            }
        }
}
