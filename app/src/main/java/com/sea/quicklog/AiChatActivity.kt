package com.sea.quicklog

import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * AI 助手（重做版）。
 *
 * 上一版为什么会漏东西：它按"范围 + 检索"裁剪上下文 —— 你问"所有 ✅ 待办"，
 * 它可能只看到 138 条里的 20 条；就算看到 138 条，让模型自己在长列表里数也一定会跳行。
 *
 * 这一版只有三条规则，其余全砍：
 *
 *  1. **整份日志全发，不裁不检索。** 日志几万字，模型上下文装得下。
 *  2. **编号 + ✅ 单独成段**（在 [AiContext] 里本地做）—— 让"数漏"变成"逐条核对"。
 *  3. **不显示 token、不设档位、不选范围。** 界面上只有对话和一个设置按钮。
 *
 * 聊天记录存在 `ai/chat.md`，长期记忆在 `ai/memory.md`，都不清空。
 */
class AiChatActivity : AppCompatActivity() {

    companion object {
        private const val EXTRA_SNIPPET = "ai_snippet"
        private const val EXTRA_SNIPPET_LABEL = "ai_snippet_label"

        /** 带几轮历史（6 轮）。日志本身是完整的，历史只是让追问能接上上下文 */
        private const val HISTORY_TURNS = 12

        fun open(
            ctx: Context,
            snippet: String? = null,
            snippetLabel: String? = null
        ) {
            val i = Intent(ctx, AiChatActivity::class.java).apply {
                snippet?.let { putExtra(EXTRA_SNIPPET, it.take(AiContext.MAX_ENTRY * 2)) }
                snippetLabel?.let { putExtra(EXTRA_SNIPPET_LABEL, it) }
            }
            ctx.startActivity(i)
        }

        /** 正文里选中一段 → 带进来当补充材料（不复制、不粘贴） */
        fun openSnippet(ctx: Context, text: String) =
            open(ctx, snippet = text, snippetLabel = "正文里选中的一段")
    }

    private lateinit var pal: UiTheme.Palette
    private lateinit var scroll: ScrollView
    private lateinit var msgBox: LinearLayout
    private lateinit var input: EditText
    private lateinit var sendBtn: Button
    private lateinit var chipRow: LinearLayout

    private val main = Handler(Looper.getMainLooper())

    /** 正文里选进来的一段，随下一条发出，发完清空 */
    private var snippet: String? = null
    private var snippetLabel: String? = null

    /** 日志缓存（进程内只读一次；设置里可「重读日志」） */
    private var entries: List<Pair<String, String>>? = null
    private var loadError: String? = null

    private var memory: String = ""
    private val history = ArrayList<Pair<String, String>>()

    private var roundsSinceMemory = 0
    private var lastMemoryAt = 0L

    private var streamBubble: TextView? = null
    private var client: AiClient? = null

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun todayStr() = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        supportActionBar?.hide()
        pal = UiTheme.palette(this)

        runCatching { File(Storage.aiDir(this), "memory.json").delete() }   // 旧版遗留
        memory = AiMemory.load(this)

        intent?.getStringExtra(EXTRA_SNIPPET)?.takeIf { it.isNotBlank() }?.let {
            snippet = it
            snippetLabel = intent?.getStringExtra(EXTRA_SNIPPET_LABEL) ?: "补充材料"
        }

