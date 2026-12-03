// SPDX-License-Identifier: GPL-3.0-only
package com.hongguotv.nativeapp

import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.drawable.BitmapDrawable
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ImageSpan

/**
 * Generic Fluent emoji illustrations, not the platform's original stickers. Unknown tags remain
 * intact.
 */
class CommentEmoji(private val context: Context) {
    private val names =
        mapOf(
            "笑哭" to "1f602",
            "微笑" to "1f642",
            "呲牙" to "1f601",
            "大笑" to "1f606",
            "流泪" to "1f622",
            "大哭" to "1f62d",
            "赞" to "1f44d",
            "点赞" to "1f44d",
            "鼓掌" to "1f44f",
            "爱心" to "2764-fe0f",
            "比心" to "2764-fe0f",
            "玫瑰" to "1f339",
            "捂脸" to "1f926",
            "偷笑" to "1f92d",
            "思考" to "1f914",
            "害羞" to "1f60a",
            "发怒" to "1f620",
            "惊讶" to "1f62e",
        )

    /** 弹幕用 Unicode 彩色表情：比贴图轻，能跟随字号缩放，也不破坏 DrawText 测宽。 */
    private val unicode =
        mapOf(
            "握手" to "🤝", "撒花" to "🎉", "送花" to "💐", "鲜花" to "🌸",
            "玫瑰" to "🌹", "赞" to "👍", "点赞" to "👍", "强" to "👍",
            "弱" to "👎", "鼓掌" to "👏", "爱心" to "❤️", "比心" to "❤️",
            "笑哭" to "😂", "捂脸" to "🤦", "偷笑" to "🤭", "思考" to "🤔",
            "害羞" to "😊", "发怒" to "😠", "惊讶" to "😮", "流泪" to "😢",
            "大哭" to "😭", "微笑" to "🙂", "呲牙" to "😁", "大笑" to "😆",
            "狗头" to "🐶", "墨镜" to "😎", "吃瓜" to "🍉", "咖啡" to "☕",
            "烟花" to "🎆", "火箭" to "🚀", "星星" to "⭐", "火" to "🔥",
            "牛" to "🐮", "疑问" to "❓", "问号" to "❓", "打脸" to "🤕",
            "打call" to "🙌", "awsl" to "😍", "爱慕" to "😍", "没看够" to "😍",
            "辣眼睛" to "🙈", "裂开" to "💔", "苦涩" to "😖", "鼓掌" to "👏",
            "送心" to "😍", "哭" to "😭", "泪" to "😭", "笑" to "😄", "心" to "❤️",
        )
    private val tagPattern = Regex("""(?:\[|［|【)([^\]］】]{1,20})(?:\]|］|】)""")

    /** 把 [握手]、[撒花] 这类社区标签换成真正的彩色表情，未知标签原样保留。 */
    fun decorate(text: String): String =
        tagPattern.replace(text) { match -> unicode[match.groupValues[1]] ?: match.value }

    private val cache = mutableMapOf<String, android.graphics.Bitmap>()

    fun render(text: String, size: Float): CharSequence {
        val result = SpannableStringBuilder(text)
        val pattern = Regex("""(?:\[|［|【)([^\]］】]{1,20})(?:\]|］|】)""")
        for (match in pattern.findAll(text)) {
            val file = names[match.groupValues[1]] ?: continue
            val bitmap =
                cache[file]
                    ?: runCatching {
                            context.assets.open("comment_emoji/$file.webp").use {
                                BitmapFactory.decodeStream(it)
                            }
                        }
                        .getOrNull()
                        ?.also { cache[file] = it }
                    ?: continue
            val drawable =
                BitmapDrawable(context.resources, bitmap).apply {
                    setBounds(0, 0, size.toInt(), size.toInt())
                }
            result.setSpan(
                ImageSpan(drawable, ImageSpan.ALIGN_BOTTOM),
                match.range.first,
                match.range.last + 1,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
            )
        }
        return result
    }
}
