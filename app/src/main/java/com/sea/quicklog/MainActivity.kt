package com.sea.quicklog
import android.Manifest
import android.animation.ValueAnimator
import android.app.Dialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextWatcher
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.animation.AccelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowInsetsControllerCompat
import jp.wasabeef.richeditor.RichEditor
import org.json.JSONObject
import org.json.JSONTokener
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.max
import kotlin.math.roundToInt
/**
 * 个人运行日志 —打开即写的本地日志应用
 *
 * 数据模型：一个持续追加的 HTML 文档（log.html）。每条日志是一div.ql-entry 容器
 * （flow-root BFC，浮动图片不会串到其他日期的日志里），容器内每一行是 div（回车换
 * 仍留在容器里，可以一直贴着图片往下写）。日志之间的分割线是「派生显示线」：
 * 只要一条日志以标准灰色时间戳开头，CSS 就在它上方画一条淡色线，格式不符就自动消失
 * 标签：tags.txt 每行一个；检索打开时兼作快捷搜索词
 * 保存：输入停800ms 后自动写入，onPause 兜底保存；同时维log.html.bak 备份
 * 备份：BackupManager 每日自动快照 + 手动快照，支持导导入 zip
 * 导出：HTML docx（见 DocxExporter），经系SAF 选择位置，无需任何权限
 * 主题：主题色 / 圆润·方正 / 明暗，见 UiTheme */
class MainActivity : AppCompatActivity() {
    private lateinit var editor: RichEditor
    private lateinit var saveState: TextView
    private lateinit var searchBar: LinearLayout
    private lateinit var etSearch: EditText
    private lateinit var tvMatchCount: TextView
    private lateinit var drawerPanel: LinearLayout
    private lateinit var bottomBar: LinearLayout
    /** 字号三档胶囊（v2.8）：固定占底栏第 1 格 */
    private lateinit var fontSeg: FontSizeSegmented
    /** 三页容器（v2.9）：左=成长 ｜ 中=日志 ｜ 右=知了 */
    private lateinit var pagerHost: PagerHost
    private lateinit var pageDots: PageDots
    private lateinit var toolBar: View
    private lateinit var growthPanel: GrowthPanel
    private lateinit var aiPanel: AiChatPanel
    private var currentPage = 1
    /** 从桌面小部件点进来的那一条（页面没就绪时先记住，就绪后再滚过去） */
    private var pendingWidgetStamp: String? = null
    
/**    
 * 主页按键（v2.7）：底栏 [HomeDock.BAR_SLOTS] + 右侧 [HomeDock.SIDE_SLOTS] 全部由代码生成，    
 * 放哪个功能由用户自己定。这里按 actionId 索引，同一功能只会有一个按钮（[HomeDock.assign] 保证互换）     */
    private val dockButtons = LinkedHashMap<String, Button>()
    /** 槽位 → 那个位置上固定的 View（v2.7：7 个位置全部来自 activity_main.xml，不动态增删） */
    private val slotButtons = LinkedHashMap<String, Button>()
    private var searchQuery = ""
    /**
     * 字号 / 字色的粘性记忆（v2.8）。
     * 初值不再写死：onCreate 里从 [EditorFormat] 读回上次的档位与颜色，
     * 页面就绪后再回灌给编辑器（见 setupEditor 的 onInitialLoadListener）。
     */
    private var lastForeColor = EditorFormat.DEFAULT_COLOR
    private val tags = mutableListOf<String>()
    private var tagPopup: PopupWindow? = null
    private val handler = Handler(Looper.getMainLooper())
    private val saveTask = Runnable { saveNow() }
    private var pageReady = false
    private var drawerOpen = false
    private var drawerAnimating = false
    // 副文档面板（待办集）：右侧按钮打开
    private lateinit var todoPanel: LinearLayout
    private lateinit var todoList: LinearLayout
    private lateinit var todoEdit: EditText
    private lateinit var todoAddBtn: Button
    private lateinit var scrim: View
    private var todoPanelOpen = false
    private var todoPanelWidth = 0f
    
/** 通知权限本次会话是否已经问过（避onResume 反复弹） */
    private var notifPermissionAsked = false
    
/** 采样通知点进正文就绪后再插一条新日志（页面没就绪时直append 会丢*/
    private var pendingSampleEntry = false
    
/** 右下角常驻按键组，贴常驻栏上*/
    private lateinit var sideActions: View
    
/** 数据根目录跟着用户设置走（v2.7），这里只做一次转发，别处继续logFile/tagsFile */
    private val logFile: File get() = Storage.logFile(this)
    private val tagsFile: File get() = Storage.tagsFile(this)
    private val prefs: SharedPreferences get() = UiTheme.prefs(this)
    private var fontStep = EditorFormat.DEFAULT_STEP
    /**
     * 三档字号：小 / 中 / 大 = <font size="2"> / "4" / "6"，
     * 真实像素由 style.css 定（14 / 18 / 30px），差距一眼能看出来。
     *
     * 走 execCommand("fontSize")：内核会把档位带进 typing style，
     * 折叠光标下接下来输入的字也自动是这一档（无头浏览器实测
     * insertText 产出的字符被 <font size=N> 包住，computed px 随档位变化）。
     * v2.7.1 改成内联 span + 零宽空格那版是坏的：只撑高行盒、字落在外面，
     * 用户看到「字没变大、格子变大」，已回退。
     */
    private val fontSizes = intArrayOf(2, 4, 6)
    private val fontLabels = arrayOf("小", "中", "大")
    private val foreColors = arrayOf(
        "#1A1A1A", "#8E8E93", "#FF3B30", "#FF9500",
        "#34C759", "#007AFF", "#5856D6", "#AF52DE"
    )
    private val exportDocx = registerForActivityResult(
        ActivityResultContracts.CreateDocument(
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
        )
    ) { uri: Uri? -> uri?.let { doExport(it) } }
    // 选图：Android 13+ 走系统照片选择器，低版本自动回退，全程零权限
    private val pickImage = registerForActivityResult(
        ActivityResultContracts.PickVisualMedia()
    ) { uri: Uri? -> uri?.let { onImagePicked(it) } }
    // 日历界面：点日期后回这里定位到当天第一
    private val openCalendar = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val date = result.data?.getStringExtra("date")
        if (result.resultCode == RESULT_OK && !date.isNullOrEmpty()) {
            jumpToDate(date)
        }
    }
    // 备份界面：恢复成功后回来重新载入正文
    private val openBackup = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == RESULT_OK && result.data?.getBooleanExtra("restored", false) == true) {
            reloadContent()
            toast("已恢复到所选备份")
        }
    }
    
/** 选图后是「插入新图」还是「替换长按选中的那张图*/
    private var replacingImage = false
    
/** 图片文件保存在这里（跟着存储位置设置走）；正文用 file://，只有导出时才内嵌 */
    private val imagesDir: File get() = Storage.imagesDir(this)

    /** v2.7：从设置页回来时，判断布局/文件位置有没有变过（null = 刚启动，不算变化） */
    private var lastDockSignature: String? = null
    private var lastStorageMode: String? = null
    private fun dockSignature(): String =
        HomeDock.ALL_SLOTS.joinToString("|") { HomeDock.slot(this, it) }
    companion object {
        /** 三页序号（v2.9）：左=成长 / 中=日志（启动落点）/ 右=知了 */
        private const val PAGE_GROWTH = 0
        private const val PAGE_LOG = 1
        private const val PAGE_AI = 2

/** 图片长边上限（px）：压完单张100~200KB，兼顾清晰度与存储占*/
        private const val IMAGE_MAX_EDGE = 1600
        private const val IMAGE_JPEG_QUALITY = 85
        
/** 新插入图片的默认排版与宽度：靠左 25%（最小档），文字绕右侧排 */
        private const val FLOAT_IMAGE_WIDTH = "25%"
        
/** 请求通知权限requestCode（Android 13+ 待办常驻通知*/
        private const val REQ_NOTIF_PERMISSION = 2001

        /** 主页按键可长按换位置：这句引导只弹一次 */
        private const val KEY_DOCK_HINT_SEEN = "dock_hint_seen"
        
/** 置顶待办的强调色（红）—标记的卡片描边与标签文字都用*/
        private val PIN_COLOR = Color.parseColor("#FF3B30")
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        // v2.8：先把上次的档位 / 颜色读回来，后面 applyDock 刷新键面才有正确状态
        fontStep = EditorFormat.step(this)
        lastForeColor = EditorFormat.color(this)
        editor = findViewById(R.id.editor)
        saveState = findViewById(R.id.save_state)
        drawerPanel = findViewById(R.id.drawer_panel)
        bottomBar = findViewById(R.id.bottom_bar)
        todoPanel = findViewById(R.id.todo_panel)
        todoList = findViewById(R.id.todo_list)
        sideActions = findViewById(R.id.side_actions)
        todoEdit = findViewById(R.id.et_todo)
        todoAddBtn = findViewById(R.id.btn_todo_add)
        bindDockSlots()
        setupEditor()
        setupPager()
        applyDock()
          // 先按用户布局把按钮摆好，后面的主题/状态刷新才有对象可用
        setupToolbar()
        setupSearch()
        setupTodoPanel()
        loadTags()
        loadContentIntoEditor()
        applyAppearance()
        // 每天第一次打开自动做一份快照（后台线程，不卡界面），防手滑丢数
        Thread { BackupManager.autoSnapshot(this) }.start()
        // 待办常驻通知：用户在设置里开了就启动服务
        if (prefs.getBoolean(SettingsActivity.KEY_TODO_ENABLED, false)) {
            ensureNotifPermissionAndStart()
        }
        // 从通知点进来时自动拉出副文档面
        if (intent?.getBooleanExtra("open_todo_panel", false) == true) {
            openTodoPanel()
        }
        // v2.6 采样：每次打开都重排一次闹钟、把进度刷成最
        // （被「强行停止」或重启后闹钟会丢，这里是最可靠的兜底）
        SampleReminder.refresh(this)
        if (intent?.getBooleanExtra(SampleReminder.EXTRA_RECORD, false) == true) {
            pendingSampleEntry = true
            intent.removeExtra(SampleReminder.EXTRA_RECORD)
        }
        // v2.8：从桌面小部件点进来（冷启动）：等页面就绪后滚到那一条
        intent?.getStringExtra(TodoWidgetProvider.EXTRA_WIDGET_STAMP)?.let {
            pendingWidgetStamp = it
        }
        maybeHintDock()
    }
    private fun dpx(v: Int) = (v * resources.displayMetrics.density).toInt()

    /**
     * 三页容器（v2.9）：**左=成长记录 ｜ 中=日志 ｜ 右=知了**。
     *
     * 用户原话：「正文在主页中间，左右滑才是」「不要这样列出来几项，
     * 那我还不如直接点菜单打开呢」—— 所以：
     *  - 日志页放在**中间**（index 1），启动就停在这一页，左右各一边；
     *  - 左右两页都是**真内容**，不是入口按钮列表：
     *    左页 = 成长记录（今日进度 / 累计 / 本组 5 格 / 最近 14 天）
     *    右页 = 知了（真对话，带输入框和流式输出）
     *
     * 硬约束：
     *  1. 三页常驻不销毁（销毁会重建 WebView，正文弹回顶部）。
     *  2. 全屏横向滑动翻页，光标位置由系统输入栏的长按操作负责。
     *  3. 右下角悬浮键所在区域让路，点按不被翻页抢走。
     */
    private fun setupPager() {
        pagerHost = findViewById(R.id.pager_host)
        pageDots = findViewById(R.id.page_dots)
        toolBar = findViewById(R.id.tool_bar)

        pageDots.count = pagerHost.pageCount
        pageDots.selected = PAGE_LOG
        pageDots.onDotClick = { page -> pagerHost.setCurrentPage(page, true) }

        pagerHost.touchBlock = { x, y ->
            if (currentPage != PAGE_LOG || sideActions.visibility != View.VISIBLE) {
                false
            } else {
                val hostLoc = IntArray(2)
                val sideLoc = IntArray(2)
                pagerHost.getLocationOnScreen(hostLoc)
                sideActions.getLocationOnScreen(sideLoc)
                val sideLeft = (sideLoc[0] - hostLoc[0]).toFloat() - dpx(8)
                val sideTop = (sideLoc[1] - hostLoc[1]).toFloat() - dpx(8)
                x >= sideLeft && y >= sideTop
            }
        }

        // ---- 左页：成长记录 ----
        // 用 runCatching 包住：某一页自己炸了也不能把整个 App 带崩
        // （v2.9.0 就是 GrowthPanel 里二次 addView 抛异常，直接开不了机）
        growthPanel = GrowthPanel(this) { openCalendarPage() }
        runCatching { growthPanel.initPanel() }
            .onFailure { toast("成长页初始化失败：${it.message}") }
        findViewById<android.widget.FrameLayout>(R.id.page_growth).addView(
            growthPanel,
            android.widget.FrameLayout.LayoutParams(
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT
            )
        )

        // ---- 右页：知了（真对话） ----
        aiPanel = AiChatPanel(this)
        runCatching { aiPanel.initPanel() }
            .onFailure { toast("知了初始化失败：${it.message}") }
        findViewById<android.widget.FrameLayout>(R.id.page_ai).addView(
            aiPanel,
            android.widget.FrameLayout.LayoutParams(
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT
            )
        )

        pagerHost.onPageChanged = { page ->
            currentPage = page
            pageDots.selected = page
            // 中间页才有格式键；左右两页只留 ☰ + 回日志
            bottomBar.visibility = if (page == PAGE_LOG) View.VISIBLE else View.GONE
            toolBar.visibility = if (page == PAGE_LOG) View.GONE else View.VISIBLE
            sideActions.visibility = if (page == PAGE_LOG) {
                if (HomeDock.SIDE_SLOTS.all { HomeDock.slot(this, it) == HomeDock.NONE }) View.GONE
                else View.VISIBLE
            } else {
                View.GONE
            }
            if (page == PAGE_GROWTH) growthPanel.refresh()
            if (page != PAGE_LOG) {
                if (drawerOpen) closeDrawer()
                tagPopup?.dismiss()
            }
        }

        findViewById<Button>(R.id.btn_tool_drawer).setOnClickListener { toggleDrawer() }
        findViewById<Button>(R.id.btn_tool_back).setOnClickListener { pagerHost.setCurrentPage(PAGE_LOG, true) }

        // 启动就停在中间（日志页）。三页常驻所以这个 scroll 只是一次布局内的位移
        pagerHost.post { pagerHost.setCurrentPage(PAGE_LOG, false) }
    }

    private fun setupEditor() {
        editor.setEditorFontSize(17)
        editor.setEditorFontColor(Color.parseColor("#1A1A1A"))
        editor.setPadding(16, 16, 16, 16)
        editor.setPlaceholder("想到什么，记下来…")
        // 有输入变防抖自动保存
        editor.setOnTextChangeListener { scheduleSave() }
        // 页面就绪：应用外观（含深分割线设置）定位到文
        // 正文的灌入不在这里做：loadContentIntoEditor() 会让脚本自己排队等页面就绪，
        // 这样「注入内容」和「结构升级」就不会出现「升级跑在空文档上」的竞态
        editor.setOnInitialLoadListener { ready ->
            pageReady = ready
            if (ready) {
                applyAppearance()
                // v2.9.1：把「上次选的档位/颜色」同步给编辑器（只设 JS 状态 + 在空行放格式锚点，
                // 不调 execCommand）。这样「按钮上显示的」就是「下一个字会长成什么样」。
                // 默认档（中/黑）不设，避免无谓地改动版面。
                if (fontStep != EditorFormat.DEFAULT_STEP || lastForeColor != EditorFormat.DEFAULT_COLOR) {
                    editor.evaluateJavascript(
                        "javascript:RE.setWanted(${EditorFormat.sizeOf(fontStep)}, '${lastForeColor}');",
                        null
                    )
                }
                editor.postDelayed({ scrollEditorToEnd() }, 150)
                // 从小部件点进来：等滚动定位完成后再跳，否则会被「滚到文末」盖掉
                pendingWidgetStamp?.let { stamp ->
                    pendingWidgetStamp = null
                    editor.postDelayed({ jumpToStamp(stamp) }, 260)
                }
            }
        }
        // 长按编辑器里的图弹自定义菜单（换/ 改宽/ 排版 / 删除
        editor.setOnImageActionListener { action, _, percent, floatMode ->
            if (action == "open") showImageMenu(percent, floatMode)
        }
        // 选中一段文字后浮出的「AI」→ 带着选中的文字打开内嵌 DeepSeek
        editor.setOnAskAiListener { askAiWithSelection() }
        // 点正文时若抽标签面板开着，顺手收起（不拦截事件，编辑器行为不受影响）
        @Suppress("ClickableViewAccessibility")
        editor.setOnTouchListener { _, event ->
            if (event.action == MotionEvent.ACTION_DOWN) {
                if (drawerOpen) closeDrawer()
                tagPopup?.dismiss()
            }
            false
        }
        // 键盘拉起 / 收起（WebView 可视高度变化）时重新定位光标
        watchEditorViewport()
    }
    // ---------- 副文档面板（待办集）：右侧按钮拉----------
    //
    // v2.2：原来的「主页向右滑动」手势在 WebView 上根本不触发 —编辑器会吃掉所有触摸事件，
    // 父容器（root）的 onTouchListener ACTION_MOVE 都收不到，所以怎么划都没反应
    // 改成右侧贴边按钮打开：点了就一定有效，也不跟正文的手势打架
    private fun setupTodoPanel() {
        val w = (resources.displayMetrics.widthPixels * 0.86f).toInt()
        todoPanelWidth = w.toFloat()
        val lp = todoPanel.layoutParams as FrameLayout.LayoutParams
        lp.width = w
        todoPanel.layoutParams = lp
        todoPanel.translationX = todoPanelWidth   // 初始藏在屏幕右外
        findViewById<Button>(R.id.btn_todo_close).setOnClickListener { closeTodoPanel() }
        scrim = findViewById(R.id.todo_scrim)
        scrim.setOnClickListener { closeTodoPanel() }   // 点面板左边露出的一点主界面 收起
        // 面板内直接加待办：输回车/「添加」→ 正文末尾同步落一条新日志
        todoEdit = findViewById(R.id.et_todo)
        todoAddBtn = findViewById(R.id.btn_todo_add)
        todoAddBtn.setOnClickListener { addTodoFromPanel() }
        todoEdit.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE ||
                actionId == EditorInfo.IME_ACTION_UNSPECIFIED
            ) {
                addTodoFromPanel()
                true
            } else {
                false
            }
        }
        // 「待办集 / 加待办」按键由 applyDock 按用户布局接管（默认在右下），这里不再固定绑定
    }
    private fun toggleTodoPanel() {
        if (todoPanelOpen) closeTodoPanel() else openTodoPanel()
    }
    
