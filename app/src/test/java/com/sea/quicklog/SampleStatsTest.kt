package com.sea.quicklog

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 采样计数的口径：**带时间戳 + 真写了内容**才算一笔。
 *
 * 原来日历直接数时间戳，结果「点了新日志没写字」的空条目也算 ——
 * 一天点三次按钮就骗出个达标，采样就白做了。这里把这条线钉死。
 */
class SampleStatsTest {

    private fun entry(stamp: String, body: String) =
        "<div class=\"ql-entry\"><div class=\"ql-line\">" +
            "<span style=\"color:#9E9E9E\">[$stamp]</span>" +
            " <span style=\"color:#1A1A1A\">$body</span></div></div>"

    private fun imageEntry(stamp: String) =
        "<div class=\"ql-entry\"><div class=\"ql-line\">" +
            "<span style=\"color:#9E9E9E\">[$stamp]</span>" +
            " <span style=\"color:#1A1A1A\">&#8203;</span>" +
            "<div><img src=\"file:///photo.jpg\"></div></div></div>"

    private val emptyEntry = entry("Sat 2026-10-10 09:00:00", "&#8203;")

    @Test
    fun counts_空条目不算数() {
        assertEquals(0, SampleStats.counts(emptyEntry).size)
        // 空 HTML / null 也不能崩
        assertEquals(0, SampleStats.counts("").size)
        assertEquals(0, SampleStats.counts(null).size)
    }

    @Test
    fun counts_写了字才算一笔() {
        val html = entry("Sat 2026-10-10 09:00:00", "&#8203;跑步五公里") +
            entry("Sat 2026-10-10 12:00:00", "&#8203;午饭吃了面") +
            emptyEntry
        val counts = SampleStats.counts(html)
        assertEquals(2, counts["2026-10-10"])
    }

    @Test
    fun counts_只有图片的条目也算() {
        // 拍张照也是一笔记录，不该被判成空
        val html = imageEntry("Sat 2026-10-10 09:00:00")
        assertEquals(1, SampleStats.counts(html)["2026-10-10"])
    }

    @Test
    fun counts_按日期分组且忽略分割线与无时间戳的内容() {
        val html = entry("Sat 2026-10-09 23:00:00", "&#8203;睡前一句") +
            "<hr class=\"ql-div\">" +
            entry("Sun 2026-10-10 08:00:00", "&#8203;早上") +
            entry("Sun 2026-10-10 21:00:00", "&#8203;晚上") +
            "<div>没时间戳的杂项</div>"
        val counts = SampleStats.counts(html)
        assertEquals(1, counts["2026-10-09"])
        assertEquals(2, counts["2026-10-10"])
        assertEquals(2, counts.size)
    }

    @Test
    fun doneDays_凑够笔数才算达标且按起点过滤() {
        val html =
            entry("Thu 2026-10-08 09:00:00", "&#8203;a") +
                entry("Thu 2026-10-08 21:00:00", "&#8203;b") +   // 10-08 满 2 笔
                entry("Fri 2026-10-09 09:00:00", "&#8203;c") +   // 10-09 只有 1 笔
                entry("Sat 2026-10-10 09:00:00", "&#8203;d") +
                entry("Sat 2026-10-10 21:00:00", "&#8203;e")     // 10-10 满 2 笔
        assertEquals(listOf("2026-10-08", "2026-10-10"), SampleStats.doneDays(html, 2, null))
        // 起点之后：10-08 在起点之前，不算
        assertEquals(listOf("2026-10-10"), SampleStats.doneDays(html, 2, "2026-10-09"))
        // 目标 3 笔：一天都没到
        assertEquals(0, SampleStats.doneDays(html, 3, null).size)
        // 目标 <= 0：直接空（没设次数就不该冒出「达标」）
        assertEquals(0, SampleStats.doneDays(html, 0, null).size)
    }

    @Test
    fun batches_每5个达标天一组() {
        assertEquals(0, SampleStats.batches(0))
        assertEquals(0, SampleStats.batches(4))
        assertEquals(1, SampleStats.batches(5))
        assertEquals(2, SampleStats.batches(11))
        assertEquals(5, SamplePlan.BATCH)
    }
}
