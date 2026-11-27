package com.sea.quicklog

import org.jsoup.Jsoup

/**
 * 采样统计（v2.6）—— 从正文 HTML 里数「真正写了东西」的条目。
 *
 * 为什么不用 LogParser.dayCounts：那个是给日历画点的，只认时间戳，
 * 时间戳后面的零宽空格（= 只按了「log新日志」没写字的空条目）也算一条。
 * 拿它算采样会自欺欺人：一天点三次「新日志」就「达标」了。这里额外要求
 * 时间戳之外还有正文（或者至少有一张图）。
 */
object SampleStats {

    private val DATE_REGEX = Regex("(\\d{4}-\\d{2}-\\d{2})")
    private val SPACES = Regex("\\s+")

    /** 日期 → 当天有内容的条目数 */
    @JvmStatic
    fun counts(html: String?): Map<String, Int> {
        if (html.isNullOrBlank()) return emptyMap()
        val out = LinkedHashMap<String, Int>()
        val doc = Jsoup.parseBodyFragment(html)
        for (el in doc.body().children()) {
            if (el.tagName().equals("hr", ignoreCase = true)) continue
            val raw = el.text().replace('\u200B', ' ')
            val stamp = LogParser.STAMP_REGEX.find(raw) ?: continue
            val day = DATE_REGEX.find(stamp.value)?.groupValues?.get(1) ?: continue
            val body = raw.replace(LogParser.STAMP_REGEX, "").replace(SPACES, " ").trim()
            val hasImage = !el.select("img").isEmpty()
            if (body.isNotEmpty() || hasImage) out[day] = (out[day] ?: 0) + 1
        }
        return out
    }

    fun todayCount(html: String?, day: String): Int = counts(html)[day] ?: 0

    /**
     * 达标日（升序）。
     * @param since 只算这天及以后（采样开启的那天起点）；null = 不限
     */
    @JvmStatic
    fun doneDays(html: String?, target: Int, since: String?): List<String> {
        if (target <= 0) return emptyList()
        return counts(html).entries
            .filter { it.value >= target && (since == null || it.key >= since) }
            .map { it.key }
            .sorted()
    }

    /** 已达成几组（每 BATCH 个达标日一组），用于成长系统 */
    fun batches(doneCount: Int): Int = doneCount / SamplePlan.BATCH
}