/** 面板展开/收起动画（丝滑，统一ValueAnimator，不抖） */
    private fun animateTodoPanel(open: Boolean) {
        val from = todoPanel.translationX
        val to = if (open) 0f else todoPanelWidth
        dockButtons["todo"]?.isActivated = open
        if (from == to) {
            todoPanel.visibility = if (open) View.VISIBLE else View.GONE
            scrim.visibility = if (open) View.VISIBLE else View.GONE
            return
        }
        todoPanel.visibility = View.VISIBLE
        if (open) scrim.visibility = View.VISIBLE
        scrim.animate().alpha(if (open) 1f else 0f).setDuration(240).withEndAction {
            if (!open) scrim.visibility = View.GONE
        }.start()
        ValueAnimator.ofFloat(from, to).apply {
            duration = 240
            interpolator = if (open) DecelerateInterpolator(2f) else AccelerateInterpolator(2f)
            addUpdateListener { a ->
                val v = a.animatedValue as Float
                todoPanel.translationX = v
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    todoPanel.translationX = to
                    if (!open) todoPanel.visibility = View.GONE
                }
            })
            start()
        }
        todoPanelOpen = open
    }
    private fun openTodoPanel(focusInput: Boolean = false) {
        if (todoPanelOpen) {
            if (focusInput) focusTodoInput()
            return
        }
        if (drawerOpen) closeDrawer()
        renderTodoList()
        animateTodoPanel(true)
        // 面板是压在正文上的浮层：这期间键盘开合引起的高度变化不要当成「正文要跟随
        editor.evaluateJavascript("try{RE.suppressFollow=true;}catch(e){}", null)
        // 等面板滑到位再要键盘，否则键盘先弹、面板再滑，看着
        if (focusInput) todoPanel.postDelayed({ focusTodoInput() }, 280)
    }
    private fun closeTodoPanel() {
        if (!todoPanelOpen) return
        hideIme(todoEdit)
        animateTodoPanel(false)
        editor.evaluateJavascript("try{RE.suppressFollow=false;}catch(e){}", null)
    }
    
/** 把焦点和键盘交给面板里的输入框（右下「待办符号」键一步到位用*/
    private fun focusTodoInput() {
        if (!todoPanelOpen) return
        todoEdit.requestFocus()
        todoEdit.setSelection(todoEdit.text.length)
        try {
            val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
            imm.showSoftInput(todoEdit, 0)
        } catch (e: Exception) {
            // 拿不回键盘也不影响手点输入框
        }
    }
    
/**    
 * 在待办面板里直接加一条：    
 * 正文末尾同步落一条新日志（时间戳 + 待办标签 + 文字），保存并刷新列表    
 * 键盘不收，输入框清空 —可以连着写第二条，不用出去再点一次     */
    private fun addTodoFromPanel() {
        val tag = SettingsActivity.todoTag(prefs)
        if (tag.isBlank()) {
            toast("先去 ⚙ 设置 → 待办通知 里选一个待办标签")
            return
        }
        val text = todoEdit.text.toString().trim()
        if (text.isEmpty()) return
        val html = todoEntryHtml(tag, text)
        editor.evaluateJavascript(
            "RE.appendEntryQuiet(${JSONObject.quote(html)})"
        ) {
            todoEdit.setText("")
            saveNow()
            renderTodoList()
        }
    }
    
/** 待办条目 HTML：时间戳 + 固定的待办标+ 文字（都放在同一行，抽取时就是「标签后面的文字」） */
    private fun todoEntryHtml(tag: String, text: String): String {
        return "<div class=\"ql-entry\"><div class=\"ql-line\">" +
            "<span style=\"color:#9E9E9E\">${timestampText()}</span>" +
            " <span style=\"color:#1A1A1A\">${escapeHtml(tag)} ${escapeHtml(text)}</span></div></div>"
    }
    private fun escapeHtml(s: String): String =
        s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
    
/** 右下快捷键上显示的字：待办标签本身；太长（比如整句话）只取前两个字符，免得把按钮撑爆 */
    private fun todoButtonLabel(tag: String): String {
        if (tag.isBlank()) return ""
        if (tag.codePointCount(0, tag.length) <= 2) return tag
        return tag.substring(0, tag.offsetByCodePoints(0, 2))
    }
    
/** 渲染副文档：按设置里的待办标+ 排序方向，从正文里抽出待办条*/
    private fun renderTodoList() {
        todoList.removeAllViews()
        val tag = SettingsActivity.todoTag(prefs)
        val newestFirst = prefs.getBoolean(SettingsActivity.KEY_TODO_ORDER, true)
        findViewById<TextView>(R.id.todo_title).text = "待办"
        if (tag.isBlank()) {
            todoList.addView(emptyHint("还没有设置待办标签。\n去 ⚙ 设置 → 待办通知 → 点选一个标签"))
            return
        }
        // 正文必须异步取（同线程阻塞等 evaluateJavascript 回调 = 永远超时拿到空串
        withHtml { html ->
            val todos = TodoStore.collect(html, listOf(tag), newestFirst)
            findViewById<TextView>(R.id.todo_title).text = "待办 · ${todos.size} 条"
            if (todos.isEmpty()) {
                todoList.addView(emptyHint("还没有「tag」待办。\n在上面输入框写一条，回车就加进正文"))
                return@withHtml
            }
            val p = pal()
            for (t in todos) {
                val card = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    // 置顶（带 / / 🚨 / ⚠）的卡片：红描边，一眼就能挑出来
                    background = GradientDrawable().apply {
                        cornerRadius = UiTheme.corner(this@MainActivity, p, 12f)
                        setColor(UiTheme.withAlpha(p.surface, 255))
                        if (t.pinned) setStroke(dpx(2), PIN_COLOR)
                        else setStroke(1, p.border)
                    }
                    setPadding(dpx(14), dpx(12), dpx(14), dpx(12))
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = dpx(10) }
                    setOnClickListener {
                        closeTodoPanel()
                        if (t.stamp.isNotEmpty()) jumpToHit(LogParser.Hit(t.stamp, t.title))
                    }
                }
                card.addView(TextView(this).apply {
                    text = if (t.pinned) "${t.tag}" else t.tag
                    textSize = 12f
                    setTextColor(if (t.pinned) PIN_COLOR else p.accent)
                    setTypeface(typeface, Typeface.BOLD)
                })
                card.addView(TextView(this).apply {
                    text = t.title
                    textSize = 15f
                    setTextColor(p.text)
                    setPadding(0, dpx(4), 0, if (t.date.isEmpty()) 0 else dpx(4))
                })
                if (t.date.isNotEmpty()) {
                    card.addView(TextView(this).apply {
                        text = t.date
                        textSize = 11f
                        setTextColor(p.textSub)
                    })
                }
                todoList.addView(card)
            }
            // 新→旧时新加的那条在最上面：顺手回到顶部，加完立刻能看
            if (newestFirst) {
                findViewById<ScrollView>(R.id.todo_scroll).post {
                    findViewById<ScrollView>(R.id.todo_scroll).smoothScrollTo(0, 0)
                }
            }
        }
    }
    private fun emptyHint(msg: String): View = TextView(this).apply {
        text = msg
        textSize = 13f
        setTextColor(pal().textSub)
        gravity = Gravity.CENTER
        setPadding(dpx(24), dpx(48), dpx(24), dpx(48))
    }
    
