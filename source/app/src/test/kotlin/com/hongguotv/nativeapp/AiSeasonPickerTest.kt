package com.hongguotv.nativeapp

import com.hongguotv.core.Series
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AiSeasonPickerTest {
    private fun s(title: String) = Series(id = title, title = title)

    private val rows = listOf(
        s("文盲修仙 第一季"),
        s("文盲修仙 第二季"),
        s("文盲修仙 第三季"),
    )

    @Test fun firstSeasonIsPickedByChineseNumber() {
        assertEquals("文盲修仙 第一季", AiSeasonPicker.pick(rows, "第一季")?.series?.title)
    }

    @Test fun latestSeasonIsPickedByLatest() {
        assertEquals("文盲修仙 第三季", AiSeasonPicker.pick(rows, "最新的")?.series?.title)
    }

    @Test fun arabicSeasonAlsoWorks() {
        assertEquals("文盲修仙 第二季", AiSeasonPicker.pick(rows, "第2季")?.series?.title)
    }

    @Test fun missingSeasonReturnsNull() {
        assertNull(AiSeasonPicker.pick(rows, "第五季"))
    }
}
