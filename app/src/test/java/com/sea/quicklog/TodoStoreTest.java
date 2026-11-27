package com.sea.quicklog;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import org.junit.Test;

/**
 * 待办抽取器回测：从正文里挑出「带指定标签的条目」，按排序方向排列，
 * 每条只取「标签后面的一行」，多字折叠成一行，通知栏不拥挤。
 */
public class TodoStoreTest {

    private static final String HTML =
            "<div class=\"ql-entry\"><div class=\"ql-line\">"
                    + "<span>[Sat 2026-10-10 09:00:00]</span>"
                    + " <span>\u200B今天去跑步了，心情不错</span></div></div>"
                    + "<div class=\"ql-entry\"><div class=\"ql-line\">"
                    + "<span>[Sat 2026-10-10 10:00:00]</span>"
                    + " <span>\u200BTODO 买牛奶和面包，记得买全麦的</span></div></div>"
                    + "<div class=\"ql-entry\"><div class=\"ql-line\">"
                    + "<span>[Sun 2026-10-11 08:30:00]</span>"
                    + " <span>\u200B跑步 5 公里，配速 6'00\"</span></div></div>"
                    + "<div class=\"ql-entry\"><div class=\"ql-line\">"
                    + "<span>[Sun 2026-10-11 09:00:00]</span>"
                    + " <span>\u200BTODO 写周报，明天早上发给老板</span></div></div>";

    @Test
    public void collect_只挑带指定标签的条目() {
        List<TodoStore.Todo> todos = TodoStore.collect(HTML, Arrays.asList("TODO"), true);
        assertEquals(2, todos.size());
        assertEquals("TODO", todos.get(0).getTag());
        assertEquals("TODO", todos.get(1).getTag());
    }

    @Test
    public void collect_新到旧排序_默认() {
        List<TodoStore.Todo> todos = TodoStore.collect(HTML, Arrays.asList("TODO"), true);
        // 新→旧：10-11 在前，10-10 在后
        assertEquals("2026-10-11", todos.get(0).getDate());
        assertEquals("2026-10-10", todos.get(1).getDate());
    }

    @Test
    public void collect_旧到新排序_可切换() {
        List<TodoStore.Todo> todos = TodoStore.collect(HTML, Arrays.asList("TODO"), false);
        assertEquals("2026-10-10", todos.get(0).getDate());
        assertEquals("2026-10-11", todos.get(1).getDate());
    }

    @Test
    public void collect_标题只取标签后面那一行() {
        List<TodoStore.Todo> todos = TodoStore.collect(HTML, Arrays.asList("TODO"), true);
        String title = todos.get(1).getTitle();   // 10-10 那条
        assertTrue("标题应含标签后内容: " + title, title.contains("买牛奶"));
        // 不应带开头的时间戳
        assertTrue(!title.contains("2026-10-10"));
    }

    @Test
    public void collect_多个标签时每个条目归到自己命中的标签() {
        List<TodoStore.Todo> todos = TodoStore.collect(
                HTML, Arrays.asList("TODO", "跑步"), true);
        // TODO 两条 + 跑步两条
        assertEquals(4, todos.size());
    }

    @Test
    public void collect_空标签列表或空正文返回空() {
        assertTrue(TodoStore.collect(HTML, Collections.emptyList(), true).isEmpty());
        assertTrue(TodoStore.collect("", Arrays.asList("TODO"), true).isEmpty());
        assertTrue(TodoStore.collect(null, Arrays.asList("TODO"), true).isEmpty());
    }

    @Test
    public void notifTitle_条数为零显示待办() {
        assertEquals("待办", TodoStore.notifTitle(0));
        assertEquals("待办 · 3 条", TodoStore.notifTitle(3));
        // 有置顶时点明「几条要紧」
        assertEquals("待办 · 3 条（1 条要紧）", TodoStore.notifTitle(3, 1));
    }

    @Test
    public void line_拼接日期标签标题() {
        TodoStore.Todo t = new TodoStore.Todo("", "2026-10-11", "写周报", "TODO");
        assertEquals("2026-10-11 · TODO 写周报", TodoStore.line(t));
    }

