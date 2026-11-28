package com.sea.quicklog

import android.app.AlertDialog
import android.app.TimePickerDialog
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowInsetsControllerCompat
import java.io.File

/**
 * 设置界面 ——
 *  · 主题色：蓝 / 黑 / 粉 / 天蓝（全局按钮与强调色跟随，白字保证各底色上都清晰）
 *  · 界面风格：圆润（默认）/ 方正简洁
 *  · 日志分割线：开关 + 颜色（淡/暗几种）
 *  · 待办通知：常驻通知开关 + 选标签 + 排序方向
 * 全部存 SharedPreferences，主界面 onResume 时统一应用。
 */
class SettingsActivity : AppCompatActivity() {

    companion object {
        const val PREFS = UiTheme.PREFS
        const val KEY_DIVIDER_ENABLED = "divider_enabled"
        const val KEY_DIVIDER_COLOR = "divider_color"
        const val DEFAULT_DIVIDER_COLOR = "#E4E6EB"

        /**
         * v2.8 起设置拆成分页（`SettingsHomeActivity` 列表 → 这里按 section 只建一张卡）。
         *
         * 为什么拆：原来 808 行的单页，加任何一项都要在长文件里找位置，
         * 改错了还看不清影响面。现在每个入口只看自己那一页。
         *
         * 不传 [EXTRA_SECTION] 时仍然显示全部 —— 兼容旧入口（别处的 startActivity 不会断）。
         */
        const val EXTRA_SECTION = "settings_section"
        const val SECTION_APPEARANCE = "appearance"
        const val SECTION_DOCK = "dock"
        const val SECTION_NOTIFY = "notify"
        const val SECTION_DATA = "data"
        const val SECTION_SAMPLE = "sample"

        /** 分页标题（首页列表和页内标题共用一份，避免两处不一致） */
        val SECTION_TITLES = linkedMapOf(
            SECTION_APPEARANCE to "外观",
            SECTION_DOCK to "主页按键",
            SECTION_NOTIFY to "通知与待办",
            SECTION_DATA to "数据与备份",
            SECTION_SAMPLE to "采样记录"
        )

        /** 待办通知：**一个**待办标签（v2.3 起从多选改成单选）、排序方向（true=新→旧，false=旧→新） */
        const val KEY_TODO_TAG = "todo_tag"
        const val KEY_TODO_ORDER = "todo_newest_first"
        const val KEY_TODO_ENABLED = "todo_enabled"

        /** 旧版本的多选键，只在迁移时读一次，别再写它 */
        @Deprecated("v2.3 起待办标签只有一个，改用 KEY_TODO_TAG")
        const val KEY_TODO_TAGS = "todo_tags"

        /**
         * 当前待办标签（只有这一个）。
         * 老用户之前勾了多个：取其中一个迁过来（按字典序取第一个，结果稳定），之后只认这一个。
         */
        fun todoTag(prefs: android.content.SharedPreferences): String {
            val one = prefs.getString(KEY_TODO_TAG, "") ?: ""
            if (one.isNotBlank()) return one
            @Suppress("DEPRECATION")
            val old = prefs.getStringSet(KEY_TODO_TAGS, null)
            val pick = old?.filter { it.isNotBlank() }?.minOrNull() ?: return ""
            prefs.edit().putString(KEY_TODO_TAG, pick).apply()
            return pick
        }

        /** 可选分割线颜色：前四种淡色、后两种暗色，都不喧宾夺主 */
        val DIVIDER_COLORS = arrayOf(
            "淡灰" to "#E4E6EB",
            "淡蓝" to "#C7D8F2",
            "淡绿" to "#CBE7D2",
            "淡粉" to "#F3D9DE",
            "暗灰" to "#9AA0A6",
            "暗蓝" to "#8A9BB8"
        )
    }

    private lateinit var pal: UiTheme.Palette
    private lateinit var scroller: ScrollView
    private lateinit var root: LinearLayout

    /** 需要跟随明暗渐变的元素登记处 */
    private data class TrackedText(val v: TextView, val primary: Boolean)
    private val trackedTexts = mutableListOf<TrackedText>()
    private val trackedCards = mutableListOf<GradientDrawable>()

