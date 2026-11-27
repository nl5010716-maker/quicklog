package com.sea.quicklog

import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

/**
 * 把日志拼成一次请求要发的文本。
 *
 * **v2.5.2 起只有一个策略：整份日志全发。**
 *
 * 之前试过"按范围 + 检索命中几条"，结果是你问"所有 ✅ 待办"，它只看到 138 条里的几条，
 * 或者看到 138 条但自己数漏 —— 这不是调参能修好的：**只要让它做检索裁剪，就一定会漏。**
 * 日志几万字，模型上下文装得下，那就别裁。省下的那点 token 换来"漏东西"不值。
 *
 * 但光"全发"还不够，模型在长列表里仍然会跳行。所以再加两件确定性的活（本地做，不靠模型）：
 *  1. **编号**：每条带 `#12`，并要求它按编号逐条扫、最后核对条数；
 *  2. **✅ 单独成段**：把带 ✅（以及 ⬜ / 待办 / 未完成 这类标记）的条目原样抽出来，
 *     编好号、写明总条数 —— 模型只需要逐条判断，不需要自己在 138 行里找。
 *
 * 纯逻辑、无 Android 依赖，可单测。
 */
object AiContext {

    /** 中文约 1.6 字 = 1 token（内部估算，界面不再展示） */
    const val CHARS_PER_TOKEN = 1.6

    /** 单次带上限：防止极端长的日志把请求撑爆（正常几万字远达不到） */
    const val MAX_CHARS = 900_000

    /** 一条日志最多截成多少字（防止某一条巨长把上下文吃光） */
    const val MAX_ENTRY = 1500

    /**
     * 视为"没做完"的标记。
     * 用户自己教过的规则：「有 ✅ 的就是没完成的，写着的"完成"是指要完成」。
     */
    private val PENDING_MARKS =
        listOf("✅", "☑", "⬜", "⚑", "待办", "未完成", "todo", "TODO")

    fun shiftDay(day: String, delta: Int): String {
        val cal = Calendar.getInstance()
        runCatching { cal.time = SimpleDateFormat("yyyy-MM-dd", Locale.US).parse(day)!! }
        cal.add(Calendar.DAY_OF_MONTH, delta)
        return SimpleDateFormat("yyyy-MM-dd", Locale.US).format(cal.time)
    }

    fun weekday(day: String): String {
        val cal = Calendar.getInstance()
        runCatching { cal.time = SimpleDateFormat("yyyy-MM-dd", Locale.US).parse(day)!! }
        return SimpleDateFormat("EEE", Locale.CHINA).format(cal.time)
    }

    /** 这一条算不算"没做完" */
    fun isPending(text: String): Boolean {
        for (m in PENDING_MARKS) if (text.contains(m)) return true
        return false
    }

    /** `[Sat 2026-10-29 09:12:00] 正文` → `10-29 09:12  正文` */
    private fun compact(text: String): String {
        val stamp = LogParser.STAMP_REGEX.find(text)?.value ?: return clip(text)
        val body = text.replace(stamp, "").trim().ifEmpty { text }
        val t = Regex("(\\d{2})-(\\d{2})\\s+(\\d{2}:\\d{2})").find(stamp)
        val head = if (t != null) "${t.groupValues[1]}-${t.groupValues[2]} ${t.groupValues[3]}" else ""
        val body2 = clip(body)
        return if (head.isEmpty()) body2 else "$head  $body2"
    }

    private fun clip(text: String): String =
        if (text.length > MAX_ENTRY) text.take(MAX_ENTRY) + "…" else text

    class Pack(
        val system: String,
        val entryCount: Int,
        val pendingCount: Int,
        val chars: Int
    ) {
        val estTokens: Int get() = (chars / CHARS_PER_TOKEN).toInt()
    }

    /**
     * 组装上下文。
     *
     * @param entries 全部条目（日期, 整条文本），日期可能为空（没时间戳的条目）
     * @param today   今天的日期（`yyyy-MM-dd`）；**只以这个为准**，别信聊天记录里的日期
     * @param rules   用户可编辑的提示词
     * @param memory  长期记忆（markdown 原文）
     */
    fun pack(
        entries: List<Pair<String, String>>,
        today: String,
        rules: String,
        memory: String = ""
    ): Pack {
        // 超出上限就从最旧的丢，保留最近的部分（宁可少几条最早的，也不能发不出去）
        var list = entries
        var dropped = 0
        while (list.size > 1 && list.sumOf { it.second.length + 12 } > MAX_CHARS) {
            list = list.subList(1, list.size)
            dropped++
        }

        val sb = StringBuilder()
        sb.append(rules.trim()).append('\n')

        if (memory.isNotBlank()) {
            sb.append("\n【我长期告诉过你的事（记忆，优先遵守）】\n")
            sb.append(AiMemory.trim(memory).trim()).append('\n')
        }

        val dates = list.map { it.first }.filter { it.isNotEmpty() }
        sb.append("\n今天是 ").append(today)
        sb.append("（").append(weekday(today)).append("）。")
        if (list.isEmpty()) {
            sb.append("\n\n（这次没有任何日志可用。直接问我就行，别硬编。）\n")
            return Pack(sb.toString(), 0, 0, sb.length)
        }

        sb.append("日志共 ").append(list.size).append(" 条")
        if (dates.isNotEmpty()) {
            // 用最早/最晚，不假设输入已经排好序
            val first = dates.min()
            val last = dates.max()
            sb.append("，从 ").append(first).append(" 到 ").append(last)
            val gap = daysBetween(last, today)
            if (gap > 0) sb.append("（最后一条是 ").append(gap).append(" 天前）")
        }
        if (dropped > 0) sb.append("；前面 ").append(dropped).append(" 条太久，没带")
        sb.append("。\n")
        sb.append("下面每行是一条日志，格式：#编号 [月-日 时:分] 原文\n")

        sb.append("\n【全部日志】\n")
        for ((i, e) in list.withIndex()) {
            sb.append('#').append(i + 1).append(' ').append(compact(e.second)).append('\n')
        }

        // ✅ 标记的条目单独成段：列举类问题最容易漏的地方，本地抽全，别让它自己找
        val pending = list.withIndex().filter { isPending(it.value.second) }
        if (pending.isNotEmpty()) {
            sb.append("\n【带 ✅ / 待办 标记的条目，共 ").append(pending.size).append(" 条】\n")
            sb.append("（这些是还没做完的事。用户的原话：有 ✅ 的就是没完成的）\n")
            for ((i, e) in pending) {
                sb.append('#').append(i + 1).append(' ').append(compact(e.second)).append('\n')
            }
        }

        return Pack(sb.toString(), list.size, pending.size, sb.length)
    }

    private fun daysBetween(from: String, to: String): Int {
        val f = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        return runCatching {
            val a = f.parse(from)!!.time
            val b = f.parse(to)!!.time
            ((b - a) / 86_400_000L).toInt()
        }.getOrDefault(0)
    }
}
