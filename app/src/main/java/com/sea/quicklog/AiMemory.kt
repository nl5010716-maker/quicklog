package com.sea.quicklog

import android.content.Context
import java.io.File
import java.util.Locale

/**
 * 长期记忆 —— 一个你自己也能看、也能改的 markdown 文件。
 *
 * 为什么必须是文件而不是「靠模型记得」：接口是**无状态**的，明天再问，模型对今天的
 * 对话一无所知，我们发什么它就只看什么。所谓「缓存」只是让**同样的前缀**更便宜更快，
 * 那是计费/传输层面的事，模型并不会因此记住任何东西，过期也就没了。所以想让助手越来越
 * 懂你，只能把「记住的东西」写下来、每次带上。
 *
 * 文件：`filesDir/ai/memory.md`，纯 markdown，分三节：
 *  - 术语对照：`离职 = 辞职 = 跳槽`（同一件事的不同说法）
 *  - 偏好：希望怎么回答
 *  - 长期事实：长期成立的背景
 *
 * 两个作用，缺一不可：
 *  1. 每轮作为提示词的一部分带上 → 模型真的"记得"；
 *  2. 术语对照拿去**扩展本地检索词** → 你问「离职」，也能查到写「辞职」的记录。
 *     第二条零算力，比"让模型自己联想"便宜得多。
 *
 * 不记流水账：只记「以后每次都用得上」的。文件上限 [MAX_CHARS] 字，超了从最旧的条目删，
 * 否则越记越长，每轮都贵。
 */
object AiMemory {

    const val DIR = "ai"
    const val FILE = "memory.md"

    /** 上限：这是每轮都要发的固定开销，控制在 2000 字以内（约 1200 token） */
    const val MAX_CHARS = 2000

    /** 每节最多几条 */
    const val MAX_PER_SECTION = 20

    enum class Kind(val title: String) {
        ALIAS("术语对照"),
        PREF("偏好"),
        FACT("长期事实");

        companion object {
            /** 模型输出里的类型名 → Kind（宽松匹配） */
            fun of(text: String): Kind? = when {
                text.contains("术语") || text.contains("对照") -> ALIAS
                text.contains("偏好") || text.contains("习惯") -> PREF
                text.contains("事实") || text.contains("背景") -> FACT
                else -> null
            }
        }
    }

    private fun file(ctx: Context): File =
        File(Storage.aiDir(ctx), FILE)

    fun load(ctx: Context): String {
        val f = file(ctx)
        if (!f.exists()) return ""
        return runCatching { f.readText() }.getOrDefault("")
    }

    fun save(ctx: Context, text: String) {
        runCatching { file(ctx).writeText(text) }
    }

    fun clear(ctx: Context) {
        runCatching { file(ctx).delete() }
    }

    /** 空文件时的骨架 */
    fun skeleton(): String = buildString {
        append("# 记忆\n\n")
        append("> AI 助手的长期记忆，每轮都会带上。你可以直接改。\n")
        for (k in Kind.values()) {
            append("\n## ").append(k.title).append('\n')
        }
    }

    /** 某节下的条目行（去掉 "- " 前缀） */
    fun sectionLines(md: String, kind: Kind): List<String> {
        val out = ArrayList<String>()
        var inSection = false
        for (raw in md.lines()) {
            val line = raw.trim()
            if (line.startsWith("## ")) {
                inSection = line.removePrefix("## ").trim() == kind.title
                continue
            }
            if (inSection && line.startsWith("-")) {
                val body = line.removePrefix("-").trim()
                if (body.isNotEmpty()) out.add(body)
            }
        }
        return out
    }

    /**
     * 把新条目并进文件：去重、追加到对应小节末尾、超上限从旧条目删。
     * @return 合并后的全文
     */
    fun merge(md: String, kind: Kind, notes: List<String>): String {
        val base = if (md.isBlank()) skeleton() else md
        val existing = sectionLines(base, kind).toHashSet()
        val fresh = notes
            .map { it.replace(Regex("\\s+"), " ").trim().trimStart('-', '·').trim() }
            .filter { it.isNotEmpty() && it !in existing }
            .distinct()
        if (fresh.isEmpty()) return base

        var text = base
        for (n in fresh) text = appendToSection(text, kind, n)
        return trim(text)
    }

    /** 在 `## 标题` 小节末尾插一行；没有这个标题就在末尾新建 */
    private fun appendToSection(md: String, kind: Kind, note: String): String {
        val lines = md.trimEnd().lines().toMutableList()
        val headerIdx = lines.indexOfFirst { it.trim() == "## " + kind.title }
        if (headerIdx < 0) {
            lines.add("")
            lines.add("## " + kind.title)
            lines.add("- " + note)
            return lines.joinToString("\n")
        }
        var insertAt = lines.size
        for (i in headerIdx + 1 until lines.size) {
            if (lines[i].trim().startsWith("## ")) {
                insertAt = i
                break
            }
        }
        while (insertAt > headerIdx + 1 && lines[insertAt - 1].isBlank()) insertAt--
        lines.add(insertAt, "- " + note)
        return lines.joinToString("\n")
    }

