package com.sea.quicklog

import android.Manifest
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import java.io.File
import java.util.Calendar
import java.util.concurrent.Executors

/**
 * 采样提醒（v2.6）—— 常驻进度通知 + 到点提醒 + 闹钟排程。
 *
 * 两条通知分工：
 *  · 常驻进度（静默，不可滑掉）：永远显示「今日采样 1/2」，未达标时数字标红；
 *  · 到点提醒（会响）：只在「该有的笔数还没到」时响一次，带「记一笔 / 今天不记」。
 *
 * 调度用 setAndAllowWhileIdle：不需要「精确闹钟」权限，代价是 Doze 下可能晚十几分钟 ——
 * 对一个「提醒你写两句」的功能来说，晚几分钟完全可接受，反而省电、不折腾用户。
 * 闹钟在重启/被强行停止后会丢，所以有 BOOT_COMPLETED 重排 + 每次打开 App 重排兜底。
 */
object SampleReminder {

    const val CH_STATUS = "quicklog_sample_status"
    const val CH_ALERT = "quicklog_sample_alert"
    const val ID_STATUS = 3001
    const val ID_ALERT = 3002
    private const val REQ_ALARM = 3201
    private const val REQ_OPEN = 3202
    private const val REQ_MUTE = 3203

    const val ACTION_TICK = "com.sea.quicklog.SAMPLE_TICK"
    const val ACTION_MUTE = "com.sea.quicklog.SAMPLE_MUTE"
    const val EXTRA_REQUIRE = "require"
    const val EXTRA_LABEL = "label"
    const val EXTRA_RECORD = "sample_record"

    private val RED = Color.parseColor("#FF3B30")

    /** 单线程串行：避免「刷新进度」和「排闹钟」并发把闹钟设成两份 */
    private val io = Executors.newSingleThreadExecutor { r ->
        Thread(r, "quicklog-sample").apply { isDaemon = true }
    }

    fun refresh(c: Context) {
        val app = c.applicationContext
        io.execute { try { doRefresh(app) } catch (_: Exception) { } }
    }

    fun tick(c: Context, require: Int, label: String) {
        val app = c.applicationContext
        io.execute { try { doTick(app, require, label) } catch (_: Exception) { } }
    }

    fun mute(c: Context) {
        val app = c.applicationContext
        io.execute {
            try {
                SamplePlan.prefs(app).edit()
                    .putString(SamplePlan.KEY_MUTED_DAY, SamplePlan.today()).apply()
                cancelAlert(app)
                doRefresh(app)
            } catch (_: Exception) {
            }
        }
    }

    // ---------- 刷新 ----------

    private fun doRefresh(ctx: Context) {
        val p = SamplePlan.prefs(ctx)
        val nm = NotificationManagerCompat.from(ctx)
        if (!SamplePlan.isEnabled(p)) {
            cancelAlarm(ctx)
            nm.cancel(ID_STATUS)
            nm.cancel(ID_ALERT)
            return
        }
        ensureChannels(ctx)
        scheduleNext(ctx)

        val today = SamplePlan.today()
        val slots = SamplePlan.slots(p)
        val count = SampleStats.todayCount(readLog(ctx), today)
        val muted = SamplePlan.mutedDay(p) == today
        if (count >= slots.size || muted) cancelAlert(ctx)
        showStatus(ctx, count, slots.size, muted)
    }

    private fun doTick(ctx: Context, require: Int, label: String) {
        val p = SamplePlan.prefs(ctx)
        if (!SamplePlan.isEnabled(p)) return
        ensureChannels(ctx)

        val today = SamplePlan.today()
        val slots = SamplePlan.slots(p)
        val count = SampleStats.todayCount(readLog(ctx), today)
        val muted = SamplePlan.mutedDay(p) == today

        // 只在该响的时候响：过期的提醒补发没有意义，只会让人烦
        if (require > 0 && count < require && !muted && SamplePlan.alertEnabled(p)) {
            showAlert(ctx, label, count, slots.size)
        }
        showStatus(ctx, count, slots.size, muted)
        scheduleNext(ctx)
    }

    // ---------- 常驻进度 ----------

    private fun showStatus(ctx: Context, count: Int, target: Int, muted: Boolean) {
        if (!canNotify(ctx)) return
        val done = count >= target
        val head = "今日采样 "
        val num = "$count/$target"
        val title = SpannableString(head + num + if (done) " ✓" else "")
        if (!done) {
            title.setSpan(
                ForegroundColorSpan(RED), head.length, head.length + num.length,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
            )
        }

        val body = when {
            done -> "今天的采样记满了，保持这个节奏"
            muted -> "今天不再提醒 · 想写随时写"
            else -> {
                val slots = SamplePlan.slots(SamplePlan.prefs(ctx))
                val idx = count.coerceAtMost(slots.size - 1)
                val slotText = SamplePlan.formatSlot(slots[idx])
                val nowMin = Calendar.getInstance().let {
                    it.get(Calendar.HOUR_OF_DAY) * 60 + it.get(Calendar.MINUTE)
                }
                if (nowMin > slots[idx]) {
                    "还差 ${target - count} 笔 · 补上 $slotText 那一笔"
                } else {
                    "还差 ${target - count} 笔 · $slotText 前后写一笔"
                }
            }
        }

        val n = NotificationCompat.Builder(ctx, CH_STATUS)
            .setSmallIcon(android.R.drawable.ic_menu_agenda)
            .setContentTitle(title)
            .setContentText(body)
            .setContentIntent(openPending(ctx))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setShowWhen(false)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()

        try {
            NotificationManagerCompat.from(ctx).notify(ID_STATUS, n)
        } catch (_: SecurityException) {
        }
    }

