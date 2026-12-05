package com.hongguotv.core

import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DetailStoreTest {
    @get:Rule val temp = TemporaryFolder()

    private fun detail(id: String, episodes: Int = 3) =
        Detail(Series(id, "测试剧", "cover", "简介", "全 $episodes 集", "标签"), (1..episodes).map { "$id-$it" })

    @Test fun diskRoundTripKeepsOrderAndCard() {
        val store = DetailStore(temp.root)
        store.write("123", detail("123", 4))
        val back = store.read("123")
        assertNotNull(back)
        assertEquals(listOf("123-1", "123-2", "123-3", "123-4"), back!!.episodes)
        assertEquals("测试剧", back.series.title)
        assertEquals("全 4 集", back.series.badge)
    }

    @Test fun expiredEntryFallsBackToMiss() {
        var now = 0L
        val store = DetailStore(temp.root, ttl = 1000) { now }
        store.write("123", detail("123"))
        now = 1001
        assertNull(store.read("123"))
        assertFalse("过期文件应被删掉", File(temp.root, "123.json").exists())
    }

    @Test fun brokenFileIsIgnoredAndRemoved() {
        val store = DetailStore(temp.root)
        File(temp.root, "123.json").writeText("{not json")
        assertNull(store.read("123"))
        assertFalse(File(temp.root, "123.json").exists())
    }

    @Test fun memoryExpiresAndStaysBounded() {
        var now = 0L
        val memo = DetailMemo(limit = 2, ttl = 100) { now }
        memo.put("a", detail("a")); memo.put("b", detail("b")); memo.put("c", detail("c"))
        assertNull("最老的一条被挤出", memo.get("a"))
        assertEquals("c", memo.get("c")?.series?.id)
        now = 101
        assertNull(memo.get("c"))
    }
}