/** 待办常驻通知：Android 13+ 需要用户授权，先申请再起服*/
    private fun ensureNotifPermissionAndStart() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                // onResume 也会走到这里：一次会话只弹一次授权，别每次切回来都弹
                if (notifPermissionAsked) return
                notifPermissionAsked = true
                requestPermissions(
                    arrayOf(Manifest.permission.POST_NOTIFICATIONS),
                    REQ_NOTIF_PERMISSION
                )
                return
            }
        }
        TodoNotificationService.start(this)
    }
    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_NOTIF_PERMISSION) {
            if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                TodoNotificationService.start(this)
                toast("已开启待办常驻通知")
            } else {
                toast("未授权通知权限，待办通知不会显示")
            }
        }
    }
    private fun setupToolbar() {
        val boldBtn = findViewById<Button>(R.id.btn_bold)
        val italicBtn = findViewById<Button>(R.id.btn_italic)
        val underlineBtn = findViewById<Button>(R.id.btn_underline)
        boldBtn.setOnClickListener { editor.setBold() }
        italicBtn.setOnClickListener { editor.setItalic() }
        underlineBtn.setOnClickListener { editor.setUnderline() }
        findViewById<Button>(R.id.btn_image).setOnClickListener {
            closeDrawer()
            startInsertImage()
        }
        findViewById<Button>(R.id.btn_search).setOnClickListener {
            closeDrawer()
            toggleSearchBar()
        }
        findViewById<Button>(R.id.btn_copy).setOnClickListener {
            closeDrawer()
            startCopyRange()
        }
        findViewById<Button>(R.id.btn_day).setOnClickListener {
            closeDrawer()
            openCalendarPage()
        }
        // v2.6 采样：日历页里带「采样成长」卡，所以「采样成长」和「日历」进的是同一页；
        // 「采样设置」直达设置页的采样计划段
        findViewById<Button>(R.id.btn_sample).setOnClickListener {
            closeDrawer()
            openCalendarPage()
        }
        findViewById<Button>(R.id.btn_sample_plan).setOnClickListener {
            closeDrawer()
            saveNow()
            startActivity(Intent(this, SettingsHomeActivity::class.java))
            overridePendingTransition(R.anim.slide_in_right, R.anim.slide_out_left)
        }
        findViewById<Button>(R.id.btn_ai).setOnClickListener {
            closeDrawer()
            saveNow()
          // 先去保存，免得助手读到旧内容
            openAssistant()
        }
        findViewById<Button>(R.id.btn_ai_web).setOnClickListener {
            closeDrawer()
            saveNow()
            openChatBlank()
        }
        findViewById<Button>(R.id.btn_backup).setOnClickListener {
            closeDrawer()
            saveNow()
            openBackup.launch(Intent(this, BackupActivity::class.java))
            overridePendingTransition(R.anim.slide_in_right, R.anim.slide_out_left)
        }
        findViewById<Button>(R.id.btn_export).setOnClickListener {
            closeDrawer()
            startExport()
        }
        findViewById<Button>(R.id.btn_settings).setOnClickListener {
            closeDrawer()
            startActivity(Intent(this, SettingsHomeActivity::class.java))
            overridePendingTransition(R.anim.slide_in_right, R.anim.slide_out_left)
        }
        // 光标所在位置的格式状按钮高亮（上游库re-state 回调）
        editor.setOnDecorationChangeListener { state, types ->
            boldBtn.isActivated = types.contains(RichEditor.Type.BOLD)
            italicBtn.isActivated = types.contains(RichEditor.Type.ITALIC)
            underlineBtn.isActivated = types.contains(RichEditor.Type.UNDERLINE)
            parseStateColor(state)?.let {
                lastForeColor = it
                dockButtons["color"]?.setTextColor(displayForeColor())
            }
        }
    }
    // ---------- 主页按键布局（v2.7：位置固定，放什么用户自己定） ----------
    /**
     * 7 个位置全部来自布局文件（v2.6 那套按钮原封不动），这里只做「槽位 → View」的登记。
     * 不动态增删 View 的原因：增删会让 WebView 重新布局，正文滚动位置会被顶回最上面。
     */
    private fun bindDockSlots() {
        slotButtons.clear()
        // bar0 是固定槽位（字号胶囊），不进 slotButtons —— 它由 fontSeg 单独管
        slotButtons["bar1"] = findViewById(R.id.btn_fore_color)
        slotButtons["bar2"] = findViewById(R.id.btn_bold_dock)
        slotButtons["bar3"] = findViewById(R.id.btn_new_entry)
        slotButtons["bar4"] = findViewById(R.id.btn_drawer_toggle)
        slotButtons["side0"] = findViewById(R.id.btn_add_todo)
        slotButtons["side1"] = findViewById(R.id.btn_tags)
        slotButtons["side2"] = findViewById(R.id.btn_todo)
        fontSeg = findViewById(R.id.font_segmented)
        fontSeg.setStepSilently(fontStep)
        fontSeg.onStepSelected = { step -> setFontStep(step) }
        // 固定槽位：长按只提示，不弹换功能菜单
        fontSeg.onLongPress = { toast("字号键固定在这儿；其它键可以长按换功能") }
    }

    /**
     * 把用户配置套到 7 个固定按钮上：换文字、换点击、换高亮，隐藏留空的那些。
     * 幂等 —— 每次主题刷新、从设置页回来调一遍就行，不重建 View。
     */
    private fun applyDock() {
        val p = pal()
        dockButtons.clear()
        // 字号胶囊：固定槽位，只跟主题走，永远可见
        fontSeg.applyPalette(p)
        fontSeg.setStepSilently(fontStep)
        for (slot in HomeDock.ALL_SLOTS) {
            val b = slotButtons[slot] ?: continue
            val action = HomeDock.slot(this, slot)
            if (action == HomeDock.NONE) {
                b.visibility = View.GONE
                continue
            }
            b.visibility = View.VISIBLE
            dockButtons[action] = b
            b.isAllCaps = false
            if (action == "new_entry") {
                b.background = UiTheme.primaryButtonBg(this, p)
                b.setTextColor(p.onAccent)
            } else {
                UiTheme.styleToolButton(this, b, p)
            }
            b.setOnClickListener { performAction(action) }
            // 长按 = 改这个位置放什么（不用进设置就能摆）
            b.setOnLongClickListener { showSlotPicker(slot); true }
        }
        // v2.8：底栏永远可见（字号胶囊固定在第一格，不能整条收掉）；
        // 右侧键列仍然「全留空就收起」
        bottomBar.visibility = View.VISIBLE
        sideActions.visibility =
            if (HomeDock.SIDE_SLOTS.all { HomeDock.slot(this, it) == HomeDock.NONE }) View.GONE else View.VISIBLE
        // 把「抽屉是否开着」「待办面板是否开着」的状态补回按钮上
        dockButtons["drawer"]?.isActivated = drawerOpen
        dockButtons["todo"]?.isActivated = todoPanelOpen
        refreshDockFaces()
    }

    /** 点胶囊某一段：换档位 → 写 prefs → 刷键面（v2.8 一处改，三处同步） */
    private fun setFontStep(step: Int) {
        fontStep = EditorFormat.normalizeStep(step)
        editor.setFontSize(EditorFormat.sizeOf(fontStep))
        EditorFormat.saveStep(this, fontStep)
        fontSeg.setStepSilently(fontStep)
        // 兜底：如果用户把「字号」也塞进了别的槽位（第二处入口），那枚按钮的文字跟着变
        dockButtons["font"]?.text = EditorFormat.labelOf(fontStep)
    }
    
/** 按钮上的字要跟着状态变（字号档位、当前字色、当前待办标签） */
    private fun refreshDockFaces() {
        // 字号胶囊永远显示当前档位（不依赖槽位配置）
        fontSeg.setStepSilently(fontStep)
        for ((action, b) in dockButtons) {
            when (action) {
                "new_entry" -> b.text = "✏ log新日志"
                "font" -> b.text = EditorFormat.labelOf(fontStep)
                "color" -> {
                    b.text = "字色"
                    b.setTextColor(displayForeColor())
                }
                "add_todo" -> b.text = todoButtonLabel(SettingsActivity.todoTag(prefs))
                else -> b.text = HomeDock.actionOf(action).face
            }
        }
    }
    private fun performAction(action: String) {
        if (action == "none") return
        if (action != "drawer" && drawerOpen) closeDrawer()
        when (action) {
            "new_entry" -> {
                // 按压回弹，让「记一条」更有手
                dockButtons["new_entry"]?.let { v ->
                    v.animate().scaleX(0.95f).scaleY(0.95f).setDuration(70).withEndAction {
                        v.animate().scaleX(1f).scaleY(1f).setDuration(130).start()
                    }.start()
                }
                newEntry()
            }
            "font" -> cycleFontSize()
            "color" -> showColorDialog()
            "drawer" -> toggleDrawer()
            "search" -> toggleSearchBar()
            "tags" -> showTagPopup(searchBar.visibility == View.VISIBLE)
            "todo" -> toggleTodoPanel()
            "add_todo" -> openTodoPanel(focusInput = true)
            "calendar", "sample" -> openCalendarPage()
            "ai" -> {
                saveNow()
          // 先去保存，免得助手读到旧内容
                openAssistant()
            }
            "backup" -> {
                saveNow()
                openBackup.launch(Intent(this, BackupActivity::class.java))
                overridePendingTransition(R.anim.slide_in_right, R.anim.slide_out_left)
            }
            "export" -> startExport()
            "settings" -> {
                saveNow()
                startActivity(Intent(this, SettingsHomeActivity::class.java))
                overridePendingTransition(R.anim.slide_in_right, R.anim.slide_out_left)
            }
            "bold" -> editor.setBold()
            "italic" -> editor.setItalic()
            "underline" -> editor.setUnderline()
            "image" -> startInsertImage()
            "copy" -> startCopyRange()
        }
    }
    
    /** 长按按钮 → 直接改它所在的那个位置 */
    private fun showSlotPicker(slot: String) {
        val current = HomeDock.slot(this, slot)
        val titles = HomeDock.ACTIONS.map { it.title }.toTypedArray()
        val checked = HomeDock.ACTIONS.indexOfFirst { it.id == current }.coerceAtLeast(0)
        AlertDialog.Builder(this)
            .setTitle("${HomeDock.slotName(slot)} · 现在放的是「${HomeDock.titleOf(current)}」")
            .setSingleChoiceItems(titles, checked) { dialog, which ->
                HomeDock.assign(this, slot, HomeDock.ACTIONS[which].id)
                dialog.dismiss()
                applyAppearance()
                toast("换好了：${HomeDock.slotName(slot)} = ${HomeDock.titleOf(HomeDock.slot(this, slot))}")
            }
            .setNegativeButton("取消", null)
            .setNeutralButton("全部恢复默认") { _, _ ->
                HomeDock.reset(this)
                applyAppearance()
                toast("已恢复出厂布局")
            }
            .show()
    }
    
