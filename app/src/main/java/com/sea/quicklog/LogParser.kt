package com.sea.quicklog

import org.jsoup.Jsoup
import java.util.Locale

/**
 * 日志正文解析 —— 纯逻辑、无 Android 依赖，方便单元测试。
 *
 * 正文结构：顶层若干 div.ql-entry（每条日志一个），行内可有 div/span/img。
 * 分割线是 CSS 派生显示线（不在 DOM 里），所以这里只需要跳过可能残留的 <hr>。
 *
 * 上一版「搜索结果那一页是空的」就是因为把抽取放在 WebView 里跑、结果经
 * JSON 字符串往返回 Kotlin，转义一出错整页空白。现在改成在 Kotlin 侧用 jsoup
 * 直接解析同一份 HTML，行为确定、可回测。
 */
object LogParser {

    /** 标准时间戳：[Sat 2026-10-10 00:35:40] */
    val STAMP_REGEX = Regex("\\[[A-Za-z]{3}\\s+\\d{4}-\\d{2}-\\d{2}\\s+\\d{2}:\\d{2}:\\d{2}\\]")

    /** 一条日志：stamp 用于回正文精确定位，text 是去除标签后的整条文本 */
    data class Hit(val stamp: String, val text: String)

    /** 抽顶层条目（跳过分割线），空文本忽略 */
    @JvmStatic
    fun entries(html: String?): List<Hit> {
        if (html.isNullOrBlank()) return emptyList()
        val out = ArrayList<Hit>()
        val doc = Jsoup.parseBodyFragment(html)
        for (el in doc.body().children()) {
            if (el.tagName().equals("hr", ignoreCase = true)) continue
            val txt = el.text().replace('\u200B', ' ').replace(Regex("\\s+"), " ").trim()
            if (txt.isEmpty()) continue
            val m = STAMP_REGEX.find(txt)
            out.add(Hit(m?.value ?: "", txt))
        }
        return out
    }

    /** 含关键词的条目（大小写不敏感），逐条列出 */
    @JvmStatic
    fun search(html: String?, query: String?): List<Hit> {
        if (query.isNullOrBlank()) return emptyList()
        val needle = query.lowercase(Locale.ROOT)
        return entries(html).filter { it.text.lowercase(Locale.ROOT).contains(needle) }
    }

    /** 按日期范围取日志：(yyyy-MM-dd, 整条文本)，给「日期复制」用 */
    @JvmStatic
    fun byDate(html: String?): List<Pair<String, String>> =
        entries(html).mapNotNull { h ->
            val d = Regex("(\\d{4}-\\d{2}-\\d{2})").find(h.stamp)?.groupValues?.get(1)
                ?: return@mapNotNull null
            d to h.text
        }

    /** 有记录的日期 → 当天条数，给日历用 */
    @JvmStatic
    fun dayCounts(html: String?): Map<String, Int> {
        val out = LinkedHashMap<String, Int>()
        for ((d, _) in byDate(html)) out[d] = (out[d] ?: 0) + 1
        return out
    }
}
