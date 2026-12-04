// SPDX-License-Identifier: GPL-3.0-only
package com.hongguotv.nativeapp

import android.app.Dialog
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import com.hongguotv.core.BackupData
import com.hongguotv.core.LibraryBackup
import java.util.Locale
import org.json.JSONObject

/**
 * 手机端的电视控制台：控制页负责遥控播放，同步页负责拉取/推送本机片库。
 * 连接走电视前台广播 + 局域网 HTTP；找不到时保留“等待电视连接”，不伪造在线状态。
 */
internal class DeviceConsole(
    private val activity: MainActivity,
    private val library: Library,
    private val tools: TvTools,
) {
    private val main = Handler(Looper.getMainLooper())
    private val prefs = activity.getSharedPreferences("device_console", Context.MODE_PRIVATE)
    private val reservations by lazy { ReservationBook(activity) }
    private var dialog: Dialog? = null
    private var peer: TvPeer? = null
    private var status: JSONObject? = null
    private var tab = 0
    private var discovering = false
    private var busy = false
    private var mode = prefs.getString("syncMode", "merge") ?: "merge"
    private val sections = mutableSetOf<String>()
    private var body: LinearLayout? = null
    private var scroll: ScrollView? = null
    private var seeking = false
    /** 输入框有焦点时暂停整页重绘，否则 1.5 秒一次的状态轮询会把 EditText 重建、键盘被顶掉。 */
    private var editing = false
    /** 重绘后恢复用户已经敲进去的字，避免轮询/切页时半句话被清空。 */
    private var queryDraft = ""
    private var pollToken = 0
    private var foreground = false
    private var autoEnabled = prefs.getBoolean("deviceInterconnect", false)
    private var autoSync = prefs.getBoolean("autoSync", false)
    private var homeEntry = prefs.getBoolean("homeSyncEntry", true)
    private var syncing = false
    private var lastSyncAt = prefs.getLong("lastSyncAt", 0L)
    private var lastSyncError = prefs.getString("lastSyncError", "").orEmpty()
    private var lastAutoAttempt = 0L
    private var connectBlocked = false

    private val sectionDefs =
        listOf(
            "history" to "历史与进度",
            "favorites" to "收藏 / 追剧",
            "later" to "稍后观看",
            "watched" to "已看完标记",
            "searches" to "搜索历史",
            "hidden" to "隐藏内容",
            "settings" to "播放设置",
            "danmaku" to "弹幕设置",
            "appearance" to "外观导航",
        )

    init {
        val saved = prefs.getStringSet("sections", null)
        if (saved == null) {
            sections += listOf("history", "favorites", "later", "watched", "settings", "danmaku", "appearance")
        } else {
            sections += saved
        }
    }

    fun autoEnabled(): Boolean = autoEnabled
    fun autoSyncEnabled(): Boolean = autoSync
    fun homeEntryEnabled(): Boolean = homeEntry

    fun setAutoEnabled(value: Boolean) {
        if (autoEnabled == value) return
        autoEnabled = value
        if (value) connectBlocked = false
        prefs.edit().putBoolean("deviceInterconnect", value).apply()
        if (!value) {
            pollToken++
            peer = null
            status = null
            discovering = false
            lastSyncError = ""
            prefs.edit().putString("lastSyncError", "").apply()
        } else if (foreground) {
            lastAutoAttempt = 0L
            if (peer == null) connectSavedOrDiscover() else poll()
        }
        if (dialog?.isShowing == true) render()
    }

    fun setAutoSync(value: Boolean) {
        if (autoSync == value) return
        autoSync = value
        prefs.edit().putBoolean("autoSync", value).apply()
        if (value && foreground && peer != null && status != null) {
            lastAutoAttempt = 0L
            syncCoreNow()
        }
        if (dialog?.isShowing == true) render()
    }

    fun setHomeEntry(value: Boolean) {
        if (homeEntry == value) return
        homeEntry = value
        prefs.edit().putBoolean("homeSyncEntry", value).apply()
    }

    fun statusShort(): String =
        when {
            syncing -> "同步中…"
            status != null -> "已连接 · ${peer?.name ?: "电视"}"
            lastSyncError.isNotBlank() -> "同步异常"
            else -> "未连接"
        }

    fun lastSyncLabel(): String {
        val time =
            if (lastSyncAt <= 0) "尚未同步"
            else java.text.SimpleDateFormat("M/d HH:mm", Locale.getDefault()).format(java.util.Date(lastSyncAt))
        return if (lastSyncError.isBlank()) time else "$time · ${lastSyncError.take(46)}"
    }

    fun onForeground() {
        foreground = true
        if (autoEnabled) {
            if (peer == null) connectSavedOrDiscover() else poll()
        }
    }

    fun onBackground() {
        foreground = false
        pollToken++
    }

    fun destroy() {
        onBackground()
        dialog?.dismiss()
        dialog = null
    }

    fun show(startTab: Int? = null) {
        if (startTab != null) tab = startTab
        connectBlocked = false
        foreground = true
        dialog?.dismiss()
        val d = Dialog(activity)
        dialog = d
        d.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
        val root =
            LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                background = TvVisual.panel(activity)
                setPadding(dp(16), dp(14), dp(16), dp(16))
                setOnApplyWindowInsetsListener { view, insets ->
                    view.setPadding(
                        dp(16),
                        dp(14) + insets.systemWindowInsetTop,
                        dp(16),
                        dp(16) + insets.systemWindowInsetBottom,
                    )
                    insets
                }
            }
        val top = LinearLayout(activity).apply { gravity = Gravity.CENTER_VERTICAL }
        top.addView(space(0, 0, 1f))
        top.addView(tabButton("遥控电视", 0))
        top.addView(space(dp(10), 1, 0f))
        top.addView(tabButton("追剧同步", 1))
        top.addView(space(0, 0, 1f))
        top.addView(closeButton())
        root.addView(top, LinearLayout.LayoutParams(-1, dp(46)))

        val scrollView = ScrollView(activity).apply { isVerticalScrollBarEnabled = false }
        this.scroll = scrollView
        body = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        scrollView.addView(body)
        root.addView(scrollView, LinearLayout.LayoutParams(-1, 0, 1f))
        d.setContentView(root)
        d.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setDimAmount(0f)
            setGravity(Gravity.TOP)
            setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT)
            setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or
                WindowManager.LayoutParams.SOFT_INPUT_STATE_UNSPECIFIED)
        }
        d.setOnDismissListener {
            if (!autoEnabled) {
                pollToken++
                peer = null
                status = null
            }
            dialog = null
            body = null
            scroll = null
        }
        d.show()
        render()
        connectSavedOrDiscover()
    }

    private fun tabButton(label: String, index: Int): TextView =
        text(label, 15f, if (tab == index) Color.WHITE else TvStyle.muted).apply {
            gravity = Gravity.CENTER
            isClickable = true
            background =
                if (tab == index) TvStyle.shape(activity, TvStyle.accent, radius = TvStyle.RADIUS_FULL)
                else TvStyle.shape(activity, Color.TRANSPARENT, radius = TvStyle.RADIUS_FULL)
            setPadding(dp(20), 0, dp(20), 0)
            setOnClickListener {
                if (tab != index) {
                    tab = index
                    scroll?.scrollTo(0, 0)
                    render()
                }
            }
        }

    private fun closeButton(): TextView =
        text("✕", 18f, TvStyle.muted).apply {
            gravity = Gravity.CENTER
            isClickable = true
            contentDescription = "关闭"
            minWidth = dp(44)
            minHeight = dp(44)
            setPadding(dp(12), 0, dp(4), 0)
            setOnClickListener { dialog?.dismiss() }
        }

    private fun render() {
        val body = body ?: return
        if (seeking || editing) return
        val keep = scroll?.scrollY ?: 0
        body.removeAllViews()
        if (tab == 0) renderControl(body) else renderSync(body)
        scroll?.post { scroll?.scrollTo(0, keep) }
    }

    private fun renderControl(body: LinearLayout) {
        val connection = status
        val connected = connection != null
        val header = row().apply { gravity = Gravity.CENTER_VERTICAL }
        header.addView(
            text(
                if (connected) "● 已连接 · ${peer?.name ?: "电视"}" else "● 等待电视连接",
                13f,
                if (connected) Color.rgb(34, 197, 94) else TvStyle.muted,
            ),
            LinearLayout.LayoutParams(0, -2, 1f),
        )
        if (connected) {
            header.addView(text("断开", 13f, TvStyle.muted).apply {
                isClickable = true
                setPadding(dp(10), dp(8), 0, dp(8))
                setOnClickListener { disconnect() }
            })
        } else {
            header.addView(text("搜索", 13f, TvStyle.accent).apply {
                isClickable = true
                setPadding(dp(10), dp(8), 0, dp(8))
                setOnClickListener { discover() }
            })
        }
        body.addView(header, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })

        // 小智入口做成一整条显眼按钮：遥控面板里原来只有「语音/打字找剧」，用户不知道那背后是 AI。
        val aiEntry =
            LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(16), dp(14), dp(16), dp(14))
                background =
                    TvStyle.shape(
                        activity,
                        Color.rgb(240, 82, 69),
                        Color.argb(90, 255, 255, 255),
                        16,
                    )
                isClickable = true
                setOnClickListener {
                    dialog?.dismiss()
                    activity.showAiFinder()
                }
                addView(
                    text("✦ 小智 AI 找剧", 17f, Color.WHITE).apply { typeface = TvType.strong },
                )
                addView(
                    text("说一句「找重生复仇的」，或打一句话，手机上聊、电视上直接播", 12.5f, Color.argb(235, 255, 255, 255))
                        .apply { setPadding(0, dp(5), 0, 0) },
                )
            }
        body.addView(aiEntry, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })

        val card = card()
        if (connected) {
            val title = connection!!.optString("title").ifBlank { "电视正在播放" }
            val episode = connection.optInt("episode")
            val episodes = connection.optInt("episodes")
            card.addView(text(if (title.isNotBlank()) title else "电视已连接", 18f, TvStyle.text).apply {
                typeface = TvType.strong
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            })
            card.addView(
                text(
                    if (episodes > 0) "第 $episode 集 / 共 $episodes 集" else "电视端暂未提供剧集信息",
                    12f,
                    TvStyle.muted,
                ).apply { setPadding(0, dp(4), 0, 0) },
            )
        } else {
            card.addView(text("等待设备连接", 20f, TvStyle.accent).apply {
                gravity = Gravity.CENTER
                typeface = TvType.strong
            })
            card.addView(text(if (discovering) "正在同一局域网搜索电视…" else "电视端打开唐三果后自动发现", 12.5f, TvStyle.muted).apply {
                gravity = Gravity.CENTER
                setPadding(0, dp(5), 0, 0)
            })
        }
        body.addView(card, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(14) })

        val positionMs = connection?.optLong("position", 0) ?: 0
        val duration = connection?.optLong("duration", 0) ?: 0
        val timeRow = row().apply { gravity = Gravity.CENTER_VERTICAL; setPadding(dp(2), dp(8), dp(2), dp(2)) }
        timeRow.addView(text(clock(positionMs), 11f, TvStyle.muted), LinearLayout.LayoutParams(0, -2, 1f))
        timeRow.addView(text(clock(duration), 11f, TvStyle.muted))
        body.addView(timeRow)
        val seek = android.widget.SeekBar(activity).apply {
            max = 1000
            progress = if (duration > 0) ((positionMs * 1000L) / duration).toInt().coerceIn(0, 1000) else 0
            isEnabled = connected
            setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: android.widget.SeekBar?, value: Int, fromUser: Boolean) = Unit
                override fun onStartTrackingTouch(seekBar: android.widget.SeekBar?) {
                    seeking = true
                }
                override fun onStopTrackingTouch(seekBar: android.widget.SeekBar?) {
                    seeking = false
                    if (duration <= 0) return
                    command("seek", JSONObject().put("value", ((seekBar?.progress ?: 0) * duration) / 1000L))
                }
            })
        }
        body.addView(seek, LinearLayout.LayoutParams(-1, dp(28)))

        val transport = row().apply { gravity = Gravity.CENTER; setPadding(0, dp(4), 0, dp(8)) }
        transport.addView(transportButton("⏮", "上一集", "previous"))
        transport.addView(transportButton("↶", "快退 15 秒", "backward"))
        transport.addView(playButton(connection?.optBoolean("playing") == true))
        transport.addView(transportButton("↷", "快进 15 秒", "forward"))
        transport.addView(transportButton("⏭", "下一集", "next"))
        body.addView(transport)

        sectionTitle(body, "方向与确认 · 等同遥控器")
        fun padKey(value: String, label: String, widthDp: Int = 56): TextView =
            text(label, 16f, if (connected) TvStyle.text else TvStyle.muted).apply {
                gravity = Gravity.CENTER
                isClickable = true
                contentDescription = label
                background = TvStyle.shape(activity, TvStyle.surface, radius = 12)
                setOnClickListener { if (connected) command("key", JSONObject().put("value", value)) }
            }
        fun padRow(cells: List<View?>) {
            val row = row().apply { gravity = Gravity.CENTER }
            cells.forEach { cell ->
                if (cell == null) {
                    row.addView(
                        android.view.View(activity),
                        LinearLayout.LayoutParams(dp(56), dp(44)).apply { leftMargin = dp(3); rightMargin = dp(3) },
                    )
                } else {
                    row.addView(
                        cell,
                        LinearLayout.LayoutParams(dp(56), dp(44)).apply { leftMargin = dp(3); rightMargin = dp(3) },
                    )
                }
            }
            body.addView(row, LinearLayout.LayoutParams(-1, -2))
        }
        padRow(listOf(null, padKey("up", "▲"), null))
        padRow(listOf(padKey("left", "◀"), padKey("ok", "确定"), padKey("right", "▶")))
        padRow(listOf(null, padKey("down", "▼"), null))
        val navKeys = row().apply { gravity = Gravity.CENTER; setPadding(0, dp(2), 0, dp(6)) }
        listOf("back" to "返回", "menu" to "菜单", "home" to "桌面").forEach { (key, label) ->
            navKeys.addView(
                text(label, 13f, TvStyle.text).apply {
                    gravity = Gravity.CENTER
                    isClickable = true
                    background = TvStyle.shape(activity, TvStyle.surface, radius = TvStyle.RADIUS_FULL)
                    setOnClickListener { if (connected) command("key", JSONObject().put("value", key)) }
                },
                LinearLayout.LayoutParams(0, dp(38), 1f).apply { leftMargin = dp(3); rightMargin = dp(3) },
            )
        }
        body.addView(navKeys, LinearLayout.LayoutParams(-1, -2))
        val volumeKeys = row().apply { gravity = Gravity.CENTER; setPadding(0, 0, 0, dp(8)) }
        listOf(-1 to "音量 −", 1 to "音量 ＋").forEach { (step, label) ->
            volumeKeys.addView(
                text(label, 13f, TvStyle.text).apply {
                    gravity = Gravity.CENTER
                    isClickable = true
                    background = TvStyle.shape(activity, TvStyle.surface, radius = TvStyle.RADIUS_FULL)
                    setOnClickListener { if (connected) command("volume", JSONObject().put("value", step)) }
                },
                LinearLayout.LayoutParams(0, dp(38), 1f).apply { leftMargin = dp(3); rightMargin = dp(3) },
            )
        }
        body.addView(volumeKeys, LinearLayout.LayoutParams(-1, -2))

        sectionTitle(body, "语音 / 打字找剧")
        val queryRow = row().apply { gravity = Gravity.CENTER_VERTICAL }
        val input =
            android.widget.EditText(activity).apply {
                hint = "输入剧名，电视直接搜"
                setSingleLine(true)
                textSize = 14f
                setTextColor(TvStyle.text)
                setHintTextColor(TvStyle.muted)
                setPadding(dp(12), 0, dp(12), 0)
                background = TvStyle.shape(activity, TvStyle.surface, radius = 12)
                setText(queryDraft)
                if (queryDraft.isNotEmpty()) setSelection(queryDraft.length)
                addTextChangedListener(object : android.text.TextWatcher {
                    override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                    override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                        queryDraft = s?.toString().orEmpty()
                    }
                    override fun afterTextChanged(s: android.text.Editable?) = Unit
                })
                setOnFocusChangeListener { _, focused ->
                    editing = focused
                    // 收起键盘后恢复轮询；延迟一拍，避免和输入法的收起动画抢焦点。
                    if (!focused) main.postDelayed({ if (!editing) render() }, 260)
                }
            }
        input.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == android.view.inputmethod.EditorInfo.IME_ACTION_DONE) {
                val q = input.text?.toString()?.trim().orEmpty()
                if (q.isNotBlank()) {
                    command("search", JSONObject().put("value", q))
                    queryDraft = ""
                    input.setText("")
                }
                true
            } else {
                false
            }
        }
        queryRow.addView(input, LinearLayout.LayoutParams(0, dp(42), 1f))
        val send =
            text("发送", 13f, Color.WHITE).apply {
                gravity = Gravity.CENTER
                isClickable = true
                background = TvStyle.shape(activity, TvStyle.accent, radius = 12)
                setOnClickListener {
                    val q = input.text?.toString()?.trim().orEmpty()
                    if (q.isBlank()) return@setOnClickListener
                    command("search", JSONObject().put("value", q))
                    queryDraft = ""
                    input.setText("")
                }
            }
        queryRow.addView(send, LinearLayout.LayoutParams(dp(64), dp(42)).apply { leftMargin = dp(6) })
        val voice =
            text("🎤 语音", 13f, TvStyle.text).apply {
                gravity = Gravity.CENTER
                isClickable = true
                background = TvStyle.shape(activity, TvStyle.surface, radius = 12)
                setOnClickListener {
                    if (!connected) return@setOnClickListener
                    input.clearFocus()
                    activity.startRemoteVoice { spoken ->
                        command("search", JSONObject().put("value", spoken))
                    }
                }
            }
        queryRow.addView(voice, LinearLayout.LayoutParams(dp(84), dp(42)).apply { leftMargin = dp(6) })
        body.addView(queryRow, LinearLayout.LayoutParams(-1, -2))
        body.addView(
            text("语音在手机上识别，只把文字发到电视；电视不需要麦克风。", 11.5f, TvStyle.muted)
                .apply { setPadding(0, dp(5), 0, 0) },
        )

        sectionTitle(body, "选集")
        val episodeCount = connection?.optInt("episodes", 0) ?: 0
        if (episodeCount <= 0) {
            body.addView(text("电视端暂未提供选集", 12f, TvStyle.muted))
        } else {
            val grid = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
            val current = connection!!.optInt("episode", 1)
            val first = ((current - 1) / 10) * 10 + 1
            repeat(minOf(10, episodeCount - first + 1)) { offset ->
                val number = first + offset
                grid.addView(
                    text("$number", 12f, if (number == current) Color.WHITE else TvStyle.text).apply {
                        gravity = Gravity.CENTER
                        background = TvStyle.shape(activity, if (number == current) TvStyle.accent else TvStyle.surface, radius = 8)
                        isClickable = true
                        setOnClickListener { command("episode", JSONObject().put("value", number)) }
                    },
                    LinearLayout.LayoutParams(0, dp(34), 1f).apply { leftMargin = dp(2); rightMargin = dp(2) },
                )
            }
            body.addView(grid, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) })
        }

        sectionTitle(body, "播放设置")
        body.addView(settingRow("播放与弹幕设置", "倍速、清晰度与电视端弹幕") { showPlaybackSettings() })
        body.addView(settingRow("后台运行配置", "权限与保活，避免锁屏后断连") {
            runCatching {
                activity.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${activity.packageName}")))
            }
        })
        body.addView(settingRow("管理已配对电视", "查看或撤销当前配对") { showPaired() })
        body.addView(text("电视和手机需要连接同一个可互通的局域网；电视退出应用后连接会失效。", 11.5f, TvStyle.muted).apply {
            setPadding(0, dp(8), 0, 0)
        })
    }

    private fun renderSync(body: LinearLayout) {
        val connected = status != null
        val deviceCard = card()
        deviceCard.addView(switchRow("设备互联", "同一局域网直连，接收端无需点击确认", autoEnabled) { setAutoEnabled(it) })
        deviceCard.addView(divider())
        deviceCard.addView(switchRow("首页显示同步入口", "在首页与「最近观看」顶部显示互联状态，可直接点一下同步", homeEntry) { setHomeEntry(it) })
        deviceCard.addView(divider())
        val identity = row().apply { gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(8), 0, 0) }
        identity.addView(text("▣", 20f, TvStyle.muted), LinearLayout.LayoutParams(dp(36), -2))
        val nameColumn = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        val model = Build.MODEL?.takeIf { it.isNotBlank() } ?: "本机"
        nameColumn.addView(text(model, 15f, TvStyle.text).apply { typeface = TvType.strong })
        nameColumn.addView(text("本机用户 · 管理员", 11.5f, TvStyle.muted).apply { setPadding(0, dp(2), 0, 0) })
        identity.addView(nameColumn, LinearLayout.LayoutParams(0, -2, 1f))
        deviceCard.addView(identity, LinearLayout.LayoutParams(-1, -2))
        body.addView(deviceCard, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })

        val connectCard = card()
        val connectTitle =
            when {
                connected -> "已连接 · ${peer?.name ?: "电视"}"
                autoEnabled -> "正在查找同一局域网的电视…"
                else -> "设备互联已关闭"
            }
        connectCard.addView(text(connectTitle, 17f, TvStyle.text).apply { typeface = TvType.strong })
        connectCard.addView(text(
            if (connected) "电视端保持运行时会维持连接；手机回到前台会自动恢复。"
            else "回到前台后自动连接；只发现一台设备时自动连，多台时由你选择。",
            11.5f, TvStyle.muted,
        ).apply { setPadding(0, dp(4), 0, dp(8)) })
        if (autoEnabled || connected) {
            connectCard.addView(settingRow(if (connected) "重新搜索设备" else "选择设备", "扫描同一 Wi-Fi 下的唐三果电视端") {
                if (autoEnabled || connected) chooseDevice() else toast("先打开「设备互联」开关")
            })
        }
        if (connected) {
            connectCard.addView(settingRow("断开并关闭设备互联", "之后可重新打开开关或手动选择设备") { disconnect() })
        }
        body.addView(connectCard, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })

        val syncCard = card()
        syncCard.addView(switchRow("自动同步", "同步追剧、观看状态和这些剧目的续播进度", autoSync) { setAutoSync(it) })
        val syncText =
            when {
                syncing -> "正在双向合并…"
                lastSyncError.isNotBlank() -> "同步异常：$lastSyncError"
                lastSyncAt > 0 -> "上次同步：${lastSyncLabel()}"
                else -> "尚未同步"
            }
        syncCard.addView(text(syncText, 12f, if (lastSyncError.isNotBlank()) TvStyle.accent else TvStyle.muted).apply {
            setPadding(0, dp(8), 0, dp(8))
        })
        syncCard.addView(syncButton("立即同步", "把本机与电视的记录双向合并，不会让进度倒退", "syncNow", connected && !syncing))
        body.addView(syncCard, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })

        sectionTitle(body, "手动同步")
        body.addView(text("双向合并、覆盖对方或覆盖本机。合并时同一部剧先看更靠后的集数；同集看更远的播放位置；都一样才看更新时间。", 11.5f, TvStyle.muted).apply {
            setPadding(dp(2), 0, dp(2), dp(8))
        })
        body.addView(syncButton("双向合并（推荐）", "两端取并集；同一部剧保留更靠后的集数", "mergeNow", connected && !syncing))
        body.addView(syncButton("覆盖对方 · 用本机", "电视端记录会被手机完整替换", "pushOverwrite", connected && !busy).apply {
            setPadding(0, dp(8), 0, 0)
        })
        body.addView(syncButton("覆盖本机 · 用电视", "手机端记录会被电视完整替换", "pullOverwrite", connected && !busy).apply {
            setPadding(0, dp(8), 0, 0)
        })

        sectionTitle(body, "同步内容")
        body.addView(text("已选 ${sections.size} 项", 11.5f, TvStyle.muted).apply { gravity = Gravity.END })
        val grid = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        sectionDefs.chunked(2).forEach { rowDefs ->
            val line = row()
            rowDefs.forEach { (key, label) ->
                line.addView(checkRow(key, label), LinearLayout.LayoutParams(0, dp(44), 1f).apply { rightMargin = dp(4) })
            }
            if (rowDefs.size == 1) line.addView(View(activity), LinearLayout.LayoutParams(0, dp(44), 1f))
            grid.addView(line)
        }
        grid.addView(disabledRow("登录信息", "电视端维护"))
        grid.addView(disabledRow("设备身份", "电视端维护"))
        body.addView(grid, LinearLayout.LayoutParams(-1, -2))

        sectionTitle(body, "手动操作")
        body.addView(syncButton("拉取电视到本机", "按当前方式写入手机", "pull", connected && !busy))
        body.addView(syncButton("推送本机到电视", "按当前方式写入电视", "push", connected && !busy).apply {
            setPadding(0, dp(8), 0, 0)
        })
        body.addView(text("同步只传记录和偏好，不传视频文件；登录态与设备身份由两端各自维护。", 11.5f, TvStyle.muted).apply {
            setPadding(0, dp(10), 0, 0)
        })
    }

    private fun connectSavedOrDiscover() {
        val saved = prefs.getString("url", null)
        if (!saved.isNullOrBlank()) {
            peer = TvPeer(prefs.getString("name", null) ?: "电视", saved)
            poll()
        } else {
            discover()
        }
    }

    private fun discover() {
        if (discovering || connectBlocked) return
        if (!foreground && dialog?.isShowing != true) return
        discovering = true
        if (dialog?.isShowing == true) render()
        DeviceFinderBridge.discover(activity) { peers ->
            main.post {
                discovering = false
                val allowed = foreground || dialog?.isShowing == true
                if (allowed && status == null) {
                    if (peers.size == 1) {
                        connect(peers.first())
                    } else if (peers.size > 1) {
                        if (dialog?.isShowing == true) chooseDeviceList(peers)
                        else lastSyncError = "发现 ${peers.size} 台电视，请打开「追剧同步」选择设备"
                    } else {
                        lastSyncError = "没有发现电视，请确认同一 Wi-Fi 且电视端已打开"
                        if (dialog?.isShowing == true) render()
                    }
                } else if (dialog?.isShowing == true) {
                    render()
                }
            }
        }
    }

    private fun chooseDevice() {
        if (discovering) return
        connectBlocked = false
        discovering = true
        if (dialog?.isShowing == true) render()
        DeviceFinderBridge.discover(activity) { peers ->
            main.post {
                discovering = false
                if (peers.isEmpty()) {
                    lastSyncError = "没有发现电视，请确认同一 Wi-Fi 且电视端已打开"
                    toast(lastSyncError)
                } else if (peers.size == 1) {
                    connect(peers.first())
                } else {
                    chooseDeviceList(peers)
                }
                if (dialog?.isShowing == true) render()
            }
        }
    }

    private fun chooseDeviceList(peers: List<TvPeer>) {
        if (peers.isEmpty()) return
        tools.choose(
            "选择电视",
            peers.map { "${it.name}  ${it.url.removePrefix("http://").substringBefore("/")}" },
            null,
            { index -> peers.getOrNull(index)?.let { connect(it) } },
            extra = "只选择同一局域网、且电视端正在运行的设备。",
        )
    }

    private fun connect(target: TvPeer) {
        peer = target
        status = null
        lastSyncError = ""
        prefs.edit().putString("lastSyncError", "").apply()
        prefs.edit().putString("url", target.url).putString("name", target.name).apply()
        poll()
        if (dialog?.isShowing == true) render()
    }

    private fun disconnect() {
        connectBlocked = true
        autoEnabled = false
        prefs.edit().putBoolean("deviceInterconnect", false).apply()
        pollToken++
        status = null
        peer = null
        prefs.edit().remove("url").remove("name").apply()
        render()
    }

    private fun poll() {
        val current = peer ?: return
        val token = ++pollToken
        Thread({
            val next = DeviceLink.post(current.url, JSONObject().put("action", "status"))
            main.post {
                if (token != pollToken) return@post
                if (next == null || next.has("error")) {
                    status = null
                    if (dialog?.isShowing == true) {
                        if (tab == 0) render()
                        discover()
                    } else if (autoEnabled && foreground) {
                        discover()
                    }
                } else {
                    status = next
                    if (dialog?.isShowing == true && tab == 0) render()
                    if (autoEnabled && autoSync && !syncing &&
                        SystemClock.elapsedRealtime() - lastAutoAttempt > 30_000L
                    ) {
                        lastAutoAttempt = SystemClock.elapsedRealtime()
                        syncCoreNow()
                    }
                    if (token == pollToken && foreground && (autoEnabled || dialog?.isShowing == true)) {
                        main.postDelayed({ if (token == pollToken) poll() }, 1500)
                    }
                }
            }
        }, "hongguotv-device-poll").apply { isDaemon = true; start() }
    }

    /** 自动 / 一键同步只合并「追剧、观看状态、续播进度」，不改两端各自的播放设置。 */
    private fun syncCoreNow() {
        if (syncing) return
        val current = peer
        if (current == null) {
            lastSyncError = "未连接电视"
            prefs.edit().putString("lastSyncError", lastSyncError).apply()
            if (dialog?.isShowing == true) render()
            return
        }
        syncing = true
        lastSyncError = ""
        prefs.edit().putString("lastSyncError", "").apply()
        if (dialog?.isShowing == true) render()
        Thread({
            val remote = DeviceLink.post(current.url, JSONObject().put("action", "syncExport"))
            if (remote == null || remote.has("error")) {
                main.post { finishSync(false, remote?.optString("error").orEmpty().ifBlank { "电视没有响应，请确认同一 Wi-Fi 且电视端在前台" }) }
                return@Thread
            }
            val raw = remote.optString("data")
            val incoming = runCatching { LibraryBackup.decode(raw) }.getOrNull()
            if (incoming == null) {
                main.post { finishSync(false, "电视返回的同步数据格式不正确") }
                return@Thread
            }
            main.post {
                val local = library.snapshot()
                val core = incoming.copy(searches = emptyList(), settings = local.settings)
                val restored = runCatching { library.restore(core, false); library.flush() }
                if (restored.isFailure) {
                    finishSync(false, restored.exceptionOrNull()?.message ?: "写入本机失败")
                    return@post
                }
                val merged = runCatching { LibraryBackup.encode(library.snapshot()) }.getOrNull()
                if (merged == null) {
                    finishSync(false, "本机记录过大，先清理搜索历史再同步")
                    return@post
                }
                Thread({
                    // 预约账本随同一次同步走：电视合并后回传，手机再合并一次，两端一致。
                    runCatching {
                        val reply = DeviceLink.post(
                            current.url,
                            JSONObject().put("action", "reservations").put("data", reservations.export()),
                        )
                        val mergedBook = reply?.optString("data").orEmpty()
                        if (mergedBook.isNotBlank()) reservations.merge(mergedBook)
                    }
                    val push = DeviceLink.post(
                        current.url,
                        JSONObject()
                            .put("action", "syncImport")
                            .put("data", merged)
                            .put("overwrite", false),
                    )
                    main.post {
                        if (push == null || push.has("error")) {
                            finishSync(false, "本机已合并，但回传电视失败：${push?.optString("error").orEmpty().ifBlank { "电视未确认" }}")
                        } else {
                            finishSync(true, "")
                        }
                    }
                }, "hongguotv-device-merge-push").apply { isDaemon = true; start() }
            }
        }, "hongguotv-device-merge-pull").apply { isDaemon = true; start() }
    }

    private fun finishSync(success: Boolean, error: String) {
        syncing = false
        if (success) {
            lastSyncAt = System.currentTimeMillis()
            lastSyncError = ""
            prefs.edit().putLong("lastSyncAt", lastSyncAt).putString("lastSyncError", "").apply()

        } else {
            lastSyncError = error
            prefs.edit().putString("lastSyncError", lastSyncError).apply()
        }
        if (dialog?.isShowing == true) render()
    }

    private fun command(action: String, extra: JSONObject? = null) {
        val current = peer ?: return
        val payload = JSONObject().put("action", action)
        extra?.keys()?.forEach { key -> payload.put(key, extra.get(key)) }
        Thread({
            val result = DeviceLink.post(current.url, payload)
            main.post {
                if (result?.has("error") == true) toast(result.optString("error"))
                pollToken++
                poll()
            }
        }, "hongguotv-device-command").apply { isDaemon = true; start() }
    }

    private fun showPlaybackSettings() {
        val speeds = listOf(0.75f, 1f, 1.25f, 1.5f, 2f)
        val qualities = listOf(480, 720, 1080)
        tools.choose(
            "播放与弹幕设置",
            listOf("倍速 1.0×", "倍速 1.25×", "倍速 1.5×", "清晰度 720P", "清晰度 1080P", "电视端弹幕设置"),
            null,
            { choice ->
                when (choice) {
                    0, 1, 2 -> command("speed", JSONObject().put("value", speeds[choice].toDouble()))
                    3 -> command("quality", JSONObject().put("value", 720))
                    4 -> command("quality", JSONObject().put("value", 1080))
                    5 -> toast("请在电视播放页打开弹幕设置，手机端改不了电视的字体与特效")
                }
            },
            extra = "弹幕字号、特效和透明度在电视端设置；这里只调播放。",
        )
    }

    private fun showPaired() {
        val url = prefs.getString("url", null)
        if (url.isNullOrBlank()) {
            toast("还没有配对电视")
            return
        }
        tools.choose(
            "已配对电视",
            listOf("${prefs.getString("name", null) ?: "电视"} · $url"),
            null,
            { _ -> },
            extra = "撤销当前配对",
            onExtra = {
                prefs.edit().remove("url").remove("name").apply()
                disconnect()
            },
        )
    }

    private fun filter(data: BackupData): BackupData {
        val local = library.snapshot()
        return data.copy(
            favorites = if ("favorites" in sections) data.favorites else emptyList(),
            history = if ("history" in sections) data.history else emptyList(),
            watched = if ("watched" in sections) data.watched else emptySet(),
            searches = if ("searches" in sections) data.searches else emptyList(),
            settings = if ("settings" in sections) data.settings else local.settings,
            later = if ("later" in sections) data.later else emptyList(),
            hidden = if ("hidden" in sections) data.hidden else emptySet(),
        )
    }

    private fun pull(overwrite: Boolean = mode == "overwrite") {
        val current = peer ?: return
        busy = true
        render()
        Thread({
            val result = DeviceLink.post(current.url, JSONObject().put("action", "syncExport"))
            if (result == null || result.has("error")) {
                main.post { busy = false; toast(result?.optString("error") ?: "读取电视数据失败"); render() }
                return@Thread
            }
            val incoming = runCatching { LibraryBackup.decode(result.getString("data")) }.getOrNull()
            if (incoming == null) {
                main.post { busy = false; toast("电视返回的数据无法解析"); render() }
                return@Thread
            }
            main.post {
                runCatching {
                    val selected = filter(incoming)
                    if (overwrite) library.replace(selected, "settings" in sections)
                    else library.restore(selected, "settings" in sections)
                    if ("danmaku" in sections) applyPrefs("social", result.optJSONObject("danmaku"))
                    if ("appearance" in sections) applyPrefs("appearance", result.optJSONObject("appearance"))
                }.onFailure { toast(it.message ?: "写入本机失败") }
                busy = false
                toast("已从电视同步到手机")
                render()
            }
        }, "hongguotv-device-pull").apply { isDaemon = true; start() }
    }

    private fun push(overwrite: Boolean = mode == "overwrite") {
        val current = peer ?: return
        busy = true
        render()
        val data = runCatching { LibraryBackup.encode(filter(library.snapshot())) }.getOrNull()
        if (data == null) {
            busy = false
            toast("本机记录过大，先清理搜索历史再同步")
            render()
            return
        }
        val payload =
            JSONObject()
                .put("action", "syncImport")
                .put("data", data)
                .put("overwrite", overwrite)
                .put("danmaku", prefsJson("social").takeIf { "danmaku" in sections })
                .put("appearance", prefsJson("appearance").takeIf { "appearance" in sections })
        Thread({
            val result = DeviceLink.post(current.url, payload)
            main.post {
                busy = false
                toast(if (result?.has("error") == true) result.optString("error") else "已推送到电视")
                render()
            }
        }, "hongguotv-device-push").apply { isDaemon = true; start() }
    }

    private fun prefsJson(name: String): JSONObject {
        val out = JSONObject()
        activity.getSharedPreferences(name, 0).all.forEach { (key, value) ->
            when (value) {
                is Boolean, is Int, is Long, is Float, is String -> out.put(key, value)
            }
        }
        return out
    }

    private fun applyPrefs(name: String, source: JSONObject?) {
        if (source == null) return
        val edit = activity.getSharedPreferences(name, 0).edit()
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

    private fun checkRow(key: String, label: String): View {
        val selected = key in sections
        return row().apply {
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            background = TvStyle.shape(activity, if (selected) TvStyle.raised else Color.TRANSPARENT, radius = 8)
            setPadding(dp(6), 0, dp(6), 0)
            addView(text(if (selected) "✓" else "○", 14f, if (selected) TvStyle.accent else TvStyle.muted), LinearLayout.LayoutParams(dp(22), -2))
            addView(text(label, 13f, if (selected) TvStyle.text else TvStyle.muted), LinearLayout.LayoutParams(0, -2, 1f))
            setOnClickListener {
                if (key in sections) sections.remove(key) else sections.add(key)
                prefs.edit().putStringSet("sections", sections).apply()
                render()
            }
        }
    }

    private fun disabledRow(label: String, note: String): View =
        row().apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(6), 0, dp(6), 0)
            addView(text("○", 14f, TvStyle.muted), LinearLayout.LayoutParams(dp(22), -2))
            addView(text(label, 13f, TvStyle.muted), LinearLayout.LayoutParams(0, -2, 1f))
            addView(text(note, 10.5f, TvStyle.muted))
        }

    private fun switchRow(
        title: String,
        subtitle: String,
        checked: Boolean,
        onChange: (Boolean) -> Unit,
    ): View =
        row().apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(3), 0, dp(3))
            val column = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
            column.addView(text(title, 15f, TvStyle.text))
            column.addView(text(subtitle, 11.5f, TvStyle.muted).apply { setPadding(0, dp(2), 0, 0) })
            addView(column, LinearLayout.LayoutParams(0, -2, 1f))
            val toggle = Switch(activity).apply {
                isChecked = checked
                contentDescription = title
                setOnCheckedChangeListener { _, value -> onChange(value) }
            }
            addView(toggle, LinearLayout.LayoutParams(dp(52), dp(44)))
        }

    private fun divider(): View =
        View(activity).apply {
            setBackgroundColor(TvStyle.outline)
            layoutParams = LinearLayout.LayoutParams(-1, dp(1)).apply { topMargin = dp(6); bottomMargin = dp(2) }
        }

    private fun segment(label: String, value: String): TextView =
        text(label, 14f, if (mode == value) Color.WHITE else TvStyle.text).apply {
            gravity = Gravity.CENTER
            isClickable = true
            background = TvStyle.shape(activity, if (mode == value) TvStyle.accent else TvStyle.rasiedOrSurface(), radius = 20)
            setOnClickListener {
                mode = value
                prefs.edit().putString("syncMode", value).apply()
                render()
            }
        }

    private fun syncButton(title: String, subtitle: String, action: String, enabled: Boolean): View =
        LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(11), dp(14), dp(11))
            background = TvStyle.shape(activity, TvStyle.raised, radius = 12)
            alpha = if (enabled) 1f else .5f
            isClickable = enabled
            addView(text(title, 15f, TvStyle.text).apply { typeface = TvType.strong })
            addView(text(subtitle, 11.5f, TvStyle.muted).apply { setPadding(0, dp(2), 0, 0) })
            if (enabled) setOnClickListener {
                when (action) {
                    "pull" -> pull()
                    "push" -> push()
                    "syncNow", "mergeNow" -> syncCoreNow()
                    "pullOverwrite" -> pull(true)
                    "pushOverwrite" -> push(true)
                }
            }
        }

    private fun settingRow(title: String, subtitle: String, action: () -> Unit): View =
        row().apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = TvStyle.shape(activity, TvStyle.surface, radius = 10)
            isClickable = true
            setOnClickListener { action() }
            val textColumn = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
            textColumn.addView(text(title, 14.5f, TvStyle.text))
            textColumn.addView(text(subtitle, 11f, TvStyle.muted).apply { setPadding(0, dp(2), 0, 0) })
            addView(textColumn, LinearLayout.LayoutParams(0, -2, 1f))
            addView(text("›", 18f, TvStyle.muted))
        }.also { view -> (view as LinearLayout).layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) } }

    private fun transportButton(icon: String, description: String, action: String): TextView =
        text(icon, 17f, TvStyle.text).apply {
            gravity = Gravity.CENTER
            contentDescription = description
            isClickable = status != null
            alpha = if (status != null) 1f else .45f
            background = TvStyle.shape(activity, TvStyle.surface, radius = TvStyle.RADIUS_FULL)
            setOnClickListener { command(action) }
        }.also { button ->
            (button.parent as? ViewGroup)?.let { }
            button.layoutParams = LinearLayout.LayoutParams(dp(44), dp(44)).apply { leftMargin = dp(4); rightMargin = dp(4) }
        }

    private fun playButton(playing: Boolean): TextView =
        text(if (playing) "⏸" else "▶", 20f, Color.WHITE).apply {
            gravity = Gravity.CENTER
            contentDescription = if (playing) "暂停" else "播放"
            isClickable = status != null
            alpha = if (status != null) 1f else .45f
            background = TvStyle.shape(activity, TvStyle.accent, radius = 32)
            setOnClickListener { command(if (playing) "pause" else "resume") }
        }.also { it.layoutParams = LinearLayout.LayoutParams(dp(62), dp(62)).apply { leftMargin = dp(6); rightMargin = dp(6) } }

    private fun badge(text: String, on: Boolean): TextView =
        text(text, 11f, if (on) TvStyle.accent else TvStyle.muted).apply {
            gravity = Gravity.CENTER
            background = TvStyle.shape(activity, TvStyle.raised, radius = 12)
            setPadding(dp(8), dp(4), dp(8), dp(4))
        }

    private fun sectionTitle(parent: LinearLayout, title: String) {
        parent.addView(text(title, 16f, TvStyle.text).apply {
            typeface = TvType.strong
            setPadding(0, dp(16), 0, dp(6))
        })
    }

    private fun card(): LinearLayout =
        LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(14), dp(14), dp(14))
            background = TvStyle.shape(activity, TvStyle.surface, TvStyle.outline, 14)
        }

    private fun row(): LinearLayout = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }

    private fun space(width: Int, height: Int, weight: Float = 0f): View =
        View(activity).also { it.layoutParams = LinearLayout.LayoutParams(width, height, weight) }

    private fun text(value: String, size: Float, color: Int): TextView =
        TvTextView(activity).apply {
            text = value
            textSize = UiType.snap(size)
            setTextColor(color)
        }

    private fun clock(ms: Long): String {
        val total = (ms.coerceAtLeast(0) / 1000).toInt()
        return String.format(Locale.US, "%02d:%02d", total / 60, total % 60)
    }

    private fun toast(message: String) {
        if (message.isNotBlank()) Toast.makeText(activity, message, Toast.LENGTH_SHORT).show()
    }

    private fun dp(value: Int): Int = (value * activity.resources.displayMetrics.density).toInt()
}

/** 把 DeviceLink.discover 的回调切回主线程前的一层薄封装。 */
private object DeviceFinderBridge {
    fun discover(context: Context, found: (List<TvPeer>) -> Unit) {
        DeviceLink.discover(context, 2500L, found)
    }
}

private fun TvStyle.rasiedOrSurface(): Int = if (isLight) surface else raised
