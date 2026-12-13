package com.roulete.chastity.bridge

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import androidx.core.app.NotificationCompat

// The notification never contains operation IDs, task text, amounts or credentials.
internal object BridgeInboxAlerts {
    private const val channel = "bridge_business_confirmation"
    private const val id = 12312
    fun update(context: Context, count: Int) {
        runCatching {
            val manager = context.getSystemService(NotificationManager::class.java)
            if (count == 0) {
                manager.cancel(id)
                return
            }
            manager.createNotificationChannel(NotificationChannel(channel, "Bridge 待确认", NotificationManager.IMPORTANCE_DEFAULT))
            if (!manager.areNotificationsEnabled()) return
            val launch = context.packageManager.getLaunchIntentForPackage(context.packageName) ?: return
            val app = PendingIntent.getActivity(context, id, launch, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            manager.notify(id, NotificationCompat.Builder(context, channel)
                .setSmallIcon(android.R.drawable.stat_notify_more)
                .setContentTitle("ProjectBeta Bridge · 待确认 $count 项")
                .setContentText("打开设置 → ProjectBeta Bridge → 操作记录核对请求。")
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE).setOnlyAlertOnce(true)
                .setContentIntent(app).setAutoCancel(true).build())
        }
    }
}