    /** 超上限就从最旧的非标题条目开始删（文件里越靠上越旧） */
    fun trim(md: String): String {
        var text = md
        var guard = 0
        while (text.length > MAX_CHARS && guard++ < 300) {
            val lines = text.lines().toMutableList()
            val idx = lines.indexOfFirst { it.trim().startsWith("- ") }
            if (idx < 0) break
            lines.removeAt(idx)
            text = lines.joinToString("\n")
        }
        for (k in Kind.values()) {
            while (sectionLines(text, k).size > MAX_PER_SECTION) {
                val lines = text.lines().toMutableList()
                var inThis = false
                var removed = false
                for (i in lines.indices) {
                    val t = lines[i].trim()
                    if (t.startsWith("## ")) {
                        inThis = t.removePrefix("## ").trim() == k.title
                        continue
                    }
                    if (inThis && t.startsWith("- ")) {
                        lines.removeAt(i)
                        removed = true
                        break
                    }
                }
                if (!removed) break
                text = lines.joinToString("\n")
            }
        }
        return text
    }

    /**
     * 让模型「把这次对话里值得长期记住的东西挑出来」的提示词。
     * 输出定死成一行一条，省得解析 JSON 出错。
     */
    fun distillPrompt(exchange: String, current: String): String = buildString {
        append("你在维护我的长期记忆。下面是我和助手的这次对话。\n")
        append("只挑「以后每次提问都用得上」的内容，最多 3 条，一条一行，格式：\n")
        append("术语: A = B = C   （同一件事的不同说法）\n")
        append("偏好: 一句祈使句（我一直希望你这样回答）\n")
        append("事实: 长期成立的背景（在做什么、长期目标）\n")
        append("没有就只输出：无。不要复述聊天内容，不要写日期。\n")
        if (current.isNotBlank()) {
            append("\n已有的记忆（别重复）：\n").append(current.take(1200)).append('\n')
        }
        append("\n对话：\n").append(exchange.take(3000))
    }

    /** 解析模型输出 → (类型, 内容) */
    fun parseNotes(reply: String): List<Pair<Kind, String>> {
        val out = ArrayList<Pair<Kind, String>>()
        for (raw in reply.lines()) {
            val line = raw.trim().removePrefix("-").trim()
            if (line.isEmpty() || line == "无") continue
            val sep = line.indexOfFirst { it == ':' || it == '：' }
            if (sep <= 0) continue
            val kind = Kind.of(line.substring(0, sep).trim()) ?: continue
            val body = line.substring(sep + 1).trim()
            if (body.isEmpty()) continue
            out.add(kind to body)
        }
        return out.take(3)
    }

    // ---------------------------------------------------------------- 聊天记录

    const val CHAT_FILE = "chat.md"

    /** 聊天记录上限（文件层面；界面里按模式决定带多少） */
    const val CHAT_MAX_CHARS = 400_000

    private fun chatFile(ctx: Context): File =
        File(Storage.aiDir(ctx), CHAT_FILE)

    /**
     * 追加一条对话到 `filesDir/ai/chat.md`。
     *
     * 为什么不放内存：退出 App 就没了。用户明确要求「不要清聊天记录」，
     * 所以写文件、下次打开继续。
     */
    fun appendChat(ctx: Context, role: String, text: String) = appendChatTo(chatFile(ctx), role, text)

    fun loadChat(ctx: Context, limit: Int): List<Pair<String, String>> =
        loadChatFrom(chatFile(ctx), limit)

    fun clearChat(ctx: Context) {
        runCatching { chatFile(ctx).delete() }
    }

    /** 文件版（可在 JVM 测试里用临时文件跑） */
    fun appendChatTo(f: File, role: String, text: String) {
        val body = text.trim()
        if (body.isEmpty()) return
        runCatching {
            val stamp = java.text.SimpleDateFormat("MM-dd HH:mm", Locale.US)
                .format(java.util.Date())
            val who = if (role == "user") "我" else "助手"
            f.appendText("\n### $stamp $who\n\n$body\n")
            if (f.length() > CHAT_MAX_CHARS) trimChat(f)
        }
    }

    /** 超长时保留后半段（最新的），别把文件撑爆 */
    private fun trimChat(f: File) {
        val text = f.readText()
        val keep = text.takeLast(CHAT_MAX_CHARS / 2)
        val cut = keep.indexOf("### ")
        f.writeText("# 聊天记录（超出上限，旧的已丢弃）\n" + keep.substring(if (cut >= 0) cut else 0))
    }

    /**
     * 读回最近几轮对话（成对使用）。
     * @param limit 最多几条消息（user+assistant 各算一条）
     */
    fun loadChatFrom(f: File, limit: Int): List<Pair<String, String>> {
        if (!f.exists()) return emptyList()
        val text = runCatching { f.readText() }.getOrDefault("")
        if (text.isBlank()) return emptyList()
        val out = ArrayList<Pair<String, String>>()
        var role: String? = null
        val buf = StringBuilder()
        fun flush() {
            val r = role ?: return
            val body = buf.toString().trim()
            if (body.isNotEmpty()) out.add(r to body)
            buf.setLength(0)
        }
        for (line in text.lines()) {
            if (line.startsWith("### ")) {
                flush()
                role = if (line.contains(" 我")) "user" else "assistant"
            } else {
                if (role != null) buf.append(line).append('\n')
            }
        }
        flush()
        return if (out.size <= limit) out else out.takeLast(limit)
    }

}
