package com.sea.quicklog

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import java.io.File

/**
 * 待办常驻通知服务 —— 「关掉 app 也能看到」的待办集。
 *
 * 设计：
 *  · 前台服务 + 常驻通知（FOREGROUND_SERVICE_TYPE_DATA_SYNC，minSdk 26，targetSdk 34）。
 *  · 通知只做「简略显示」：一行标题「待办 · N 条」+ 折叠式待办清单。
 *  · 点通知回主界面（PendingIntent），右滑面板就是完整副文档。
 *  · 每次正文变化 / 设置变化时刷新一次，保证和日志同步。
 *
 * 权限：API 33+ 需要 POST_NOTIFICATIONS 运行时权限，由 MainActivity 在用户开启待办时申请。
 */
class TodoNotificationService : Service() {

    companion object {
        /**
         * v2.8：渠道 id 加 `_v2`。
         *
         * 为什么不能沿用旧的 `quicklog_todo`：Android **不允许**改已建渠道的重要性
         * （用户装过一次就固定在 IMPORTANCE_LOW 了），想让通知排得靠前、能展开，
         * 只能新建一个渠道，再把旧渠道删掉。这是硬限制，不是偷懒。
         */
        const val CHANNEL_ID = "quicklog_todo_v2"
        /** v2.7 及以前的旧渠道：启动时删掉，免得同一条待办出现两个通知 */
        const val OLD_CHANNEL_ID = "quicklog_todo"
        const val NOTIF_ID = 1001
        const val ACTION_REFRESH = "com.sea.quicklog.REFRESH_TODO"
        const val ACTION_STOP = "com.sea.quicklog.STOP_TODO"

        /** 服务是否在跑（用于 UI 显示开关状态） */
        @Volatile
        var running = false

        fun start(ctx: Context) {
            val i = Intent(ctx, TodoNotificationService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                ctx.startForegroundService(i)
            } else {
                ctx.startService(i)
            }
        }

        fun stop(ctx: Context) {
            ctx.stopService(Intent(ctx, TodoNotificationService::class.java))
        }

        fun refresh(ctx: Context) {
            ctx.startService(Intent(ctx, TodoNotificationService::class.java).apply {
                action = ACTION_REFRESH
            })
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        running = true
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
        }
        // 每次进来都重新读一次正文，保证待办集是最新的
        val notification = buildNotification()
        startForeground(NOTIF_ID, notification)
        return START_STICKY
    }

    override fun onDestroy() {
        super.onDestroy()
        running = false
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val mgr = getSystemService(NotificationManager::class.java)
            // 旧渠道（IMPORTANCE_LOW）删掉：它的重要性改不了，留着会跟新渠道打架
            runCatching { mgr.deleteNotificationChannel(OLD_CHANNEL_ID) }
            val channel = NotificationChannel(
                CHANNEL_ID,
                "待办提醒",
                // v2.8：提到 DEFAULT（排序靠前、可展开），但静音不震动 —— 常驻不等于吵
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = "个人运行日志的待办集常驻通知"
                setShowBadge(false)
                setSound(null, null)
                enableVibration(false)
                enableLights(false)
            }
            mgr.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(): Notification {
        val todos = loadTodos()
        val pinnedCount = todos.count { it.pinned }
        // 有置顶（❗/‼/🚨/⚠）时标题里点明「几条要紧」，通知栏一眼就知道有没有急事
        val title = TodoStore.notifTitle(todos.size, pinnedCount)

        // 折叠态只显示「标题 + 一行正文」：正文写最急那条（置顶优先），别浪费在第一条普通待办上
        val summary = todos.firstOrNull { it.pinned } ?: todos.firstOrNull()

        // 点通知打开主界面（副文档面板入口）
        val contentIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
                putExtra("open_todo_panel", true)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_agenda)
            .setContentTitle(title)
            .setContentText(if (summary == null) "没有待办" else TodoStore.line(summary))
            .setContentIntent(contentIntent)
            .setOngoing(true)          // 常驻、不能被滑掉
            .setOnlyAlertOnce(true)
            .setSilent(true)           // 常驻但不吵（渠道层已静音，这里再兜一层）
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)

        // 折叠式待办清单（最多 8 条，再多折叠成「还有 N 条」）
        val maxShow = 8
        val inbox = NotificationCompat.InboxStyle()
        for ((i, t) in todos.withIndex()) {
            if (i >= maxShow) break
            inbox.addLine(TodoStore.line(t))
        }
        if (todos.size > maxShow) {
            inbox.setSummaryText("还有 ${todos.size - maxShow} 条")
        }
        builder.setStyle(inbox)

        // 「停止」按钮：一键关掉常驻通知
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, TodoNotificationService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        builder.addAction(0, "停止", stopIntent)

        return builder.build()
    }

    /** 从磁盘读正文 + 从设置读待办标签（只有一个），抽待办 */
    private fun loadTodos(): List<TodoStore.Todo> {
        return try {
            val log = Storage.logFile(this)
            val html = if (log.exists()) log.readText() else ""
            val prefs = UiTheme.prefs(this)
            val tag = SettingsActivity.todoTag(prefs)
            val newestFirst = prefs.getBoolean(SettingsActivity.KEY_TODO_ORDER, true)
            if (tag.isBlank()) emptyList() else TodoStore.collect(html, listOf(tag), newestFirst)
        } catch (e: Exception) {
            emptyList()
        }
    }

    private fun ensureNotifPermission(): Boolean {
        return NotificationManagerCompat.from(this).areNotificationsEnabled()
    }
}