/** 第一次用的人不知道能长按，只提示一次，别反复烦 */
    private fun maybeHintDock() {
        if (prefs.getBoolean(KEY_DOCK_HINT_SEEN, false)) return
        prefs.edit().putBoolean(KEY_DOCK_HINT_SEEN, true).apply()
        handler.postDelayed({
            toast("长按底部或右侧的任意按钮，可以把这个位置换成别的功能")
        }, 1500)
    }
    // ---------- 主题外观（主题色/方圆，全局应用） ----------
    private fun pal() = UiTheme.palette(this)

    /** 常驻栏「字色」按钮上显示的颜色 = 当前字体颜色 */
    private fun displayForeColor(): Int = Color.parseColor(lastForeColor)
    private fun applyAppearance() {
        val p = pal()
        findViewById<View>(R.id.root).setBackgroundColor(p.bg)
        bottomBar.setBackgroundColor(p.surface)
        searchBar.setBackgroundColor(p.surface)
        drawerPanel.background = UiTheme.panelBg(this, p, 18f)
        findViewById<View>(R.id.bottom_divider).setBackgroundColor(p.border)
        // v2.8：翻页圆点跟主题色；三条底栏也统一白底
        pageDots.applyAccent(p.accent)
        toolBar.setBackgroundColor(p.surface)
        editor.setBackgroundColor(p.editorBg)
        // 待办面板与它的标题也跟着主题
        todoPanel.setBackgroundColor(p.surface)
        findViewById<android.widget.TextView>(R.id.todo_title).setTextColor(p.text)
        findViewById<android.widget.TextView>(R.id.todo_hint).setTextColor(p.textSub)
        // 抽屉 / 检索栏里的固定按钮：主题化背景（圆边框）与文字
        val toolIds = intArrayOf(
            R.id.btn_bold, R.id.btn_italic, R.id.btn_underline, R.id.btn_image,
            R.id.btn_search, R.id.btn_day, R.id.btn_copy, R.id.btn_ai, R.id.btn_ai_web,
            R.id.btn_backup, R.id.btn_export, R.id.btn_settings, R.id.btn_sample,
            R.id.btn_sample_plan, R.id.btn_todo_add,
            R.id.btn_search_prev, R.id.btn_search_next, R.id.btn_search_close, R.id.btn_search_list
        )
        for (id in toolIds) UiTheme.styleToolButton(this, findViewById(id), p)
        // 主页按键（底部 + 右侧）：位置可能刚在设置里改过，主题色也可能刚换
        applyDock()
        // 待办面板里的输入框：给个浅底 + 细边框，一眼看出这里能打字
        todoEdit.setTextColor(p.text)
        todoEdit.setHintTextColor(p.textSub)
        todoEdit.background = GradientDrawable().apply {
            cornerRadius = UiTheme.corner(this@MainActivity, p, 10f)
            setColor(p.bg)
            setStroke(dpx(1), p.border)
        }
        saveState.setTextColor(p.textSub)
        etSearch.setTextColor(p.text)
        etSearch.setHintTextColor(p.textSub)
        tvMatchCount.setTextColor(p.textSub)
        // 抽屉里的分类小标
        for (i in 0 until drawerPanel.childCount) {
            val child = drawerPanel.getChildAt(i)
            if (child is TextView && child !is Button) child.setTextColor(p.textSub)
        }
        // 状态栏跟页面底色一体（界面固定浅色，图标始终用深色
        window.statusBarColor = p.bg
        WindowInsetsControllerCompat(window, window.decorView)
            .isAppearanceLightStatusBars = true
        // 抽屉与保存浮标都要贴住常驻栏的上沿（常驻栏高度要等布局完才准）
        alignDrawerAboveBottomBar()
        applyEditorSettings()
    }
    // ---------- 编辑器侧设置（分割线 + 深色模式，只改显示不改日志数据） ----------
    private fun dividerEnabled(): Boolean =
        prefs.getBoolean(SettingsActivity.KEY_DIVIDER_ENABLED, true)
    private fun dividerColor(): String =
        prefs.getString(SettingsActivity.KEY_DIVIDER_COLOR, SettingsActivity.DEFAULT_DIVIDER_COLOR)
            ?: SettingsActivity.DEFAULT_DIVIDER_COLOR
    
/**    
 * 把「分割线 / 基础字色 / 底部留白」下发给编辑器    
 *    
 * 页面还没就绪时不做「直接放弃」，而是200ms 重试（约 6 秒内）—    
 * 否则一旦监听时序有变化，这些设置可能一次都没下发到编辑器里    
 * 每条设置各自try：一条出错不连累后面的     */
    private fun applyEditorSettings(attempt: Int = 0) {
        if (!pageReady) {
            if (attempt < 30) handler.postDelayed({ applyEditorSettings(attempt + 1) }, 200)
            return
        }
        val js = "try{RE.setDividerEnabled(${dividerEnabled()});}catch(e){}" +
            "try{RE.setDividerColor('${dividerColor()}');}catch(e){}" +
            "try{RE.setBaseTextColor('#1A1A1A');}catch(e){}" +
            "try{RE.setAccent('${accentHex()}');}catch(e){}" +
            "try{RE.setBottomInset(${editorBottomInset()}, ${drawerOpen});}catch(e){}"
        editor.evaluateJavascript(js, null)
    }
    
/** 主题色转 #RRGGBB：正文里「AI」小按钮的底色跟着它走 */
    private fun accentHex(): String = String.format("#%06X", 0xFFFFFF and pal().accent)
    
/** 编辑器底部需要让出多少像素：抽屉开着 = 抽屉高度，否= 常驻栏高*/
    private fun editorBottomInset(): Int {
        val h = if (drawerOpen && drawerPanel.height > 0) drawerPanel.height else bottomBar.height
        return (if (h > 0) h else dpx(56)) + dpx(8)
    }
    
/**    
 * 保证「正在写的那一行」在可视区里看得到    
 *    
 * alignTop = true 把光标行顶到可视区上沿附近（工具面板 / 键盘占了屏幕下半部时用，    
 *                    这样正在写的那一行一定看得见，下方还能看到续写空间）    
 * alignTop = false 最小滚动（只在光标被挡住时才挪），日常输入跟随用，不打扰    
 *    
 * 三种场景都靠它兜底：只拉键盘、键+ 面板、只拉面板     */
    private fun keepCaretVisible(alignTop: Boolean = false) {
        if (!pageReady) return
        val inset = editorBottomInset()
        editor.evaluateJavascript(
            "try{RE.setBottomInset($inset, $alignTop);" +
                "RE.scrollCaretIntoView($inset, $alignTop);}catch(e){}",
            null
        )
    }
    
/**    
 * 键盘弹起 / 收起时重新定位光标    
 *    
 * v2.3 第三轮：具体判断全部交给 JS `RE.viewportCheck()` —    
 * 它用「变矮前后的视口高度差」量键盘高度，光标没被盖住就一动不动，    
 * 被盖住才平滑上移一个键盘高度（不再「顶到上+ 一步跳到」）    
 *    
 * 这里只负责在布局稳定后兜底触发一次（JS 侧自己会去重，重复调用无副作用）    
 * 因为 WebView resize 事件和布局回调不保证谁先到     */
    private fun watchEditorViewport() {
        editor.addOnLayoutChangeListener { _, _, top, _, bottom, _, oldTop, _, oldBottom ->
            val h = bottom - top
            if (!pageReady || oldBottom - oldTop == h) return@addOnLayoutChangeListener
            if (viewportCheckPending) return@addOnLayoutChangeListener
            viewportCheckPending = true
            handler.postDelayed({
                viewportCheckPending = false
                editor.evaluateJavascript("try{RE.viewportCheck();}catch(e){}", null)
            }, 140)
        }
    }
    private var viewportCheckPending = false
    override fun onResume() {
        super.onResume()
        // v2.7：设置页可能改过按键布局或文件保存位置
        val dockSig = dockSignature()
        val mode = Storage.mode(this)
        val dockChanged = lastDockSignature != null && lastDockSignature != dockSig
        val storageChanged = lastStorageMode != null && lastStorageMode != mode
        lastDockSignature = dockSig
        lastStorageMode = mode
        if (storageChanged) {
            // 位置一变，正文/图片/标签的路径全换；重建 Activity 是最干净的重载方式
            Storage.invalidate()
            toast("文件位置已切换到 ${Storage.modeLabel(mode)}")
            recreate()
            return
        }
        if (dockChanged) toast("主页按键布局已更新")
        // 从设置界面回来：主题/分割线可能有更新（内部会按新布局重建按钮）
        applyAppearance()
        // 待办开关状态要跟设置实时对齐（原来只认 onCreate 那一刻：
        // 在设置里刚打开开关，回到主界面通知栏没东西，非得杀掉重开才生效）
        val todoEnabled = prefs.getBoolean(SettingsActivity.KEY_TODO_ENABLED, false)
        when {
            todoEnabled && !TodoNotificationService.running -> ensureNotifPermissionAndStart()
            !todoEnabled && TodoNotificationService.running -> TodoNotificationService.stop(this)
            todoEnabled -> TodoNotificationService.refresh(this)
        }
        // 采样：进度可能在别的界面改过（设置里改了次数/时段），回来重新算一
        SampleReminder.refresh(this)
        handler.postDelayed({ celebrateSampleIfNeeded() }, 900)
    }
    // ---------- 采样（v2.6）：通知点进来直接开+ 5 天的庆祝 ----------
    /** 通知里点「记一笔」：App 还活着时走这里（onCreate 处理冷启动） */
    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent?.getBooleanExtra(SampleReminder.EXTRA_RECORD, false) == true) {
            intent.removeExtra(SampleReminder.EXTRA_RECORD)
            if (drawerOpen) closeDrawer()
            if (searchBar.visibility == View.VISIBLE) closeSearch()
            if (pageReady) newEntry() else pendingSampleEntry = true
        }
        // v2.8：桌面小部件点了某一条 → 滚到对应日志
        intent?.getStringExtra(TodoWidgetProvider.EXTRA_WIDGET_STAMP)?.let { stamp ->
            pendingWidgetStamp = null
            jumpToStamp(stamp)
        }
    }
    private val sampleRefreshTask = Runnable { SampleReminder.refresh(this) }
    
/** 保存后顺手刷采样进度（合并成停手 1.2 秒后一次，别跟着每次自动保存跑全文解析） */
    private fun refreshSampleSoon() {
        handler.removeCallbacks(sampleRefreshTask)
        handler.postDelayed(sampleRefreshTask, 1200)
    }
    
/**    
 * 每攒5 个达标日 下次打开 App 顶部滑下一条庆祝    
 *    
 * 「达标日」不必连续：采样本来就是「想起来补上也行」，要求连续反而逼人演戏    
 * 已庆祝到第几组记prefs 里，跨设重装会重置（本地应用，够用）     */
    private fun celebrateSampleIfNeeded() {
        if (!SamplePlan.isEnabled(prefs)) return
        val target = SamplePlan.target(prefs)
        val since = SamplePlan.startDay(prefs)
        val seen = prefs.getInt(SamplePlan.KEY_SEEN_BATCHES, 0)
        Thread {
            val html = try {
                if (logFile.exists()) logFile.readText() else ""
            } catch (e: Exception) {
                ""
            }
            val done = SampleStats.doneDays(html, target, since)
            val batches = SampleStats.batches(done.size)
            when {
                batches > seen -> {
                    prefs.edit().putInt(SamplePlan.KEY_SEEN_BATCHES, batches).apply()
                    runOnUiThread { showSampleBanner(batches * SamplePlan.BATCH) }
                }
                // 改大了次数导致组数回退：把已庆祝数拉回去，免得下次白弹一
                batches < seen -> prefs.edit().putInt(SamplePlan.KEY_SEEN_BATCHES, batches).apply()
            }
        }.start()
    }
    
/** 顶部滑下的庆祝条.6 秒后自己收起，不打扰继续*/
    private fun showSampleBanner(days: Int) {
        val p = pal()
        val root = findViewById<View>(R.id.root) as? FrameLayout ?: return
        val tv = TextView(this).apply {
            text = "🎉 采样完成 ${days / SamplePlan.BATCH} 组 · 累计 $days 天"
            setTextColor(Color.WHITE)
            textSize = 14f
            gravity = Gravity.CENTER
            setPadding(dpx(16), dpx(12), dpx(16), dpx(12))
            background = GradientDrawable().apply {
                cornerRadius = UiTheme.corner(this@MainActivity, p, 14f)
                setColor(p.accent)
            }
            elevation = dpx(6).toFloat()
            alpha = 0f
            translationY = -dpx(64).toFloat()
        }
        root.addView(tv, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            gravity = Gravity.TOP
            topMargin = dpx(36)
            leftMargin = dpx(16)
            rightMargin = dpx(16)
        })
        tv.animate().translationY(0f).alpha(1f).setDuration(240)
            .setInterpolator(DecelerateInterpolator()).start()
        handler.postDelayed({
            tv.animate().translationY(-dpx(64).toFloat()).alpha(0f).setDuration(200)
                .withEndAction { (tv.parent as? ViewGroup)?.removeView(tv) }.start()
        }, 2600)
    }
    // ---------- 底部抽屉（悬浮式分类工具面板----------
    /** 抽屉是悬浮层，不占编辑器的高—开关时编辑器尺寸不变，所以不会有「蹦两下*/
    private fun alignDrawerAboveBottomBar() {
        bottomBar.post {
            val lp = drawerPanel.layoutParams as FrameLayout.LayoutParams
            val target = bottomBar.height
            if (lp.bottomMargin != target) {
                lp.bottomMargin = target
                drawerPanel.layoutParams = lp
            }
            val sp = saveState.layoutParams as FrameLayout.LayoutParams
            val sTarget = bottomBar.height + dpx(6)
            if (sp.bottomMargin != sTarget) {
                sp.bottomMargin = sTarget
                saveState.layoutParams = sp
            }
            // 右下常驻按键组（标签 / 待办）也贴住常驻栏上
            val ap = sideActions.layoutParams as FrameLayout.LayoutParams
            val aTarget = bottomBar.height + dpx(10)
            if (ap.bottomMargin != aTarget) {
                ap.bottomMargin = aTarget
                sideActions.layoutParams = ap
            }
        }
    }
    private fun toggleDrawer() {
        if (drawerAnimating) return
        if (drawerOpen) closeDrawer() else openDrawer()
    }
    private fun openDrawer() {
        if (drawerOpen || drawerAnimating) return
        drawerOpen = true
        drawerAnimating = true
        dockButtons["drawer"]?.isActivated = true
        alignDrawerAboveBottomBar()
        drawerPanel.clearAnimation()
        drawerPanel.visibility = View.VISIBLE
        // 侧键组让位：三个键叠起来会跟抽屉里的「日期复/ 设置」抢位置
        sideActions.animate().alpha(0f).setDuration(140).withEndAction {
            if (drawerOpen) sideActions.visibility = View.INVISIBLE
        }.start()
        drawerPanel.post {
            drawerPanel.translationY = drawerPanel.height.toFloat()
            drawerPanel.alpha = 0f
            drawerPanel.animate()
                .translationY(0f).alpha(1f)
                .setDuration(220)
                .setInterpolator(DecelerateInterpolator())
                .withEndAction {
                    drawerAnimating = false
                    // 面板盖住屏幕下半部：把正在写的那一行顶到可视区上沿附近
                    // 这样在面板里点「标/ 图片」时能立刻看到字有没有插进去
                    applyEditorSettings()
                    keepCaretVisible(alignTop = true)
                }
                .start()
        }
    }
    private fun closeDrawer() {
        if (!drawerOpen || drawerAnimating) return
        drawerOpen = false
        drawerAnimating = true
        dockButtons["drawer"]?.isActivated = false
        drawerPanel.clearAnimation()
        // 侧键组回
        sideActions.visibility = View.VISIBLE
        sideActions.animate().alpha(1f).setDuration(140).start()
        drawerPanel.animate()
            .translationY(drawerPanel.height.toFloat()).alpha(0f)
            .setDuration(170)
            .setInterpolator(AccelerateInterpolator())
            .withEndAction {
                drawerPanel.visibility = View.GONE
                drawerPanel.translationY = 0f
                drawerPanel.alpha = 1f
                drawerAnimating = false
                // 面板收起 底部让位恢复成常驻栏高度，留白收回、光标回到自然位
                applyEditorSettings()
                keepCaretVisible(alignTop = false)
            }
            .start()
    }
    
