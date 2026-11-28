package com.sea.quicklog

import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.widget.Button
import android.widget.GridLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowInsetsControllerCompat
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

/**
 * 日历界面 —— 月视图直观看日志分布。
 *
 * v2.6 起多两件事：
 *  · 每格按「当天真正写了几笔」上 5 档深浅底色（空条目不计数），凑够采样次数的日子加主题色描边；
 *  · 下面加一张「采样成长」卡：累计达标天数、每 5 天一组、还差几天到下一组。
 * 打开定位当月；今天用主题色描边标识；点有记录的日期 → 回主界面定位到当天。
 */
class CalendarActivity : AppCompatActivity() {

    private lateinit var monthLabel: TextView
    private lateinit var grid: GridLayout
    private lateinit var todayLabel: TextView
    private lateinit var pal: UiTheme.Palette

    private val prefs get() = UiTheme.prefs(this)

    /** 有记录的日期：yyyy-MM-dd -> 当天有效条数 */
    private val recordDays = LinkedHashMap<String, Int>()

    private val shown = Calendar.getInstance() // 当前显示的月份（day 字段无意义）

    /** 5 档热度对应的 accent 透明度：1 笔 / 2 笔 / 3 笔 / 4 笔 / 5 笔以上 */
    private val heatAlphas = intArrayOf(32, 64, 98, 132, 172)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        supportActionBar?.hide()
        pal = UiTheme.palette(this)

