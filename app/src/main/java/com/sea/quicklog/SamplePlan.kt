package com.sea.quicklog

import android.content.Context
import android.content.SharedPreferences
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 采样计划 —— 「每天固定几笔」的配置与时间计算（v2.6）。
 *
 * 设计取舍：不按「时间段内必须写」判定，只按当天笔数算。
 *  · 采样是逼自己留痕的手段，不是打卡机：12:00 忘了，21:00 补上两笔，当天照样算达标；
 *  · 时段只用来决定「什么时候提醒」，不参与达标计算 —— 这样就不会出现
 *    「明明写了却因为晚了 3 分钟不算」的挫败感。
 *
 * 纯计算部分（slots 解析、下一个检查点、各处应达笔数）都不碰 Android 对象，方便单测。
 */
object SamplePlan {

    const val KEY_ENABLED = "sample_enabled"
    const val KEY_SLOTS = "sample_slots"          // "720,1260"（分钟数，逗号分隔）
    const val KEY_ALERT = "sample_alert"          // 到点提醒开关
    const val KEY_START_DAY = "sample_start_day"  // 开始积累的日期 yyyy-MM-dd
    const val KEY_SEEN_BATCHES = "sample_seen_batches" // 已经庆祝过几组（防重复弹动画）
    const val KEY_MUTED_DAY = "sample_muted_day"  // 点了「今天不记」的日期

    const val MIN_COUNT = 2
    const val MAX_COUNT = 6
    const val BATCH = 5

    /** 每天的固定检查点（分钟数）：00:01 换日刷新进度，22:30 最后催一次 */
    const val RESET_MINUTE = 1
    const val CLOSE_MINUTE = 22 * 60 + 30

    val DEFAULT_SLOTS = listOf(12 * 60, 21 * 60)

    /** 加时段时依次从这里补，尽量铺开（用户之后可以自己改） */
    private val SLOT_POOL = listOf(15 * 60, 9 * 60, 18 * 60, 23 * 60, 7 * 60 + 30)

    fun prefs(c: Context): SharedPreferences = UiTheme.prefs(c)

    fun isEnabled(p: SharedPreferences): Boolean = p.getBoolean(KEY_ENABLED, false)

    fun alertEnabled(p: SharedPreferences): Boolean = p.getBoolean(KEY_ALERT, true)

    /** 今天的日期键（yyyy-MM-dd），全应用统一用这个格式 */
    fun today(): String = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())

    fun mutedDay(p: SharedPreferences): String = p.getString(KEY_MUTED_DAY, "") ?: ""

    fun startDay(p: SharedPreferences): String? = p.getString(KEY_START_DAY, null)

    /** 时段列表（分钟数，升序）；没配过就用默认的 12:00 / 21:00 */
    fun slots(p: SharedPreferences): List<Int> = parseSlots(p.getString(KEY_SLOTS, null))

    fun setSlots(p: SharedPreferences, slots: List<Int>) {
        val clean = slots.distinct().sorted()
            .filter { it in 0 until 24 * 60 }
            .ifEmpty { DEFAULT_SLOTS }
        p.edit().putString(KEY_SLOTS, clean.joinToString(",")).apply()
    }

    /** 目标笔数 == 时段数：设了几个时段，就默认那天该写几笔 */
    fun target(p: SharedPreferences): Int = slots(p).size

    /** 首次开启：记下起点，并把「已庆祝组数」清零，避免历史上的日子一次性刷屏 */
    fun enable(p: SharedPreferences, day: String) {
        val e = p.edit().putBoolean(KEY_ENABLED, true)
        if (p.getString(KEY_START_DAY, null) == null) {
            e.putString(KEY_START_DAY, day)
            e.putInt(KEY_SEEN_BATCHES, 0)
        }
        e.apply()
    }

    // ---------- 纯计算 ----------

    fun parseSlots(raw: String?): List<Int> {
        if (raw.isNullOrBlank()) return DEFAULT_SLOTS
        val list = raw.split(',')
            .mapNotNull { it.trim().toIntOrNull() }
            .filter { it in 0 until 24 * 60 }
            .distinct()
            .sorted()
        return if (list.isEmpty()) DEFAULT_SLOTS else list
    }

    /** 分钟数 → "HH:mm" */
    fun formatSlot(minute: Int): String =
        String.format(Locale.US, "%02d:%02d", (minute / 60) % 24, minute % 60)

    /**
     * 下一个检查点（分钟数）。
     *
     * 检查点 = 00:01（换日）+ 各时段 + 22:30（收官）。返回值若不大于 now，调用方按「明天」处理。
     */
    fun nextTriggerMinute(nowMinute: Int, slots: List<Int>): Int {
        val points = (slots + RESET_MINUTE + CLOSE_MINUTE).distinct().sorted()
        return points.firstOrNull { it > nowMinute } ?: points.first()
    }

    /**
     * 到某个检查点时「本该写完几笔」。
     *  · 换日检查点：0（只是把昨天的进度刷成 0/2）
     *  · 第 i 个时段：i —— 即「这个时段之前的那几笔都该有了」；
     *    所以第一个时段不催（那时候今天才刚开始），从第二个时段起才可能响。
     *  · 收官检查点：全部
     */
    fun requirementFor(minute: Int, slots: List<Int>): Int {
        val sorted = slots.sorted()
        return when {
            minute <= RESET_MINUTE -> 0
            minute >= CLOSE_MINUTE -> sorted.size
            else -> sorted.indexOf(minute).coerceAtLeast(0)
        }
    }

    /** 提醒文案里说的「哪一笔」：缺的是第 require 笔，对应的窗口起点是 slots[require-1] */
    fun missingLabel(require: Int, slots: List<Int>): String {
        val sorted = slots.sorted()
        if (sorted.isEmpty()) return ""
        return formatSlot(sorted[(require - 1).coerceIn(0, sorted.size - 1)])
    }

    /**
     * 把时段数量改成 n（加/减次数时调用）：
     *  · 变少：均匀保留（保住首尾），不是简单砍尾巴；
     *  · 变多：从 SLOT_POOL 里挑一个差得开的补上。
     */
    fun resizeSlots(current: List<Int>, n: Int): List<Int> {
        val target = n.coerceIn(MIN_COUNT, MAX_COUNT)
        val base = current.distinct().sorted()
        if (base.size == target) return base
        if (base.size > target) {
            val span = (base.size - 1).toFloat() / (target - 1).toFloat()
            return (0 until target).map { i -> base[(i * span).toInt().coerceIn(0, base.size - 1)] }
                .distinct().sorted()
        }
        val out = base.toMutableList()
        for (cand in SLOT_POOL) {
            if (out.size >= target) break
            if (out.none { kotlin.math.abs(it - cand) < 30 }) out.add(cand)
        }
        var extra = 60
        while (out.size < target) {
            if (out.none { kotlin.math.abs(it - extra) < 30 }) out.add(extra)
            extra += 60
        }
        return out.sorted()
    }
}
