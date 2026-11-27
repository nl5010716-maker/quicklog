package com.sea.quicklog

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import org.json.JSONObject

/**
 * 内嵌的 DeepSeek 网页版 —— 「问 AI」时不用跳出 App。
 *
 * 为什么是嵌网页版而不是接 API：网页版用你现有账号、不额外花钱（详见 README 的取舍说明）。
 *
 * 三个必须做对的点：
 *  1. **登录态要留住**：Cookie + DOM Storage 打开，退出时 flush；下次进来还是登录状态。
 *  2. **带过去的文字要能填进输入框**：网页是前端框架画的，直接改 DOM 它不认，
 *     所以要「先聚焦，再走浏览器自己的输入通道」（textarea 用原生 setter + input 事件，
 *     contenteditable 用 execCommand('insertText')）。填不进去就退化成「已复制，长按粘贴」。
 *  3. **打不开不能让用户看白屏**：主框架加载失败就换成一个人话提示 + 重试 / 用浏览器打开。
 */
class ChatActivity : AppCompatActivity() {

    companion object {
        private const val EXTRA_TEXT = "text"
        private const val HOME = "https://chat.deepseek.com/"
        /** 一次最多带多少字进去（网页版输入框塞太长也没意义，剩下的留在剪贴板里） */
        private const val MAX_FILL = 4000

        /** 带着一段文字打开（text 为空 = 只开个干净的聊天页） */
        fun open(ctx: Context, text: String? = null) {
            val i = Intent(ctx, ChatActivity::class.java)
            if (!text.isNullOrBlank()) i.putExtra(EXTRA_TEXT, text)
            ctx.startActivity(i)
        }
    }

    private lateinit var pal: UiTheme.Palette
    private lateinit var web: WebView
    private lateinit var progress: ProgressBar
    private lateinit var errorPanel: LinearLayout

    /** 等着填进输入框的文字；填成功后清空，避免重复填 */
    private var pendingText: String? = null
    private var fillTries = 0

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        supportActionBar?.hide()
        pal = UiTheme.palette(this)

