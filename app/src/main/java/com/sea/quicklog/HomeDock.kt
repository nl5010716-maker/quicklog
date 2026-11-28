package com.sea.quicklog

import android.content.Context

/**
 * 主页按键布局（v2.8）。
 *
 * 主页底部工具条 = 5 个位置（bar0…bar4），右侧悬浮键列 = 3 个位置（side0…side2），
 * 一共 8 个"位置"。每个位置放哪个功能由用户自己定，存 SharedPreferences。
 *
 * v2.8 变化：**bar0 固定是字号胶囊**（小｜中｜大 并排），不可换 ——
 * 用户要的是「常驻一个字号控件」，但整个模型又是「位置 → 功能」，
 * 所以只把它标成固定槽位：设置页不列、长按只提示，其余 4 格照旧随便换。
 *
 * 位置本身是 activity_main.xml 里的固定 View（v2.6 的 3 个 + v2.8 新增的胶囊与 B 键）——
 * 这里只决定它们的文字、点击和上色，不动态增删 View（增删会让 WebView 重新布局，
 * 把正文顶回顶部，这是 v2.7 踩过的坑）。
 *
 * 三个设计取舍，都是为了"不用教就会用"：
 *  1. **位置 → 功能**，不是"功能 → 位置"。用户看着屏幕上有几个坑，一个个往里放东西，
 *     比让他去一堆功能里勾选"我要显示在哪"直观得多。
 *  2. **交换而不是挤出**。把"标签"放到原来"字色"的位置，字色自动跑到标签原来的位置；
 *     用户不会莫名其妙少掉一个按钮，也不用事后去补。
 *  3. **长按主页按钮就能改**，不必先进设置找。设置页那份只是同一份配置的另一个入口。
 */
object HomeDock {

    const val BAR_COUNT = 5
    const val SIDE_COUNT = 3

    /** 空槽位用这个占位：留白也是种选择 */
    const val NONE = "none"

    val BAR_SLOTS = (0 until BAR_COUNT).map { "bar$it" }
    val SIDE_SLOTS = (0 until SIDE_COUNT).map { "side$it" }
    val ALL_SLOTS = BAR_SLOTS + SIDE_SLOTS

    /** 可换的槽位（设置页只列这些） */
    val EDITABLE_SLOTS = ALL_SLOTS.filterNot { it == "bar0" }

    /** 固定槽位：bar0 = 字号胶囊，长按只提示不让换 */
    fun isFixed(slot: String): Boolean = slot == "bar0"

    /** 一个可摆放的功能 */
    class Action(
        val id: String,
        /** 设置页里的全名，说清楚它干什么 */
        val title: String,
        /** 按钮上显示的短字（图标或两三字） */
        val face: String
    )

    /**
     * 可选功能表。顺序就是设置页弹窗里的顺序：
     * 先"最常用的"，再"工具类"，最后格式类 —— 用户 90% 只动前三行。
     */
    val ACTIONS: List<Action> = listOf(
        Action(NONE, "留空（这个位置不要按钮）", "·"),
        Action("new_entry", "记一条 · 主按钮（主题色大键）", "✏ log"),
        Action("font", "字号（小 14 / 中 18 / 大 30 循环）", "中"),
        Action("color", "字色（选颜色写字）", "字色"),
        Action("drawer", "更多工具（开关抽屉）", "☰"),
        Action("search", "检索正文", "🔍"),
        Action("tags", "标签", "🏷"),
        Action("todo", "待办集面板", "☑"),
        Action("add_todo", "加一条待办", "＋"),
        Action("calendar", "日历 / 采样成长", "📅"),
        Action("ai", "知了（AI 对话）", "🫧"),
        Action("backup", "备份与恢复", "💾"),
        Action("export", "导出 Word", "📄"),
        Action("settings", "设置", "⚙"),
        Action("bold", "粗体", "B"),
        Action("italic", "斜体", "I"),
        Action("underline", "下划线", "U"),
        Action("image", "插入图片", "🖼"),
        Action("copy", "按日期复制", "📋")
    )

    /** 出厂布局（v2.8）：底栏 = 字号胶囊 / 字色 / B粗体 / 主按钮 / 抽屉，右下 ＋/🏷/☑ */
    private val DEFAULTS = linkedMapOf(
        "bar0" to "font",
        "bar1" to "color",
        "bar2" to "bold",
        "bar3" to "new_entry",
        "bar4" to "drawer",
        "side0" to "add_todo",
        "side1" to "tags",
        "side2" to "todo"
    )

    fun actionOf(id: String): Action =
        ACTIONS.firstOrNull { it.id == id } ?: ACTIONS.first()

    fun titleOf(id: String): String = actionOf(id).title

    /** 槽位名说人话：底部①…④ / 右侧①…③ */
    fun slotName(slot: String): String = when {
        slot.startsWith("bar") -> "底部 ${"①②③④⑤".getOrNull(slot.removePrefix("bar").toIntOrNull() ?: 0) ?: "?"}"
        slot.startsWith("side") -> "右侧 ${"①②③".getOrNull(slot.removePrefix("side").toIntOrNull() ?: 0) ?: "?"}"
        else -> slot
    }

    private fun key(slot: String) = "dock_slot_$slot"

    fun slot(ctx: Context, slot: String): String {
        val v = UiTheme.prefs(ctx).getString(key(slot), null)
        val fallback = DEFAULTS[slot] ?: NONE
        if (v == null) return fallback
        return if (ACTIONS.any { it.id == v }) v else fallback
    }

    fun bar(ctx: Context): List<String> = BAR_SLOTS.map { slot(ctx, it) }
    fun side(ctx: Context): List<String> = SIDE_SLOTS.map { slot(ctx, it) }

    /**
     * 把 [slot] 换成 [actionId]。如果这个功能已经在别的槽位上，两个槽位互换 ——
     * 保证"摆过一次就不会凭空消失"，也不会出现两个一模一样的按钮。
     */
    fun assign(ctx: Context, slot: String, actionId: String) {
        // 固定槽位（bar0 字号胶囊）不参与互换：直接拒绝，宿主负责提示
        if (isFixed(slot)) return
        val p = UiTheme.prefs(ctx)
        val current = slot(ctx, slot)
        if (current == actionId) return
        val holder = ALL_SLOTS.firstOrNull { it != slot && slot(ctx, it) == actionId && actionId != NONE }
        val e = p.edit().putString(key(slot), actionId)
        if (holder != null) e.putString(key(holder), current)
        e.apply()
    }

    fun reset(ctx: Context) {
        val e = UiTheme.prefs(ctx).edit()
        for ((slot, action) in DEFAULTS) e.putString(key(slot), action)
        e.apply()
    }

    /** 是不是出厂设置（设置页据此显示"已恢复默认"之类的小字） */
    fun isDefault(ctx: Context): Boolean = ALL_SLOTS.all { slot(ctx, it) == (DEFAULTS[it] ?: NONE) }

    /** 用户在主页上长按换布局时，给一句引导用 */
    fun hint(): String = "长按任意按钮 → 这个位置换成什么功能，选完立刻生效（字号胶囊固定）"
}
