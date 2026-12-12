package com.roulete.chastity

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.widget.RemoteViews

class LockWidget : AppWidgetProvider() {
    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray,
    ) {
        appWidgetIds.forEach { appWidgetId ->
            updateWidget(context, appWidgetManager, appWidgetId)
        }
    }
}

internal fun updateWidget(context: Context, appWidgetManager: AppWidgetManager, appWidgetId: Int) {
    val state = try {
        AppStore.load(context)
    } catch (_: SoftwareDatabaseRequired) {
        val views = RemoteViews(context.packageName, R.layout.widget_lock)
        views.setTextViewText(R.id.widget_hours_text, "需要兼容的纯软件构建")
        appWidgetManager.updateAppWidget(appWidgetId, views)
        return
    }
    val now = System.currentTimeMillis()
    val isLocked = state.lockedUntilMillis > now

    val elapsedMillis = (now - state.lockedSinceMillis).coerceAtLeast(0L)
    val hoursLocked = elapsedMillis / 3_600_000L
    val daysLocked = elapsedMillis / 86_400_000L

    val hoursText = when {
        BuildConfig.BRIDGE_SOFTWARE_RUNTIME && isLocked && state.bridgeTimerOwned ->
            "软件倒计时 ${(state.lockedUntilMillis - now + 59_999L) / 60_000L} 分钟"
        BuildConfig.BRIDGE_SOFTWARE_RUNTIME -> "软计时未运行"
        !isLocked -> "未锁定"
        daysLocked >= 1L -> "已锁 ${daysLocked} 天"
        hoursLocked == 1L -> "已锁 1 小时"
        else -> "已锁 ${hoursLocked} 小时"
    }

    val views = RemoteViews(context.packageName, R.layout.widget_lock)
    views.setTextViewText(R.id.widget_hours_text, hoursText)

    appWidgetManager.updateAppWidget(appWidgetId, views)
}