    private var currentThemeKey = "blue"
    private var currentRound = true
    private var currentDividerColor = DEFAULT_DIVIDER_COLOR

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        supportActionBar?.hide()
        pal = UiTheme.palette(this)
        buildUi()
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun buildUi() {
        val prefs = UiTheme.prefs(this)
        currentThemeKey = prefs.getString(UiTheme.KEY_THEME_COLOR, "blue") ?: "blue"
        currentRound = prefs.getBoolean(UiTheme.KEY_UI_ROUND, true)
        currentDividerColor = prefs.getString(KEY_DIVIDER_COLOR, DEFAULT_DIVIDER_COLOR)!!

        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(24), dp(20), dp(20))
            setBackgroundColor(pal.bg)
        }

        root.addView(TextView(this).apply {
            // v2.8：分页进来时标题写这一页的名字；不分页（旧入口）仍叫「设置」
            val section = intent?.getStringExtra(EXTRA_SECTION)
            text = SECTION_TITLES[section] ?: "设置"
            textSize = 22f
            setTextColor(pal.text)
            setTypeface(typeface, Typeface.BOLD)
            trackedTexts.add(TrackedText(this, primary = true))
        })

        // v2.8：section 为空 = 老入口，全部显示；否则只建这一页
        val section = intent?.getStringExtra(EXTRA_SECTION)
        fun show(vararg names: String) = section == null || names.contains(section)

        if (section != null) {
            // 分页里给一条「‹ 全部分类」，返回首页列表
            root.addView(TextView(this).apply {
                text = "‹ 全部分类"
                textSize = 13f
                setTextColor(pal.accent)
                setPadding(0, dp(8), 0, dp(4))
                setOnClickListener {
                    finish()
                    overridePendingTransition(com.sea.quicklog.R.anim.slide_in_left, com.sea.quicklog.R.anim.slide_out_right)
                }
            })
        }

        // ---- 主题色 ----
        val themeCard = card()
        themeCard.addView(sectionTitle("主题色"))
        val themeRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(6), 0, dp(2))
        }
        for ((key, pair) in UiTheme.THEME_COLORS) {
            val (name, hex) = pair
            val selected = key == currentThemeKey
            val item = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
            }
            val sw = View(this).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(Color.parseColor(hex))
                    if (selected) setStroke(dp(3), pal.accent)
                    else setStroke(dp(1), pal.border)
                }
                setOnClickListener {
                    prefs.edit().putString(UiTheme.KEY_THEME_COLOR, key).apply()
                    recreate() // 主题色变了，整个设置页重建最快也最干净
                }
            }
            item.addView(sw, LinearLayout.LayoutParams(dp(36), dp(36)))
            item.addView(TextView(this).apply {
                text = name
                textSize = 11f
                setTextColor(pal.textSub)
                setPadding(0, dp(4), 0, 0)
                trackedTexts.add(TrackedText(this, primary = false))
            })
            themeRow.addView(item, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = dp(18) })
        }
        themeCard.addView(themeRow)
        if (show(SECTION_APPEARANCE)) root.addView(themeCard, cardParams())

        // ---- 界面风格（圆润/方正） ----
        val styleCard = card()
        styleCard.addView(sectionTitle("界面风格"))
        val styleRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(6), 0, dp(2))
        }
        for ((round, label) in arrayOf(true to "圆润", false to "方正")) {
            val selected = round == currentRound
            styleRow.addView(Button(this).apply {
                text = label
                textSize = 14f
                minHeight = dp(42)
                background = GradientDrawable().apply {
                    cornerRadius = UiTheme.corner(this@SettingsActivity, pal, 12f)
                    if (selected) {
                        setColor(pal.accent)
                    } else {
                        setColor(pal.surface)
                        setStroke(dp(1), pal.border)
                    }
                }
                setTextColor(if (selected) pal.onAccent else pal.text)
                setOnClickListener {
                    prefs.edit().putBoolean(UiTheme.KEY_UI_ROUND, round).apply()
                    recreate()
                }
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = if (round) dp(10) else 0
            })
        }
        styleCard.addView(styleRow)
        if (show(SECTION_APPEARANCE)) root.addView(styleCard, cardParams())

        // ---- 日志分割线 ----
        val divCard = card()
        divCard.addView(sectionTitle("日志分割线"))
        val switchRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        switchRow.addView(TextView(this).apply {
            text = "显示分割线"
            textSize = 14f
            setTextColor(pal.text)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            trackedTexts.add(TrackedText(this, primary = true))
        })
        val dividerSwitch = Switch(this).apply {
            isChecked = prefs.getBoolean(KEY_DIVIDER_ENABLED, true)
            thumbTintList = android.content.res.ColorStateList.valueOf(pal.accent)
            trackTintList = android.content.res.ColorStateList.valueOf(UiTheme.withAlpha(pal.accent, 80))
        }
        switchRow.addView(dividerSwitch)
        divCard.addView(switchRow)

        val colorLabel = TextView(this).apply {
            text = "分割线颜色"
            textSize = 14f
            setTextColor(pal.text)
            setPadding(0, dp(12), 0, dp(8))
            trackedTexts.add(TrackedText(this, primary = true))
        }
        divCard.addView(colorLabel)

        val swatchRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        divCard.addView(swatchRow)

        fun refreshEnabled() {
            val on = dividerSwitch.isChecked
            colorLabel.alpha = if (on) 1f else 0.35f
            swatchRow.alpha = if (on) 1f else 0.35f
            swatchRow.isEnabled = on
            for (i in 0 until swatchRow.childCount) swatchRow.getChildAt(i).isEnabled = on
        }

        fun renderSwatches() {
            swatchRow.removeAllViews()
            for ((name, hex) in DIVIDER_COLORS) {
                val selected = hex.equals(currentDividerColor, ignoreCase = true)
                val swatch = View(this).apply {
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(Color.parseColor(hex))
                        setStroke(dp(1), pal.border)
                        if (selected) setStroke(dp(3), pal.accent)
                    }
                    contentDescription = name
                    setOnClickListener {
                        currentDividerColor = hex
                        prefs.edit().putString(KEY_DIVIDER_COLOR, hex).apply()
                        renderSwatches()
                    }
                }
                swatchRow.addView(swatch, LinearLayout.LayoutParams(dp(34), dp(34)).apply {
                    setMargins(dp(5), dp(2), dp(5), dp(2))
                })
            }
            refreshEnabled()
        }
        renderSwatches()

        dividerSwitch.setOnCheckedChangeListener { _, isChecked ->
            prefs.edit().putBoolean(KEY_DIVIDER_ENABLED, isChecked).apply()
            refreshEnabled()
        }
        if (show(SECTION_APPEARANCE)) root.addView(divCard, cardParams())

        // ---- 待办通知（常驻通知栏待办集） ----
        if (show(SECTION_NOTIFY)) buildTodoSection()
        if (show(SECTION_NOTIFY)) buildPermissionSection()

        // ---- 采样记录（每天几笔 + 时段提醒，v2.6） ----
        if (show(SECTION_SAMPLE)) buildSampleSection()

        // ---- v2.7：主页按键布局 + 文件保存位置 ----
        if (show(SECTION_DOCK)) buildDockSection()
        if (show(SECTION_DATA)) buildStorageSection()

        // ---- 底部版本信息 ----
        root.addView(TextView(this).apply {
            text = "个人运行日志 v${BuildConfig.VERSION_NAME}"
            textSize = 12f
            setTextColor(pal.textSub)
            gravity = Gravity.CENTER
            trackedTexts.add(TrackedText(this, primary = false))
        }, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(24) })

        scroller = ScrollView(this).apply {
            addView(root)
            setBackgroundColor(pal.bg)
        }
        setContentView(scroller)
        window.statusBarColor = pal.bg
        WindowInsetsControllerCompat(window, window.decorView)
            .isAppearanceLightStatusBars = true   // 固定浅色界面，状态栏图标始终深色
    }

    private fun cardParams(): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(16) }

    private fun card(): LinearLayout {
        val bg = GradientDrawable().apply {
            cornerRadius = UiTheme.corner(this@SettingsActivity, pal, 16f)
            setColor(pal.surface)
        }
        trackedCards.add(bg)
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = bg
            setPadding(dp(16), dp(14), dp(16), dp(16))
        }
    }

    private fun sectionTitle(text: String): TextView = TextView(this).apply {
        this.text = text
        textSize = 15f
        setTextColor(pal.text)
        setTypeface(typeface, Typeface.BOLD)
        trackedTexts.add(TrackedText(this, primary = true))
    }

    /** 待办通知设置：常驻通知开关 + 选标签 + 排序方向 */
    private fun buildTodoSection() {
        val prefs = UiTheme.prefs(this)
        val card = card()
        card.addView(sectionTitle("待办通知"))
        // 一句灰色小字：这块术语最多（标签、通知栏、置顶），新用户最容易卡在这里
        card.addView(TextView(this).apply {
            text = "只认一个待办标签：那条日志里出现它，就收进「待办集」；带 ❗ 的自动置顶"
            textSize = 12f
            setTextColor(pal.textSub)
            setPadding(0, dp(6), 0, dp(2))
            trackedTexts.add(TrackedText(this, primary = false))
        })

        // ---- 常驻通知开关 ----
        val switchRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        switchRow.addView(TextView(this).apply {
            text = "常驻通知栏显示待办集"
            textSize = 14f
            setTextColor(pal.text)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            trackedTexts.add(TrackedText(this, primary = true))
        })
        val todoSwitch = Switch(this).apply {
            isChecked = prefs.getBoolean(KEY_TODO_ENABLED, false)
            thumbTintList = android.content.res.ColorStateList.valueOf(pal.accent)
            trackTintList = android.content.res.ColorStateList.valueOf(UiTheme.withAlpha(pal.accent, 80))
        }
        switchRow.addView(todoSwitch)
        card.addView(switchRow)

        // ---- 排序方向 ----
        val orderRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(12), 0, dp(6))
        }
        orderRow.addView(TextView(this).apply {
            text = "排序方向"
            textSize = 14f
            setTextColor(pal.text)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            trackedTexts.add(TrackedText(this, primary = true))
        })
        val newestFirst = prefs.getBoolean(KEY_TODO_ORDER, true)
        val orderNewBtn = TextView(this).apply {
            text = "新→旧"
            textSize = 13f
            setPadding(dp(14), dp(8), dp(14), dp(8))
            background = GradientDrawable().apply {
                cornerRadius = UiTheme.corner(this@SettingsActivity, pal, 10f)
                setColor(if (newestFirst) pal.accent else pal.surface)
                setStroke(dp(1), pal.border)
            }
            setTextColor(if (newestFirst) pal.onAccent else pal.text)
            setOnClickListener {
                prefs.edit().putBoolean(KEY_TODO_ORDER, true).apply()
                refreshTodoUi()
            }
        }
        val orderOldBtn = TextView(this).apply {
            text = "旧→新"
            textSize = 13f
            setPadding(dp(14), dp(8), dp(14), dp(8))
            background = GradientDrawable().apply {
                cornerRadius = UiTheme.corner(this@SettingsActivity, pal, 10f)
                setColor(if (!newestFirst) pal.accent else pal.surface)
                setStroke(dp(1), pal.border)
            }
            setTextColor(if (!newestFirst) pal.onAccent else pal.text)
            setOnClickListener {
                prefs.edit().putBoolean(KEY_TODO_ORDER, false).apply()
                refreshTodoUi()
            }
        }
        orderRow.addView(orderNewBtn)
        orderRow.addView(orderOldBtn)
        card.addView(orderRow)

        // ---- 待办标签（单选） ----
        val tagLabel = TextView(this).apply {
            text = "待办标签（点一下选中，再点取消）"
            textSize = 14f
            setTextColor(pal.text)
            setPadding(0, dp(12), 0, dp(8))
            trackedTexts.add(TrackedText(this, primary = true))
        }
        card.addView(tagLabel)

        val tagWrap = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        card.addView(tagWrap)

        fun renderTags() {
            tagWrap.removeAllViews()
            val allTags = loadAllTags().toMutableList()
            val selected = todoTag(prefs)
            // 选中的标签若已被删除，仍然列出来，免得「明明设了却看不到」
            if (selected.isNotEmpty() && !allTags.contains(selected)) allTags.add(0, selected)
            if (allTags.isEmpty()) {
                tagWrap.addView(TextView(this).apply {
                    text = "还没有标签。先在主界面 🏷 标签 里创建"
                    textSize = 12f
                    setTextColor(pal.textSub)
                    setPadding(dp(2), dp(8), dp(2), dp(8))
                })
                return
            }
            val flow = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
            }
            // 每行 3 个标签
            var row: LinearLayout? = null
            for ((i, tag) in allTags.withIndex()) {
                if (i % 3 == 0) {
                    row = LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL
                        setPadding(0, dp(3), 0, dp(3))
                    }
                    flow.addView(row)
                }
                val on = tag == selected
                val chip = TextView(this).apply {
                    text = tag
                    textSize = 13f
                    setPadding(dp(12), dp(8), dp(12), dp(8))
                    background = GradientDrawable().apply {
                        cornerRadius = UiTheme.corner(this@SettingsActivity, pal, 12f)
                        setColor(if (on) UiTheme.withAlpha(pal.accent, 30) else pal.surface)
                        setStroke(dp(1), if (on) pal.accent else pal.border)
                    }
                    setTextColor(if (on) pal.accent else pal.text)
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { setMargins(dp(4), 0, dp(4), 0) }
                    // 单选：点中的那个生效，再点一下取消
                    setOnClickListener {
                        prefs.edit().putString(KEY_TODO_TAG, if (on) "" else tag).apply()
                        // 通知栏开着的话立刻按新标签重算，不用等下次保存
                        if (TodoNotificationService.running) TodoNotificationService.refresh(this@SettingsActivity)
                        renderTags()
                    }
                }
                row?.addView(chip)
            }
            tagWrap.addView(flow)
        }
        renderTags()

        todoSwitch.setOnCheckedChangeListener { _, isChecked ->
            prefs.edit().putBoolean(KEY_TODO_ENABLED, isChecked).apply()
            refreshTodoUi()
        }

        root.addView(card, cardParams())
    }

    /**
     * 采样记录（v2.6）：
     *  · 一天几笔（2–6，默认 2 笔 = 12:00 / 21:00）；
     *  · 哪几个时段提醒（点时间胶囊改 HH:mm）；
     *  · 到点响不响 —— 关掉也保留通知栏常驻进度，只是不弹提醒。
     * 达标口径见 SampleStats：带时间戳且真有内容才算一笔，空条目不算。
     */
    private fun buildSampleSection() {
        val prefs = UiTheme.prefs(this)
        val card = card()
        card.addView(sectionTitle("采样记录"))
        card.addView(TextView(this).apply {
            text = "一天分几笔写：带时间戳、真写了内容才算一笔（空条目不算），晚补的也算当天"
            textSize = 12f
            setTextColor(pal.textSub)
            setPadding(0, dp(6), 0, dp(2))
            trackedTexts.add(TrackedText(this, primary = false))
        })

        val enabled = SamplePlan.isEnabled(prefs)

        fun switchRow(label: String, on: Boolean): Pair<LinearLayout, Switch> {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            row.addView(TextView(this).apply {
                text = label
                textSize = 14f
                setTextColor(pal.text)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                trackedTexts.add(TrackedText(this, primary = true))
            })
            val sw = Switch(this).apply {
                isChecked = on
                thumbTintList = android.content.res.ColorStateList.valueOf(pal.accent)
                trackTintList = android.content.res.ColorStateList.valueOf(UiTheme.withAlpha(pal.accent, 80))
            }
            row.addView(sw)
            return row to sw
        }

        val (mainRow, sampleSwitch) = switchRow("开启每日采样", enabled)
        card.addView(mainRow)

        // 关着的时候这几行压暗：能看懂有这些设置，但不误导「已经生效」
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            alpha = if (enabled) 1f else 0.45f
        }

        fun commit(newSlots: List<Int>) {
            SamplePlan.setSlots(prefs, newSlots)
            SampleReminder.refresh(this)
            recreate()
        }

        // ---- 每天几次 ----
        val countRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(12), 0, dp(4))
        }
        countRow.addView(TextView(this).apply {
            text = "每天记"
            textSize = 14f
            setTextColor(pal.text)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            trackedTexts.add(TrackedText(this, primary = true))
        })
        fun stepBtn(label: String, delta: Int): TextView = TextView(this).apply {
            text = label
            textSize = 16f
            gravity = Gravity.CENTER
            setTextColor(pal.accent)
            background = GradientDrawable().apply {
                cornerRadius = UiTheme.corner(this@SettingsActivity, pal, 10f)
                setColor(pal.surface)
                setStroke(dp(1), pal.border)
            }
            layoutParams = LinearLayout.LayoutParams(dp(36), dp(36))
            setOnClickListener {
                if (!SamplePlan.isEnabled(prefs)) return@setOnClickListener
                val cur = SamplePlan.slots(prefs)
                val next = (cur.size + delta).coerceIn(SamplePlan.MIN_COUNT, SamplePlan.MAX_COUNT)
                if (next == cur.size) return@setOnClickListener
                commit(SamplePlan.resizeSlots(cur, next))
            }
        }
        countRow.addView(stepBtn("−", -1))
        countRow.addView(TextView(this).apply {
            text = SamplePlan.target(prefs).toString()
            textSize = 15f
            setTextColor(pal.text)
            gravity = Gravity.CENTER
            setTypeface(typeface, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(dp(40), LinearLayout.LayoutParams.WRAP_CONTENT)
        })
        countRow.addView(stepBtn("＋", 1))
        countRow.addView(TextView(this).apply {
            text = "次"
            textSize = 14f
            setTextColor(pal.textSub)
            setPadding(dp(6), 0, 0, 0)
        })
        body.addView(countRow)

        // ---- 提醒时段 ----
        body.addView(TextView(this).apply {
            text = "提醒时段（点一下改时间）"
            textSize = 14f
            setTextColor(pal.text)
            setPadding(0, dp(10), 0, dp(8))
            trackedTexts.add(TrackedText(this, primary = true))
        })
        val slotRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        for ((i, minute) in SamplePlan.slots(prefs).withIndex()) {
            slotRow.addView(TextView(this).apply {
                text = SamplePlan.formatSlot(minute)
                textSize = 13f
                setPadding(dp(12), dp(8), dp(12), dp(8))
                background = GradientDrawable().apply {
                    cornerRadius = UiTheme.corner(this@SettingsActivity, pal, 12f)
                    setColor(UiTheme.withAlpha(pal.accent, 30))
                    setStroke(dp(1), pal.accent)
                }
                setTextColor(pal.accent)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { setMargins(0, 0, dp(8), 0) }
                setOnClickListener {
                    if (!SamplePlan.isEnabled(prefs)) return@setOnClickListener
                    TimePickerDialog(this@SettingsActivity, { _, h, m ->
                        val fresh = SamplePlan.slots(prefs).toMutableList()
                        if (i < fresh.size) fresh[i] = h * 60 + m
                        commit(fresh)
                    }, minute / 60, minute % 60, true).show()
                }
            })
        }
        body.addView(slotRow)

        // ---- 到点提醒开关 ----
        val (alertRow, alertSwitch) = switchRow("到点提醒（关掉只留常驻进度）", SamplePlan.alertEnabled(prefs))
        alertRow.setPadding(0, dp(16), 0, 0)
        body.addView(alertRow)

        body.addView(TextView(this).apply {
            text = "通知栏常驻「今日采样 1/2」：没凑够数字是红的。提醒里点「今天不记」当天就不再响"
            textSize = 12f
            setTextColor(pal.textSub)
            setPadding(0, dp(10), 0, 0)
            trackedTexts.add(TrackedText(this, primary = false))
        })

        card.addView(body)

        alertSwitch.setOnCheckedChangeListener { _, on ->
            prefs.edit().putBoolean(SamplePlan.KEY_ALERT, on).apply()
            SampleReminder.refresh(this)
        }

        sampleSwitch.setOnCheckedChangeListener { _, on ->
            if (on) {
                SamplePlan.enable(prefs, SamplePlan.today())
                SampleReminder.refresh(this)
                maybeAskNotifPermission()
            } else {
                prefs.edit().putBoolean(SamplePlan.KEY_ENABLED, false).apply()
                SampleReminder.refresh(this)
            }
            // 直接 recreate 会把系统权限弹窗怼掉，等它先浮上来
            window.decorView.postDelayed({ recreate() }, 250)
        }

        root.addView(card, cardParams())
    }

    /** Android 13+ 通知权限：采样通知是「常驻」的，没有权限等于白开 */
    private fun maybeAskNotifPermission() {
        if (android.os.Build.VERSION.SDK_INT < 33) return
        val granted = checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED
        if (granted) return
        requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 2002)
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        // 给了权限就把常驻进度补出来（之前没有权限，通知根本没发出去）
        if (requestCode == 2002) SampleReminder.refresh(this)
    }

    /** 设置变更后刷新（重建最简单干净） */
    private fun refreshTodoUi() {
        recreate()
    }

    // ---------- v2.7：主页按键布局 ----------

    private fun say(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }

    /** 设置卡片里的一行小字说明 */
    private fun infoLine(text: String): TextView = TextView(this).apply {
        this.text = text
        textSize = 12f
        setTextColor(pal.textSub)
        setPadding(0, dp(4), 0, dp(6))
        trackedTexts.add(TrackedText(this, primary = false))
    }

    private fun buildDockSection() {
        val c = card()
        c.addView(sectionTitle("主页按键布局"))
        c.addView(infoLine("底部第 1 格固定是字号胶囊（小｜中｜大），其余 4 格 + 右侧 3 格可以换成任何功能。主页上长按任意按钮也能直接改，选完立刻生效。"))
        c.addView(infoLine("被换下来的功能不会丢，19 项里随时能再摆回来；想清空某个位置就选「留空」。"))
        // bar0 是固定槽位，不列出来（列出来也换不掉，只会让人以为坏了）
        for (slot in HomeDock.EDITABLE_SLOTS) {
            val cur = HomeDock.slot(this, slot)
            val row = TextView(this).apply {
                text = "${HomeDock.slotName(slot)}   →   ${HomeDock.titleOf(cur)}"
                textSize = 14f
                setTextColor(pal.text)
                setPadding(dp(10), dp(11), dp(10), dp(11))
                background = GradientDrawable().apply {
                    cornerRadius = UiTheme.corner(this@SettingsActivity, pal, 10f)
                    setColor(pal.bg)
                    setStroke(dp(1), pal.border)
                }
                setOnClickListener { pickDockAction(slot) }
                trackedTexts.add(TrackedText(this, primary = true))
            }
            c.addView(row, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(6) })
        }
        c.addView(infoLine(if (HomeDock.isDefault(this)) "现在是出厂布局" else "已自定义，随时可以还原"))
        c.addView(Button(this).apply {
            text = "全部恢复默认"
            textSize = 13f
            setOnClickListener {
                HomeDock.reset(this@SettingsActivity)
                say("主页按键已恢复默认")
                recreate()
            }
        }, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(4) })
        root.addView(c, cardParams())
    }

    private fun pickDockAction(slot: String) {
        val cur = HomeDock.slot(this, slot)
        val titles = HomeDock.ACTIONS.map { "${it.face}   ${it.title}" }.toTypedArray()
        val checked = HomeDock.ACTIONS.indexOfFirst { it.id == cur }.coerceAtLeast(0)
        AlertDialog.Builder(this)
            .setTitle("${HomeDock.slotName(slot)} · 现在放的是「${HomeDock.titleOf(cur)}」")
            .setSingleChoiceItems(titles, checked) { dialog, which ->
                val picked = HomeDock.ACTIONS[which]
                HomeDock.assign(this@SettingsActivity, slot, picked.id)
                dialog.dismiss()
                say("${HomeDock.slotName(slot)} 换成「${picked.title}」")
                recreate()
            }
            .setNegativeButton("取消", null)
            .setNeutralButton("全部恢复默认") { _, _ ->
                HomeDock.reset(this@SettingsActivity)
                say("主页按键已恢复默认")
                recreate()
            }
            .show()
    }

    // ---------- v2.7：文件保存位置 ----------

    private fun buildStorageSection() {
        val c = card()
        c.addView(sectionTitle("文件保存位置"))
        c.addView(infoLine("主文档 log.html、标签、图片、AI 记忆、备份都在这一层。换位置时把现有文件复制过去，旧位置保留不删，方便自己核对。"))
        c.addView(TextView(this).apply {
            text = "当前目录：${Storage.root(this@SettingsActivity).absolutePath}"
            textSize = 12f
            setTextColor(pal.textSub)
            setPadding(0, dp(2), 0, dp(8))
            trackedTexts.add(TrackedText(this, primary = false))
        })
        for ((id, name, desc) in Storage.MODES) {
            val selected = id == Storage.mode(this)
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = GradientDrawable().apply {
                    cornerRadius = UiTheme.corner(this@SettingsActivity, pal, 10f)
                    setColor(pal.bg)
                    setStroke(dp(if (selected) 2 else 1), if (selected) pal.accent else pal.border)
                }
                setPadding(dp(12), dp(10), dp(12), dp(10))
                setOnClickListener { switchStorage(id) }
            }
            row.addView(TextView(this).apply {
                text = (if (selected) "● " else "○ ") + name
                textSize = 14f
                setTextColor(pal.text)
                setTypeface(typeface, if (selected) Typeface.BOLD else Typeface.NORMAL)
                trackedTexts.add(TrackedText(this, primary = true))
            })
            row.addView(TextView(this).apply {
                text = desc
                textSize = 12f
                setTextColor(pal.textSub)
                setPadding(0, dp(3), 0, 0)
                trackedTexts.add(TrackedText(this, primary = false))
            })
            c.addView(row, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(6) })
        }
        if (Storage.isFallback(this)) {
            c.addView(infoLine("⚠ 选的位置现在写不进去，已自动退回应用内部。授权或换个位置后可重试。"))
        }
        if (Storage.needsPermission(this, Storage.MODE_DOWNLOAD)) {
            c.addView(Button(this).apply {
                text = "去授权「所有文件访问」"
                textSize = 13f
                setOnClickListener {
                    if (!Storage.openPermissionPage(this@SettingsActivity)) say("这台机器没有该设置入口")
                }
            }, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) })
        }
        c.addView(infoLine("切到 Download/QuickLog 后，用文件管理器就能直接打开、重命名、移动或分享 log.html；卸载 App 也不会删。"))
        root.addView(c, cardParams())
    }

    /** 换位置：先确认能不能写、要不要授权，再后台复制文件 */
    private fun switchStorage(target: String) {
        if (target == Storage.mode(this)) {
            say("已经在这个位置了")
            return
        }
        if (Storage.needsPermission(this, target)) {
            AlertDialog.Builder(this)
                .setTitle("需要「所有文件访问」")
                .setMessage("写公共 Download 目录要先在系统设置里给本 App 开「所有文件访问」。开完回到这里再点一次即可。")
                .setPositiveButton("去授权") { _, _ ->
                    if (!Storage.openPermissionPage(this@SettingsActivity)) say("这台机器没有该设置入口")
                }
                .setNegativeButton("取消", null)
                .show()
            return
        }
        if (!Storage.canWrite(this, target)) {
            say("这个位置暂时写不进去")
            return
        }
        AlertDialog.Builder(this)
            .setTitle("把文件搬到 ${Storage.modeLabel(target)}？")
            .setMessage("主文档、标签、图片、备份会复制过去，旧位置保留一份；切换后主界面会重新读取。")
            .setPositiveButton("搬过去") { _, _ ->
                Thread {
                    val result = runCatching { Storage.migrate(this@SettingsActivity, target) }
                    runOnUiThread {
                        val n = result.getOrNull()
                        if (n == null) {
                            say("搬家失败：${result.exceptionOrNull()?.message}")
                        } else {
                            say("已搬 $n 个文件到 ${Storage.root(this@SettingsActivity).absolutePath}")
                            recreate()
                        }
                    }
                }.start()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    /** 从 tags.txt 读全部标签 */
    /**
     * v2.8：后台常驻的三项权限引导。
     *
     * 为什么放这里而不是启动就弹：三项都是「不授权也能用，只是体验差一点」，
     * 一上来就弹三个系统页，用户第一反应是把通知也一起关掉。
     * 全部跳系统页面由用户自己点，被拒就静默降级（不反复提示、不假装成功）。
     */
    private fun buildPermissionSection() {
        val c = card()
        c.addView(sectionTitle("后台常驻权限"))
        c.addView(infoLine("三项都不授权也能用。差别是：提醒可能晚十几分钟、切后台久了会被系统清掉、重启后常驻通知不会自己起来。MIUI / EMUI 上尤其要手动允许。"))

        fun row(label: String, hint: String, action: () -> Unit) {
            c.addView(TextView(this).apply {
                text = label
                textSize = 14f
                setTextColor(pal.text)
                setPadding(0, dp(10), 0, dp(2))
                trackedTexts.add(TrackedText(this, primary = true))
            })
            c.addView(infoLine(hint))
            c.addView(Button(this).apply {
                text = "去开启"
                textSize = 13f
                setOnClickListener { runCatching { action() } }
            }, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(2); bottomMargin = dp(4) })
        }

        row("① 精确闹钟", "有它采样提醒才准点；没有就退到「大概这个时间」") {
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
                startActivity(Intent(android.provider.Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, android.net.Uri.parse("package:$packageName")))
            } else {
                say("当前系统不需要单独授权")
            }
        }

        row("② 电池优化白名单", "关掉优化，切后台才不容易被清") {
            @Suppress("BatteryLife")
            startActivity(Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, android.net.Uri.parse("package:$packageName")))
        }

        row("③ 自启动 / 后台弹出", "MIUI 等系统在这页；允许后重启才会自动恢复常驻") {
            startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.parse("package:$packageName")))
        }

        root.addView(c, cardParams())
    }

    private fun loadAllTags(): List<String> {        val f = Storage.tagsFile(this)
        return if (f.exists()) f.readLines().filter { it.isNotBlank() } else emptyList()
    }

    override fun finish() {
        super.finish()
        overridePendingTransition(R.anim.slide_in_left, R.anim.slide_out_right)
    }
}
