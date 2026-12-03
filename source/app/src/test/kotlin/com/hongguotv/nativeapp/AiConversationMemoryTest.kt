package com.hongguotv.nativeapp

import android.content.Context
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import com.hongguotv.core.Series
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
class AiConversationMemoryTest {
    private val context: Context = RuntimeEnvironment.getApplication()

    private fun series(id: String, title: String) = Series(id, title, tags = "玄幻")

    @Test
    fun remembersPushedAndResolvesNextWithoutRepeatingCurrent() {
        val memory = AiConversationMemory(context)
        memory.rememberPushed(listOf(series("a", "甲"), series("b", "乙"), series("c", "丙")))
        memory.rememberViewing(series("a", "甲"), 187)

        assertEquals("乙", memory.nextPushed()?.title)
        assertEquals("甲", memory.lastDiscussed()?.title)
        assertEquals(187, memory.current()?.episode)
    }

    @Test
    fun lastDiscussedFollowsMostRecentCardEvenIfAnotherDramaIsPlaying() {
        val memory = AiConversationMemory(context)
        memory.rememberViewing(series("old", "旧剧"), 9)
        memory.rememberPushed(listOf(series("a", "甲"), series("b", "乙")))

        assertEquals("甲", memory.lastDiscussed()?.title)
        assertEquals("乙", memory.nextPushed()?.title)
    }

    @Test
    fun contextLineAndPersistenceSurviveNewInstance() {
        val memory = AiConversationMemory(context)
        memory.addTurn("user", "我想看男主重生复仇打脸的都市短剧")
        memory.addTurn("user", "换一部")
        memory.rememberQuery("玄幻")
        memory.rememberPushed(listOf(series("a", "甲"), series("b", "乙")))
        memory.rememberViewing(series("a", "甲"), 187)

        val restored = AiConversationMemory(context)
        val contextLine = restored.contextLine()
        assertTrue(contextLine.contains("本机会话记忆"))
        assertTrue(contextLine.contains("上次搜的是：玄幻"))
        assertTrue(contextLine.contains("正在看：《甲》第187集"))
        assertTrue(contextLine.contains("用户上次说：换一部"))
        assertNotNull(restored.current())
        assertEquals(187, restored.current()?.episode)
        assertEquals("【上下文】\n结果", restored.withContext("【上下文】", "结果"))
    }
}