/**    
 * 把磁盘正文灌进编辑器    
 *    
 * RichEditor.setHtmlChunked（分+ JS 侧一次性写入并顺手升级结构）而不editor.setHtml    
 *  · 旧的 setHtml 会把整篇正文 URL 编码后拼成一个超长脚本，长文档有失败风险 —一旦失    
 *    编辑器就是空的，用户接着输入一点东西就把空壳写回磁盘，这正是「打开只剩一/ 整篇空白」；    
 *  · 分块下发exec() 排队，页面没就绪时会自动等，注完立刻升级结构，不存在时序竞争     */
    private fun loadContentIntoEditor() {
        // 磁盘正文要被整篇替换（首次进/ 从备份恢复）：条目数缓存作废，下次保存重新数
        diskEntryCount = -1
        val saved = if (logFile.exists()) logFile.readText() else ""
        // v2.9.2 曾把图片内嵌进主日志；这里优先恢复成轻量 file://，避免 base64 拖慢打字
        // 只有在图片文件缺失时才保留内嵌副本，保证旧日志仍能显示
        val html = if (saved.isBlank()) entryHtml() else editorHtml(saved)
        editor.setHtmlChunked(html) {
            editor.post {
                applyAppearance()
                editor.postDelayed({ scrollEditorToEnd() }, 120)
                if (pendingSampleEntry) {
                    pendingSampleEntry = false
                    newEntry()
                }
            }
        }
    }
    
/** 从备份恢复后重新载入正文 */
    private fun reloadContent() {
        loadContentIntoEditor()
    }
    // ---------- 时间戳条----------
    private fun timestampText(): String =
        SimpleDateFormat("[EEE yyyy-MM-dd HH:mm:ss]", Locale.US).format(Date())
    
/**    
 * 条目 HTML：每条日志一div.ql-entry（浮动图片关在容器内、不串日期）    
 * 容器内首行是 div.ql-line —回车时会在这层新建同div    
 * 光标留在容器里，可以顺着图片往下写     */
    private fun entryHtml(): String {
        return "<div class=\"ql-entry\"><div class=\"ql-line\">" +
            "<span style=\"color:#9E9E9E\">${timestampText()}</span>" +
            " <span style=\"color:#1A1A1A\">&#8203;</span></div></div>"
    }
    private fun newEntry() {
        // 新条目永远追加到文档末尾（RE.appendEntry 内部把光标落到新条目里）
        editor.evaluateJavascript("RE.appendEntry(${JSONObject.quote(entryHtml())})", null)
        editor.postDelayed({ scrollEditorToEnd() }, 120)
        scheduleSave()
    }
    // ---------- 自动保存 ----------
    private fun scheduleSave() {
        handler.removeCallbacks(saveTask)
        handler.postDelayed(saveTask, 800)
    }
    
/**    
 * 保存相关的内部状态（v2.3 优化：别再让每次保存都做全量重复工作    
 *    
 *  · diskEntryCount —磁盘正文的条目数缓存。原来每次保存都要把「编辑区 HTML」和    
 *    「磁HTML」各jsoup 整篇解析一遍来比条目数；正文一长，这就是两次几十毫秒的    
 *    DOM 解析，每 800ms 一趟。现在只class 里带 ql-entry 的标签（正则扫一遍，O(n) 无对象分配）    
 *    磁盘侧的数落盘后直接记住，不再读盘重解析    
 *  · lastBakCopyAt —log.html.bak 的复制节流。原来每次保存都整份复制一遍（等于写两倍数据）    
 *    备份是「原子替换」之外的第二道保险，一分钟一份足够，不必跟每一次输入    
 *  · lastSaveWarnAt —保存被拦/失败时提示的节流，免得连点几次弹出好几条 Toast     */
    private var diskEntryCount = -1
    private var lastBakCopyAt = 0L
    private var lastSaveWarnAt = 0L
    private var saveSeq = 0
    
/** 串行后台线程：只做「删孤儿图片」这类不影响正确性的杂活 */
    private val diskIo = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
        Thread(r, "quicklog-io").apply { isDaemon = true }
    }
    
/**    
 * 保存正文log.html    
 *    
 * 关键：内容来源必须是 WebView DOM 实时值，不能editor.html（那JS re-callback://    
 * 异步回传mContents，会滞后/丢包）。v2.0 的图片丢失就出在这里：拿滞后值写盘，    
 * 再拿滞后值去 cleanOrphanImages 删图片文件，正文里图片还在、文件却没了，图变成一个符    
 *    
 * 这里改成 evaluateJavascript 直读 RE.editor.innerHTML（DOM 直读），拿到 JSON 字符    
 * 解引号后写盘；同时把图片引用清单也一起读出来交给清理器，避免再靠"文件名是否在 HTML 猜     */
    private fun saveNow() {
        handler.removeCallbacks(saveTask)
        if (!pageReady) return
        val seq = ++saveSeq
        // 保存慢（长文档）时才显字，正常情况别让「保存中」一闪一
        val slowHint = Runnable {
            if (seq == saveSeq) {
                saveState.setTextColor(pal().textSub)
                saveState.text = getString(R.string.saving)
            }
        }
        handler.postDelayed(slowHint, 250)
        editor.getHtmlAsync { json ->
            handler.removeCallbacks(slowHint)
            writeLogAndClean(decodeJsString(json))
        }
    }
    
/** evaluateJavascript 返回的是 JSON 编码的字符串..."），这里解成普通字符串 */
    private fun decodeJsString(json: String?): String {
        if (json.isNullOrBlank() || json == "null") return ""
        return try {
            // evaluateJavascript 的返回值就是一JSON 文本，直接交JSONTokener 解析
            // 解出来如果是字符串就用它，否则退回空（避免误把非字符串当成正文写盘）
            val v = JSONTokener(json).nextValue()
            if (v is String) v else ""
        } catch (e: Exception) {
            ""
        }
    }
    
/**    
 * 异步取正DOM 实时值（区别editor.html = JS 异步回传mContents，会滞后/丢包）    
 *    
 * **为什么必须异*：evaluateJavascript 的结果回调也是投递到主线程的。如果在主线程里    
 * 「阻塞等结果」，就成了主线程等主线程 —只能一直等到超时，然后拿到空字符串    
 * v2.1 `currentHtml()` 正是这么写的（CountDownLatch + 300ms），后果是：    
 * 待办面板「什么都识别不到」、检索结果列表「经常漏」、日期复制和导出也全是空的    
 * 现在统一改成回调式，谁用谁在回调里拿结果     */
    private fun withHtml(onReady: (String) -> Unit) {
        if (!pageReady) {
            onReady("")
            return
        }
        editor.getHtmlAsync { json -> onReady(decodeJsString(json)) }
    }
    
/** 数条目：只认 class 里带 ql-entry 的标签（正则扫一遍，不做 DOM 解析、不建对象） */
    private val entryClassRegex = Regex("class\\s*=\\s*[\"'][^\"']*\\bql-entry\\b")
    private fun countEntries(html: String): Int =
        if (html.isEmpty()) 0 else entryClassRegex.findAll(html).count()
    
/**    
 * 真正的写+ 清孤儿图片（回调线程是主线程，写盘本身只花几毫秒）    
 *    
 * v2.2 针对「打开只剩一/ 整篇空白」的两处关键加固    
 *  1. 防「内容缩水」覆—新内容比磁盘上已有的条目少一大截时，判定为编辑区没灌    
 *     （WebView 状态异/ 加载失败），拒绝覆盖磁盘，并把可疑内容单独留证，事后还能捞回来；    
 *  2. 原子替换 —先写 tmp，再ATOMIC_MOVE 一步换log.html。旧copyTo 是「先截断主文    
 *     再写」，一旦此刻进程被杀，主文档就被削掉一半    
 *    
 * v2.3 减负（功能不变）：条目数改用轻量计数 + 磁盘侧走缓存bak 复制节流、删孤儿图挪后台 —    
 * 原来每存一次要两次整篇 jsoup 解析 + 一次整份复+ 一次目录扫描，全都压在主线程上     */
    private fun writeLogAndClean(html: String) {
        try {
            // 磁盘条目数只算一次：落盘后再更新缓存（正文没变过就不必读盘重解析
            if (diskEntryCount < 0) {
                diskEntryCount = if (logFile.exists()) countEntries(logFile.readText()) else 0
            }
            val newEntries = countEntries(html)
            // 「看起来像真正文」：有标签、有旧结构残留（ql-*）或至少有一行标准时间戳都算
            // 免得旧文档结构没升级时被误判成空壳、一次都不肯保存
            val looksReal = html.isNotBlank() && html.contains("<") &&
                (newEntries > 0 || html.contains("ql-") || LogParser.STAMP_REGEX.containsMatchIn(html))
            // (1) 空壳内容：磁盘里还有东西就绝不覆
            if (!looksReal) {
                if (diskEntryCount > 0) quarantine(html, "empty")
                return
            }
            // (2) 内容突然大幅缩水：留+ 拒绝覆盖（宁可这次不存，也不能把正文档换成残本）
            if (diskEntryCount >= 3 && newEntries < (diskEntryCount + 1) / 2) {
                quarantine(html, "shrink")
                warnSave(getString(R.string.save_blocked))
                return
            }
            val tmp = Storage.tmp(this, "log.html.tmp")
            // 主日志保持轻量 file:// 引用；图片内嵌只在导出时进行
            tmp.writeText(html)
            // .bak 是原子替换之外的第二道保险：一分钟留一份就够，不必跟着每次输入整份复制
            val now = System.currentTimeMillis()
            if (now - lastBakCopyAt > 60_000L && logFile.exists() && logFile.length() > 0L) {
                logFile.copyTo(Storage.tmp(this, "log.html.bak"), overwrite = true)
                lastBakCopyAt = now
            }
            try {
                java.nio.file.Files.move(
                    tmp.toPath(), logFile.toPath(),
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                    java.nio.file.StandardCopyOption.ATOMIC_MOVE
                )
            } catch (e: Exception) {
                // 个别文件系统不支持原子移动：退回普通覆盖（至少先删再拷，别把主文件写成半截
                tmp.copyTo(logFile, overwrite = true)
                tmp.delete()
            }
            diskEntryCount = newEntries
            cleanOrphanImagesAsync(html)
            val time = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())
            saveState.setTextColor(pal().textSub)
            saveState.text = getString(R.string.saved_at, time)
            // 正文变了 常驻通知里的待办集跟着刷新（含置顶排序），别让通知栏停在旧内容
            refreshTodoNotificationSoon()
            // 采样进度也一起跟上（刚写的那一笔要算进 x/y
            refreshSampleSoon()
        } catch (e: Exception) {
            warnSave(getString(R.string.save_failed))
        }
    }
    
/**    
 * 保存状态提示（v2.3）：    
 *  - 正常 灰字「已保存 HH:mm」；    
 *  - 被拦/ 写盘失败 红字 + 一Toast。原来只有左下角 11sp 灰字    
 *    正文一长就容易漏看，以为存上了，其实这次没写     */
    private fun warnSave(message: String) {
        saveState.setTextColor(Color.parseColor("#D93025"))
        saveState.text = message
        val now = System.currentTimeMillis()
        if (now - lastSaveWarnAt > 20_000L) {
            lastSaveWarnAt = now
            toast(message)
        }
    }
    
/** 清孤儿图片丢到后台：纯文件操作，慢一点无所谓，别占主线*/
    private fun cleanOrphanImagesAsync(html: String) {
        val snapshot = html
        try {
            diskIo.execute { try { cleanOrphanImages(snapshot) } catch (_: Exception) {} }
        } catch (_: Exception) {
            // 线程池已关（理论上不会）就跳过，清理不是必须
        }
    }
    private var todoNotifPending = false
    
