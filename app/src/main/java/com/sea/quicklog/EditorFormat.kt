package com.sea.quicklog

import android.content.Context

/**
 * 字号 / 字色的「粘性记忆」（v2.8）。
 *
 * 用户原话：「不记忆，和字号一样，换行之后虽然还会显示前面用的字体状态，
 * 但是输出又会变回中+黑色」—— 两个毛病合起来是同一件事：格式状态没地方存。
 *
 * 这里只负责**持久化**和**档位映射**，真正把格式贴回光标上的是
 * `rich_editor.js` 的 `RE.applySticky()`（见那边的注释）。
 *
 * 三个档位保持 v2.7.1 定的真实像素（style.css 里 `font[size=2/4/6]`）：
 * 小 14px / 中 18px / 大 30px。
 * 「中」= 18px 比"完全没设过字号"的 17px 大 1px，所以点它回不到无格式状态 ——
 * 用户已明确接受（「为什么要这个复位呢，我手动就行了，全局记住」）。
 */
object EditorFormat {

    /** prefs 键（挂在 [UiTheme.PREFS] = quicklog_prefs 下） */
    const val KEY_SIZE_STEP = "fmt_size_step"
    const val KEY_FORE_COLOR = "fmt_fore_color"

    /** `<font size>` 档位：2 / 4 / 6 → 14 / 18 / 30px */
    val SIZES = intArrayOf(2, 4, 6)
    /** 对应的真实像素，必须与 style.css 的 `#editor font[size]` 一致 */
    val PIXELS = intArrayOf(14, 18, 30)
    val LABELS = arrayOf("小", "中", "大")

    const val DEFAULT_STEP = 1
    const val DEFAULT_COLOR = "#1A1A1A"

    /** 8 色色板（用户确认不扩到 12 色、不加取色器） */
    val COLORS = arrayOf(
        "#1A1A1A", "#8E8E93", "#FF3B30", "#FF9500",
        "#34C759", "#007AFF", "#5856D6", "#AF52DE"
    )

    private val HEX = Regex("^#[0-9A-F]{6}$")

    /** 越界一律落回「中」——老配置/脏数据不能让编辑器崩在 setFontSize 上 */
    fun normalizeStep(step: Int): Int = if (step in SIZES.indices) step else DEFAULT_STEP

    fun sizeOf(step: Int): Int = SIZES[normalizeStep(step)]

    /** 档位对应的真实像素（只用于显示/断言，真正生效的是 style.css） */
    fun pxOf(step: Int): Int = PIXELS[normalizeStep(step)]

    fun labelOf(step: Int): String = LABELS[normalizeStep(step)]

    /** 只接受 `#RRGGBB`（大写）；其余（null / 空 / `rgba(...)` / 乱码）回默认黑 */
    fun normalizeColor(color: String?): String {
        val c = color?.trim()?.uppercase() ?: return DEFAULT_COLOR
        return if (HEX.matches(c)) c else DEFAULT_COLOR
    }

    fun step(ctx: Context): Int =
        normalizeStep(UiTheme.prefs(ctx).getInt(KEY_SIZE_STEP, DEFAULT_STEP))

    fun color(ctx: Context): String =
        normalizeColor(UiTheme.prefs(ctx).getString(KEY_FORE_COLOR, DEFAULT_COLOR))

    fun saveStep(ctx: Context, step: Int) {
        UiTheme.prefs(ctx).edit().putInt(KEY_SIZE_STEP, normalizeStep(step)).apply()
    }

    fun saveColor(ctx: Context, color: String) {
        UiTheme.prefs(ctx).edit().putString(KEY_FORE_COLOR, normalizeColor(color)).apply()
    }

    // 注意：**不要**在这里加「打开页面就把档位/颜色回灌给编辑器」的方法。
    // v2.8.0 试过（applyToEditor），页面就绪时对文末再跑一次 execCommand("fontSize")，
    // 屏幕上就是「字没变大、行盒被撑高」—— 正是 v2.7.1 已经修掉的那个坑。
    // 字号/字色的渲染路径只允许一条：用户点胶囊/色板 → RichEditor.setFontSize / setTextColor。
    // 这里只负责「记住用户上次选了哪一档」，纯 UI 状态。
}