        buildUi()
        refreshChip()
        restoreHistory()
        loadEntries { }
    }

    override fun onDestroy() {
        client?.cancel()
        super.onDestroy()
    }

    // ---------------------------------------------------------------- 界面

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(pal.bg)
        }

        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(pal.surface)
            setPadding(dp(6), dp(4), dp(6), dp(4))
        }
        bar.addView(toolButton("‹") { finish() })
        bar.addView(TextView(this).apply {
            text = "🤖 AI 助手"
            textSize = 16f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(pal.text)
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(6), 0, 0, 0)
        })
        bar.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        bar.addView(toolButton("⟳") { newTopic() })
        bar.addView(toolButton("⚙") { showSettings() })
        root.addView(bar)

        msgBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }
        scroll = ScrollView(this).apply {
            isFillViewport = true
            addView(msgBox, ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        root.addView(scroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))

        val bottom = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(pal.surface)
            setPadding(dp(8), dp(6), dp(8), dp(8))
        }
        chipRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
        }
        bottom.addView(chipRow)

        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.BOTTOM
        }
        input = EditText(this).apply {
            hint = "问点什么…（日志我自己读，不用再贴）"
            textSize = 15f
            setTextColor(pal.text)
            setHintTextColor(pal.textSub)
            maxLines = 4
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            imeOptions = EditorInfo.IME_ACTION_SEND
            background = GradientDrawable().apply {
                cornerRadius = UiTheme.corner(this@AiChatActivity, pal, 12f)
                setColor(pal.bg)
                setStroke(dp(1).coerceAtLeast(1), pal.border)
            }
            setPadding(dp(10), dp(8), dp(10), dp(8))
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_SEND) {
                    send(); true
                } else false
            }
        }
        row.addView(input, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        sendBtn = Button(this).apply {
            text = "发送"
            textSize = 15f
            isAllCaps = false
            minWidth = 0
            minimumWidth = 0
            setPadding(dp(14), 0, dp(14), 0)
            background = UiTheme.primaryButtonBg(this@AiChatActivity, pal)
            setTextColor(pal.onAccent)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(42)).apply { marginStart = dp(8) }
            setOnClickListener { send() }
        }
        row.addView(sendBtn)
        bottom.addView(row)
        root.addView(bottom)

        setContentView(root)
    }

    private fun toolButton(label: String, onClick: () -> Unit): Button = Button(this).apply {
        text = label
        textSize = 14f
        isAllCaps = false
        minWidth = 0
        minimumWidth = 0
        setPadding(dp(8), 0, dp(8), 0)
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, dp(36)).apply { marginStart = dp(2) }
        UiTheme.styleToolButton(this@AiChatActivity, this, pal)
        setOnClickListener { onClick() }
    }

    private fun refreshChip() {
        chipRow.removeAllViews()
        val s = snippet
        if (s == null) {
            chipRow.visibility = View.GONE
            return
        }
        chipRow.visibility = View.VISIBLE
        chipRow.addView(TextView(this).apply {
            text = "📎 ${snippetLabel ?: "补充材料"}（${s.length} 字，随下一条发出）  ✕"
            textSize = 12f
            setTextColor(pal.textSub)
            setPadding(dp(8), dp(4), dp(8), dp(4))
            background = GradientDrawable().apply {
                cornerRadius = UiTheme.corner(this@AiChatActivity, pal, 8f)
                setColor(pal.bg)
                setStroke(dp(1).coerceAtLeast(1), pal.border)
            }
            setOnClickListener {
                snippet = null
                snippetLabel = null
                refreshChip()
            }
        })
    }

    // ---------------------------------------------------------------- 气泡

    private fun bubble(who: String, text: String, save: Boolean = false): TextView {
        val isUser = who == "user"
        val tv = TextView(this).apply {
            this.text = text
            textSize = 15f
            setTextColor(if (isUser) pal.onAccent else pal.text)
            setLineSpacing(dp(3).toFloat(), 1f)
            setTextIsSelectable(!isUser)
            setPadding(dp(11), dp(9), dp(11), dp(9))
            background = GradientDrawable().apply {
                cornerRadius = UiTheme.corner(this@AiChatActivity, pal, 12f)
                setColor(if (isUser) pal.accent else pal.surface)
                if (!isUser) setStroke(dp(1).coerceAtLeast(1), pal.border)
            }
        }
        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = if (isUser) Gravity.END else Gravity.START
            setPadding(0, dp(4), 0, dp(4))
        }
        tv.maxWidth = (resources.displayMetrics.widthPixels * 0.86f).toInt()
        wrap.addView(tv)
        msgBox.addView(wrap)
        scrollDown()
        if (save) AiMemory.appendChat(this, who, text)
        return tv
    }

    private fun scrollDown() = scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }

    private fun hint(text: String) {
        msgBox.addView(TextView(this).apply {
            this.text = text
            textSize = 12f
            setTextColor(pal.textSub)
            gravity = Gravity.CENTER
            setPadding(dp(6), dp(9), dp(6), dp(9))
        })
        scrollDown()
    }

    /** 上次聊到哪儿 —— 退出 App 也不清（ai/chat.md） */
    private fun restoreHistory() {
        val saved = AiMemory.loadChat(this, HISTORY_TURNS)
        if (saved.isEmpty()) return
        hint("—— 上次聊到这里 ——")
        for ((role, text) in saved) {
            history.add(role to text)
            bubble(role, text)
        }
    }

    // ---------------------------------------------------------------- 日志读取

    /**
     * 读日志。**不裁剪、不按范围、不检索**：全部条目按日期顺序交给 [AiContext]。
     * 读失败要留原因（[loadError]）并在设置里显示，不能静默空手。
     */
    private fun loadEntries(after: (List<Pair<String, String>>) -> Unit) {
        val cached = entries
        if (cached != null) {
            after(cached)
            return
        }
        Thread {
            var err: String? = null
            var list: List<Pair<String, String>> = emptyList()
            val f = Storage.logFile(this)
            if (!f.exists()) {
                err = "还没生成 log.html（没写过日志？）"
            } else {
                val html = try {
                    f.readText()
                } catch (e: Exception) {
                    err = "读取失败：${e.message}"
                    ""
                }
                if (html.isNotBlank()) {
                    list = try {
                        LogParser.entries(html).map { h ->
                            val d = Regex("(\\d{4}-\\d{2}-\\d{2})")
                                .find(h.stamp)?.groupValues?.get(1) ?: ""
                            d to h.text
                        }
                    } catch (e: Exception) {
                        err = "解析失败：${e.message}"
                        emptyList()
                    }
                    if (list.isEmpty()) {
                        // 结构认不出来：整份 HTML 去标签当一个条目，至少还能问答
                        val plain = runCatching { Jsoup.parse(html).text() }.getOrDefault("")
                        if (plain.contains(Regex("[\\u4e00-\\u9fa5]"))) {
                            list = listOf("" to plain)
                            err = "没认出日志结构，已退化成整份文本"
                        }
                    }
                }
            }
            val result = list
            main.post {
                loadError = err
                after(result)
            }
        }.apply { isDaemon = true }.start()
    }

    // ---------------------------------------------------------------- 发送

    private fun send() {
        if (streamBubble != null) return
        val text = input.text.toString().trim()
        val snip = snippet
        if (text.isEmpty() && snip.isNullOrBlank()) {
            toast("先写点问题")
            return
        }
        if (!AiConfig.ready(this)) {
            showProvider()
            return
        }

        val payload = buildString {
            if (!snip.isNullOrBlank()) {
                append("（补充材料：").append(snippetLabel ?: "选中的内容").append("）\n")
                append(snip.trim()).append("\n\n")
            }
            append(text.ifEmpty { "说说这段。" })
        }
        snippet = null
        snippetLabel = null
        refreshChip()

        input.setText("")
        bubble("user", payload, save = true)
        history.add("user" to payload)

        loadEntries { list ->
            entries = list
            if (list.isEmpty()) {
                hint(loadError?.let { "⚠️ $it" } ?: "⚠️ 没读到日志")
            }
            val pack = AiContext.pack(
                entries = list,
                today = todayStr(),
                rules = AiConfig.prompt(this),
                memory = memory
            )
            stream(messages(pack))
        }
    }

    /** 提示词 + 记忆 + 整份日志（固定前缀） + 最近几轮 + 本轮 */
    private fun messages(p: AiContext.Pack): JSONArray = JSONArray().apply {
        put(JSONObject().put("role", "system").put("content", p.system))
        for ((role, content) in history.takeLast(HISTORY_TURNS)) {
            put(JSONObject().put("role", role).put("content", content))
        }
    }

    private fun stream(messages: JSONArray) {
        val tv = bubble("assistant", "…")
        streamBubble = tv
        sendBtn.text = "停止"
        sendBtn.setOnClickListener { stop() }

        val acc = StringBuilder()
        val c = AiClient()
        client = c
        c.chat(
            baseUrl = AiConfig.baseUrl(this),
            apiKey = AiConfig.apiKey(this),
            model = AiConfig.model(this),
            messages = messages,
            listener = object : AiClient.Listener {
                override fun onDelta(text: String) {
                    acc.append(text)
                    tv.text = acc.toString()
                    scrollDown()
                }

                override fun onDone(full: String) {
                    history.add("assistant" to full)
                    AiMemory.appendChat(this@AiChatActivity, "assistant", full)
                    endStream()
                    roundsSinceMemory++
                    if (roundsSinceMemory >= 2) distillMemory(silent = true)
                }

                override fun onError(message: String) {
                    tv.text = "⚠️ $message"
                    tv.setTextColor(pal.textSub)
                    if (history.isNotEmpty() && history.last().first == "user") {
                        history.removeAt(history.size - 1)
                    }
                    endStream()
                }
            }
        )
    }

    private fun stop() {
        client?.cancel()
        client = null
        val tv = streamBubble
        if (tv != null) {
            val got = tv.text.toString()
            if (got == "…") tv.text = "（已停止）" else {
                history.add("assistant" to got)
                AiMemory.appendChat(this, "assistant", got)
            }
        }
        endStream()
    }

    private fun endStream() {
        streamBubble = null
        client = null
        sendBtn.text = "发送"
        sendBtn.setOnClickListener { send() }
    }

    /** 开个新话题：只清这一屏，ai/chat.md 不动 */
    private fun newTopic() {
        client?.cancel()
        endStream()
        history.clear()
        msgBox.removeAllViews()
        hint("新话题（之前的聊天记录还在，没删）")
    }

    // ---------------------------------------------------------------- 设置

    private fun showSettings() {
        val items = arrayOf(
            "服务商 / Key",
            "前置提示词",
            "长期记忆",
            "重读日志",
            "清空聊天记录"
        )
        AlertDialog.Builder(this)
            .setTitle("设置")
            .setItems(items) { _, which ->
                when (which) {
                    0 -> showProvider()
                    1 -> showPromptEditor()
                    2 -> showMemory()
                    3 -> {
                        entries = null
                        loadEntries { list ->
                            toast(
                                if (loadError != null) "⚠️ $loadError"
                                else "读到 ${list.size} 条日志"
                            )
                        }
                    }
                    4 -> confirmClearChat()
                }
            }
            .setNegativeButton("关闭", null)
            .show()
    }

    private fun showProvider() {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(8), dp(16), 0)
        }
        var provider = AiConfig.provider(this)

        val providerBtn = TextView(this).apply {
            text = "服务商：" + AiConfig.presetOf(provider).title
            textSize = 14f
            setTextColor(pal.accent)
            setPadding(0, dp(6), 0, dp(10))
        }
        box.addView(providerBtn)

        val hintView = TextView(this).apply {
            text = AiConfig.presetOf(provider).hint
            textSize = 12f
            setTextColor(pal.textSub)
            setPadding(0, 0, 0, dp(8))
        }
        box.addView(hintView)

        val baseEdit = EditText(this).apply {
            setText(AiConfig.baseUrl(this@AiChatActivity))
            hint = "Base URL（到 /v4 这级）"
            textSize = 13f
        }
        box.addView(baseEdit)
        val modelEdit = EditText(this).apply {
            setText(AiConfig.model(this@AiChatActivity))
            hint = "模型名"
            textSize = 13f
        }
        box.addView(modelEdit)
        val keyEdit = EditText(this).apply {
            setText(AiConfig.apiKey(this@AiChatActivity))
            hint = "API Key"
            textSize = 13f
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
        }
        box.addView(keyEdit)

        if (loadError != null) {
            box.addView(TextView(this).apply {
                text = "⚠️ " + loadError
                textSize = 12f
                setTextColor(pal.textSub)
                setPadding(0, dp(6), 0, 0)
            })
        }

        providerBtn.setOnClickListener {
            val titles = AiConfig.PRESETS.map { it.title }.toTypedArray()
            AlertDialog.Builder(this)
                .setTitle("选服务商")
                .setItems(titles) { _, which ->
                    val p = AiConfig.PRESETS[which]
                    provider = p.id
                    providerBtn.text = "服务商：" + p.title
                    hintView.text = p.hint
                    baseEdit.setText(p.base)
                    modelEdit.setText(p.model)
                }
                .show()
        }

        val dlg = AlertDialog.Builder(this)
            .setTitle("AI 服务")
            .setView(box)
            .setPositiveButton("保存", null)
            .setNeutralButton("测试", null)
            .setNegativeButton("取消", null)
            .create()

        dlg.setOnShowListener {
            dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                AiConfig.save(this, provider, baseEdit.text.toString(),
                    modelEdit.text.toString(), keyEdit.text.toString())
                dlg.dismiss()
                toast("已保存")
            }
            dlg.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                val base = baseEdit.text.toString().trim()
                val model = modelEdit.text.toString().trim()
                val key = keyEdit.text.toString().trim()
                if (key.isEmpty() || base.isEmpty() || model.isEmpty()) {
                    toast("先把 Key / 地址 / 模型填全")
                    return@setOnClickListener
                }
                AiConfig.save(this, provider, base, model, key)
                toast("正在测…")
                val probe = JSONArray().put(
                    JSONObject().put("role", "user").put("content", "只回两个字：可用"))
                AiClient().chat(base, key, model, probe, object : AiClient.Listener {
                    override fun onDelta(text: String) {}
                    override fun onDone(full: String) = toast("连接正常：" + full.trim().take(20))
                    override fun onError(message: String) {
                        AlertDialog.Builder(this@AiChatActivity)
                            .setTitle("连不上")
                            .setMessage(message)
                            .setPositiveButton("知道了", null)
                            .show()
                    }
                })
            }
        }
        dlg.show()
    }

    private fun showPromptEditor() {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(8), dp(16), 0)
        }
        val edit = EditText(this).apply {
            setText(AiConfig.prompt(this@AiChatActivity))
            textSize = 13f
            gravity = Gravity.TOP
            minLines = 8
            maxLines = 16
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
        }
        box.addView(edit)

        AlertDialog.Builder(this)
            .setTitle("前置提示词")
            .setView(box)
            .setPositiveButton("保存") { _, _ ->
                val t = edit.text.toString().trim()
                if (t.isEmpty()) toast("不能为空") else {
                    AiConfig.savePrompt(this, t)
                    toast("已保存")
                }
            }
            .setNeutralButton("恢复默认") { _, _ ->
                AiConfig.resetPrompt(this)
                toast("已恢复默认")
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showMemory() {
        if (memory.isBlank()) memory = AiMemory.skeleton()

        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(8), dp(16), 0)
        }
        box.addView(TextView(this).apply {
            text = "每轮都会带上。写「术语对照」还能让同一个意思的不同说法对上号，比如「离职 = 辞职」。"
            textSize = 12f
            setTextColor(pal.textSub)
        })
        val edit = EditText(this).apply {
            setText(memory)
            textSize = 12f
            gravity = Gravity.TOP
            minLines = 8
            maxLines = 16
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
        }
        box.addView(edit)

        val dlg = AlertDialog.Builder(this)
            .setTitle("长期记忆")
            .setView(box)
            .setPositiveButton("保存", null)
            .setNeutralButton("记住这次", null)
            .setNegativeButton("关闭", null)
            .create()

        dlg.setOnShowListener {
            dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                memory = AiMemory.trim(edit.text.toString())
                AiMemory.save(this, memory)
                dlg.dismiss()
                toast("已保存")
            }
            dlg.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                memory = AiMemory.trim(edit.text.toString())
                AiMemory.save(this, memory)
                dlg.dismiss()
                distillMemory(silent = false)
            }
        }
        dlg.show()
    }

    private fun confirmClearChat() {
        AlertDialog.Builder(this)
            .setTitle("清空聊天记录？")
            .setMessage("会删掉 ai/chat.md 里的全部对话（日志和长期记忆不受影响）。")
            .setPositiveButton("清空") { _, _ ->
                AiMemory.clearChat(this)
                history.clear()
                msgBox.removeAllViews()
                hint("聊天记录已清空")
            }
            .setNegativeButton("取消", null)
            .show()
    }

    /**
     * 让模型从最近几轮里挑「值得长期记」的东西，写进 memory.md。
     * 攒够 2 轮才跑、60 秒内不重复、模型说「没有」就不写。
     */
    private fun distillMemory(silent: Boolean) {
        if (!AiConfig.ready(this)) return
        if (history.size < 2) {
            if (!silent) toast("先聊一轮再记")
            return
        }
        val now = System.currentTimeMillis()
        if (silent && now - lastMemoryAt < 60_000) return
        lastMemoryAt = now
        roundsSinceMemory = 0

        val exchange = history.takeLast(6).joinToString("\n") { (role, text) ->
            (if (role == "user") "我：" else "助手：") + text.take(800)
        }
        val prompt = AiMemory.distillPrompt(exchange, memory)
        val probe = JSONArray().put(JSONObject().put("role", "user").put("content", prompt))

        if (!silent) toast("正在整理…")
        AiClient().chat(
            baseUrl = AiConfig.baseUrl(this),
            apiKey = AiConfig.apiKey(this),
            model = AiConfig.model(this),
            messages = probe,
            listener = object : AiClient.Listener {
                override fun onDelta(text: String) {}
                override fun onDone(full: String) {
                    val notes = AiMemory.parseNotes(full)
                    if (notes.isEmpty()) {
                        if (!silent) toast("这次没有值得长期记的")
                        return
                    }
                    var md = memory
                    for ((kind, body) in notes) md = AiMemory.merge(md, kind, listOf(body))
                    memory = md
                    AiMemory.save(this@AiChatActivity, memory)
                }

                override fun onError(message: String) {
                    if (!silent) toast("整理失败：$message")
                }
            }
        )
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
}
