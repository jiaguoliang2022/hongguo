// SPDX-License-Identifier: GPL-3.0-only
package com.hongguotv.nativeapp

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

/**
 * 小智激活卡片：把“设备号 + 激活码 + 下一步动作”放到首屏。
 *
 * 参照官方小智面板的做法：大号 6 位激活码、自动检测状态、复制、去绑定和教程入口；
 * 这里把“去控制台”换成 App 内手机号登录，登录后由 [XiaozhiAccount] 自动完成绑定。
 */
class XiaozhiActivationCard(
    context: Context,
    private val device: XiaozhiDevice,
    private val account: XiaozhiAccount,
    private val onLogin: () -> Unit,
    private val onTutorial: () -> Unit,
    private val onBound: () -> Unit = {},
) : LinearLayout(context) {

    private val codeText = TextView(context)
    private val macText = TextView(context)
    private val statusText = TextView(context)
    private val primary = TextView(context)
    private var last: XiaozhiDevice.State = device.stored()
    private var notice = ""

    init {
        orientation = VERTICAL
        setPadding(dp(16), dp(14), dp(16), dp(10))
        background = TvStyle.shape(context, Color.parseColor("#241A16"), Color.parseColor("#7C3A1D"), 18)

        addView(
            TextView(context).apply {
                text = "🔗  激活小智 AI 助手"
                setTextColor(TvStyle.text)
                textSize = UiType.snap(17f)
                setTypeface(null, Typeface.BOLD)
            }
        )
        addView(
            TextView(context).apply {
                text = "绑定后能和小智连续对话、换集、播放；未绑定时先登录一次，绑定后自动继续刚才的话。"
                setTextColor(TvStyle.muted)
                textSize = UiType.snap(11.5f)
                setLineSpacing(dp(2).toFloat(), 1f)
                setPadding(0, dp(5), 0, dp(8))
            }
        )

        statusText.apply {
            text = "◌ 正在自动检测配对状态，绑定后自动连接"
            setTextColor(Color.parseColor("#FB923C"))
            textSize = UiType.snap(11.5f)
            setPadding(0, 0, 0, dp(10))
        }
        addView(statusText, LayoutParams(-1, -2))

        val codeBox =
            LinearLayout(context).apply {
                orientation = VERTICAL
                gravity = Gravity.CENTER
                setPadding(dp(10), dp(12), dp(10), dp(10))
                background = TvStyle.shape(context, TvStyle.raised, TvStyle.outline, 14)
            }
        codeText.apply {
            text = "------"
            setTextColor(TvStyle.accent)
            textSize = UiType.snap(30f)
            letterSpacing = 0.16f
            gravity = Gravity.CENTER
            setTypeface(null, Typeface.BOLD)
        }
        codeBox.addView(codeText, LayoutParams(-1, -2))
        macText.apply {
            text = "设备 MAC："
            setTextColor(TvStyle.muted)
            textSize = UiType.snap(10.5f)
            gravity = Gravity.CENTER
            setPadding(0, dp(4), 0, 0)
        }
        codeBox.addView(macText, LayoutParams(-1, -2))
        addView(codeBox, LayoutParams(-1, -2).apply { bottomMargin = dp(9) })

        val actions = LinearLayout(context).apply { orientation = HORIZONTAL }
        actions.addView(
            action("复制激活码", Color.parseColor("#2B2B33"), TvStyle.text) {
                val state = last
                val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                clipboard.setPrimaryClip(
                    ClipData.newPlainText(
                        "小智设备激活码",
                        "设备 MAC：${state.deviceId}\n激活码：${state.code.ifBlank { "（请先点立即检测）" }}",
                    )
                )
                Toast.makeText(context, "已复制设备 MAC 和激活码", Toast.LENGTH_SHORT).show()
            },
            LayoutParams(0, -2).apply { weight = 1f; rightMargin = dp(8) },
        )
        primary.apply {
            gravity = Gravity.CENTER
            setPadding(dp(6), dp(10), dp(6), dp(10))
            background = TvStyle.shape(context, TvStyle.accent, TvStyle.accent, 12)
            setTextColor(Color.WHITE)
            textSize = UiType.snap(13f)
            setTypeface(null, Typeface.BOLD)
            isClickable = true
            // 电视遥控器：激活/重连按钮必须能被方向键选中，聚焦时给出明显描边。
            isFocusable = true
            isFocusableInTouchMode = false
            setOnFocusChangeListener { view, hasFocus ->
                view.background =
                    TvStyle.shape(
                        context,
                        if (hasFocus) Color.parseColor("#FF8F5A") else TvStyle.accent,
                        if (hasFocus) Color.WHITE else TvStyle.accent,
                        12,
                    )
                view.scaleX = if (hasFocus) 1.04f else 1f
                view.scaleY = if (hasFocus) 1.04f else 1f
            }
            setOnClickListener { onLogin() }
        }
        actions.addView(primary, LayoutParams(0, -2).apply { weight = 1.15f })
        addView(actions, LayoutParams(-1, -2))

        addView(
            action("查看如何配对（从注册到使用完整教程）", Color.parseColor("#3A2117"), Color.parseColor("#FDBA74"), filled = false) {
                onTutorial()
            },
            LayoutParams(-1, -2).apply { topMargin = dp(8) },
        )

        val retry =
            TextView(context).apply {
                text = "立即检测一次"
                setTextColor(TvStyle.muted)
                textSize = UiType.snap(11.5f)
                gravity = Gravity.CENTER
                setPadding(dp(4), dp(9), dp(4), dp(3))
                isClickable = true
                isFocusable = true
                isFocusableInTouchMode = false
                setOnFocusChangeListener { view, hasFocus ->
                    (view as TextView).setTextColor(if (hasFocus) Color.WHITE else TvStyle.muted)
                    view.scaleX = if (hasFocus) 1.03f else 1f
                    view.scaleY = if (hasFocus) 1.03f else 1f
                }
                setOnClickListener { refresh() }
            }
        addView(retry, LayoutParams(-1, -2))

        addOnAttachStateChangeListener(
            object : OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) {
                    render(device.stored())
                }

                override fun onViewDetachedFromWindow(v: View) = Unit
            }
        )
        render(last)
    }

    fun render(state: XiaozhiDevice.State) {
        last = state
        codeText.text = state.code.ifBlank { "------" }
        macText.text = "设备 MAC：${state.deviceId}"
        primary.text = if (account.signedIn()) "一键重新激活" else "手机号登录激活"
        statusText.text =
            when {
                notice.isNotBlank() -> notice
                state.loading -> "◌ 正在检测配对状态…"
                state.error.isNotBlank() -> "检测失败：${state.error}，可点下方重试"
                state.bound -> "✓ 已绑定，正在连接智能体"
                else -> "◌ 正在自动检测配对状态，绑定后自动连接"
            }
        statusText.setTextColor(
            if (notice.isNotBlank()) Color.parseColor("#F87171")
            else if (state.bound) Color.parseColor("#4ADE80") else Color.parseColor("#FB923C")
        )
        if (state.bound) {
            notice = ""
            visibility = View.GONE
        }
    }

    /** 控制台删除智能体后，激活卡要重新露出来并明确告诉用户发生了什么。 */
    fun showDeleted() {
        notice = "⚠ 原智能体已被删除，正在生成新的激活码…"
        visibility = View.VISIBLE
        statusText.text = notice
        statusText.setTextColor(Color.parseColor("#F87171"))
    }

    /** 新激活码已经拿到、只差用户点一下绑定时，保留“被删除”的上下文。 */
    fun showDeletedReady(message: String = "⚠ 原智能体已被删除，新激活码已生成，点“一键重新激活”即可恢复") {
        notice = message
        visibility = View.VISIBLE
        statusText.text = notice
        statusText.setTextColor(Color.parseColor("#F87171"))
    }

    fun clearDeletedNotice() {
        notice = ""
    }

    fun refresh() {
        statusText.text = "◌ 正在向小智账号核对这台设备…"
        val mac = last.deviceId
        if (!account.signedIn()) {
            statusText.text = "还没登录小智账号，只能刷新设备码；登录后才能核对绑定"
            device.refresh { state -> post { render(state) } }
            return
        }
        Thread {
            val check = account.verifyDeviceBinding(mac)
            post {
                when {
                    check == "正常" -> {
                        device.markBound()
                        notice = ""
                        render(device.stored())
                        onBound()
                    }
                    check == "设备未绑定" || check == "没有智能体" -> {
                        notice = "账号里没有这台设备，已重新获取激活码"
                        device.markUnbound(last.code)
                        device.refresh { state -> post { render(state) } }
                    }
                    else -> {
                        notice = check
                        statusText.text = check
                        statusText.setTextColor(Color.parseColor("#F87171"))
                    }
                }
            }
        }.start()
    }

    private fun action(label: String, bgColor: Int, fgColor: Int, filled: Boolean = true, onClick: () -> Unit): TextView =
        TextView(context).apply {
            text = label
            gravity = Gravity.CENTER
            setPadding(dp(8), dp(10), dp(8), dp(10))
            background =
                if (filled) TvStyle.shape(context, bgColor, TvStyle.outline, 12)
                else TvStyle.shape(context, bgColor, fgColor, 12)
            setTextColor(fgColor)
            textSize = UiType.snap(if (filled) 12.5f else 11.5f)
            isClickable = true
            // 遥控器方向键可落到“复制激活码/教程”等按钮上。
            isFocusable = true
            isFocusableInTouchMode = false
            setOnFocusChangeListener { view, hasFocus ->
                view.background =
                    TvStyle.shape(
                        context,
                        if (hasFocus) Color.parseColor("#3A3A46") else bgColor,
                        if (hasFocus) Color.WHITE else if (filled) TvStyle.outline else fgColor,
                        12,
                    )
                view.scaleX = if (hasFocus) 1.04f else 1f
                view.scaleY = if (hasFocus) 1.04f else 1f
            }
            setOnClickListener { onClick() }
        }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
