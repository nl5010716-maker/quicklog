package com.sea.quicklog;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.List;
import java.util.Map;

import org.junit.Test;

/**
 * 回测「搜索结果那一页是空的」这个 Bug。
 *
 * 上一版把抽取放在 WebView 里跑，结果经 JSON 字符串往返回 Kotlin，转义一出错整页空白。
 * 现在抽取搬到 LogParser（Kotlin 侧 jsoup 直接解析同一份 HTML），行为确定、可测。
 */
public class LogParserTest {

    private static final String HTML =
            "<div class=\"ql-entry\"><div class=\"ql-line\">"
                    + "<span style=\"color:#9E9E9E\">[Sat 2026-10-10 09:00:00]</span>"
                    + " <span style=\"color:#1A1A1A\">\u200B今天去跑步了，心情不错</span></div></div>"
                    + "<hr class=\"ql-div\">"
                    + "<div class=\"ql-entry\"><div class=\"ql-line\">"
                    + "<span style=\"color:#9E9E9E\">[Sat 2026-10-11 08:30:00]</span>"
                    + " <span style=\"color:#1A1A1A\">\u200B跑步 5 公里，配速 6'00\"</span></div></div>"
                    + "<div class=\"ql-entry\"><div class=\"ql-line\">"
                    + "<span style=\"color:#9E9E9E\">[Sun 2026-10-12 07:10:00]</span>"
                    + " <span style=\"color:#1A1A1A\">\u200B读书 &lt;深入理解计算机系统&gt; 第 3 章</span></div></div>";

    @Test
    public void entries_解析出全部日志并跳过分割线() {
        List<LogParser.Hit> hits = LogParser.entries(HTML);
        assertEquals(3, hits.size());
        assertEquals("[Sat 2026-10-10 09:00:00]", hits.get(0).getStamp());
        assertTrue(hits.get(0).getText().contains("今天去跑步了"));
        // 零宽字符不能留在文本里
        assertFalse(hits.get(0).getText().contains("\u200B"));
    }

    @Test
    public void search_命中多条且能拿到时间戳用于跳转() {
        List<LogParser.Hit> hits = LogParser.search(HTML, "跑步");
        assertEquals(2, hits.size());
        assertEquals("[Sat 2026-10-10 09:00:00]", hits.get(0).getStamp());
        assertEquals("[Sat 2026-10-11 08:30:00]", hits.get(1).getStamp());
    }

    @Test
    public void search_大小写不敏感_并且搜不到时返回空表而不是崩() {
        assertTrue(LogParser.search(HTML, "RUNNING").isEmpty());
        // 英文词大小写不敏感
        List<LogParser.Hit> hits = LogParser.search("<div class=\"ql-entry\"><div>"
                + "<span>[Mon 2026-10-13 10:00:00]</span> ABC running</div></div>", "abc RUNNING");
        assertEquals(1, hits.size());
        assertTrue(LogParser.search(HTML, "").isEmpty());
        assertTrue(LogParser.search(null, "跑步").isEmpty());
        assertTrue(LogParser.search(HTML, null).isEmpty());
    }

    @Test
    public void search_含引号反斜杠等特殊字符不会把结果搞没() {
        // 正是上一版「整页空白」的诱因：查询词里带引号/反斜杠
        String html = "<div class=\"ql-entry\"><div><span>[Tue 2026-10-14 10:00:00]</span>"
                + " 他说\"这句话\"很重要 \\\\ 反斜杠</div></div>";
        List<LogParser.Hit> hits = LogParser.search(html, "\"这句话\"");
        assertEquals(1, hits.size());
        assertTrue(hits.get(0).getText().contains("这句话"));
        assertEquals(1, LogParser.search(html, "反斜杠").size());
    }

    @Test
    public void byDate_按日期取日志并统计每天条数() {
        List<kotlin.Pair<String, String>> list = LogParser.byDate(HTML);
        assertEquals(3, list.size());
        assertEquals("2026-10-10", list.get(0).getFirst());
        assertEquals("2026-10-12", list.get(2).getFirst());

        Map<String, Integer> counts = LogParser.dayCounts(HTML);
        assertEquals(Integer.valueOf(1), counts.get("2026-10-10"));
        assertEquals(Integer.valueOf(1), counts.get("2026-10-12"));
    }

    @Test
    public void 没有时间戳的内容不会被当成日志条目() {
        String html = "<div>只是一段没有时间戳的文字</div><div class=\"ql-entry\">"
                + "<div>[Sat 2026-10-10 09:00:00] 正常日志</div></div>";
        List<LogParser.Hit> hits = LogParser.entries(html);
        assertEquals(2, hits.size());
        assertEquals("", hits.get(0).getStamp());   // 没有时间戳 → stamp 空
    }
}
