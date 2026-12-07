package com.galaxyrio.gracelauncher.data.notifications

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import com.galaxyrio.gracelauncher.MainActivity
import com.galaxyrio.gracelauncher.R

/** The one notification that announces a delivered batch. Tapping it opens the batch on the home screen. */
internal object NotificationBatchSummary {
    const val NotificationId = 0x6261
    private const val ChannelId = "notification_batches"

    fun show(context: Context, count: Int, appLabels: List<String>) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        manager.createNotificationChannel(NotificationChannel(ChannelId,
            context.getString(R.string.notification_batch_channel), NotificationManager.IMPORTANCE_DEFAULT).apply {
            description = context.getString(R.string.notification_batch_channel_description)
        })
        val open = PendingIntent.getActivity(context, NotificationId,
            Intent(context, MainActivity::class.java)
                .setAction(MainActivity.ACTION_OPEN_NOTIFICATION_BATCH)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val notification = NotificationCompat.Builder(context, ChannelId)
            .setSmallIcon(R.drawable.ms_notifications_unread)
            .setContentTitle(context.getString(R.string.notification_batch_check))
            .setContentText(listOf(context.resources.getQuantityString(R.plurals.notification_batch_summary_title, count, count),
                appLabels.joinToString(", ")).filter { it.isNotBlank() }.joinToString(" · "))
            .setContentIntent(open)
            .setAutoCancel(true)
            // An unread summary is updated in place; only a new summary alerts.
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .build()
        runCatching { manager.notify(NotificationId, notification) }
    }

    fun cancel(context: Context) {
        context.getSystemService(NotificationManager::class.java)?.cancel(NotificationId)
    }
}
