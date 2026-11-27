package com.sea.quicklog

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 上下文组装的回归测试。
 *
 * 这一版的核心约定只有一条：**整份日志全发，一条不漏**。
 * 所以这些测试盯的不是"带多少"，而是"该带的是不是都在"。
 */
class AiContextTest {

    private val today = "2026-11-01"
    private val rules = "你是我的日志助手。"

    private fun entry(date: String, time: String, body: String) =
        date to "[Sat $date $time] $body"

    @Test
    fun `整份日志都在 不按范围裁`() {
        val e = listOf(
            entry("2026-09-14", "09:00:00", "很早的一条"),
            entry("2026-10-29", "10:00:00", "中间的一条"),
            entry("2026-10-30", "11:00:00", "最近的一条")
        )
        val p = AiContext.pack(e, today, rules)
        assertTrue(p.system.contains("很早的一条"))
        assertTrue(p.system.contains("中间的一条"))
        assertTrue(p.system.contains("最近的一条"))
        assertEquals(3, p.entryCount)
    }

    @Test
    fun `每条都带编号 便于核对条数`() {
        val e = (1..5).map { i -> entry("2026-10-2$i", "09:00:00", "第${i}条") }
        val p = AiContext.pack(e, today, rules)
        for (i in 1..5) assertTrue("缺 #$i", p.system.contains("#$i "))
        assertTrue(p.system.contains("日志共 5 条"))
    }

    @Test
    fun `没有时间戳的条目也要在`() {
        val e = listOf("" to "手打的一段，没有时间戳")
        val p = AiContext.pack(e, today, rules)
        assertTrue(p.system.contains("手打的一段"))
        assertEquals(1, p.entryCount)
    }

    @Test
    fun `带 ✅ 的条目单独成段 并写明条数`() {
        val e = listOf(
            entry("2026-10-20", "09:00:00", "✅ 毛概视频剪辑"),
            entry("2026-10-21", "09:00:00", "今天天气不错"),
            entry("2026-10-22", "09:00:00", "✅ PTA 算法题 11.1 截止"),
            entry("2026-10-23", "09:00:00", "✅ OS 作业 P186")
        )
        val p = AiContext.pack(e, today, rules)
        assertEquals(3, p.pendingCount)
        assertTrue(p.system.contains("带 ✅ / 待办 标记的条目，共 3 条"))
        // 三条都在 ✅ 段落里出现（编号与正文一致，便于被指出漏了哪条）
        val section = p.system.substringAfter("带 ✅ / 待办 标记的条目")
        assertTrue(section.contains("毛概视频剪辑"))
        assertTrue(section.contains("PTA 算法题"))
        assertTrue(section.contains("OS 作业"))
        assertFalse(section.contains("天气不错"))
    }

    @Test
    fun `待办文字也能识别`() {
        assertTrue(AiContext.isPending("待办：交作业"))
        assertTrue(AiContext.isPending("未完成 视频剪辑"))
        assertTrue(AiContext.isPending("TODO 复习"))
        assertFalse(AiContext.isPending("今天天气不错"))
    }

    @Test
    fun `今天写在 system 里 并写明星期`() {
        val e = listOf(entry("2026-10-30", "09:00:00", "x"))
        val p = AiContext.pack(e, today, rules)
        assertTrue(p.system.contains("今天是 2026-11-01"))
        assertTrue(p.system.contains("最后一条是 2 天前"))
    }

    @Test
    fun `提示词在最前 记忆紧随其后`() {
        val mem = "# 记忆\n\n## 术语对照\n- 离职 = 辞职"
        val p = AiContext.pack(listOf(entry("2026-10-30", "09:00:00", "x")), today, rules, mem)
        assertTrue(p.system.startsWith("你是我的日志助手。"))
        assertTrue(p.system.contains("【我长期告诉过你的事（记忆，优先遵守）】"))
        assertTrue(p.system.contains("离职 = 辞职"))
        assertTrue(p.system.indexOf("离职 = 辞职") < p.system.indexOf("【全部日志】"))
    }

    @Test
    fun `没有日志时明说 不许硬编`() {
        val p = AiContext.pack(emptyList(), today, rules)
        assertEquals(0, p.entryCount)
        assertTrue(p.system.contains("没有任何日志可用"))
    }

    @Test
    fun `单条超长会截断 但不丢这一条`() {
        val big = "很长".repeat(2000)
        val p = AiContext.pack(listOf(entry("2026-10-30", "09:00:00", big)), today, rules)
        assertTrue(p.system.contains("#1 "))
        assertTrue(p.system.contains("…"))
        assertTrue("单条不超过上限", p.system.length < big.length + 5000)
    }

    @Test
    fun `日志巨大时丢最旧的 并说明丢了几条`() {
        val big = "内容".repeat(500)                 // 每条 ~1000 字
        val e = (1..1200).map { i -> entry("2026-10-30", "09:00:00", "$i $big") }
        val p = AiContext.pack(e, today, rules)
        assertTrue("不能超过上限", p.chars <= AiContext.MAX_CHARS + 5000)
        assertTrue(p.system.contains("前面 "))
        assertTrue(p.system.contains("太久，没带"))
        assertTrue("最新的要在", p.system.contains("1200 内容"))
    }

    @Test
    fun `时间戳被压缩成月日 时保留原文`() {
        val p = AiContext.pack(listOf(entry("2026-10-29", "09:12:00", "洗牙")), today, rules)
        assertTrue(p.system.contains("10-29 09:12  洗牙"))
        assertFalse(p.system.contains("[Sat 2026-10-29 09:12:00]"))
    }

    @Test
    fun `换提示词 system 开头就跟着换`() {
        val e = listOf(entry("2026-10-30", "09:00:00", "x"))
        assertTrue(AiContext.pack(e, today, "A规则").system.startsWith("A规则"))
        assertTrue(AiContext.pack(e, today, "B规则").system.startsWith("B规则"))
    }
}