        loadRecordDays()
        buildUi()
        renderMonth(animate = false)
    }

    private fun readLog(): String = try {
        val f = Storage.logFile(this)
        if (f.exists()) f.readText() else ""
    } catch (e: Exception) {
        ""
    }

    /** 统计每天的有效条数（SampleStats 已经把空条目滤掉了） */
    private fun loadRecordDays() {
        recordDays.clear()
        recordDays.putAll(SampleStats.counts(readLog()))
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(20), dp(16), dp(24))
            setBackgroundColor(pal.bg)
        }

        // 顶部：标题 + 回到今天
        val topRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        topRow.addView(TextView(this).apply {
            text = "日历"
            textSize = 22f
            setTextColor(pal.text)
            setTypeface(typeface, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        topRow.addView(Button(this).apply {
            text = "回到今天"
            textSize = 13f
            UiTheme.styleToolButton(this@CalendarActivity, this, pal)
            setOnClickListener {
                val now = Calendar.getInstance()
                if (shown.get(Calendar.YEAR) != now.get(Calendar.YEAR) ||
                    shown.get(Calendar.MONTH) != now.get(Calendar.MONTH)
                ) {
                    shown.timeInMillis = now.timeInMillis
                    renderMonth(animate = true)
                }
            }
        })
        root.addView(topRow)

        // 今天信息行
        todayLabel = TextView(this).apply {
            textSize = 13f
            setTextColor(pal.textSub)
            setPadding(dp(2), dp(4), 0, dp(10))
        }
        root.addView(todayLabel)

        // 月份卡片
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = UiTheme.panelBg(this@CalendarActivity, pal, 16f, allCorners = true)
            setPadding(dp(12), dp(10), dp(12), dp(16))
        }
        root.addView(card)

        // 月份切换行：‹ 2026年10月 ›
        val navRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val prevBtn = Button(this).apply {
            text = "‹"
            textSize = 20f
            setTextColor(pal.accent)
            setBackgroundColor(Color.TRANSPARENT)
            setOnClickListener { shiftMonth(-1) }
        }
        val nextBtn = Button(this).apply {
            text = "›"
            textSize = 20f
            setTextColor(pal.accent)
            setBackgroundColor(Color.TRANSPARENT)
            setOnClickListener { shiftMonth(1) }
        }
        monthLabel = TextView(this).apply {
            textSize = 16f
            setTextColor(pal.text)
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
        }
        navRow.addView(prevBtn, LinearLayout.LayoutParams(dp(48), dp(44)))
        navRow.addView(monthLabel, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        navRow.addView(nextBtn, LinearLayout.LayoutParams(dp(48), dp(44)))
        card.addView(navRow)

        // 星期头（周一开头，贴合国内习惯）
        val weekRow = GridLayout(this).apply { columnCount = 7 }
        for (w in arrayOf("一", "二", "三", "四", "五", "六", "日")) {
            weekRow.addView(TextView(this).apply {
                text = w
                textSize = 12f
                setTextColor(pal.textSub)
                gravity = Gravity.CENTER
            }, cellParams(dp(32)))
        }
        card.addView(weekRow)

        grid = GridLayout(this).apply {
            columnCount = 7
            setPadding(0, dp(6), 0, 0)
        }
        card.addView(grid)

        // 采样成长卡
        root.addView(buildGrowthCard(), LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(16) })

        // 图例：越深记得越多
        root.addView(buildLegend(), LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(12) })

        setContentView(ScrollView(this).apply {
            addView(root)
            setBackgroundColor(pal.bg)
        })

        window.statusBarColor = pal.bg
        WindowInsetsControllerCompat(window, window.decorView)
            .isAppearanceLightStatusBars = true

        val today = SimpleDateFormat("yyyy年M月d日 EEEE", Locale.CHINA).format(Calendar.getInstance().time)
        val target = SamplePlan.target(prefs)
        val todayCount = recordDays[SamplePlan.today()] ?: 0
        todayLabel.text = if (SamplePlan.isEnabled(prefs)) {
            "今天是 $today · 采样 $todayCount/$target 笔"
        } else {
            "今天是 $today"
        }
    }

    private fun cellParams(heightPx: Int): GridLayout.LayoutParams {
        val p = GridLayout.LayoutParams()
        p.width = 0
        p.height = heightPx
        p.columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f)
        p.setMargins(dp(2), dp(2), dp(2), dp(2))
        return p
    }

    private fun shiftMonth(delta: Int) {
        shown.add(Calendar.MONTH, delta)
        renderMonth(animate = true, fromRight = delta > 0)
    }

    /** 单格底色：当天笔数 → 5 档 alpha；0 笔返回 0（不上色） */
    private fun heatAlpha(count: Int): Int =
        if (count <= 0) 0 else heatAlphas[count.coerceIn(1, heatAlphas.size) - 1]

    /** 底色深浅到一定程度后改白字（黑主题色下尤其明显），否则用正文色 */
    private fun textOnHeat(alpha: Int): Int {
        if (alpha <= 0) return pal.text
        val a = alpha / 255f
        val r = Color.red(pal.accent) * a + 255 * (1 - a)
        val g = Color.green(pal.accent) * a + 255 * (1 - a)
        val b = Color.blue(pal.accent) * a + 255 * (1 - a)
        val lum = (0.299 * r + 0.587 * g + 0.114 * b) / 255.0
        return if (lum < 0.6) Color.WHITE else pal.text
    }

    private fun renderMonth(animate: Boolean, fromRight: Boolean = true) {
        monthLabel.text = "${shown.get(Calendar.YEAR)}年${shown.get(Calendar.MONTH) + 1}月"
        grid.removeAllViews()

        val cal = shown.clone() as Calendar
        cal.set(Calendar.DAY_OF_MONTH, 1)
        // 周一开头：Calendar.SUNDAY=1 ... 转成 0(周一)..6(周日)
        val leadBlanks = (cal.get(Calendar.DAY_OF_WEEK) + 5) % 7
        val daysInMonth = cal.getActualMaximum(Calendar.DAY_OF_MONTH)

        val now = Calendar.getInstance()
        val isThisMonth = now.get(Calendar.YEAR) == shown.get(Calendar.YEAR) &&
            now.get(Calendar.MONTH) == shown.get(Calendar.MONTH)
        val todayNum = now.get(Calendar.DAY_OF_MONTH)
        val target = SamplePlan.target(prefs)

        val cellH = dp(44)
        repeat(leadBlanks) {
            grid.addView(View(this), cellParams(cellH))
        }

        for (day in 1..daysInMonth) {
            val dateStr = String.format(
                Locale.US, "%04d-%02d-%02d",
                shown.get(Calendar.YEAR), shown.get(Calendar.MONTH) + 1, day
            )
            val count = recordDays[dateStr] ?: 0
            val isToday = isThisMonth && day == todayNum
            val reached = count >= target && target > 0
            val alpha = heatAlpha(count)

            val cell = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
            }
            val num = TextView(this).apply {
                text = day.toString()
                textSize = 14f
                gravity = Gravity.CENTER
                background = GradientDrawable().apply {
                    cornerRadius = UiTheme.corner(this@CalendarActivity, pal, 9f)
                    if (alpha > 0) setColor(UiTheme.withAlpha(pal.accent, alpha))
                    // 达标日描边；今天永远描边（两者都有时以今天为优先）
                    if (reached || isToday) {
                        setStroke(dp(1).coerceAtLeast(1), if (isToday) pal.accent else UiTheme.withAlpha(pal.accent, 170))
                    }
                }
                when {
                    isToday -> {
                        setTextColor(if (alpha > 0) textOnHeat(alpha) else pal.accent)
                        setTypeface(typeface, Typeface.BOLD)
                    }
                    count > 0 -> setTextColor(textOnHeat(alpha))
                    else -> setTextColor(UiTheme.withAlpha(pal.textSub, 110))
                }
            }
            cell.addView(num, LinearLayout.LayoutParams(dp(30), dp(30)))

            cell.setOnClickListener { v ->
                if (count > 0) {
                    // 按压小回弹，再带日期回主界面
                    v.animate().scaleX(0.88f).scaleY(0.88f).setDuration(70).withEndAction {
                        v.animate().scaleX(1f).scaleY(1f).setDuration(110).withEndAction {
                            setResult(RESULT_OK, Intent().putExtra("date", dateStr))
                            finish()
                        }.start()
                    }.start()
                } else {
                    Toast.makeText(this, "这一天没有记录", Toast.LENGTH_SHORT).show()
                }
            }
            grid.addView(cell, cellParams(cellH))
        }

        if (animate) {
            // 整月淡入 + 轻滑，切月丝滑不突兀
            grid.alpha = 0f
            grid.translationX = (if (fromRight) 1 else -1) * dp(28).toFloat()
            grid.animate()
                .alpha(1f)
                .translationX(0f)
                .setDuration(200)
                .setInterpolator(DecelerateInterpolator())
                .start()
        }
    }

    /**
     * 采样成长卡：把「每天记」变成看得见的积累。
     * 只统计开启采样之后的日子（之前的日志不算，免得一开就白送 20 组）。
     */
    private fun buildGrowthCard(): LinearLayout {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = UiTheme.panelBg(this@CalendarActivity, pal, 16f, allCorners = true)
            setPadding(dp(14), dp(12), dp(14), dp(14))
        }
        card.addView(TextView(this).apply {
            text = "采样成长"
            textSize = 15f
            setTextColor(pal.text)
            setTypeface(typeface, Typeface.BOLD)
        })

        val enabled = SamplePlan.isEnabled(prefs)
        val target = SamplePlan.target(prefs)
        val start = SamplePlan.startDay(prefs)

        if (!enabled) {
            card.addView(TextView(this).apply {
                text = "还没开启。设置 → 采样记录 里定个节奏：一天几笔、几点提醒。"
                textSize = 13f
                setTextColor(pal.textSub)
                setPadding(0, dp(8), 0, 0)
            })
            return card
        }

        val doneDays = SampleStats.doneDays(readLog(), target, start).size
        val batches = doneDays / SamplePlan.BATCH
        val rest = doneDays % SamplePlan.BATCH

        card.addView(TextView(this).apply {
            // v2.8：加上「本组 x/5」—— 用户原话「5 天累积」，进度要看得见
            text = if (doneDays == 0) "从今天开始：凑够 $target 笔就算一天"
            else "累计 $doneDays 天达标 · 已解锁 $batches 组 · 本组 $rest/${SamplePlan.BATCH}"
            textSize = 13f
            setTextColor(pal.textSub)
            setPadding(0, dp(8), 0, dp(10))
        })

        // 本组进度：5 个小方块，凑满一组就弹一次庆祝
        val bar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val filled = if (rest == 0 && doneDays > 0) SamplePlan.BATCH else rest
        for (i in 1..SamplePlan.BATCH) {
            val on = i <= filled
            bar.addView(TextView(this).apply {
                text = if (on) "✓" else ""
                textSize = 11f
                gravity = Gravity.CENTER
                setTextColor(pal.onAccent)
                background = GradientDrawable().apply {
                    cornerRadius = UiTheme.corner(this@CalendarActivity, pal, 8f)
                    setColor(if (on) pal.accent else Color.TRANSPARENT)
                    setStroke(dp(1), if (on) pal.accent else pal.border)
                }
                layoutParams = LinearLayout.LayoutParams(dp(30), dp(30)).apply {
                    setMargins(0, 0, dp(6), 0)
                }
            })
        }
        card.addView(bar)

        card.addView(TextView(this).apply {
            text = if (rest == 0 && doneDays > 0) "这一组满了，再记 5 天解锁下一组"
            else "距下一组还差 ${SamplePlan.BATCH - rest} 天 · 不用连续，想补就补"
            textSize = 12f
            setTextColor(pal.textSub)
            setPadding(0, dp(10), 0, 0)
        })

        // 已解锁的组：一行最多 3 个，多出来的往下排
        if (batches > 0) {
            val show = minOf(batches, 9)
            var row: LinearLayout? = null
            for (i in 1..show) {
                if ((i - 1) % 3 == 0) {
                    row = LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL
                        setPadding(0, dp(8), 0, 0)
                    }
                    card.addView(row)
                }
                row?.addView(TextView(this).apply {
                    text = "🎉 第 $i 组"
                    textSize = 12f
                    setPadding(dp(10), dp(6), dp(10), dp(6))
                    setTextColor(pal.accent)
                    background = GradientDrawable().apply {
                        cornerRadius = UiTheme.corner(this@CalendarActivity, pal, 10f)
                        setColor(UiTheme.withAlpha(pal.accent, 30))
                    }
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { setMargins(0, 0, dp(8), 0) }
                })
            }
            if (batches > show) {
                card.addView(TextView(this).apply {
                    text = "…… 还有 ${batches - show} 组"
                    textSize = 12f
                    setTextColor(pal.textSub)
                    setPadding(0, dp(6), 0, 0)
                })
            }
        }
        return card
    }

    /** 图例：一条渐深的小色带，告诉用户「颜色越深记得越多」 */
    private fun buildLegend(): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        row.addView(TextView(this).apply {
            text = "少"
            textSize = 11f
            setTextColor(pal.textSub)
            setPadding(0, 0, dp(6), 0)
        })
        for (a in heatAlphas) {
            row.addView(View(this).apply {
                background = GradientDrawable().apply {
                    cornerRadius = UiTheme.corner(this@CalendarActivity, pal, 4f)
                    setColor(UiTheme.withAlpha(pal.accent, a))
                }
                layoutParams = LinearLayout.LayoutParams(dp(18), dp(12)).apply {
                    setMargins(0, 0, dp(4), 0)
                }
            })
        }
        row.addView(TextView(this).apply {
            text = "多 · 带框=达标"
            textSize = 11f
            setTextColor(pal.textSub)
            setPadding(dp(4), 0, 0, 0)
        })
        return row
    }

    override fun finish() {
        super.finish()
        overridePendingTransition(R.anim.slide_in_left, R.anim.slide_out_right)
    }
}
