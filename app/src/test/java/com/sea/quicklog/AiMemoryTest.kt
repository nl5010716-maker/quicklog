package com.sea.quicklog

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 长期记忆与聊天记录的回归测试。
 *
 * 两件事最怕出问题：① 记忆越记越长（每轮都要发一遍）；② 聊天记录写得出、读不回来。
 */
class AiMemoryTest {

    private val md = """
        # 记忆

        ## 术语对照
        - 离职 = 辞职 = 跳槽

        ## 偏好
        - 回答别超过 5 行

        ## 长期事实
        - 我在做 QuickLog 这个 App
    """.trimIndent()

    @Test
    fun `记忆带在 system 最前面`() {
        val p = AiContext.pack(emptyList(), "2026-11-01", "规则", md)
        assertTrue(p.system.startsWith("规则"))
        assertTrue(p.system.contains("【我长期告诉过你的事"))
        assertTrue(p.system.contains("离职 = 辞职"))
    }

    @Test
    fun `合并去重 重复的不会写两遍`() {
        val once = AiMemory.merge(md, AiMemory.Kind.ALIAS, listOf("离职 = 辞职 = 跳槽"))
        assertEquals(
            AiMemory.sectionLines(md, AiMemory.Kind.ALIAS).size,
            AiMemory.sectionLines(once, AiMemory.Kind.ALIAS).size
        )
    }

    @Test
    fun `合并到正确的小节`() {
        val out = AiMemory.merge(md, AiMemory.Kind.PREF, listOf("别用表格"))
        assertTrue(AiMemory.sectionLines(out, AiMemory.Kind.PREF).contains("别用表格"))
        assertFalse(AiMemory.sectionLines(out, AiMemory.Kind.FACT).contains("别用表格"))
        // 原有内容不受影响
        assertTrue(AiMemory.sectionLines(out, AiMemory.Kind.ALIAS).contains("离职 = 辞职 = 跳槽"))
    }

    @Test
    fun `空文件也能写 会自动建骨架`() {
        val out = AiMemory.merge("", AiMemory.Kind.FACT, listOf("我在做 QuickLog"))
        assertTrue(out.contains("## 长期事实"))
        assertEquals(listOf("我在做 QuickLog"), AiMemory.sectionLines(out, AiMemory.Kind.FACT))
    }

    @Test
    fun `记忆太长会删最旧的 不会无限涨`() {
        var text = md
        for (i in 1..60) {
            text = AiMemory.merge(text, AiMemory.Kind.FACT, listOf("第${i}条很长的记忆内容".repeat(6)))
        }
        assertTrue("实际 ${text.length} 字", text.length <= AiMemory.MAX_CHARS)
        assertTrue("最新的要还在", text.contains("第60条"))
        assertFalse("最旧的该被删", text.contains("第1条很长的记忆内容"))
        assertTrue(AiMemory.sectionLines(text, AiMemory.Kind.FACT).size <= AiMemory.MAX_PER_SECTION)
    }

    @Test
    fun `解析模型输出`() {
        val reply = """
            术语: 离职 = 辞职
            偏好：回答别超过 5 行
            事实: 我在做 QuickLog
        """.trimIndent()
        val notes = AiMemory.parseNotes(reply)
        assertEquals(3, notes.size)
        assertEquals(AiMemory.Kind.ALIAS, notes[0].first)
        assertEquals("离职 = 辞职", notes[0].second)
        assertEquals(AiMemory.Kind.PREF, notes[1].first)
        assertEquals(AiMemory.Kind.FACT, notes[2].first)
    }

    @Test
    fun `模型说没有就不记`() {
        assertTrue(AiMemory.parseNotes("无").isEmpty())
        assertTrue(AiMemory.parseNotes("").isEmpty())
        assertTrue(AiMemory.parseNotes("好的，我记住了").isEmpty())
    }

    @Test
    fun `整理提示词里带上已有记忆和对话`() {
        val p = AiMemory.distillPrompt("我：我离职了\n助手：好的", md)
        assertTrue(p.contains("术语: A = B = C"))
        assertTrue(p.contains("离职 = 辞职"))
        assertTrue(p.contains("我：我离职了"))
        assertTrue(p.contains("没有就只输出：无"))
    }

    @Test
    fun `聊天记录写进去能读回来`() {
        val f = File.createTempFile("chat", ".md")
        try {
            AiMemory.appendChatTo(f, "user", "我离职了")
            AiMemory.appendChatTo(f, "assistant", "什么时候？")
            val back = AiMemory.loadChatFrom(f, 10)
            assertEquals(2, back.size)
            assertEquals("user", back[0].first)
            assertEquals("我离职了", back[0].second)
            assertEquals("assistant", back[1].first)
            assertEquals("什么时候？", back[1].second)
        } finally {
            f.delete()
        }
    }

    @Test
    fun `聊天记录只取最近几条`() {
        val f = File.createTempFile("chat", ".md")
        try {
            for (i in 1..5) {
                AiMemory.appendChatTo(f, "user", "第${i}句")
                AiMemory.appendChatTo(f, "assistant", "回复${i}")
            }
            val back = AiMemory.loadChatFrom(f, 4)
            assertEquals(4, back.size)
            assertEquals("回复4", back[1].second)
            assertEquals("第5句", back[2].second)
            assertEquals("回复5", back[3].second)
            assertFalse("旧的不该带", back.any { it.second == "第1句" })
        } finally {
            f.delete()
        }
    }

    @Test
    fun `空文件读回来是空表 不崩`() {
        val f = File.createTempFile("chat", ".md")
        try {
            assertTrue(AiMemory.loadChatFrom(f, 6).isEmpty())
            assertTrue(AiMemory.loadChatFrom(File(f.parentFile, "nope.md"), 6).isEmpty())
        } finally {
            f.delete()
        }
    }
}
