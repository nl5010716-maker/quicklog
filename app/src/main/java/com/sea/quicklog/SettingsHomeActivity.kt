package com.sea.quicklog

import android.content.Intent
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity

/**
 * 设置首页（v2.8）：五个分类入口。
 *
 * 为什么拆：原来的 `SettingsActivity` 808 行、一张长页面上摞 6 张卡，
 * 加任何一项都要在长文件里找位置，改错了也看不清影响面。
 * 现在进来先选分类，每一页只关心自己的事。
 *
 * 兼容：`SettingsActivity` 不传 `EXTRA_SECTION` 时仍然显示全部 ——
 * 别处（抽屉里的「⚙ 设置」、主页按键、通知）旧调用不会断。
 */
class SettingsHomeActivity : AppCompatActivity() {

    private lateinit var pal: UiTheme.Palette

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        supportActionBar?.hide()
        pal = UiTheme.palette(this)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(24), dp(20), dp(20))
            setBackgroundColor(pal.bg)
        }

        root.addView(TextView(this).apply {
            text = "设置"
            textSize = 22f
            setTextColor(pal.text)
            setTypeface(typeface, Typeface.BOLD)
        })

        val hints = mapOf(
            SettingsActivity.SECTION_APPEARANCE to "主题色 · 圆润/方正 · 日志分割线",
            SettingsActivity.SECTION_DOCK to "底部 5 格 + 右侧 3 格放什么",
            SettingsActivity.SECTION_NOTIFY to "待办标签 · 排序 · 常驻通知 · 后台权限",
            SettingsActivity.SECTION_DATA to "文件保存位置 · 备份与恢复 · 导出",
            SettingsActivity.SECTION_SAMPLE to "一天几笔 · 提醒时段 · 成长"
        )

        for ((section, title) in SettingsActivity.SECTION_TITLES) {
            root.addView(TextView(this).apply {
                text = title
                textSize = 16f
                setTextColor(pal.text)
                setTypeface(typeface, Typeface.BOLD)
                setPadding(dp(14), dp(14), dp(14), dp(2))
                background = GradientDrawable().apply {
                    cornerRadius = UiTheme.corner(this@SettingsHomeActivity, pal, 14f)
                    setColor(pal.surface)
                    setStroke(dp(1), pal.border)
                }
                setOnClickListener {
                    startActivity(Intent(this@SettingsHomeActivity, SettingsActivity::class.java).apply {
                        putExtra(SettingsActivity.EXTRA_SECTION, section)
                    })
                    overridePendingTransition(R.anim.slide_in_right, R.anim.slide_out_left)
                }
            }, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(10) })

            root.addView(TextView(this).apply {
                text = hints[section].orEmpty()
                textSize = 12f
                setTextColor(pal.textSub)
                setPadding(dp(14), dp(2), dp(14), dp(10))
            })
        }

        root.addView(TextView(this).apply {
            text = "个人运行日志 v${BuildConfig.VERSION_NAME}"
            textSize = 12f
            setTextColor(pal.textSub)
            setPadding(0, dp(24), 0, 0)
        })

        setContentView(ScrollView(this).apply {
            addView(root)
            setBackgroundColor(pal.bg)
        })
    }
}
