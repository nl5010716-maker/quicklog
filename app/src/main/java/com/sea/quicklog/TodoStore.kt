package com.sea.quicklog

import org.jsoup.Jsoup
import org.jsoup.nodes.Element

/**
 * 待办抽取器 —— 从日志正文里挑出「带指定标签的条目」，组成通知栏 / 副文档里看到的待办集。
 *
 * 一条待办的内容 = 【选定的标签】+【标签后面、同一行里的文字】。
 * **图片不参与**：抽取文字时先把 <img> 删掉，图片既不影响标签匹配，也不会混进待办文字里。
 *
 * 为什么按「行」找：正文里每条日志是 div.ql-entry，条目内每行是 div.ql-line。
 * 标签一般写在某一行里，它**后面那一行的文字**才是这条待办的内容；
 * 若直接拿整条日志的文本去截，会把后面几行的无关内容也带进来看。
 *
 * 纯逻辑、无 Android 依赖，方便单元测试。
 */
object TodoStore {

    /**
     * 「紧急标记」：待办里出现其中任意一个字符，这条就**自动置顶** —— 不看日期多老。
     *
     * 为什么是这几个：❗(U+2757) / ‼(U+203C) 是最常用的「要紧」标记；
     * 🚨(U+1F6A8) 与 ⚠(U+26A0) 语义一致（警告 / 注意），一并认了，
     * 免得用户换个标记写就失效。它们都是明确的强提示，误判风险低。
     */
    val PIN_MARKS = listOf("\u2757", "\u203C", "\uD83D\uDEA8", "\u26A0")

    /**
     * 一条待办。
     * @param stamp  用于跳回正文定位
     * @param date   用于排序（yyyy-MM-dd）
     * @param title  「标签后面那一行」的文字
     * @param tag    命中的标签
     * @param pinned 正文里带紧急标记 → 置顶
     */
    data class Todo @JvmOverloads constructor(
        val stamp: String,
        val date: String,
        val title: String,
        val tag: String,
        val pinned: Boolean = false
    )

    /** 从正文里抽「命中任一标签」的待办条目 */
    @JvmStatic
    @JvmOverloads
    fun collect(html: String?, tags: List<String>, newestFirst: Boolean = true): List<Todo> {
        if (html.isNullOrBlank() || tags.isEmpty()) return emptyList()
        val tagList = tags.map { it.trim() }.filter { it.isNotEmpty() }
        if (tagList.isEmpty()) return emptyList()

        val doc = Jsoup.parseBodyFragment(html)
        val out = ArrayList<Todo>()
        for (el in doc.body().children()) {
            if (el.tagName().equals("hr", ignoreCase = true)) continue
            val entryText = textOf(el)
            if (entryText.isEmpty()) continue

            val stamp = LogParser.STAMP_REGEX.find(entryText)?.value ?: ""
            val date = Regex("(\\d{4}-\\d{2}-\\d{2})").find(stamp)?.groupValues?.get(1) ?: ""
            // 整条日志里出现紧急标记就置顶（写在哪一行都算）
            val pinned = PIN_MARKS.any { entryText.contains(it) }

            // 在条目里的每一行中找标签：命中行的「标签 + 它后面的文字」就是这条待办
            for (line in linesOf(el)) {
                val lineText = textOf(line)
                if (lineText.isEmpty()) continue
                val hitTag = tagList.firstOrNull { lineText.contains(it) } ?: continue
                out.add(Todo(stamp, date, textAfterTag(lineText, hitTag), hitTag, pinned))
                break   // 一条日志只出一条待办
            }
        }
        return order(out, newestFirst)
    }

    /**
     * 排序：**置顶的永远在最前**（组内保持用户选的方向），其余按方向排。
     * 这样「有 ❗ 就置顶，不论日期多久之前」就落在这里。
     */
    @JvmStatic
    @JvmOverloads
    fun order(list: List<Todo>, newestFirst: Boolean = true): List<Todo> {
        val sorted = list.sortedWith(
            compareByDescending<Todo> { it.pinned }
                .thenByDescending { it.date }
                .thenByDescending { it.stamp }
        )
        if (newestFirst) return sorted
        // 旧→新：置顶组仍在前，但两组内部都翻转
        return sorted.filter { it.pinned }.reversed() + sorted.filter { !it.pinned }.reversed()
    }

    /** 条目里的「行」：优先 .ql-line；旧文档没有行块时，把整个条目当作一行 */
    private fun linesOf(entry: Element): List<Element> {
        val lines = entry.children().filter { it.hasClass("ql-line") }
        return lines.ifEmpty { listOf(entry) }
    }

    /** 连续空白归一（避免每条都现编译正则） */
    private val WS = Regex("\\s+")

    /**
     * 取元素里的纯文字。
     *
     * 「出现图片不读取」由 jsoup 的 text() 天然保证：它只收集文本节点，`<img>` 没有文本节点，
     * 所以图片既不会参与标签匹配，也不会混进待办文字。
     * （v2.3 之前这里先把整棵子树 clone 一份再 select("img").remove()，每行都克隆一次 DOM，
     *  一条长日志几百行就是几百次克隆；通知栏开着时每 2.5 秒重跑一遍，纯属白做。）
     */
    private fun textOf(el: Element): String =
        el.text().replace('\u200B', ' ').replace(WS, " ").trim()

    /**
     * 取「标签后面、同一行里的文字」：
     *  1. 先去掉开头的标准时间戳；
     *  2. 从标签结束处开始取，一直取到行尾（不在逗号/句号处截断）；
     *  3. 太长才折叠（60 字）。
     * 标签后没有文字（例如后面只跟了一张图片）时返回空串，调用方只显示标签。
     */
    private fun textAfterTag(lineText: String, tag: String): String {
        var s = lineText.replace(LogParser.STAMP_REGEX, "").trim()
        val idx = s.indexOf(tag)
        if (idx >= 0) s = s.substring(idx + tag.length)
        s = s.trim().trimStart('-', '·', '•', '\u200B', ' ').trim()
        return if (s.length > 60) s.take(60) + "…" else s
    }

    /** 通知栏折叠标题：「待办 · N 条」，有置顶时点明「几条要紧」 */
    @JvmStatic
    @JvmOverloads
    fun notifTitle(n: Int, pinned: Int = 0): String = when {
        n == 0 -> "待办"
        pinned > 0 -> "待办 · $n 条（$pinned 条要紧）"
        else -> "待办 · $n 条"
    }

    /**
     * 副文档 / 通知里显示的一行：日期 · 标签 + 标签后面的文字。
     * 置顶条目统一带一个 ❗ 前缀（标记若写在别的行、这一行原本看不到，加了才不会「置顶却看不出为什么」）；
     * 这一行本来就已经有紧急标记的话就不重复加。
     */
    @JvmStatic
    fun line(t: Todo): String {
        val d = if (t.date.isNotEmpty()) "${t.date} · " else ""
        val alreadyMarked = PIN_MARKS.any { (t.tag + t.title).contains(it) }
        val mark = if (t.pinned && !alreadyMarked) "\u2757 " else ""
        return (d + mark + t.tag + if (t.title.isNotEmpty()) " " + t.title else "").trim()
    }
}
