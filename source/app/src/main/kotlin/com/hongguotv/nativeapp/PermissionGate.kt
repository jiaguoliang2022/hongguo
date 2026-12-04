// SPDX-License-Identifier: GPL-3.0-only
package com.hongguotv.nativeapp

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast

/**
 * 权限统一入口。
 *
 * 原则：安装/更新后第一次启动一次性问清楚；拒绝过的，用到对应功能时再问一次；
 * 如果被“永久拒绝”，就引导去系统设置，回到 App 时自动复查并继续原来的操作。
 */
internal object PermissionGate {

    const val REQUEST = 0x5A30

    enum class Kind(val permission: String, val title: String, val why: String) {
        AUDIO(
            Manifest.permission.RECORD_AUDIO,
            "麦克风",
            "语音找剧、按住对小智说话需要麦克风。不授权也能用，改成打字就行。",
        ),
        NOTIFY(
            Manifest.permission.POST_NOTIFICATIONS,
            "通知",
            "预约提醒、下载完成和软件更新提示需要通知权限。不授权只是收不到提醒。",
        ),
    }

    private fun supported(kind: Kind): Boolean =
        kind != Kind.NOTIFY || Build.VERSION.SDK_INT >= 33

    fun required(): List<Kind> = Kind.entries.filter(::supported)

    fun granted(context: Context, kind: Kind): Boolean =
        !supported(kind) ||
            context.checkSelfPermission(kind.permission) == PackageManager.PERMISSION_GRANTED

    fun missing(context: Context): List<Kind> = required().filterNot { granted(context, it) }

    /** 被问过一次就记下来，避免每次开机都弹。 */
    fun markAsked(context: Context, kind: Kind) {
        context.getSharedPreferences("permissions", Context.MODE_PRIVATE)
            .edit().putBoolean("asked-${kind.name}", true).apply()
    }

    fun asked(context: Context, kind: Kind): Boolean =
        context.getSharedPreferences("permissions", Context.MODE_PRIVATE)
            .getBoolean("asked-${kind.name}", false)

    fun openSystemSettings(activity: Activity) {
        runCatching {
            activity.startActivity(
                Intent(
                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.fromParts("package", activity.packageName, null),
                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }.onFailure {
            Toast.makeText(activity, "打不开系统设置，请在系统里手动授予权限", Toast.LENGTH_LONG).show()
        }
    }
}