    // ---------- 到点提醒 ----------

    private fun showAlert(ctx: Context, label: String, count: Int, target: Int) {
        if (!canNotify(ctx)) return
        val whenText = if (label.isBlank()) "这一笔" else "「$label」这一笔"
        val dialog = NotificationCompat.BigTextStyle()
            .bigText("$whenText 还空着。现在写两句就行，不用组织语言 —— 今天已记 $count/$target。")

        val n = NotificationCompat.Builder(ctx, CH_ALERT)
            .setSmallIcon(android.R.drawable.ic_menu_agenda)
            .setContentTitle("该记一笔了")
            .setContentText("$whenText 还空着 · 今天 $count/$target")
            .setStyle(dialog)
            .setContentIntent(openPending(ctx))
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .addAction(0, "记一笔", openPending(ctx))
            .addAction(0, "今天不记", mutePending(ctx))
            .build()

        try {
            NotificationManagerCompat.from(ctx).notify(ID_ALERT, n)
        } catch (_: SecurityException) {
        }
    }

    private fun cancelAlert(ctx: Context) {
        NotificationManagerCompat.from(ctx).cancel(ID_ALERT)
    }

    // ---------- 闹钟 ----------

    private fun scheduleNext(ctx: Context) {
        val p = SamplePlan.prefs(ctx)
        val slots = SamplePlan.slots(p)
        val now = Calendar.getInstance()
        val nowMin = now.get(Calendar.HOUR_OF_DAY) * 60 + now.get(Calendar.MINUTE)
        val next = SamplePlan.nextTriggerMinute(nowMin, slots)
        val require = SamplePlan.requirementFor(next, slots)
        val label = SamplePlan.missingLabel(require, slots)

        val at = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, next / 60)
            set(Calendar.MINUTE, next % 60)
            set(Calendar.SECOND, 5)
            set(Calendar.MILLISECOND, 0)
            if (next <= nowMin) add(Calendar.DAY_OF_YEAR, 1)
        }

        val intent = Intent(ctx, SampleReceiver::class.java).apply {
            action = ACTION_TICK
            putExtra(EXTRA_REQUIRE, require)
            putExtra(EXTRA_LABEL, label)
        }
        val pi = PendingIntent.getBroadcast(
            ctx, REQ_ALARM, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        am.cancel(pi)
        // v2.8：有「精确闹钟」权限就准点（Doze 下也准时），没有就退回 while-idle
        // （晚几分钟到十几分钟）。权限被拒不算失败，静默降级即可。
        val exact = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || am.canScheduleExactAlarms()
        try {
            if (exact) {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at.timeInMillis, pi)
            } else {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at.timeInMillis, pi)
            }
        } catch (e: SecurityException) {
            // 个别 ROM 会拦 setAndAllowWhileIdle：退回普通闹钟（Doze 下可能更晚）
            am.set(AlarmManager.RTC_WAKEUP, at.timeInMillis, pi)
        }
    }

    private fun cancelAlarm(ctx: Context) {
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val intent = Intent(ctx, SampleReceiver::class.java).setAction(ACTION_TICK)
        val pi = PendingIntent.getBroadcast(
            ctx, REQ_ALARM, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        am.cancel(pi)
    }

    // ---------- 小工具 ----------

    private fun readLog(ctx: Context): String {
        val f = Storage.logFile(ctx)
        return try {
            if (f.exists()) f.readText() else ""
        } catch (_: Exception) {
            ""
        }
    }

    private fun canNotify(ctx: Context): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            return ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
        }
        return NotificationManagerCompat.from(ctx).areNotificationsEnabled()
    }

    private fun openPending(ctx: Context): PendingIntent = PendingIntent.getActivity(
        ctx, REQ_OPEN,
        Intent(ctx, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra(EXTRA_RECORD, true)
        },
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    private fun mutePending(ctx: Context): PendingIntent = PendingIntent.getBroadcast(
        ctx, REQ_MUTE,
        Intent(ctx, SampleReceiver::class.java).setAction(ACTION_MUTE),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    private fun ensureChannels(ctx: Context) {
        val mgr = ctx.getSystemService(NotificationManager::class.java) ?: return
        if (mgr.getNotificationChannel(CH_STATUS) == null) {
            mgr.createNotificationChannel(
                NotificationChannel(CH_STATUS, "采样进度", NotificationManager.IMPORTANCE_LOW).apply {
                    description = "常驻显示今天已经记了几笔"
                    setShowBadge(false)
                    setSound(null, null)
                    enableVibration(false)
                }
            )
        }
        if (mgr.getNotificationChannel(CH_ALERT) == null) {
            mgr.createNotificationChannel(
                NotificationChannel(CH_ALERT, "采样提醒", NotificationManager.IMPORTANCE_DEFAULT).apply {
                    description = "到点还没记满时提醒一次"
                }
            )
        }
    }
}
