package com.sea.quicklog

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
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
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 「知了」对话面板（v2.9）：主页第③页直接能聊，不再跳页面。
 *
 * ## 为什么另写一个 Panel，而不是把 AiChatActivity 搬过来
 * `AiChatActivity`（777 行）是整页：带标题栏、设置弹窗、提示词编辑器。
 * 主页里这些都属于「进设置才做的事」，塞进来会把聊天窗挤掉。
 * 所以这里只保留**聊天本身**：气泡 + 输入 + 流式输出，逻辑全部复用
 * `AiContext` / `AiClient` / `AiMemory` / `AiConfig`（都是纯 object，和界面无关）。
 * 设置、提示词、记忆查看仍在全屏页里（点右上角 ⚙ 进去）。
 *
 * ## 名字
 * 「知了」——知晓你的记录，两个字，好念。抽屉里那个按钮也叫这个。
 */
class AiChatPanel @JvmOverloads constructor(
    context: Context,
    /** 正文里选中的一段（随下一条发出），null = 不带 */
    private var snippet: String? = null
) : LinearLayout(context) {

    companion object {
        /** 带几轮历史，够接上话就行；日志本身永远是完整的 */
        private const val HISTORY_TURNS = 12
        private const val NAME = "知了"
    }

    private lateinit var pal: UiTheme.Palette
    private lateinit var msgBox: LinearLayout
    private lateinit var scroll: ScrollView
    private lateinit var input: EditText
    private var sendBtn: Button? = null

    private var client: AiClient? = null
    private var streamBubble: TextView? = null
    private var streamText = StringBuilder()

    private var entries: List<Pair<String, String>>? = null
    private var memory: String = ""
    private val history = ArrayList<Pair<String, String>>()

    private var inited = false
    private var busy = false

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun today() = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())

    /** 宿主调一次 */
    fun initPanel() {
        if (inited) return
        inited = true
        pal = UiTheme.palette(context)
        orientation = VERTICAL
        setBackgroundColor(pal.bg)

        scroll = ScrollView(context).apply {
            isFillViewport = true
            setBackgroundColor(pal.bg)
        }
        msgBox = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }
        scroll.addView(msgBox, ViewGroup.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(scroll, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))

        // 输入区（底部）
        val bottom = LinearLayout(context).apply {
            orientation = VERTICAL
            setBackgroundColor(pal.surface)
            setPadding(dp(8), dp(6), dp(8), dp(8))
        }
        bottom.addView(TextView(context).apply {
            text = "问 $NAME 一句（它读你整份日志，不用再贴）"
            textSize = 11f
            setTextColor(pal.textSub)
            setPadding(dp(2), 0, 0, dp(4))
        })
        val row = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.BOTTOM
        }
        input = EditText(context).apply {
            hint = "这周干了什么？还有哪些待办没动？"
            textSize = 15f
            setTextColor(pal.text)
            setHintTextColor(pal.textSub)
            maxLines = 4
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            imeOptions = EditorInfo.IME_ACTION_SEND
            background = GradientDrawable().apply {
                cornerRadius = UiTheme.corner(context, pal, 12f)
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
        row.addView(input, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        sendBtn = Button(context).apply {
            text = "发送"
            textSize = 15f
            isAllCaps = false
            minWidth = 0
            minimumWidth = 0
            setPadding(dp(14), 0, dp(14), 0)
            background = UiTheme.primaryButtonBg(context, pal)
            setTextColor(pal.onAccent)
            layoutParams = LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, dp(42)).apply { marginStart = dp(8) }
            setOnClickListener { send() }
        }
        row.addView(sendBtn)
        bottom.addView(row)
        addView(bottom, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        memory = AiMemory.load(context)
        restoreHistory()
        loadEntries()
        refreshChip()
    }

    /** 宿主销毁时断开流 */
    fun release() {
        client?.cancel()
        client = null
    }

    /** 正文里带一段进来（点「问 AI」时用） */
    fun setSnippet(text: String?) {
        snippet = text?.takeIf { it.isNotBlank() }
        if (inited) refreshChip()
    }

    private fun refreshChip() {
        val s = snippet ?: return
        msgBox.addView(TextView(context).apply {
            text = "📎 带进来一段（${s.length} 字），随下一条发出  ✕"
            textSize = 12f
            setTextColor(pal.textSub)
            setPadding(dp(8), dp(4), dp(8), dp(4))
            background = GradientDrawable().apply {
                cornerRadius = UiTheme.corner(context, pal, 8f)
                setColor(pal.bg)
                setStroke(dp(1).coerceAtLeast(1), pal.border)
            }
            setOnClickListener {
                snippet = null
                visibility = View.GONE
            }
        })
        scrollDown()
    }

    private fun bubble(who: String, text: String): TextView {
        val isUser = who == "user"
        val tv = TextView(context).apply {
            this.text = text
            textSize = 15f
            setTextColor(if (isUser) pal.onAccent else pal.text)
            setLineSpacing(dp(3).toFloat(), 1f)
            setTextIsSelectable(!isUser)
            setPadding(dp(11), dp(9), dp(11), dp(9))
            background = GradientDrawable().apply {
                cornerRadius = UiTheme.corner(context, pal, 12f)
                setColor(if (isUser) pal.accent else pal.surface)
                if (!isUser) setStroke(dp(1).coerceAtLeast(1), pal.border)
            }
        }
        val wrap = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = if (isUser) Gravity.END else Gravity.START
            setPadding(0, dp(4), 0, dp(4))
        }
        tv.maxWidth = (resources.displayMetrics.widthPixels * 0.86f).toInt()
        wrap.addView(tv)
        msgBox.addView(wrap)
        scrollDown()
        return tv
    }

    private fun hint(text: String) {
        msgBox.addView(TextView(context).apply {
            this.text = text
            textSize = 11f
            setTextColor(pal.textSub)
            gravity = Gravity.CENTER
            setPadding(0, dp(6), 0, dp(6))
        })
        scrollDown()
    }

    private fun scrollDown() = scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }

    private fun restoreHistory() {
        val saved = AiMemory.loadChat(context, HISTORY_TURNS)
        if (saved.isEmpty()) {
            hint("这是 $NAME —— 它读你整份日志，问你自己的事就行")
            return
        }
        for ((role, text) in saved) {
            history.add(role to text)
            bubble(role, text)
        }
        hint("—— 上次聊到这里 ——")
    }

    /** 读日志：不裁剪、不按范围，全部条目交给 AiContext */
    private fun loadEntries() {
        if (entries != null) return
        Thread {
            var list: List<Pair<String, String>> = emptyList()
            val f: File = Storage.logFile(context)
            if (f.exists()) {
                val html = runCatching { f.readText() }.getOrDefault("")
                if (html.isNotBlank()) {
                    list = runCatching {
                        LogParser.entries(html).map { h ->
                            val d = Regex("(\\d{4}-\\d{2}-\\d{2})")
                                .find(h.stamp)?.groupValues?.get(1) ?: ""
                            d to h.text
                        }
                    }.getOrDefault(emptyList())
                    if (list.isEmpty()) {
                        val plain = runCatching { Jsoup.parse(html).text() }.getOrDefault("")
                        if (plain.contains(Regex("[\\u4e00-\\u9fa5]"))) list = listOf("" to plain)
                    }
                }
            }
            val result = list
            post { entries = result }
        }
    }

    private fun send() {
        if (busy) return
        val q = input.text?.toString()?.trim().orEmpty()
        if (q.isEmpty()) return
        if (!AiConfig.ready(context)) {
            toast("先去「设置 → AI」填一个 Key，或者点右上角 ⚙")
            return
        }
        input.setText("")
        bubble("user", q)
        AiMemory.appendChat(context, "user", q)

        val add = snippet
        snippet = null

        val entriesNow = entries ?: emptyList()
        val pack = AiContext.pack(entriesNow, today(), AiConfig.prompt(context), memory)
        val arr = JSONArray()
        arr.put(JSONObject().put("role", "system").put("content", pack.system))
        for ((role, text) in history) {
            arr.put(JSONObject().put("role", role).put("content", text))
        }
        val userText = if (add.isNullOrBlank()) q else "$q\n\n【我选中带进来的一段】\n$add"
        arr.put(JSONObject().put("role", "user").put("content", userText))

        streamText = StringBuilder()
        streamBubble = bubble("assistant", "…")
        busy = true
        sendBtn?.text = "停"

        client = AiClient()
        client?.chat(
            AiConfig.baseUrl(context),
            AiConfig.apiKey(context),
            AiConfig.model(context),
            arr,
            object : AiClient.Listener {
                override fun onDelta(text: String) {
                    streamText.append(text)
                    streamBubble?.text = streamText.toString()
                    scrollDown()
                }

                override fun onDone(full: String) {
                    val got = full.ifBlank { streamText.toString() }
                    streamBubble?.text = got.ifBlank { "（没有回复，可能是接口没通）" }
                    history.add("user" to q)
                    history.add("assistant" to got)
                    AiMemory.appendChat(context, "assistant", got)
                    endStream()
                }

                override fun onError(message: String) {
                    streamBubble?.text = "出错：$message"
                    endStream()
                }
            }
        )
    }

    private fun endStream() {
        busy = false
        sendBtn?.text = "发送"
        client?.cancel()
        client = null
        scrollDown()
    }

    private fun toast(msg: String) = Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
}