    @Test
    public void line_置顶条目带叹号前缀_已有标记则不重复() {
        // 标记写在别的行（这一行的标签与标题里都没有）→ 补一个 ❗ 前缀，用户才知道为什么它排最前
        TodoStore.Todo a = new TodoStore.Todo("", "2026-10-10", "交房租", "TODO", true);
        assertEquals("2026-10-10 · \u2757 TODO 交房租", TodoStore.line(a));
        // 这一行本来就有 ❗ → 不重复加
        TodoStore.Todo b = new TodoStore.Todo("", "2026-10-10", "\u2757 交房租", "TODO", true);
        assertEquals("2026-10-10 · TODO \u2757 交房租", TodoStore.line(b));
        // 非置顶不加
        TodoStore.Todo c = new TodoStore.Todo("", "2026-10-10", "买牛奶", "TODO", false);
        assertEquals("2026-10-10 · TODO 买牛奶", TodoStore.line(c));
    }

    @Test
    public void collect_标签后取到行尾_不在逗号处截断() {
        List<TodoStore.Todo> todos = TodoStore.collect(HTML, Arrays.asList("TODO"), true);
        String title = todos.get(1).getTitle();   // 10-10 那条
        assertTrue("应取到行尾: " + title, title.contains("记得买全麦的"));
    }

    @Test
    public void collect_标签后面的图片不读取() {
        String html = "<div class=\"ql-entry\"><div class=\"ql-line\">"
                + "<span>[Sat 2026-10-10 09:00:00]</span> <span>\u200BTODO 交房租</span>"
                + "<img src=\"file:///data/img_1.jpg\"></div></div>";
        List<TodoStore.Todo> todos = TodoStore.collect(html, Arrays.asList("TODO"), true);
        assertEquals(1, todos.size());
        assertEquals("交房租", todos.get(0).getTitle());
        assertTrue("不该把图片路径带进待办: " + todos.get(0).getTitle(),
                !todos.get(0).getTitle().contains("img_1"));
    }

    @Test
    public void collect_标签后只剩图片时标题为空_只显示标签() {
        String html = "<div class=\"ql-entry\"><div class=\"ql-line\">"
                + "<span>[Sat 2026-10-10 09:00:00]</span> <span>\u200BTODO</span>"
                + "<img src=\"file:///data/img_2.jpg\"></div></div>";
        List<TodoStore.Todo> todos = TodoStore.collect(html, Arrays.asList("TODO"), true);
        assertEquals(1, todos.size());
        assertEquals("", todos.get(0).getTitle());
        assertEquals("2026-10-10 · TODO", TodoStore.line(todos.get(0)));
    }

    @Test
    public void collect_标签写在第二行时只取那一行后面的文字() {
        String html = "<div class=\"ql-entry\">"
                + "<div class=\"ql-line\"><span>[Sat 2026-10-10 09:00:00]</span>"
                + " <span>\u200B今天的事</span></div>"
                + "<div class=\"ql-line\"><span>TODO 买牛奶</span></div>"
                + "<div class=\"ql-line\"><span>这段无关内容不该被带进来</span></div>"
                + "</div>";
        List<TodoStore.Todo> todos = TodoStore.collect(html, Arrays.asList("TODO"), true);
        assertEquals(1, todos.size());
        assertEquals("买牛奶", todos.get(0).getTitle());
    }

    // ---------- 置顶：正文里带紧急标记（❗ ‼ 🚨 ⚠）就排最前，不看日期 ----------

    /** 最老的一条带 ❗，最新的一条没有 */
    private static final String HTML_PIN =
            "<div class=\"ql-entry\"><div class=\"ql-line\">"
                    + "<span>[Sat 2026-10-10 09:00:00]</span>"
                    + " <span>\u200BTODO \u2757 交房租</span></div></div>"
                    + "<div class=\"ql-entry\"><div class=\"ql-line\">"
                    + "<span>[Sun 2026-10-11 09:00:00]</span>"
                    + " <span>\u200BTODO 写周报</span></div></div>"
                    + "<div class=\"ql-entry\"><div class=\"ql-line\">"
                    + "<span>[Mon 2026-10-12 09:00:00]</span>"
                    + " <span>\u200BTODO 买牛奶</span></div></div>";

    @Test
    public void collect_带紧急标记的待办置顶_哪怕日期最老() {
        List<TodoStore.Todo> todos = TodoStore.collect(HTML_PIN, Arrays.asList("TODO"), true);
        assertEquals(3, todos.size());
        assertTrue("最老那条带 ❗ 应被置顶到第一", todos.get(0).getPinned());
        assertEquals("2026-10-10", todos.get(0).getDate());
        // 其余仍按新→旧
        assertEquals("2026-10-12", todos.get(1).getDate());
        assertEquals("2026-10-11", todos.get(2).getDate());
    }

