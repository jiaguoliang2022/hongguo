// SPDX-License-Identifier: GPL-3.0-only
package com.hongguotv.core

/**
 * 播放取源的唯一配置入口。
 *
 * 2026-12-02 上游把批量取源切到 video_tab 单集 GET；后续再换路径时，
 * 只改这里，不再散落在 MobilePlayback / ContentRepository / Probe 中。
 *
 * App 启动时会从 GitHub 上游仓库同步端点，成功后用 [replaceSingleRoutes]
 * 替换这里的动态线路；同步失败或内容不合法时继续使用内置基线。
 */
object PlaybackRouteConfig {
    /** 现行单集取源路径（POST，gzip 单集正文）。 */
    const val SINGLE_MODEL_PATH = "/novel/player/video_model/v1/"

    /** 2026-12-02 的 video_tab 单集 GET，仅作为兼容回退。 */
    const val VIDEO_TAB_PATH = "/reading/bookapi/video_tab/video_model/v1/"

    /** v5 单集取源画像：与 2026-12-02 实测可用的 7.3.9.32 手机端一致。 */
    const val V5_VERSION_CODE = "73932"
    const val V5_VERSION_NAME = "7.3.9.32"
    const val V5_CHANNEL = "vivo_8662_64"
    const val V5_DEVICE_TYPE = "25053RT47C"
    const val V5_DEVICE_BRAND = "Redmi"
    const val V5_OS_VERSION = "16"
    const val V5_OS_API = "36"
    const val V5_RESOLUTION = "1280*2772"
    const val V5_DPI = "520"

    data class SingleGetRoute(
        val id: String,
        val host: String,
        val path: String = VIDEO_TAB_PATH,
    )

    private val builtInRoutes = listOf(
        SingleGetRoute("a", "api5-normal-sinfonlinea.fqnovel.com"),
        SingleGetRoute("b", "api5-normal-sinfonlineb.fqnovel.com"),
    )

    @Volatile
    private var activeRoutes: List<SingleGetRoute> = builtInRoutes

    /**
     * 单集 GET 的候选线路，按优先级排列。
     * 2026-12-02 A 域名可用，B 域名回 200/0B；保留 B 仅用于上游恢复时的自动切换。
     */
    val singleGetRoutes: List<SingleGetRoute>
        get() = activeRoutes

    val builtInSingleGetRoutes: List<SingleGetRoute>
        get() = builtInRoutes

    /**
     * 只接受 fqnovel 官方域名和 video_tab 单集路径，避免远端配置把流量带到
     * 任意地址；空列表或不合法内容一律拒绝并继续用内置线路。
     */
    fun replaceSingleRoutes(routes: List<SingleGetRoute>): Boolean {
        val clean = (routes + builtInRoutes)
            .filter { route ->
                route.host.endsWith(".fqnovel.com", ignoreCase = true) &&
                    route.host.isNotBlank() &&
                    (route.path.startsWith("/reading/bookapi/") || route.path.startsWith("/novel/player/")) &&
                    route.path.contains("video_model")
            }
            .distinctBy { it.host + it.path }
            .take(8)
        if (clean.isEmpty()) return false
        activeRoutes = clean
        return true
    }

    fun restoreBuiltIn() {
        activeRoutes = builtInRoutes
    }
}
