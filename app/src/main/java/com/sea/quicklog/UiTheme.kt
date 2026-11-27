package com.sea.quicklog

import android.content.Context
import android.content.SharedPreferences
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.widget.Button

/**
 * 全局界面主题引擎：主题色（蓝/黑/粉/天蓝）× 圆润·方正。
 * 三个界面（主界面/设置/日历）统一从这里取色，保证改一处全局跟随。
 * 所有偏好存 SharedPreferences（quicklog_prefs），键名见 companion。
 *
 * 注：深色模式（v2.1 引入）已按用户要求整体删除 —— 它只在原生界面生效、
 * 编辑器文档背景一直没跟着变，属于「半残」功能，留着只会让人困惑。
 */
object UiTheme {

    const val PREFS = "quicklog_prefs"
    const val KEY_THEME_COLOR = "theme_color"   // blue / black / pink / sky
    const val KEY_UI_ROUND = "ui_round"         // 默认 true（圆润）

    /** 主题色：key → (显示名, 色值)。四种颜色配白字都清晰 */
    val THEME_COLORS = linkedMapOf(
        "blue" to ("蓝色" to "#3B82F6"),
        "black" to ("黑色" to "#2B2B2E"),
        "pink" to ("粉色" to "#EC6A9C"),
        "sky" to ("天蓝" to "#0EA5E9")
    )

    /** 一套完整的界面配色（固定浅色系） */
    class Palette(val accent: Int, val round: Boolean) {
        val bg = Color.parseColor("#F6F7F9")
        val surface = Color.WHITE
        val editorBg = Color.WHITE
        val text = Color.parseColor("#1A1A1A")
        val textSub = Color.parseColor("#9AA0A6")
        val border = Color.parseColor("#DFE1E6")

        /** 按钮压在主题色上的文字色：底色浅就用黑字，深就用白字，保证哪个主题都清楚 */
        val onAccent: Int =
            if (isLightColor(accent)) Color.parseColor("#1A1A1A") else Color.WHITE
    }

    /** 感知亮度 > 0.62 视为浅色底（此时白字会看不清，该换黑字） */
    fun isLightColor(c: Int): Boolean {
        val lum = (0.299 * Color.red(c) + 0.587 * Color.green(c) + 0.114 * Color.blue(c)) / 255.0
        return lum > 0.62
    }

    fun prefs(c: Context): SharedPreferences =
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun palette(c: Context): Palette {
        val p = prefs(c)
        val key = p.getString(KEY_THEME_COLOR, "blue") ?: "blue"
        val accentHex = (THEME_COLORS[key] ?: THEME_COLORS.getValue("blue")).second
        return Palette(
            accent = Color.parseColor(accentHex),
            round = p.getBoolean(KEY_UI_ROUND, true)
        )
    }

    private fun dpF(c: Context, v: Float) = v * c.resources.displayMetrics.density

    /** 圆角半径：圆润模式全圆角，方正模式收敛为小圆角（保留一点亲和力） */
    fun corner(c: Context, pal: Palette, base: Float): Float =
        dpF(c, if (pal.round) base else base * 0.3f)

    fun withAlpha(color: Int, alpha: Int): Int =
        Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color))

    /** 工具按钮背景：激活=主题色实心，按下=主题色淡底，常态=面板色+细边框（质感来源） */
    fun toolButtonBg(c: Context, pal: Palette): StateListDrawable {
        val r = corner(c, pal, 10f)
        val strokeW = dpF(c, 1f).toInt().coerceAtLeast(1)
        fun shape(fill: Int, stroke: Int?): GradientDrawable = GradientDrawable().apply {
            cornerRadius = r
            setColor(fill)
            if (stroke != null) setStroke(strokeW, stroke)
        }
        val d = StateListDrawable()
        d.addState(intArrayOf(android.R.attr.state_activated), shape(pal.accent, null))
        d.addState(intArrayOf(android.R.attr.state_pressed), shape(withAlpha(pal.accent, 40), null))
        d.addState(intArrayOf(), shape(pal.surface, pal.border))
        return d
    }

    fun toolButtonColors(pal: Palette): ColorStateList = ColorStateList(
        arrayOf(intArrayOf(android.R.attr.state_activated), intArrayOf()),
        intArrayOf(pal.onAccent, pal.text)
    )

    fun styleToolButton(c: Context, b: Button, pal: Palette) {
        b.background = toolButtonBg(c, pal)
        b.setTextColor(toolButtonColors(pal))
    }

    /** 主按钮（log新日志）：主题色实心大圆角，按下略暗 */
    fun primaryButtonBg(c: Context, pal: Palette): StateListDrawable {
        val r = corner(c, pal, 14f)
        fun shape(fill: Int) = GradientDrawable().apply {
            cornerRadius = r
            setColor(fill)
        }
        val d = StateListDrawable()
        d.addState(intArrayOf(android.R.attr.state_pressed), shape(withAlpha(pal.accent, 180)))
        d.addState(intArrayOf(), shape(pal.accent))
        return d
    }

    /** 抽屉/卡片面板背景：只圆顶部或四角全圆 */
    fun panelBg(c: Context, pal: Palette, radius: Float, allCorners: Boolean = false): GradientDrawable {
        val r = corner(c, pal, radius)
        return GradientDrawable().apply {
            setColor(pal.surface)
            cornerRadii = if (allCorners) {
                floatArrayOf(r, r, r, r, r, r, r, r)
            } else {
                floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
            }
        }
    }
}
