package com.venusta.app.sync

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat

/**
 * Shows server alerts (Issue #18) to the server owner, once per alert message, so a sync every few minutes does not
 * repeat it. An empty list clears the shown alert, so the next failure notifies again.
 */
object ServerAlertNotifier {
    private const val CHANNEL_ID = "server_alerts"
    private const val NOTIFICATION_ID = 911_101
    private const val PREFERENCES = "venusta_server_alerts"

    fun show(context: Context, alerts: List<ServerAlert>) {
        val preferences = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
        val notifications = NotificationManagerCompat.from(context)
        if (alerts.isEmpty()) {
            if (preferences.contains("shown")) {
                preferences.edit().remove("shown").apply()
                notifications.cancel(NOTIFICATION_ID)
            }
            return
        }
        val text = alerts.joinToString("\n") { it.message }
        if (preferences.getString("shown", null) == text) return
        context.getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Server alerts", NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "Problems on your Venusta server, such as a missed backup"
            }
        )
        if (!notifications.areNotificationsEnabled()) return
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(com.venusta.app.R.drawable.ic_stat_venusta)
            .setContentTitle("Your Venusta server needs attention")
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setAutoCancel(true)
            .build()
        try {
            notifications.notify(NOTIFICATION_ID, notification)
            preferences.edit().putString("shown", text).apply()
        } catch (_: SecurityException) {
            // The notification permission was withdrawn between the check and the post.
        }
    }
}