    @Test
    public void collect_旧到新方向时置顶依然在最前() {
        List<TodoStore.Todo> todos = TodoStore.collect(HTML_PIN, Arrays.asList("TODO"), false);
        assertTrue(todos.get(0).getPinned());
        assertEquals("2026-10-10", todos.get(0).getDate());
        // 非置顶部分按旧→新
        assertEquals("2026-10-11", todos.get(1).getDate());
        assertEquals("2026-10-12", todos.get(2).getDate());
    }

    @Test
    public void collect_置顶组内仍遵守所选日期方向() {
        String html =
                "<div class=\"ql-entry\"><div class=\"ql-line\">"
                        + "<span>[Sat 2026-10-10 09:00:00]</span>"
                        + " <span>\u200BTODO \u2757 早上那件急事</span></div></div>"
                        + "<div class=\"ql-entry\"><div class=\"ql-line\">"
                        + "<span>[Mon 2026-10-12 09:00:00]</span>"
                        + " <span>\u200BTODO \u2757 晚上那件急事</span></div></div>";
        // 新→旧：置顶组内 10-12 在前
        List<TodoStore.Todo> desc = TodoStore.collect(html, Arrays.asList("TODO"), true);
        assertEquals("2026-10-12", desc.get(0).getDate());
        assertEquals("2026-10-10", desc.get(1).getDate());
        // 旧→新：置顶组内翻转，但整组仍在最前
        List<TodoStore.Todo> asc = TodoStore.collect(html, Arrays.asList("TODO"), false);
        assertTrue(asc.get(0).getPinned());
        assertEquals("2026-10-10", asc.get(0).getDate());
        assertEquals("2026-10-12", asc.get(1).getDate());
    }

    @Test
    public void collect_各种紧急标记都能触发置顶() {
        String[] marks = { "\u2757", "\u203C", "\uD83D\uDEA8", "\u26A0" };
        for (String mark : marks) {
            String html = "<div class=\"ql-entry\"><div class=\"ql-line\">"
                    + "<span>[Sat 2026-10-10 09:00:00]</span>"
                    + " <span>\u200BTODO " + mark + " 交房租</span></div></div>";
            List<TodoStore.Todo> todos = TodoStore.collect(html, Arrays.asList("TODO"), true);
            assertEquals(1, todos.size());
            assertTrue("标记 " + mark + " 应触发置顶", todos.get(0).getPinned());
        }
    }

    @Test
    public void collect_紧急标记写在别的行也能触发置顶() {
        String html = "<div class=\"ql-entry\">"
                + "<div class=\"ql-line\"><span>[Sat 2026-10-10 09:00:00]</span>"
                + " <span>\u200B\u2757 今天最要紧的事</span></div>"
                + "<div class=\"ql-line\"><span>TODO 交房租</span></div>"
                + "</div>";
        List<TodoStore.Todo> todos = TodoStore.collect(html, Arrays.asList("TODO"), true);
        assertEquals(1, todos.size());
        assertTrue("整条日志里有 ❗ 就置顶", todos.get(0).getPinned());
    }

    @Test
    public void 没有紧急标记时不置顶() {
        List<TodoStore.Todo> todos = TodoStore.collect(HTML, Arrays.asList("TODO"), true);
        for (TodoStore.Todo t : todos) {
            assertTrue("不该误判为置顶: " + t.getTitle(), !t.getPinned());
        }
        // 新建的 Todo 默认不置顶
        TodoStore.Todo t = new TodoStore.Todo("", "2026-10-11", "写周报", "TODO");
        assertTrue(!t.getPinned());
    }

    /**
     * v2.3 新增：在待办面板里直接加一条 → 正文末尾落的那条日志。
     * 结构与 MainActivity.todoEntryHtml 一致：时间戳 + 空格 + 符号标签 + 空格 + 文字，
     * 都在同一行（没有零宽空格），抽取时应当恰好得到「标签后面的文字」。
     */
    @Test
    public void collect_面板新加的一条_符号标签同一行也能抽出来() {
        String panelEntry =
                "<div class=\"ql-entry\"><div class=\"ql-line\">"
                        + "<span style=\"color:#9E9E9E\">[Mon 2026-10-23 20:30:00]</span>"
                        + " <span style=\"color:#1A1A1A\">\u2691 买鸡蛋</span></div></div>";
        List<TodoStore.Todo> todos =
                TodoStore.collect(panelEntry, Collections.singletonList("\u2691"), true);
        assertEquals(1, todos.size());
        assertEquals("买鸡蛋", todos.get(0).getTitle());
        assertEquals("2026-10-23", todos.get(0).getDate());
        assertEquals("\u2691", todos.get(0).getTag());
    }
}
