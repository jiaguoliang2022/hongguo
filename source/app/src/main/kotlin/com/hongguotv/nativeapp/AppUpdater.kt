// SPDX-License-Identifier: GPL-3.0-only
package com.hongguotv.nativeapp

// 唐三果应用更新流程：检查版本 -> 用户确认 -> 下载校验 -> 系统安装器。
// 自动检查只提示，不自动下载；播放页不弹任何更新提示。

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.FileProvider
import androidx.core.view.WindowInsetsControllerCompat
import com.hongguotv.core.AppUpdate
import com.hongguotv.core.AppUpdateRepository
import com.hongguotv.core.AppUpdateSource
import com.hongguotv.core.UpdateFiles
import java.io.File
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.Future

/** 前台更新器：只在 App 可见且不在播放时检查；任何下载都必须用户点“立即更新”。 */
class AppUpdater(
    private val activity: Activity,
    repository: AppUpdateSource? = null,
    private val idle: () -> Boolean,
) {
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private val preferences = activity.getSharedPreferences("app_updates", Activity.MODE_PRIVATE)
    private val repository = repository ?: AppUpdateRepository(
        Build.VERSION.SDK_INT,
        { preferences.getString("update_route", "auto") },
    )
    private val apk = File(activity.cacheDir, "updates/update.apk")

    private var task: Future<*>? = null
    private var generation = 0
    private var active = false
    private var busy = false
    private var available: AppUpdate? = null
    private var ready = false
    private var permissionRequested = false

    private var settingsDialog: AlertDialog? = null
    private var promptDialog: AlertDialog? = null
    private var progressDialog: AlertDialog? = null
    private var statusView: TextView? = null
    private var progressBarView: ProgressBar? = null
    private var progressPercentView: TextView? = null
    private var progressDetailView: TextView? = null
    private var anchor: View? = null
    private var status = "当前版本 ${BuildConfig.VERSION_NAME}"

    val showing: Boolean
        get() = settingsDialog?.isShowing == true || promptDialog?.isShowing == true || progressDialog?.isShowing == true

    private val auto: Boolean
        get() = preferences.getBoolean("automatic_check", true)

    private val ignoredVersion: Long
        get() = preferences.getLong("ignored_version", 0)

    /** 已经为哪个版本弹过窗：每个版本对每个用户只弹一次。 */
    private val promptedVersion: Long
        get() = preferences.getLong("prompted_version", 0)

    /** 本次冷启动是否已经查过一次：每次打开 App 都查一遍，保证新版本能被看到。 */
    private var checkedThisSession = false

    private val poll =
        object : Runnable {
            override fun run() {
                if (!active) return
                if (idle() && settingsDialog == null && promptDialog == null && progressDialog == null && !busy) {
                    val now = System.currentTimeMillis()
                    val pending = available
                    val lastPrompt = preferences.getLong("last_prompt", 0)
                    when {
                        pending != null && !ready && pending.versionCode != ignoredVersion &&
                            pending.versionCode != promptedVersion -> showPrompt(pending)
                        pending == null || !ready -> {
                            if (auto) {
                                val last = preferences.getLong("last_check", 0)
                                if (!checkedThisSession || now < last || now - last >= 60 * 60 * 1000L) {
                                    checkedThisSession = true
                                    check(silent = true)
                                }
                            }
                        }
                    }
                }
                main.postDelayed(this, 60_000)
            }
        }

    fun resume() {
        active = true
        main.removeCallbacks(poll)
        main.postDelayed(poll, 8000)
        val sessionState = activity.getSharedPreferences("update_install_session", 0)
        sessionState.getString("result_text", null)?.let {
            sessionState.edit().remove("result_text").apply()
            updateStatus(it)
        }
        if (permissionRequested) {
            permissionRequested = false
            if (Build.VERSION.SDK_INT < 26 || activity.packageManager.canRequestPackageInstalls())
                install()
            else {
                updateStatus("安装权限未开启，可重新点安装新版")
            }
        }
    }

    fun pause() {
        active = false
        main.removeCallbacks(poll)
        interrupt()
        settingsDialog?.dismiss()
        promptDialog?.dismiss()
        progressDialog?.dismiss()
    }

    fun interrupt() {
        generation++
        task?.cancel(true)
        task = null
        repository.cancel()
        runCatching { UpdateDownloadService.cancel(activity) }
        busy = false
    }

    fun destroy() {
        pause()
        worker.shutdownNow()
        Thread({ repository.close() }, "tangsanguo-update-cleanup").start()
    }

    private fun updateStatus(text: String) {
        status = text
        statusView?.text = text
    }

    private fun dp(value: Int) = (value * activity.resources.displayMetrics.density).toInt()

    private fun dialogWidthDp(): Int =
        if ((activity as? MainActivity)?.isTouchUi() == true) 340 else 560

    private fun mbText(bytes: Long): String = "%.1f".format(bytes / 1048576.0)

    /** 更新相关弹窗统一跟随当前主题，不再落回系统固定的深色 Dialog 主题。 */
    private fun styleDialog(dialog: AlertDialog, widthDp: Int = dialogWidthDp()) {
        dialog.setOnShowListener {
            dialog.window?.let { window ->
                window.setBackgroundDrawable(TvVisual.panel(activity, modal = true))
                window.setDimAmount(if (TvStyle.isLight) .38f else .62f)
                window.setLayout(
                    minOf(dp(widthDp), (activity.resources.displayMetrics.widthPixels * .94f).toInt()),
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                )
                WindowInsetsControllerCompat(window, window.decorView).apply {
                    isAppearanceLightStatusBars = TvStyle.isLight
                    isAppearanceLightNavigationBars = TvStyle.isLight
                }
            }
            dialog.findViewById<TextView>(android.R.id.message)?.apply {
                setTextColor(TvStyle.muted)
                setLineSpacing(0f, 1.28f)
            }
            val titleId = activity.resources.getIdentifier("alertTitle", "id", "android")
            if (titleId != 0) {
                dialog.findViewById<TextView>(titleId)?.apply {
                    setTextColor(TvStyle.text)
                    typeface = TvType.strong
                }
            }
            listOf(AlertDialog.BUTTON_POSITIVE, AlertDialog.BUTTON_NEGATIVE, AlertDialog.BUTTON_NEUTRAL)
                .forEach { which ->
                    dialog.getButton(which)?.let { button ->
                        themeAlertButton(button, which == AlertDialog.BUTTON_POSITIVE)
                    }
                }
        }
    }

    /** 系统 AlertDialog 的按钮默认没有可着色背景，必须显式换上主题圆角底，否则浅色主题下白字会消失。 */
    private fun themeAlertButton(button: Button, primary: Boolean) {
        val normal = if (primary) TvStyle.selection else TvStyle.surface
        val focus = if (primary) TvStyle.selection else TvStyle.raised
        button.apply {
            setAllCaps(false)
            textSize = UiType.LABEL
            typeface = if (primary) TvType.strong else TvType.regular
            setTextColor(if (primary) Color.WHITE else TvStyle.text)
            minWidth = 0
            minimumWidth = 0
            minHeight = 0
            minimumHeight = dp(44)
            setPadding(dp(20), 0, dp(20), 0)
            stateListAnimator = null
            background = TvStyle.shape(
                activity,
                normal,
                if (primary) Color.TRANSPARENT else TvStyle.outline,
                TvStyle.RADIUS_M,
            )
            isFocusable = true
            setOnFocusChangeListener { _, hasFocus ->
                background = TvStyle.shape(
                    activity,
                    if (hasFocus) focus else normal,
                    if (hasFocus) TvStyle.text else if (primary) Color.TRANSPARENT else TvStyle.outline,
                    TvStyle.RADIUS_M,
                )
            }
        }
    }

    private fun actionButton(label: String, primary: Boolean = false): Button {
        val normal = if (primary) TvStyle.selection else TvStyle.surface
        val focus = if (primary) TvStyle.selection else TvStyle.raised
        return Button(activity).apply {
            text = label
            textSize = UiType.LABEL
            setAllCaps(false)
            typeface = if (primary) TvType.strong else TvType.regular
            setTextColor(if (primary) Color.WHITE else TvStyle.text)
            minWidth = 0
            minimumWidth = 0
            minHeight = 0
            minimumHeight = 0
            setPadding(dp(18), 0, dp(18), 0)
            stateListAnimator = null
            background =
                TvStyle.shape(
                    activity,
                    normal,
                    if (primary) Color.TRANSPARENT else TvStyle.outline,
                    TvStyle.RADIUS_M,
                )
            isFocusable = true
            setOnFocusChangeListener { _, hasFocus ->
                background =
                    TvStyle.shape(
                        activity,
                        if (hasFocus) focus else normal,
                        if (hasFocus) TvStyle.text else if (primary) Color.TRANSPARENT else TvStyle.outline,
                        TvStyle.RADIUS_M,
                    )
            }
        }
    }

    private val routes =
        listOf(
            "auto" to "自动（测速失败再换）",
            "gh-proxy.com" to "gh-proxy",
            "github.com" to "GitHub 直连",
            "ghfast.top" to "ghfast",
            "ghproxy.net" to "ghproxy.net",
        )

    private fun routeLabel(): String =
        routes.firstOrNull { it.first == preferences.getString("update_route", "auto") }?.second
            ?: routes.first().second

    /** 浏览器下载兜底：软件内线路都被限速时，用户仍可一键交给浏览器。 */
    private fun openInBrowser(update: AppUpdate) {
        runCatching {
            activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(update.url)))
        }.onFailure {
            showInfo("无法打开浏览器", "请手动复制下载地址：${update.url}")
        }
    }

    /** 设置页入口：查看当前版本、自动检查开关，或手动检查。 */
    fun show(from: View?) {
        if (!active) return
        anchor = from
        settingsDialog?.dismiss()
        val body =
            LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(24), dp(12), dp(24), 0)
            }
        statusView =
            TvTextView(activity).apply {
                text = status
                textSize = UiType.LABEL
                setTextColor(TvStyle.text)
                includeFontPadding = false
                setPadding(0, 0, 0, dp(8))
            }
        body.addView(statusView)
        body.addView(
            TvTextView(activity).apply {
                text = "更新源：GitHub Releases（gh-proxy / ghfast / ghproxy 三路加速，另含 GitHub 直连），不走服务器。线路可选“自动”或手动锁定；手动模式不会偷偷换线。下载支持断点续传，中断后从已下载位置继续。发现新版后只弹提示，点“立即更新”后才开始下载。"
                textSize = UiType.BODY
                setTextColor(TvStyle.muted)
                includeFontPadding = false
                setPadding(0, 0, 0, dp(10))
            }
        )
        val routeRow =
            actionButton("更新线路：${routeLabel()}").apply {
                setOnClickListener {
                    val current = preferences.getString("update_route", "auto")
                    val index = routes.indexOfFirst { it.first == current }.coerceAtLeast(0)
                    val next = routes[(index + 1) % routes.size]
                    preferences.edit().putString("update_route", next.first).apply()
                    text = "更新线路：${next.second}"
                }
            }
        body.addView(
            routeRow,
            LinearLayout.LayoutParams(-1, dp(46)).apply { topMargin = dp(4); bottomMargin = dp(6) },
        )
        body.addView(
            CheckBox(activity).apply {
                text = "自动检查更新（每 6 小时，不自动下载）"
                textSize = UiType.BODY
                setTextColor(TvStyle.text)
                buttonTintList = ColorStateList.valueOf(TvStyle.accent)
                isChecked = auto
                setOnCheckedChangeListener { _, enabled ->
                    preferences.edit().putBoolean("automatic_check", enabled).apply()
                }
            }
        )
        body.addView(
            TvTextView(activity).apply {
                text = "播放中不会弹更新提示；回到首页或设置页后再提示。收藏与观看记录保留。"
                textSize = UiType.BODY
                setTextColor(TvStyle.muted)
                includeFontPadding = false
                setPadding(0, dp(8), 0, dp(8))
            }
        )
        val next =
            AlertDialog.Builder(activity)
                .setTitle("版本与更新 · ${BuildConfig.VERSION_NAME}")
                .setView(ScrollView(activity).apply { addView(body) })
                .setNegativeButton("关闭", null)
                .setPositiveButton("检查更新", null)
                .create()
        styleDialog(next)
        settingsDialog = next
        next.setOnDismissListener {
            if (settingsDialog === next) {
                settingsDialog = null
                statusView = null
            }
            if (from?.isAttachedToWindow == true) from.requestFocus()
        }
        next.show()
        next.getButton(AlertDialog.BUTTON_POSITIVE).apply {
            text = when {
                ready -> "安装新版"
                available != null -> "查看更新"
                else -> "检查更新"
            }
            setOnClickListener {
                when {
                    ready -> {
                        next.dismiss()
                        install()
                    }
                    available != null -> {
                        next.dismiss()
                        showPrompt(available!!)
                    }
                    else -> {
                        next.dismiss()
                        check(silent = false)
                    }
                }
            }
        }
    }

    private fun showPrompt(update: AppUpdate) {
        if (!active || !idle()) return
        promptDialog?.dismiss()
        preferences.edit()
            .putLong("last_prompt", System.currentTimeMillis())
            .putLong("prompted_version", update.versionCode)
            .apply()
        val sizeText = "%.1f".format(update.size / 1048576.0)
        val message = buildString {
            append("本次更新内容：\n")
            append(update.notes.ifBlank { "问题修复与稳定性改进" })
            append("\n\n安装包 ")
            append(sizeText)
            append(" MB，下载后由系统覆盖安装，不影响观看记录。\n")
            append("点「以后再说」本次不再提示，想更新时去 设置 → 关于与高级 → 版本与更新。")
        }
        val dialog =
            AlertDialog.Builder(activity)
                .setTitle("发现新版本 ${update.versionName}")
                .setMessage(message)
                .setPositiveButton("立即更新", null)
                .setNegativeButton("以后再说", null)
                .create()
        styleDialog(dialog)
        promptDialog = dialog
        dialog.setOnDismissListener {
            if (promptDialog === dialog) promptDialog = null
        }
        dialog.show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            dialog.dismiss()
            download(update)
        }
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener {
            // 取消后这个版本不再弹；出现更高的版本会重新提示。
            preferences.edit()
                .putLong("ignored_version", update.versionCode)
                .putLong("prompted_version", update.versionCode)
                .putLong("last_prompt", System.currentTimeMillis())
                .apply()
            dialog.dismiss()
        }
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).post {
            if (promptDialog === dialog) dialog.getButton(AlertDialog.BUTTON_POSITIVE).requestFocus()
        }
    }

    private fun showInstallPrompt(update: AppUpdate) {
        if (!active) return
        val dialog =
            AlertDialog.Builder(activity)
                .setTitle("新版已下载")
                .setMessage("${update.versionName} 已下载并校验完成。\n\n现在安装吗？安装会覆盖当前版本，收藏和观看记录保留。")
                .setPositiveButton("安装", null)
                .setNegativeButton("稍后", null)
                .create()
        styleDialog(dialog)
        promptDialog = dialog
        dialog.setOnDismissListener {
            if (promptDialog === dialog) promptDialog = null
        }
        dialog.show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            dialog.dismiss()
            install()
        }
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).post {
            if (promptDialog === dialog) dialog.getButton(AlertDialog.BUTTON_POSITIVE).requestFocus()
        }
    }

    private fun showDownloadFailed(message: String, update: AppUpdate) {
        if (!active) return
        val dialog =
            AlertDialog.Builder(activity)
                .setTitle("下载失败")
                .setMessage("$message\n\n已下载的部分会保留，下次可继续；如果加速线路一直超时，可直接用浏览器下载。")
                .setPositiveButton("浏览器下载", null)
                .setNegativeButton("知道了", null)
                .create()
        styleDialog(dialog, 340)
        dialog.show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            dialog.dismiss()
            openInBrowser(update)
        }
    }

    private fun showInfo(title: String, message: String) {
        if (!active) return
        val dialog =
            AlertDialog.Builder(activity)
                .setTitle(title)
                .setMessage(message)
                .setPositiveButton("知道了", null)
                .create()
        styleDialog(dialog, 320)
        dialog.show()
    }

    private fun <T> work(action: () -> T, done: (T) -> Unit, failed: (String) -> Unit = { updateStatus(it) }) {
        busy = true
        val ticket = ++generation
        task =
            worker.submit {
                try {
                    val result = action()
                    main.post {
                        if (active && generation == ticket) {
                            busy = false
                            done(result)
                        }
                    }
                } catch (e: Exception) {
                    main.post {
                        if (active && generation == ticket) {
                            busy = false
                            ready = false
                            failed(if (e is IOException) e.message ?: "更新失败，请重试" else "更新校验失败，请重试")
                        }
                    }
                }
            }
    }

    private fun check(silent: Boolean) {
        if (busy || !active || !idle()) return
        preferences.edit().putLong("last_check", System.currentTimeMillis()).apply()
        updateStatus("正在检查新版…")
        work(
            { repository.latest() },
            { update ->
                val newer = update.newerThan(BuildConfig.VERSION_CODE.toLong(), Build.VERSION.SDK_INT)
                when {
                    !newer -> {
                        available = null
                        ready = false
                        status = if (update.versionCode > BuildConfig.VERSION_CODE && update.minSdk > Build.VERSION.SDK_INT)
                            "新版需要 Android API ${update.minSdk}，当前设备继续使用本版"
                        else
                            "已是最新版本 ${BuildConfig.VERSION_NAME}"
                        if (!silent) showInfo("版本与更新", status)
                    }
                    silent && (update.versionCode == ignoredVersion || update.versionCode == promptedVersion) -> {
                        available = update
                        ready = false
                        updateStatus("发现 ${update.versionName}，已提示过本版；可在 设置 → 版本与更新 里手动更新")
                    }
                    else -> {
                        available = update
                        ready = false
                        updateStatus("发现新版本 ${update.versionName}")
                        showPrompt(update)
                    }
                }
            },
            { message ->
                updateStatus(message)
                if (!silent) showInfo("检查更新失败", message)
            },
        )
    }

    private fun download(update: AppUpdate) {
        if (busy || !active || !idle()) return
        val percent = TvTextView(activity).apply {
            text = "0%"
            textSize = UiType.HEADING
            typeface = TvType.strong
            setTextColor(TvStyle.text)
            gravity = android.view.Gravity.END
            minWidth = dp(76)
        }
        val title =
            TvTextView(activity).apply {
                text = "正在下载"
                textSize = UiType.TITLE
                typeface = TvType.strong
                setTextColor(TvStyle.text)
            }
        val version =
            TvTextView(activity).apply {
                text = "${update.versionName} · ${mbText(update.size)} MB"
                textSize = UiType.BODY
                setTextColor(TvStyle.muted)
                setPadding(0, dp(5), 0, 0)
            }
        val left =
            LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                addView(title)
                addView(version)
            }
        val header =
            LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL
                addView(left)
                addView(percent)
            }
        val bar =
            ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply {
                max = 100
                progress = 0
                isIndeterminate = false
                progressDrawable = UpdateProgressDrawable(activity)
                minimumHeight = 0
                setPadding(0, 0, 0, 0)
                layoutParams =
                    LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        dp(8),
                    ).apply { topMargin = dp(18) }
            }
        val detail =
            TvTextView(activity).apply {
                text = "已下载 0.0 MB / ${mbText(update.size)} MB"
                textSize = UiType.CAPTION
                setTextColor(TvStyle.muted)
                setPadding(0, dp(7), 0, 0)
            }
        val cancel = actionButton("取消")
        cancel.layoutParams = LinearLayout.LayoutParams(dp(112), dp(44))
        val footer =
            LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.END
                setPadding(0, dp(20), 0, 0)
                addView(cancel)
            }
        val content =
            LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(24), dp(22), dp(24), dp(18))
                addView(header)
                addView(bar)
                addView(detail)
                addView(footer)
            }
        val dialog =
            AlertDialog.Builder(activity)
                .setView(content)
                .setCancelable(false)
                .create()
        styleDialog(dialog)
        progressDialog = dialog
        progressBarView = bar
        progressPercentView = percent
        progressDetailView = detail
        dialog.show()
        if ((activity as? MainActivity)?.isTouchUi() != true) cancel.requestFocus()
        // 下载本体放进前台服务：切后台/息屏都继续，进度仍回显在这个弹窗里。
        val ticket = ++generation
        busy = true
        val probe =
            object : UpdateDownloadHub.Listener {
                override fun onUpdate(percent: Int) {
                    main.post {
                        if (generation == ticket && active) {
                            val shown = percent.coerceIn(0, 100)
                            progressBarView?.progress = shown
                            progressPercentView?.text = "$shown%"
                            progressDetailView?.text =
                                "已下载 ${mbText(update.size * shown / 100)} MB / ${mbText(update.size)} MB"
                        }
                    }
                }

                override fun onFinished(error: String?, cancelled: Boolean) {
                    main.post {
                        if (generation != ticket) return@post
                        UpdateDownloadHub.clear(this)
                        dialog.dismiss()
                        if (cancelled) {
                            busy = false
                            updateStatus("已取消下载，继续使用当前版本")
                            return@post
                        }
                        if (error != null) {
                            busy = false
                            updateStatus(error)
                            showDownloadFailed(error, update)
                            return@post
                        }
                        work(
                            { validateApk(update) },
                            {
                                ready = true
                                updateStatus("${update.versionName} 已下载并校验")
                                showInstallPrompt(update)
                            },
                            { message ->
                                updateStatus(message)
                                showDownloadFailed(message, update)
                            },
                        )
                    }
                }
            }
        UpdateDownloadHub.listen(probe)
        dialog.setOnDismissListener {
            if (progressDialog === dialog) {
                progressDialog = null
                progressBarView = null
                progressPercentView = null
                progressDetailView = null
            }
        }
        cancel.setOnClickListener {
            UpdateDownloadHub.clear(probe)
            UpdateDownloadService.cancel(activity)
            interrupt()
            dialog.dismiss()
            updateStatus("已取消下载，继续使用当前版本")
        }
        UpdateDownloadService.start(
            activity, update,
            preferences.getString("update_route", "auto") ?: "auto",
        )
    }

    @Suppress("DEPRECATION")
    private fun validateApk(update: AppUpdate) {
        if (!UpdateFiles.verify(apk, update)) throw IOException("安装包校验未通过，请重新下载")
        val pm = activity.packageManager
        val flags = UpdateApkSignatures.flags()
        val candidate = pm.getPackageArchiveInfo(apk.path, flags) ?: throw IOException("安装包无法识别")
        val installed = pm.getPackageInfo(activity.packageName, flags)
        val version =
            if (Build.VERSION.SDK_INT >= 28) candidate.longVersionCode
            else candidate.versionCode.toLong()
        if (
            candidate.packageName != activity.packageName ||
                version != update.versionCode ||
                candidate.versionName != update.versionName ||
                version <= BuildConfig.VERSION_CODE ||
                (Build.VERSION.SDK_INT >= 24 && candidate.applicationInfo?.minSdkVersion != update.minSdk)
        )
            throw IOException("新版包名或版本不匹配，已阻止安装")
        UpdateApkSignatures.verify(installed, candidate)
    }

    private var legacyApk: File? = null
    private var installerFailure = ""

    /** 仅 Android 6 准备旧式入口；外部目录不可用时仍保留内容授权入口。 */
    private fun prepareLegacyApk(update: AppUpdate) {
        legacyApk = null
        if (Build.VERSION.SDK_INT >= 24) return
        legacyApk =
            runCatching {
                val directory = activity.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
                    ?: throw IOException("外部目录不可用")
                stageLegacyApk(apk, directory) { UpdateFiles.verify(it, update) }
            }.onFailure {
                android.util.Log.w("HongguoTV", "Legacy update copy failed: ${installerError(it)}")
            }.getOrNull()
    }

    /** 依次尝试安装入口；查询结果不能作为是否允许启动的依据。 */
    private fun launchInstaller(uri: Uri): Boolean {
        val fileUri = if (Build.VERSION.SDK_INT < 24) legacyApk?.let(Uri::fromFile) else null
        val sources = installerIntents(uri, fileUri)
        val failures = mutableMapOf<String, Int>()
        sources.forEachIndexed { index, candidate ->
            candidate.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            candidate.clipData = ClipData.newRawUri("更新安装包", uri)
            val result = runCatching { activity.startActivity(candidate) }
            if (result.isSuccess) return true
            val reason = installerError(result.exceptionOrNull()!!)
            failures[reason] = (failures[reason] ?: 0) + 1
            android.util.Log.w(
                "HongguoTV",
                "Update installer entry=${index + 1} scheme=${candidate.data?.scheme} failure=$reason",
            )
        }
        installerFailure =
            "已尝试 ${sources.size} 个入口：" +
                failures.entries.joinToString("，") { "${it.key} ${it.value}" }
        return false
    }

    companion object {
        /** 常见电视/手机安装器的组件名；隐式匹配失败时按组件直达。 */
        private val INSTALLER_COMPONENTS =
            listOf(
                "com.android.packageinstaller" to "com.android.packageinstaller.InstallStart",
                "com.google.android.packageinstaller" to "com.android.packageinstaller.InstallStart",
                "com.miui.packageinstaller" to "com.miui.packageinstaller.PackageInstallerActivity",
                "com.android.packageinstaller" to "com.android.packageinstaller.PackageInstallerActivity",
                "com.google.android.packageinstaller" to "com.google.android.packageinstaller.PackageInstallerActivity",
            )

        /** 先尝试内容授权入口，再尝试 Android 6 外部副本的旧式文件入口。 */
        internal fun installerIntents(uri: Uri, fileUri: Uri?): List<Intent> {
            val type = "application/vnd.android.package-archive"
            val sources = mutableListOf<Intent>()
            val uris = listOfNotNull(uri, fileUri?.takeIf { Build.VERSION.SDK_INT < 24 })
            for (source in uris) {
                if (Build.VERSION.SDK_INT < 26)
                    sources += Intent(Intent.ACTION_INSTALL_PACKAGE).setDataAndType(source, type)
                sources += Intent(Intent.ACTION_VIEW).setDataAndType(source, type)
                for ((pkg, cls) in INSTALLER_COMPONENTS) {
                    sources += Intent(Intent.ACTION_VIEW).setClassName(pkg, cls).setDataAndType(source, type)
                    if (Build.VERSION.SDK_INT < 26)
                        sources += Intent(Intent.ACTION_INSTALL_PACKAGE).setClassName(pkg, cls).setDataAndType(source, type)
                }
            }
            return sources
        }

        /** 不放宽私有目录权限；复制完成并校验后才暴露旧式文件路径。 */
        internal fun stageLegacyApk(source: File, directory: File, verify: (File) -> Boolean): File {
            if (!directory.isDirectory && !directory.mkdirs()) throw IOException("无法准备外部安装目录")
            val target = File(directory, "guoying-tv-update.apk")
            val temporary = File(directory, "guoying-tv-update.apk.part")
            try {
                source.inputStream().use { input -> temporary.outputStream().use { input.copyTo(it) } }
                if (!verify(temporary)) throw IOException("外部安装副本校验失败")
                if (!temporary.renameTo(target)) throw IOException("无法保存外部安装副本")
                return target
            } finally {
                temporary.delete()
            }
        }

        internal fun installerError(error: Throwable): String =
            when (error) {
                is android.content.ActivityNotFoundException -> "入口不存在"
                is SecurityException -> "系统拒绝"
                else -> "调用失败"
            }
    }

    private fun install() {
        val update = available ?: return
        if (busy || !active || !ready) return
        work(
            {
                validateApk(update)
                prepareLegacyApk(update)
            },
            {
                try {
                    if (
                        Build.VERSION.SDK_INT >= 26 &&
                            !activity.packageManager.canRequestPackageInstalls()
                    ) {
                        val opened =
                            runCatching {
                                activity.startActivity(
                                    Intent(
                                        Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                        Uri.parse("package:${activity.packageName}"),
                                    )
                                )
                                true
                            }.getOrDefault(false)
                        if (opened) {
                            permissionRequested = true
                            updateStatus("已打开安装权限设置，允许后返回这里再次点安装新版")
                            return@work
                        }
                    }
                    val uri = FileProvider.getUriForFile(activity, "${activity.packageName}.updates", apk)
                    if (!launchInstaller(uri)) {
                        updateStatus("正在准备系统兼容安装…")
                        work(
                            { runCatching { UpdateInstallSession.submit(activity, apk) } },
                            { result ->
                                if (result.isSuccess) {
                                    updateStatus("已提交系统安装会话，请在系统确认页继续安装")
                                } else {
                                    android.util.Log.w(
                                        "HongguoTV",
                                        "Update session failed: ${installerError(result.exceptionOrNull()!!)}",
                                    )
                                    val openedSettings =
                                        runCatching {
                                            activity.startActivity(Intent(Settings.ACTION_SECURITY_SETTINGS))
                                            true
                                        }.getOrDefault(false)
                                    if (openedSettings) {
                                        updateStatus("已打开系统安全设置，请查找并允许「未知来源」，返回后再次点安装新版")
                                    } else {
                                        updateStatus(
                                            "无法打开系统安装器（$installerFailure）。" +
                                                (
                                                    if (legacyApk != null)
                                                        "安装副本位于 Android/data/${activity.packageName}/files/Download/guoying-tv-update.apk，可尝试用文件管理器打开。"
                                                    else
                                                        "请从正式发布页下载并用系统文件管理器安装新版。"
                                                )
                                        )
                                    }
                                }
                            },
                        )
                    }
                } catch (error: Exception) {
                    permissionRequested = false
                    android.util.Log.w("HongguoTV", "Update installer setup failed: ${installerError(error)}")
                    updateStatus("安装入口准备失败（${installerError(error)}），请通过系统文件管理器安装新版")
                }
            },
            { updateStatus("准备安装失败，请重试") },
        )
    }
}

