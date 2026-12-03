// SPDX-License-Identifier: GPL-3.0-only
package com.hongguotv.core

enum class ContentType(val storedValue: String, val label: String, val searchTab: Int) {
    COMIC("comic", "漫剧", 19),
    SHORT("short", "真人剧", 11),
    AI("ai", "AI剧", 20);

    companion object {
        fun fromStored(value: String?): ContentType {
            val stored = value?.trim().orEmpty()
            return entries.firstOrNull { it.storedValue == stored }
                ?: if (stored == "short_play") SHORT
                else if (stored == "ai_series") AI
                else if (stored == "comic_series") COMIC
                else COMIC
        }
    }
}
