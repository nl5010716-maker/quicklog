package com.sea.quicklog

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * 「成长记录」面板（v2.9）：主页第①页（左）——**直接就是内容**，不是一排入口按钮。
 *
 * 用户原话：「不要这样列出来几项，那我还不如直接点菜单打开呢」。
 * 所以这一页把原来日历页里的「采样成长」整块搬过来，再做密一点：
 *  - 今日进度（1/2 笔）
 *  - 累计达标天数 / 已解锁组 / 本组进度 5 格
 *  - 最近 14 天的格子（按当天真写了几笔上深浅）
 *  - 一行「打开完整日历」，想看月视图再点
 */
class GrowthPanel @JvmOverloads constructor(
    context: Context,
    /** 点「打开完整日历」时回调（宿主去 startActivity） */
    private val onOpenCalendar: (() -> Unit)? = null
) : LinearLayout(context) {

    private lateinit var pal: UiTheme.Palette
    private lateinit var content: LinearLayout
    private var inited = false

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    fun initPanel() {
        if (inited) return
        inited = true
        pal = UiTheme.palette(context)
        orientation = VERTICAL
        setBackgroundColor(pal.bg)

        val scroll = ScrollView(context).apply { isFillViewport = true }
        content = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(16))
        }
        scroll.addView(content, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(scroll, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        refresh()
    }

    /** 每次切到这一页调一次，数字跟着最新日志走 */
    fun refresh() {
        if (!inited) return
        content.removeAllViews()
        val prefs = SamplePlan.prefs(context)

        content.addView(TextView(context).apply {
            text = "成长记录"
            textSize = 20f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(pal.text)
        })

        val html = runCatching {
            val f: File = Storage.logFile(context)
            if (f.exists()) f.readText() else ""
        }.getOrDefault("")

        val enabled = SamplePlan.isEnabled(prefs)
        val target = SamplePlan.target(prefs)
        val counts = SampleStats.counts(html)
        val today = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
        val todayCount = counts[today] ?: 0

        // ---- 今日进度 ----
        addCard {
            addView(kv("今天", if (enabled) "已记 $todayCount / $target 笔" else "还没开启采样"))
            addView(
                if (enabled && todayCount >= target) "今天达标 ✓ 收工"
                else if (enabled) "再记 ${(target - todayCount).coerceAtLeast(0)} 笔就够"
                else "去「设置 → 采样记录」定一天几笔",
                pal.textSub
            )
        }

        // ---- 累计 / 本组 ----
        val start = SamplePlan.startDay(prefs)
        val doneDays = if (enabled) SampleStats.doneDays(html, target, start).size else 0
        val batches = doneDays / SamplePlan.BATCH
        val rest = doneDays % SamplePlan.BATCH

        addCard {
            addView("累计 $doneDays 天达标 · 已解锁 $batches 组", pal.text)
            // 5 格本组进度
            val bar = LinearLayout(context).apply {
                orientation = HORIZONTAL
                setPadding(0, dp(8), 0, dp(2))
            }
            val filled = if (rest == 0 && doneDays > 0) SamplePlan.BATCH else rest
            for (i in 1..SamplePlan.BATCH) {
                val on = i <= filled
                bar.addView(TextView(context).apply {
                    text = if (on) "✓" else ""
                    textSize = 12f
                    gravity = Gravity.CENTER
                    setTextColor(pal.onAccent)
                    background = GradientDrawable().apply {
                        cornerRadius = UiTheme.corner(context, pal, 8f)
                        setColor(if (on) pal.accent else Color.TRANSPARENT)
                        if (!on) setStroke(dp(1), pal.border)
                    }
                }, LinearLayout.LayoutParams(0, dp(28), 1f).apply { marginEnd = dp(5) })
            }
            addView(bar)
            addView("本组 $rest/${SamplePlan.BATCH}（满 ${SamplePlan.BATCH} 天解锁一组）", pal.textSub)
        }

        // ---- 最近 14 天 ----
        addCard {
            addView("最近 14 天", pal.text)
            val row = LinearLayout(context).apply {
                orientation = HORIZONTAL
                setPadding(0, dp(8), 0, dp(2))
            }
            val cal = Calendar.getInstance()
            val days = ArrayList<String>()
            for (i in 13 downTo 0) {
                val c = cal.clone() as Calendar
                c.add(Calendar.DAY_OF_YEAR, -i)
                days.add(SimpleDateFormat("yyyy-MM-dd", Locale.US).format(c.time))
            }
            for (d in days) {
                val n = counts[d] ?: 0
                val filled = when {
                    n == 0 -> 0f
                    target <= 1 -> 0.75f
                    else -> (0.25f + 0.75f * (n.toFloat() / target)).coerceAtMost(1f)
                }
                row.addView(View(context).apply {
                    background = GradientDrawable().apply {
                        cornerRadius = UiTheme.corner(context, pal, 6f)
                        setColor(if (filled == 0f) pal.bg else UiTheme.withAlpha(pal.accent, (filled * 255).toInt()))
                        setStroke(dp(1), pal.border)
                    }
                }, LinearLayout.LayoutParams(0, dp(26), 1f).apply { marginEnd = dp(4) })
            }
            addView(row)
            addView("每格一天，越深写得越多；空的是没记", pal.textSub)
        }

        // ---- 打开完整日历（一行文字链，不是功能列表） ----
        content.addView(TextView(context).apply {
            text = "查看完整月历 ›"
            textSize = 13f
            setTextColor(pal.accent)
            setPadding(0, dp(14), 0, dp(6))
            setOnClickListener { onOpenCalendar?.invoke() }
        })

        content.addView(TextView(context).apply {
            text = "记录不是给别人看的，是让你知道这一天没白过。"
            textSize = 11f
            setTextColor(pal.textSub)
            setPadding(0, dp(16), 0, 0)
        })
    }

    // ---- 小工具 ----

    /**
     * 一张卡：**只负责造好、不负责挂上去**。
     *
     * v2.9.0 的崩溃就是这里：这个方法内部 `content.addView(card)` 挂了一次，
     * 调用处又 `content.addView(sectionCard{...})` 挂了第二次 ——
     * 同一个 View 二次 addView → `IllegalStateException: The specified child already has a parent`
     * → 一进主页就闪退。现在只返回，挂载由调用处做一次。
     */
    private fun sectionCard(build: LinearLayout.() -> Unit): LinearLayout {
        val card = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = GradientDrawable().apply {
                cornerRadius = UiTheme.corner(context, pal, 14f)
                setColor(pal.surface)
                setStroke(dp(1), pal.border)
            }
        }
        card.build()
        return card
    }

    private fun addCard(build: LinearLayout.() -> Unit) {
        content.addView(
            sectionCard(build),
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) }
        )
    }

    private fun LinearLayout.addView(text: String, color: Int) {
        addView(TextView(context).apply {
            this.text = text
            textSize = 13f
            setTextColor(color)
            setPadding(0, dp(4), 0, 0)
        })
    }

    private fun LinearLayout.kv(label: String, value: String): View =
        TextView(context).apply {
            text = "$label：$value"
            textSize = 15f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(pal.text)
        }
}