        pendingText = intent?.getStringExtra(EXTRA_TEXT)?.trim()?.takeIf { it.isNotEmpty() }
        // 太长只带前 4000 字进去，但全文一定留在剪贴板：万一想补，用户能自己粘
        pendingText?.let {
            if (it.length > MAX_FILL) {
                copyToClipboard(it)
                Toast.makeText(this, "内容较长，只带前 $MAX_FILL 字，全文已复制", Toast.LENGTH_LONG).show()
            }
        }
        buildUi()
        setupWeb()
        web.loadUrl(HOME)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (web.canGoBack()) web.goBack() else finish()
            }
        })
    }

    // ---------------------------------------------------------------- 界面

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(pal.bg)
        }

        // 顶栏：返回 + 标题 + 刷新
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(pal.surface)
            setPadding(dp(6), dp(4), dp(8), dp(4))
        }
        bar.addView(toolButton("‹") { finish() })
        bar.addView(TextView(this).apply {
            text = "🤖 问 AI"
            textSize = 16f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(pal.text)
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(6), 0, 0, 0)
            layoutParams = LinearLayout.LayoutParams(0, dp(36), 1f)
        })
        bar.addView(toolButton("⟳") {
            fillTries = 0
            errorPanel.visibility = View.GONE
            web.visibility = View.VISIBLE
            web.reload()
        })
        bar.addView(toolButton("↗") { openInBrowser() })
        root.addView(bar, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        // 一条很细的加载进度
        progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            runCatching {
                progressDrawable.setColorFilter(pal.accent, android.graphics.PorterDuff.Mode.SRC_IN)
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(2))
            visibility = View.GONE
        }
        root.addView(progress)

        val content = FrameLayout(this)
        web = WebView(this)
        content.addView(web, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        errorPanel = buildErrorPanel()
        content.addView(errorPanel, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        root.addView(content, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))

        setContentView(root)
    }

    /** 与主界面同款的小方块按钮（问 AI 页不引主题皮肤，就按主题色画一下） */
    private fun toolButton(label: String, onClick: () -> Unit): Button = Button(this).apply {
        text = label
        textSize = 17f
        setTextColor(pal.text)
        background = GradientDrawable().apply {
            cornerRadius = dp(10).toFloat()
            setColor(pal.surface)
            setStroke(dp(1).coerceAtLeast(1), pal.border)
        }
        minWidth = 0
        minimumWidth = 0
        setPadding(dp(10), 0, dp(10), 0)
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, dp(36)).apply { marginEnd = dp(4) }
        setOnClickListener { onClick() }
    }

    private fun buildErrorPanel(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        setBackgroundColor(pal.surface)
        setPadding(dp(24), dp(24), dp(24), dp(24))
        visibility = View.GONE

        val errorText = TextView(this@ChatActivity).apply {
            text = "没打开 DeepSeek。\n可能是网络不通，或者网页版暂时拦住了 App 内置的浏览器。"
            textSize = 14f
            setTextColor(pal.textSub)
            gravity = Gravity.CENTER
            setLineSpacing(dp(4).toFloat(), 1f)
        }
        addView(errorText)
        addView(TextView(this@ChatActivity).apply {
            text = "文字已经复制好了，也可以在浏览器里打开 DeepSeek 粘贴（两端登录状态不通用，需重新登录）。"
            textSize = 12f
            setTextColor(pal.textSub)
            gravity = Gravity.CENTER
            setPadding(0, dp(8), 0, dp(14))
        })
        val row = LinearLayout(this@ChatActivity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        row.addView(toolButton("重试") {
            errorPanel.visibility = View.GONE
            web.visibility = View.VISIBLE
            web.reload()
        })
        row.addView(toolButton("用浏览器打开") { openInBrowser() })
        addView(row)
    }

    // ---------------------------------------------------------------- WebView

    private fun setupWeb() {
        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true          // 登录态 & 前端状态都靠它
            databaseEnabled = true
            loadWithOverviewMode = true
            useWideViewPort = true
            builtInZoomControls = false
            displayZoomControls = false
            mediaPlaybackRequiresUserGesture = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            // 让网页按「普通手机浏览器」对待：UA 里带 AppView/wv 标记容易被差别对待
            userAgentString = userAgentString.replace("; wv", "").replace(" wv", "")
        }
        web.setBackgroundColor(Color.WHITE)
        CookieManager.getInstance().apply {
            setAcceptCookie(true)
            setAcceptThirdPartyCookies(web, true)
        }

        web.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                progress.progress = newProgress
                progress.visibility = if (newProgress in 1..99) View.VISIBLE else View.GONE
            }
        }

        web.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                if (url?.contains("chat.deepseek.com") == true) scheduleFill()
            }

            override fun onReceivedError(
                view: WebView?, request: WebResourceRequest?, error: WebResourceError?
            ) {
                if (request?.isForMainFrame == true) showError()
            }

            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val u = request?.url?.toString() ?: return false
                return if (u.startsWith("http://") || u.startsWith("https://")) {
                    false    // 站内跳转（登录、对话）都留在里面
                } else {
                    runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(u))) }
                    true
                }
            }
        }
    }

    private fun showError() {
        web.visibility = View.INVISIBLE
        errorPanel.visibility = View.VISIBLE
        pendingText?.let { copyToClipboard(it) }
    }

    private fun openInBrowser() {
        pendingText?.let { copyToClipboard(it) }
        runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(HOME))) }
            .onFailure { toast("没有可用的浏览器") }
    }

    // ---------------------------------------------------------------- 把文字带进去

    /**
     * 页面渲染完再填 —— 网页版是前端框架，onPageFinished 时输入框往往还没画出来，
     * 所以「找不到就等 1.2 秒再试」，最多试 8 次（约 10 秒）；还不行就退回复制粘贴。
     */
    private fun scheduleFill() {
        val text = pendingText ?: return
        if (errorPanel.visibility == View.VISIBLE) return   // 页面都没打开，别再去填
        if (fillTries >= 8) {
            pendingText = null
            copyToClipboard(text)
            toast("没能自动填入，文字已复制，长按输入框粘贴")
            return
        }
        fillTries++
        web.evaluateJavascript(fillScript(text)) { result ->
            val r = result ?: ""
            when {
                r.contains("\"ok\"") -> {
                    pendingText = null
                    toast("已填进输入框，确认后按发送")
                }
                fillTries >= 8 -> {
                    pendingText = null
                    copyToClipboard(text)
                    toast("没能自动填入，文字已复制，长按输入框粘贴")
                }
                else -> web.postDelayed({ scheduleFill() }, 1200)
            }
        }
    }

    /**
     * 往网页的输入框里塞文字。
     *
     * 具体逻辑在 `assets/fill_composer.js`（`qlFillComposer()`）：
     * 别看它在 DOM 里长得像 textarea 就直接设 value —— 前端框架的值在自己状态里，
     * 必须走浏览器原生输入通道（textarea：原型 setter + input 事件；
     * contenteditable：聚焦后 execCommand('insertText')）。
     * 单独放资源文件的好处：ql-test 的无头浏览器能直接加载同一份代码做测试，不会两份走偏。
     */
    private fun fillScript(text: String): String {
        val json = JSONObject.quote(text.take(MAX_FILL))
        return "$fillComposerJs\n;qlFillComposer($json)"
    }

    /** 只读一次资源文件 */
    private val fillComposerJs: String by lazy {
        runCatching {
            assets.open("fill_composer.js").bufferedReader().use { it.readText() }
        }.getOrDefault("function qlFillComposer(){return 'none';}")
    }

    // ---------------------------------------------------------------- 杂项

    private fun copyToClipboard(text: String) {
        runCatching {
            (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
                .setPrimaryClip(ClipData.newPlainText("QuickLog", text))
        }
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

    override fun onPause() {
        super.onPause()
        // 登录态的 cookie 立刻落盘，别等进程被杀
        runCatching { CookieManager.getInstance().flush() }
    }

    override fun onDestroy() {
        runCatching {
            (web.parent as? FrameLayout)?.removeView(web)
            web.stopLoading()
            web.destroy()
        }
        super.onDestroy()
    }
}