/**    
 * 存盘后让常驻通知的待办集跟上（这样新写的 待办能尽快置顶）    
 *    
 * 用「尾沿防抖」而不是每次都重建：自动保存很频繁（输入停 800ms 就存一次）    
 * 每存一次都跑一遍全文解+ 重建通知太浪费；这里合并成「停2.5 秒后刷一次」    
 * 真正的兜底在 onPause：切走时无条件刷一次，保证离开 App 时通知栏一定是最新的     */
    private fun refreshTodoNotificationSoon() {
        if (!TodoNotificationService.running) return
        todoNotifPending = true
        handler.removeCallbacks(todoNotifTask)
        handler.postDelayed(todoNotifTask, 2500)
    }
    private val todoNotifTask = Runnable {
        if (!todoNotifPending) return@Runnable
        todoNotifPending = false
        if (TodoNotificationService.running) TodoNotificationService.refresh(this)
    }
    
/** 把「看起来不对劲、不敢写回正文」的内容单独留一份，事后还能人工捞回*/
    private fun quarantine(html: String, reason: String) {
        try {
            val dir = Storage.rejectedDir(this)
            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            File(dir, "log_${reason}_$stamp.html").writeText(html)
            // 只留最10 
            dir.listFiles()?.sortedByDescending { it.lastModified() }?.drop(10)?.forEach { it.delete() }
        } catch (e: Exception) {
            // 留证失败不影响主流程
        }
    }
    override fun onPause() {
        super.onPause()
        saveNow()
        // 切走时无条件刷一次常驻通知：保证离开 App 那一刻，通知栏的待办集（含置顶）是准
        handler.removeCallbacks(todoNotifTask)
        if (TodoNotificationService.running) TodoNotificationService.refresh(this)
        // v2.8：桌面小部件跟着刷一次（小部件不会自己知道正文变了）
        TodoWidgetProvider.notifyAll(this)
        // 采样进度同上：saveNow 是异步写盘，延后 1.2 秒再算，读到的才是刚存下的正
        refreshSampleSoon()
    }

    /** 桌面小部件点了某一条：滚到对应日志（按时间戳定位，和「日历跳转」同一套） */
    private fun jumpToStamp(stamp: String) {
        if (stamp.isBlank()) return
        if (!pageReady) {
            pendingWidgetStamp = stamp
            return
        }
        pagerHost.setCurrentPage(PAGE_LOG, true)
        val safe = stamp.replace("\\", "\\\\").replace("'", "\\'")
        val js = """
            (function(){
              var ds = RE.editor.children;
              for (var i = 0; i < ds.length; i++) {
                if ((ds[i].textContent || '').indexOf('$safe') >= 0) {
                  ds[i].scrollIntoView({block: 'start', behavior: 'smooth'});
                  return 'true';
                }
              }
              return 'false';
            })()
        """.trimIndent()
        editor.evaluateJavascript(js) { v ->
            if (v?.contains("true") != true) toast("没找到这条记录，可能已被删除")
        }
    }
    override fun onBackPressed() {
        // 返回键分层收起（v2.3）：先关「临时的东西」，最后才退到后台
        // 原来只判断抽屉和待办面板 —检索栏开着时按返回会直接退到后台，检索框还留在那儿，
        // 下次回来它还在，很别扭
        when {
            tagPopup?.isShowing == true -> tagPopup?.dismiss()
            searchBar.visibility == View.VISIBLE -> closeSearch()
            drawerOpen -> closeDrawer()
            todoPanelOpen -> closeTodoPanel()
            // v2.8：在 AI / 成长页按返回，先回日志页（不然「返回」等于直接退出）
            currentPage != PAGE_LOG -> pagerHost.setCurrentPage(PAGE_LOG, true)
            else -> moveTaskToBack(true)
        }
    }
    // ---------- 工具----------
    /** 循环档位（「字号」被塞进别的槽位时用；底栏胶囊是直接选档） */
    private fun cycleFontSize() {
        setFontStep((fontStep + 1) % EditorFormat.SIZES.size)
    }
    private fun showColorDialog() {
        // 显示「当前生效的待输入颜色」：点过的颜色立刻生效，光标移开后由 re-state 回传同步
        showColorSwatches(lastForeColor)
    }
    
/** re-state 回传里取 "COLOR:#RRGGBB"（库侧已把整串转成大写） */
    private fun parseStateColor(state: String): String? {
        val m = Regex("COLOR:(#[0-9A-Fa-f]{6})").find(state) ?: return null
        return m.groupValues[1].uppercase(Locale.US)
    }
    private fun showColorSwatches(current: String) {
        val p = pal()
        val density = resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(16))
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle("文字颜色")
            .setView(container)
            .create()
        fun addSwatchRow(colors: List<String>) {
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            for (c in colors) {
                val v = View(this)
                v.background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(Color.parseColor(c))
                    setStroke(dp(1), p.border)
                    if (c.equals(current, ignoreCase = true)) {
                        setStroke(dp(3), p.accent)
                    }
                }
                v.layoutParams = LinearLayout.LayoutParams(dp(38), dp(38)).apply {
                    setMargins(dp(6), dp(4), dp(6), dp(4))
                }
                v.setOnClickListener {
                    lastForeColor = c
                    // v2.8：颜色也持久化，重启后还是这个色
                    EditorFormat.saveColor(this, c)
                    dockButtons["color"]?.setTextColor(displayForeColor())
                    editor.setTextColor(Color.parseColor(c))
                    dialog.dismiss()
                }
                row.addView(v)
            }
            container.addView(row)
        }
        foreColors.take(4).let { addSwatchRow(it) }
        foreColors.drop(4).let { addSwatchRow(it) }
        dialog.show()
    }
    // ---------- 日期跳转（日历界定位当天第一条） ----------
    private fun openCalendarPage() {
        // 日历直接log.html，先把防抖里的最新内容落
        saveNow()
        openCalendar.launch(Intent(this, CalendarActivity::class.java))
        overridePendingTransition(R.anim.slide_in_right, R.anim.slide_out_left)
    }
    
/** 滚动到当天第一条记录，并用临时选区高亮（不修改文本，点击正文即消失*/
    private fun jumpToDate(date: String) {
        val js = """
            (function(){
              var ds = RE.editor.children;
              for (var i = 0; i < ds.length; i++) {
                if ((ds[i].textContent || '').indexOf('$date') >= 0) {
                  ds[i].scrollIntoView({block: 'start', behavior: 'smooth'});
                  var r = document.createRange();
                  r.selectNodeContents(ds[i]);
                  var s = window.getSelection();
                  s.removeAllRanges();
                  s.addRange(r);
                  return 'true';
                }
              }
              return 'false';
            })()
"""
        .trimIndent()
        editor.evaluateJavascript(js) { v ->
            if (!v.contains("true")) toast("该日期没有记录")
        }
    }
    // ---------- 滚动定位 ----------
    /**
     * 光标落到正文末尾，并把它滚进可视区
     *
     * v2.3 修：这里原来还有一window.scrollTo({top: document.body.scrollHeight})
     * 会一路滚到文档最—#editor 底下有文末留白，于是正文被顶出屏幕上方，
     * 拉开工具面板时就看到「编辑区一片空白」。现在统一交给 RE.scrollCaretIntoView
     * 它只做「保证光标行可见」这一件事，不会滚过头
     */
    private fun scrollEditorToEnd() {
        val js = """
            (function(){
              var e = RE.editor;
              if (!e) return;
              e.focus();
              var r = document.createRange();
              r.selectNodeContents(e);
              r.collapse(false);
              var s = window.getSelection();
              s.removeAllRanges();
              s.addRange(r);
              setTimeout(function(){
                try { RE.scrollCaretIntoView(RE.bottomInset, false); } catch(err){}
              }, 40);
            })()
"""
        .trimIndent()
        editor.evaluateJavascript(js, null)
    }
    // ---------- 检索（WebView 内置 find-in-page + 逐条结果列表----------
    private fun toggleSearchBar() {
        if (searchBar.visibility == View.VISIBLE) {
            closeSearch()
        } else {
            searchBar.alpha = 0f
            searchBar.visibility = View.VISIBLE
            searchBar.animate().alpha(1f).setDuration(160).start()
            etSearch.requestFocus()
            // 检索时自动弹出标签面板，标签即可作为快捷搜索词
            if (tags.isNotEmpty()) showTagPopup(searchMode = true)
        }
    }
    @Suppress("DEPRECATION") // findNext 虽标记废弃但仍是官方 find-in-page 的标准搭
    private fun setupSearch() {
        searchBar = findViewById(R.id.search_bar)
        etSearch = findViewById(R.id.et_search)
        tvMatchCount = findViewById(R.id.tv_match_count)
        editor.setFindListener { active, total, _ ->
            tvMatchCount.text = if (total > 0) "${active + 1}/$total" else "0/0"
        }
        etSearch.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable?) = doSearch()
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        })
        etSearch.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                editor.findNext(true)
                true
            } else {
                false
            }
        }
        findViewById<Button>(R.id.btn_search_prev).setOnClickListener {
            if (searchQuery.isNotEmpty()) editor.findNext(false)
        }
        findViewById<Button>(R.id.btn_search_next).setOnClickListener {
            if (searchQuery.isNotEmpty()) editor.findNext(true)
        }
        findViewById<Button>(R.id.btn_search_close).setOnClickListener { closeSearch() }
        findViewById<Button>(R.id.btn_search_list).setOnClickListener { showSearchResults() }
    }
    private fun doSearch() {
        searchQuery = etSearch.text.toString().trim()
        // 空串 = 清除所有高
        editor.findAllAsync(searchQuery)
    }
    private fun closeSearch() {
        editor.findAllAsync("")
        searchBar.animate().alpha(0f).setDuration(120).withEndAction {
            searchBar.visibility = View.GONE
            searchBar.alpha = 1f
        }.start()
        tagPopup?.dismiss()
        hideIme(etSearch)
    }
    // ---------- 搜索结果逐条列表（「≡」：命中条目一页列全，关键词高亮，点击跳回正文----------
    private fun showSearchResults() {
        val q = searchQuery
        if (q.isEmpty()) {
            toast("先输入要搜索的内容")
            return
        }
        // v2.3：结果列表是从底部弹起的 70% 高弹窗，键盘不收起来会把下半截盖
        //（弹窗里没有输入框，系统不会替它让位）。这里先把键盘收掉，再出列表
        hideIme(etSearch)
        // 正文必须异步取（同线程阻塞等 evaluateJavascript 回调 = 永远超时拿到空串，结果列表自然是空的/漏的
        withHtml { html ->
            // Kotlin 侧用 jsoup 直接解析正文（不WebView JSON 往返，避免「那一页是空的」）
            showSearchResultDialog(q, LogParser.search(html, q))
        }
    }
    
/** 收起软键盘（搜索结果弹窗、关检索时都要用） */
    private fun hideIme(view: View) {
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        imm.hideSoftInputFromWindow(view.windowToken, 0)
    }
    
/** 命中的条目一页列全（关键词高亮，点击跳回正文*/
    private fun showSearchResultDialog(q: String, hits: List<LogParser.Hit>) {
        val p = pal()
        val density = resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()
        val dialog = Dialog(this)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val rootView = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = UiTheme.panelBg(this@MainActivity, p, 18f, allCorners = true)
            setPadding(dp(16), dp(14), dp(16), dp(10))
        }
        val titleView = TextView(this).apply {
            text = "「$q」出现在 ${hits.size} 条日志里"
            textSize = 15f
            setTextColor(p.text)
            setTypeface(typeface, Typeface.BOLD)
            setPadding(dp(2), 0, 0, dp(8))
        }
        rootView.addView(titleView)
        val listLayout = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val scroller = ScrollView(this).apply { addView(listLayout) }
        rootView.addView(scroller, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
        ))
        if (hits.isEmpty()) {
            listLayout.addView(TextView(this).apply {
                text = "没有找到相关日志"
                textSize = 14f
                setTextColor(p.textSub)
                setPadding(dp(2), dp(12), dp(2), dp(12))
            })
        }
        for (hit in hits) {
            listLayout.addView(searchHitView(hit, q, p.accent, p.text) {
                dialog.dismiss()
                jumpToHit(hit)
            })
        }
        dialog.setContentView(rootView)
        dialog.window?.let { w ->
            w.setLayout(
                ViewGroup.LayoutParams.MATCH_PARENT,
                (resources.displayMetrics.heightPixels * 0.7).toInt()
            )
            w.setGravity(Gravity.BOTTOM)
            w.setBackgroundDrawableResource(android.R.color.transparent)
        }
        dialog.show()
    }
    
