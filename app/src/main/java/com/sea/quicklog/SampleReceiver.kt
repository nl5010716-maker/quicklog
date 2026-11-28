package com.sea.quicklog

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * 采样闹钟的落点（v2.6）：到点、点「今天不记」、开机/更新后重排。
 *
 * 只是个转发器 —— 真正的事情（读正文、算进度、发通知、排下一次闹钟）都在
 * SampleReminder 的串行线程里做，避免在 onReceive 里做重活。
 */
class SampleReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val app = context.applicationContext
        when (intent?.action) {
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            "android.intent.action.QUICKBOOT_POWERON" -> {
                SampleReminder.refresh(app)
                // v2.8：重启/更新后把常驻通知服务拉起来（用户开着才拉），
                // 并刷一遍桌面小部件 —— 系统不会替你恢复前台服务。
                if (UiTheme.prefs(app).getBoolean(SettingsActivity.KEY_TODO_ENABLED, false)) {
                    runCatching { TodoNotificationService.start(app) }
                }
                runCatching { TodoWidgetProvider.notifyAll(app) }
            }

            SampleReminder.ACTION_MUTE -> SampleReminder.mute(app)

            else -> SampleReminder.tick(
                app,
                intent?.getIntExtra(SampleReminder.EXTRA_REQUIRE, 0) ?: 0,
                intent?.getStringExtra(SampleReminder.EXTRA_LABEL) ?: ""
            )
        }
    }
}