/** 更新下载进度条：圆角轨道 + 主题红色填充，避免系统默认细线在高分屏上发灰。 */
private class UpdateProgressDrawable(context: Context) : Drawable() {
    private val density = context.resources.displayMetrics.density
    private val track =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = TvStyle.raised
            style = Paint.Style.FILL
        }
    private val fill =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = TvStyle.selection
            style = Paint.Style.FILL
        }
    private val rect = RectF()

    override fun draw(canvas: Canvas) {
        val bounds = bounds
        if (bounds.isEmpty) return
        val radius = bounds.height() / 2f
        rect.set(bounds)
        canvas.drawRoundRect(rect, radius, radius, track)
        val ratio = level / 10_000f
        if (ratio > 0f) {
            rect.set(bounds.left.toFloat(), bounds.top.toFloat(), bounds.left + bounds.width() * ratio, bounds.bottom.toFloat())
            canvas.drawRoundRect(rect, radius, radius, fill)
        }
    }

    override fun onLevelChange(level: Int): Boolean {
        invalidateSelf()
        return true
    }

    override fun setAlpha(alpha: Int) {
        track.alpha = alpha
        fill.alpha = alpha
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        track.colorFilter = colorFilter
        fill.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

    override fun getIntrinsicHeight(): Int = (8 * density).toInt()
    override fun getIntrinsicWidth(): Int = (120 * density).toInt()
}