/** 单条搜索结果：命中关键词用主题色加粗标出，最多三*/
    private fun searchHitView(
        hit: LogParser.Hit, query: String, accent: Int, textColor: Int, onClick: () -> Unit
    ): View {
        val density = resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()
        val p = pal()
        return TextView(this).apply {
            text = highlightKeywords(hit.text, query, accent)
            textSize = 14f
            setTextColor(textColor)
            maxLines = 3
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(dp(10), dp(10), dp(10), dp(10))
            background = GradientDrawable().apply {
                cornerRadius = UiTheme.corner(this@MainActivity, p, 10f)
                setColor(UiTheme.withAlpha(accent, 12))
                setStroke(dp(1), p.border)
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(8) }
            setOnClickListener { onClick() }
        }
    }
    private fun highlightKeywords(text: String, query: String, color: Int): CharSequence {
        val sp = SpannableStringBuilder(text)
        val hay = text.lowercase()
        val needle = query.lowercase()
        var idx = hay.indexOf(needle)
        while (idx >= 0) {
            sp.setSpan(ForegroundColorSpan(color), idx, idx + needle.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            sp.setSpan(StyleSpan(Typeface.BOLD), idx, idx + needle.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            idx = hay.indexOf(needle, idx + needle.length)
        }
        return sp
    }
    
/** 跳回正文命中那一条并高亮：优先用标准时间戳定位，没有时间戳就用文本前缀 */
    private fun jumpToHit(hit: LogParser.Hit) {
        val stamp = hit.stamp
        val prefix = hit.text.take(14)
        val js = """
            (function(){
              var s = ${JSONObject.quote(stamp)};
              var p = ${JSONObject.quote(prefix)};
              var kids = RE.editor.children;
              for (var i = 0; i < kids.length; i++) {
                var t = (kids[i].textContent || '').replace(/\u200B/g, '');
                var hit = s ? (t.indexOf(s) >= 0) : (p && t.indexOf(p) >= 0);
                if (hit) {
                  kids[i].scrollIntoView({block: 'center', behavior: 'smooth'});
                  var r = document.createRange();
                  r.selectNodeContents(kids[i]);
                  var sel = window.getSelection();
                  sel.removeAllRanges();
                  sel.addRange(r);
                  return 'true';
                }
              }
              return 'false';
            })()
"""
        .trimIndent()
        editor.evaluateJavascript(js) { v ->
            if (!v.contains("true")) toast("没能定位到那条日志")
        }
    }
    // ---------- 标签（快捷输入键 + 检索快捷词----------
    private fun loadTags() {
        tags.clear()
        if (tagsFile.exists()) {
            tags.addAll(tagsFile.readLines().filter { it.isNotBlank() })
        }
    }
    private fun saveTags() {
        tagsFile.writeText(tags.joinToString("\n"))
    }
    
/**    
 * 标签小面板：可上下滚动，标签点一下即插入正文（插完面板自动收起）    
 * 检索打开时（searchMode），点标= 填入搜索框立即搜索    
 *    
 * v2.3 关键点：    
 *  · **不抢焦点**（`PopupWindow(..., focusable = false)`）—点开面板时软键盘不掉    
 *    点标签的那一刻就能直接往正文里插，插完面板自己收起来，不用再点一下关    
 *  · 高度跟「主界面当前可用高度」走（键盘弹着时主界面变矮 面板自动变矮），    
 *    保证面板始终完整显示在键盘上方，不会被切掉     */
    private fun showTagPopup(searchMode: Boolean) {
        tagPopup?.dismiss()
        val p = pal()
        val density = resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                cornerRadius = UiTheme.corner(this@MainActivity, p, 14f)
                setColor(p.surface)
                setStroke(dp(1), p.border)
            }
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }
        // 第四个参false = 不抢焦点 软键盘保持原样（这是「用标签时键盘不掉」的关键
        val popup = PopupWindow(
            root,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            false
        )
        popup.isOutsideTouchable = true
        // focusable 的弹窗要touchInterceptor 才能「点外面就收
        popup.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        popup.setTouchInterceptor { _, event ->
            if (event.action == MotionEvent.ACTION_OUTSIDE) {
                popup.dismiss()
                true
            } else {
                false
            }
        }
        tagPopup = popup
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val scroller = ScrollView(this).apply { addView(list) }
        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        headerRow.addView(TextView(this).apply {
            text = "标签"
            textSize = 15f
            setTextColor(p.text)
            setTypeface(typeface, Typeface.BOLD)
            setPadding(dp(2), dp(6), 0, dp(2))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        headerRow.addView(Button(this).apply {
            text = "➕添加"
            textSize = 14f
            minHeight = dp(44)
            setPadding(dp(14), 0, dp(14), 0)
            setOnClickListener {
                showAddTagDialog { refreshTagList(list, density, searchMode) }
            }
        })
        // 一句灰色小字：新用户点开就知道这里能干什
        val hint = TextView(this).apply {
            text = if (searchMode) {
                "点一个标签 → 填进搜索框"
            } else {
                "点一个标签 → 插到光标处，面板自动收起"
            }
            textSize = 12f
            setTextColor(p.textSub)
            setPadding(dp(2), 0, dp(2), dp(8))
        }
        root.addView(headerRow)
        root.addView(hint)
        root.addView(scroller)
        refreshTagList(list, density, searchMode)
        // 尺寸：宽不小260dp；高度跟着「主界面当前可用高度」走 —
        // 键盘弹着时主界面本身变矮，面板跟着变矮，就不会被键盘切掉
        root.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
        var w = root.measuredWidth
        val minW = dp(260)
        if (w < minW) {
            root.measure(View.MeasureSpec.makeMeasureSpec(minW, View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
            w = root.measuredWidth
        }
        val upper = (resources.displayMetrics.heightPixels * 2 / 5).coerceAtLeast(dp(200))
        val usable = findViewById<View>(R.id.root).height
        val maxH = if (usable > 0) (usable * 0.62f).toInt().coerceIn(dp(160), upper) else upper
        val h = minOf(root.measuredHeight, maxH)
        popup.width = w
        popup.height = h
        // 贴着 🏷 按钮上方弹出
        // v2.3：按钮挪到右下角后，单纯「以按钮为中心」算出的 x 会把面板推出屏幕右侧
        // 所以左右都clamp 到屏幕内（面板比按钮宽得多）
        // 贴着标签按钮上方弹出；用户可能把标签挪到别的位置，那就以整个页面为锚
        val anchor: View = dockButtons["tags"] ?: findViewById(R.id.root)
        anchor.post {
            val loc = IntArray(2)
            anchor.getLocationOnScreen(loc)
            val screenW = resources.displayMetrics.widthPixels
            val maxX = (screenW - w - dp(8)).coerceAtLeast(dp(8))
            val x = (loc[0] + anchor.width / 2 - w / 2)
                .coerceIn(dp(8), maxX)
            val y = (loc[1] - h - dp(8)).coerceAtLeast(dp(8))
            popup.showAtLocation(anchor, Gravity.NO_GRAVITY, x, y)
        }
    }
    
/**    
 * 「添加标签」用对话框而不是内嵌输入栏    
 * 标签面板本身是「不抢焦点」的（为了让软键盘不掉），里面放输入框点不动    
 * 只有真要打字时才弹一个对话框把焦键盘借过来，打完就还回去     */
    private fun showAddTagDialog(onAdded: () -> Unit) {
        val p = pal()
        val input = EditText(this).apply {
            hint = "输入标签，支持文字 / 表情"
            textSize = 15f
            setTextColor(p.text)
            setHintTextColor(p.textSub)
            setPadding(dpx(22), dpx(14), dpx(22), dpx(14))
            isSingleLine = true
        }
        AlertDialog.Builder(this)
            .setTitle("添加标签")
            .setView(input)
            .setPositiveButton("添加") { _, _ ->
                val t = input.text.toString().trim()
                if (t.isEmpty()) return@setPositiveButton
                if (tags.contains(t)) {
                    toast("标签已保存")
                    return@setPositiveButton
                }
                tags.add(t)
                saveTags()
                onAdded()
            }
            .setNegativeButton("取消", null)
            .show()
    }
    private fun refreshTagList(list: LinearLayout, density: Float, searchMode: Boolean) {
        val p = pal()
        fun dp(v: Int) = (v * density).toInt()
        list.removeAllViews()
        if (tags.isEmpty()) {
            list.addView(TextView(this).apply {
                text = "还没有标签，点「➕添加」创建"
                textSize = 13f
                setTextColor(p.textSub)
                setPadding(dp(2), dp(10), dp(2), dp(10))
            })
            return
        }
        for (tag in tags) {
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            row.addView(TextView(this).apply {
                text = tag
                textSize = 15f
                setTextColor(p.text)
                setPadding(dp(6), dp(15), dp(6), dp(15))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                // 点标签：编辑态插入正/ 检索态填入搜索框
                setOnClickListener { useTag(tag, searchMode) }
            })
            row.addView(TextView(this).apply {
                text = ""
                textSize = 15f
                setTextColor(p.textSub)
                setPadding(dp(14), dp(15), dp(6), dp(15))
                setOnClickListener {
                    tags.remove(tag)
                    saveTags()
                    refreshTagList(list, density, searchMode)
                }
            })
            list.addView(row)
        }
    }
    private fun useTag(tag: String, searchMode: Boolean) {
        if (searchMode) {
            etSearch.setText(tag)
            etSearch.setSelection(tag.length)
            tagPopup?.dismiss()
        } else {
            insertTagText(tag)
            // 插完就收起面板（用户要的：点标签 文字进去面板收起来）
            tagPopup?.dismiss()
        }
    }
    
/** 用系execCommand('insertText') 在光标处插入，不自研插入逻辑 */
    private fun insertTagText(tag: String) {
        val safe = JSONObject.quote(tag)
        // 把焦点要回编辑器（面板是focusable，正常不会掉焦点，这里兜底）—
        // 焦点在编辑器上，软键盘就不会收，插完能接着打字
        editor.requestFocus()
        editor.evaluateJavascript(
            "(function(){var e=RE.editor;e.focus();var ok=document.execCommand('insertText',false,$safe);return ok?'ok':'fail';})()",
            null
        )
        // 插入后只做「最小滚动」：光标本来就在眼前时画面一点不动，被挡住时才挪（面板这时已经收起）
        editor.postDelayed({ keepCaretVisible() }, 60)
    }
    // ---------- 抽屉「日期复制」：日期范围复制 可选打开 DeepSeek ----------
    private fun startCopyRange() {
        pickDate("选择起始日期") { start ->
            pickDate("选择结束日期") { end ->
                var s = start
                var e = end
                if (e < s) { s = end; e = start } // 填反了自动交
                copyRangeToClipboard(s, e)
            }
        }
    }
    private fun pickDate(title: String, onPick: (String) -> Unit) {
        val cal = java.util.Calendar.getInstance()
        android.app.DatePickerDialog(this, { _, y, m, d ->
            onPick(String.format(Locale.US, "%04d-%02d-%02d", y, m + 1, d))
        }, cal.get(java.util.Calendar.YEAR), cal.get(java.util.Calendar.MONTH), cal.get(java.util.Calendar.DAY_OF_MONTH)).apply {
            setTitle(title)
        }.show()
    }
    private fun copyRangeToClipboard(start: String, end: String) {
        // 正文异步取（这是 v2.1 主线程阻塞的老问题：拿到空串就会误报「该范围内没有记录」）
        withHtml { html ->
            val sel = LogParser.byDate(html).filter { it.first >= start && it.first <= end }
            if (sel.isEmpty()) {
                toast("该日期范围内没有记录")
                return@withHtml
            }
            val text = sel.joinToString("\n\n") { it.second }
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("log", text))
            try {
                val fmtIn = SimpleDateFormat("yyyy-MM-dd", Locale.US)
                val fmtOut = SimpleDateFormat("M月d日", Locale.CHINA)
                val label = "${fmtOut.format(fmtIn.parse(start)!!)} ~ ${fmtOut.format(fmtIn.parse(end)!!)}"
                AlertDialog.Builder(this)
                    .setTitle("已复制 ${sel.size} 条记录（$label）")
                    .setMessage("内容已在剪贴板。也可以直接在这里问 AI：它会连同你的日志记忆一起看。")
                    .setPositiveButton("🤖 问 AI") { _, _ ->
                        saveNow()
                        AiChatActivity.open(
                            this,
                            snippet = text,
                            snippetLabel = "$label 的记录"
                        )
                    }
                    .setNeutralButton("外部打开") { _, _ -> openDeepSeek() }
                    .setNegativeButton("完成", null)
                    .show()
            } catch (e: Exception) {
                toast("已复制 ${sel.size} 条记录")
            }
        }
    }
    // ---------- AI（v2.5：接接口的真助手；网页版留作兜底----------
    /** 正文里点了「AI」：选中的那段当补充材料一起带过去 */
    private fun askAiWithSelection() {
        if (!pageReady) return
        saveNow()
      // 先把刚敲的字落盘：切去问 AI 的时候也不怕丢
        editor.evaluateJavascript("RE.selectedText()") { raw ->
            val text = decodeJsString(raw ?: "").trim()
            if (text.isEmpty()) {
                AiChatActivity.open(this)
            } else {
                AiChatActivity.openSnippet(this, text)
            }
        }
    }
    
/** 抽屉「AI 助手」：打开助手页（日志由它自己读，不用带东西） */
    private fun openAssistant() = AiChatActivity.open(this)
    
/** 抽屉「网页版」：接口不通时的手动兜*/
    private fun openChatBlank() = ChatActivity.open(this)
    
/** 优先拉起 DeepSeek 应用；未安装则退回网页版 */
    private fun openDeepSeek() {
        val launch = packageManager.getLaunchIntentForPackage("com.deepseek.chat")
        if (launch != null) {
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivity(launch)
        } else {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://chat.deepseek.com/")))
            toast("未检测到 DeepSeek 应用，已打开网页版")
        }
    }
    // ---------- 图片（插入默认靠25%；长按：换图/宽度/排版/删除----------
    /** 抽屉「图片」：插入一张新*/
    private fun startInsertImage() {
        replacingImage = false
        pickImage.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
    }
    private fun onImagePicked(uri: Uri) {
        val img = importImage(uri)
        if (img == null) {
            toast("图片读取失败")
            replacingImage = false
            return
        }
        val url = fileUrl(img.file)
        if (replacingImage) {
            // 替换长按选中的那张图（版式保持不变）；编辑器继续用轻量 file:// 引用
            editor.updateImage(url, "")
            editor.setImageNaturalSize(img.width, img.height)
        } else {
            // 新图默认「靠25%」：会在条目内另起一行插—绝不会把上面的日期顶掉，
            // 之后在它旁边写字会自动绕排，回车也留在图片旁
            val html = buildImageHtml(url, img.width, img.height, "left")
            editor.evaluateJavascript("RE.insertImageAtCaret(${JSONObject.quote(html)})", null)
            editor.postDelayed({ editor.evaluateJavascript("RE.adjustFloatMargins()", null) }, 350)
        }
        replacingImage = false
        // v2.3：从相册回来时焦点和键盘都跟着相册走了。不还回来，用户得再点一下正
        // 才能继续写（图刚插进去，最想干的就是接着在它旁边写）
        restoreEditorFocus()
        editor.postDelayed({ keepCaretVisible() }, 260)
        scheduleSave()
    }
    
/** 把焦点与软键盘还给正文（选图回来、插完标签后用），不动光标位*/
    private fun restoreEditorFocus() {
        editor.requestFocus()
        editor.evaluateJavascript(
            "try{RE.restorerange();RE.editor.focus();}catch(e){}", null
        )
        editor.postDelayed({
            try {
                val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
                imm.showSoftInput(editor, 0)
            } catch (e: Exception) {
                // 拿不回键盘就算了，不打断插图
            }
        }, 120)
    }
    
/**    
 * 图片 HTML：宽度用百分比（换屏幕自动适配），data-ow/oh 存原始像素供导出 Word 算长宽比    
 * 靠左/靠右：float，文字贴着图片绕排（图片多高就绕几行）    
 * 独占一行：display:block，文字只在图片下方     */
    private fun buildImageHtml(url: String, w: Int, h: Int, mode: String): String {
        return when (mode) {
            "right" -> "<img data-float=\"right\" class=\"ql-fr\" src=\"$url\" " +
                "style=\"float:right;width:$FLOAT_IMAGE_WIDTH;margin:3px 0 6px 12px\" " +
                "data-ow=\"$w\" data-oh=\"$h\">&#8203;"
            "none" -> "<img data-float=\"none\" class=\"ql-own\" src=\"$url\" " +
                "style=\"display:block;width:${displayPercent(w)};margin:6px 0 8px\" " +
                "data-ow=\"$w\" data-oh=\"$h\">"
            else -> "<img data-float=\"left\" class=\"ql-fl\" src=\"$url\" " +
                "style=\"float:left;width:$FLOAT_IMAGE_WIDTH;margin:3px 12px 6px 0\" " +
                "data-ow=\"$w\" data-oh=\"$h\">&#8203;"
        }
    }
    
/** 原始宽度相对正文宽度的百分比，超100% 100% */
    private fun displayPercent(originalWidth: Int): String {
        val density = resources.displayMetrics.density
        val contentWidth = (editor.width - 32 * density).coerceAtLeast(1f)
        val pct = (originalWidth / contentWidth * 100f).coerceAtMost(100f)
        return String.format(Locale.US, "%.1f%%", pct)
    }
    private fun fileUrl(f: File) = "file://" + f.absolutePath

    /** 当前目录 + 三种历史存储位置，兼容旧日志在搬家后仍能按文件名找到图片 */
    private fun imageRoots(): List<File> = listOf(
        imagesDir,
        File(Storage.dirFor(this, Storage.MODE_INTERNAL), "images"),
        File(Storage.dirFor(this, Storage.MODE_APPDATA), "images"),
        File(Storage.dirFor(this, Storage.MODE_DOWNLOAD), "images")
    ).distinctBy { it.absolutePath }

    /** 旧 file:// 路径按当前位置和历史 images 目录恢复；只读 QuickLog 自己的图片目录 */
    private fun resolveLogImageFile(src: String): File? {
        if (LogImages.isDataUri(src)) return null
        return try {
            val roots = imageRoots()
            val file = LogImages.resolveFile(src, logFile, roots) ?: return null
            val allowed = (roots + File(logFile.parentFile, "images"))
                .map { it.canonicalFile }
                .distinctBy { it.path }
            val canonical = file.canonicalFile
            if (allowed.any { canonical.path.startsWith(it.path + File.separator) }) file else null
        } catch (e: Exception) {
            null
        }
    }

    /** 导出时解码内嵌图片；旧 file:// 图片按历史目录恢复 */
    private fun loadLogImage(src: String): ByteArray? {
        LogImages.decodeDataUri(src)?.let { return it }
        return try {
            resolveLogImageFile(src)?.readBytes()
        } catch (e: Exception) {
            null
        }
    }

    /** 主日志保持轻量；只有导出时才把图片字节嵌进 Word */
    private fun portableHtml(html: String): String =
        LogImages.embedImages(html) { src -> loadLogImage(src) }

    private fun editorHtml(html: String): String =
        LogImages.forEditor(html) { src -> resolveLogImageFile(src) != null }
    
/**    
 * 把相册里的图压成 JPEG 存进图片目录；正文只保存 file:// 引用，保持编辑器轻量。
 * 图片字节只在导出 Word 时临时内嵌，不进入每次自动保存的主路径。 */
    private fun importImage(uri: Uri): ImportedImage? {
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, bounds)
            }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            val opts = BitmapFactory.Options().apply {
                inSampleSize = calcInSampleSize(bounds.outWidth, bounds.outHeight, IMAGE_MAX_EDGE)
            }
            val decoded = contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, opts)
            } ?: return null
            val scaled = scaleDown(decoded, IMAGE_MAX_EDGE)
            if (scaled !== decoded) decoded.recycle()
            val out = File(imagesDir, "img_${System.currentTimeMillis()}.jpg")
            FileOutputStream(out).use {
                scaled.compress(Bitmap.CompressFormat.JPEG, IMAGE_JPEG_QUALITY, it)
            }
            val result = ImportedImage(out, scaled.width, scaled.height)
            scaled.recycle()
            result
        } catch (e: Exception) {
            null
        }
    }
    private fun calcInSampleSize(w: Int, h: Int, maxEdge: Int): Int {
        var sample = 1
        var longEdge = max(w, h)
        while (longEdge / 2 >= maxEdge) {
            longEdge /= 2
            sample *= 2
        }
        return sample
    }
    private fun scaleDown(src: Bitmap, maxEdge: Int): Bitmap {
        val longEdge = max(src.width, src.height)
        if (longEdge <= maxEdge) return src
        val ratio = maxEdge.toFloat() / longEdge
        val w = (src.width * ratio).roundToInt().coerceAtLeast(1)
        val h = (src.height * ratio).roundToInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(src, w, h, true)
    }
    private data class ImportedImage(val file: File, val width: Int, val height: Int)
    private fun showImageMenu(percent: String, floatMode: String) {
        val items = arrayOf("更换图片", "调整大小", "排版方式", "删除图片")
        AlertDialog.Builder(this)
            .setTitle("图片")
            .setItems(items) { _, which ->
                when (which) {
                    0 -> {
                        replacingImage = true
                        pickImage.launch(
                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                        )
                    }
                    1 -> showImageSizeDialog(percent)
                    2 -> showImageFloatDialog(floatMode)
                    3 -> confirmRemoveImage()
                }
            }
            .setOnCancelListener { editor.clearImageSelection() }
            .setNegativeButton("取消") { _, _ -> editor.clearImageSelection() }
            .show()
    }
    private fun showImageSizeDialog(current: String) {
        val sizes = arrayOf("25%", "50%", "75%", "100%")
        val labels = sizes.map { if (it == current) "$it（当前）" else it }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("图片宽度")
            .setItems(labels) { _, which -> editor.setImageWidth(sizes[which]) }
            .setNegativeButton("取消", null)
            .show()
    }
    
