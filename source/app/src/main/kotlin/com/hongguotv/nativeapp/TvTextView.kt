// SPDX-License-Identifier: GPL-3.0-only
package com.hongguotv.nativeapp

import android.content.Context
import android.util.AttributeSet
import android.widget.TextView

/** 全站统一文本控件：默认去掉字体上下留白，避免不同页面基线漂移。 */
internal open class TvTextView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = android.R.attr.textViewStyle,
) : TextView(context, attrs, defStyleAttr) {
    init {
        includeFontPadding = false
    }
}
