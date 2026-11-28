package com.sea.quicklog

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.view.View
import android.widget.RemoteViews
import java.io.File

/**
 * 桌面小部件（v2.8）：待办列表常驻桌面。
 *
 * ## 为什么还要做小部件（通知栏不是已经有折叠清单了吗）
 * Android **不允许** App 强制展开通知、也不允许强制置顶 —— 折叠是系统画法。
 * 想让「几条要紧」一眼看见，只有两个办法：①把关键信息写进折叠态那一行（已做）；
 * ②把列表搬到桌面（就是这里）。小部件不受折叠限制，永远完整显示。
 *
 * ## 为什么手拼固定 5 行，不用 RemoteViewsService 集合
 * 集合视图（`ListView` 型 RemoteViews）要 API 31 才有，本应用 minSdk 26。
 * 手拼固定行数在 8.0~14 全版本一致，也不用再维护一套 `RemoteViewsFactory`。
 *
 * ## 两种尺寸
 *  - **4x2**（高 ≥ 90dp）：标题 + 5 行待办
 *  - **4x1**（更矮）：只有标题这一行（「待办 8 条 · ❗3 条要紧」）
 *
 * 只读：点条目回正文对应位置，不在小部件里改数据（改写正文的活儿归编辑器）。
 */
class TodoWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        for (id in appWidgetIds) {
            runCatching { updateWidget(context, appWidgetManager, id) }
        }
    }

    companion object {

        /** 小部件高度低于这个值就用「一行」布局（4x1） */
        private const val ONE_LINE_HEIGHT_DP = 90

        /** 写日志 / 改设置后调用：把桌面上所有小部件刷一遍 */
        fun notifyAll(context: Context) {
            val app = context.applicationContext
            val mgr = AppWidgetManager.getInstance(app) ?: return
            val ids = mgr.getAppWidgetIds(ComponentName(app, TodoWidgetProvider::class.java))
            if (ids.isEmpty()) return
            for (id in ids) {
                runCatching { updateWidget(app, mgr, id) }
            }
        }

        private fun updateWidget(context: Context, mgr: AppWidgetManager, widgetId: Int) {
            val todos = loadTodos(context)
            val pinned = todos.count { it.pinned }
            val title = TodoStore.notifTitle(todos.size, pinned)

            val options = mgr.getAppWidgetOptions(widgetId)
            val minHeight = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT)
            val density = context.resources.displayMetrics.density
            val oneLine = minHeight in 1..(ONE_LINE_HEIGHT_DP * density).toInt()

            val views = if (oneLine) {
                RemoteViews(context.packageName, R.layout.widget_todo_one).apply {
                    setTextViewText(R.id.widget_title, title)
                    setTextViewText(
                        R.id.widget_summary,
                        (todos.firstOrNull { it.pinned } ?: todos.firstOrNull())
                            ?.let { TodoStore.line(it) } ?: "没有待办"
                    )
                    setOnClickPendingIntent(R.id.widget_root, openApp(context, null))
                }
            } else {
                RemoteViews(context.packageName, R.layout.widget_todo_list).apply {
                    setTextViewText(R.id.widget_title, title)
                    val rowIds = intArrayOf(
                        R.id.widget_row1, R.id.widget_row2, R.id.widget_row3,
                        R.id.widget_row4, R.id.widget_row5
                    )
                    for ((i, rowId) in rowIds.withIndex()) {
                        val todo = todos.getOrNull(i)
                        if (todo == null) {
                            setViewVisibility(rowId, View.GONE)
                        } else {
                            setViewVisibility(rowId, View.VISIBLE)
                            setTextViewText(rowId, TodoStore.line(todo))
                            setOnClickPendingIntent(rowId, openApp(context, todo.stamp))
                        }
                    }
                    setTextViewText(
                        R.id.widget_footer,
                        if (todos.size > rowIds.size) "还有 ${todos.size - rowIds.size} 条 · 点开看全部"
                        else "点一条跳回正文"
                    )
                    setOnClickPendingIntent(R.id.widget_root, openApp(context, null))
                }
            }
            mgr.updateAppWidget(widgetId, views)
        }

        /** 点小部件 → 打开 App；带 stamp 时滚到那条日志 */
        private fun openApp(context: Context, stamp: String?): PendingIntent {
            val intent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NEW_TASK
                if (!stamp.isNullOrEmpty()) putExtra(EXTRA_WIDGET_STAMP, stamp)
            }
            val code = stamp?.hashCode() ?: 0
            return PendingIntent.getActivity(
                context, code, intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }

        /** 小部件里点中某条日志时带的额外参数（MainActivity 据此滚过去） */
        const val EXTRA_WIDGET_STAMP = "widget_stamp"

        private fun loadTodos(context: Context): List<TodoStore.Todo> = try {
            val log: File = Storage.logFile(context)
            val html = if (log.exists()) log.readText() else ""
            val prefs = UiTheme.prefs(context)
            val tag = SettingsActivity.todoTag(prefs)
            val newestFirst = prefs.getBoolean(SettingsActivity.KEY_TODO_ORDER, true)
            if (tag.isBlank()) emptyList() else TodoStore.collect(html, listOf(tag), newestFirst)
        } catch (e: Exception) {
            emptyList()
        }
    }
}