/** 排版方式：靠/ 靠右 / 独占一行，作用于长按选中的图 */
    private fun showImageFloatDialog(current: String) {
        val modes = arrayOf("left", "right", "none")
        val names = arrayOf("靠左（文字绕排）", "靠右（文字绕排）", "独占一行（文字在下方）")
        val labels = names.mapIndexed { i, n ->
            if (modes[i] == current) "$n（当前）" else n
        }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("排版方式")
            .setItems(labels) { _, which ->
                editor.setImageFloat(modes[which])
                scheduleSave()
            }
            .setNegativeButton("取消", null)
            .show()
    }
    private fun confirmRemoveImage() {
        AlertDialog.Builder(this)
            .setTitle("删除这张图片？")
            .setMessage("正文里的这张图片会被移除。")
            .setPositiveButton("删除") { _, _ ->
                editor.removeCurrentImage()
                scheduleSave()
                toast("已删除图片")
            }
            .setNegativeButton("取消") { _, _ -> editor.clearImageSelection() }
            .show()
    }
    
/**    
 * 保存时顺手清掉不再被正文引用的图片文件，避免私有目录里堆孤儿图片    
 *    
 * v2.0 的图片丢失就出在这里：旧版只html 不含文件名就无条件删文件    
 * html 是从 JS 异步回传mContents 取的，会滞后/丢包 —一旦滞后，    
 * 正文里图片还在、文件却被删，图片就"变成一个符，备份也备份不到图片    
 *    
 * 现在改为多重防护，宁可漏删也不误删：    
 *  1. html 异常（空 / 过短 / 无任img 标签）→ 完全不动图片目录    
 *  2. 新图保护期：文件写入时间越近越不能删（默10 分钟）；    
 *  3. 正文里出现过任意一张图就认html 可信，反之整批不动；    
 *  4. 只删「html 里确认没有引写入超过保护期」的文件，且每批最多删 10 个（小步快跑）     */
    private fun cleanOrphanImages(html: String) {
        if (html.isBlank() || html.length < 200) return
        val imgCount = Regex("<img\\b", RegexOption.IGNORE_CASE).findAll(html).count()
        if (imgCount == 0) return   // 正文里连一img 都没大概率是滞后值，不动图片
        val files = imagesDir.listFiles() ?: return
        if (files.isEmpty()) return
        // 只要正文里出现过任意一张图，说html 至少不是空壳，可
        val anyReferenced = files.any { html.contains(it.name) }
        if (!anyReferenced) return   // 一张都不匹大概率滞后值，整批不动
        val now = System.currentTimeMillis()
        val protectMs = 10 * 60 * 1000L   // 10 分钟保护
        var deleted = 0
        for (f in files) {
            if (!f.isFile) continue
            if (now - f.lastModified() < protectMs) continue   // 新图保护
            if (html.contains(f.name)) continue
                 // 正文引用着，留着
            if (deleted >= 10) break
                            // 小批量，避免一次误删过
            try {
                if (f.delete()) deleted++
            } catch (e: Exception) {
                // 删不掉就留着，不影响保存
            }
        }
    }
    // ---------- 导出 Word ----------
    private fun startExport() {
        // 正文异步取（老写法会拿到空串，于是永远提示「还没有内容可以导出」）
        withHtml { html ->
            val plain = html.replace(Regex("<[^>]*>"), "").trim()
            if (plain.isEmpty()) {
                toast("还没有内容可以导出")
                return@withHtml
            }
            val name = "个人运行日志_${SimpleDateFormat("yyyyMMdd_HHmm", Locale.getDefault()).format(Date())}.docx"
            exportDocx.launch(name)
        }
    }
    
/** 导出时优先读取 HTML 内嵌图片，旧 file:// 图片按历史目录恢复 */
    private val docxImageProvider = DocxExporter.ImageProvider { src -> loadLogImage(src) }
    private fun doExport(uri: Uri) {
        withHtml { html ->
            toast("正在导出…")
            diskIo.execute {
                try {
                    val portable = portableHtml(html)
                    val bytes = DocxExporter.export(portable, docxImageProvider)
                    contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
                    handler.post { toast("已导出 Word 文档（含图片）") }
                } catch (e: Exception) {
                    handler.post { toast("导出失败：${e.message}") }
                }
            }
        }
    }
    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }}