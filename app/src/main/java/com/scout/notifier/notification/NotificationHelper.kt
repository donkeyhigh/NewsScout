package com.scout.notifier.notification

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.scout.notifier.MainActivity
import com.scout.notifier.R
import com.scout.notifier.data.db.AlertEntity

class NotificationHelper(private val context: Context) {

    fun ensureChannelsCreated() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

        val instantChannel = NotificationChannel(
            CHANNEL_INSTANT_ALERTS,
            context.getString(R.string.channel_instant_name),
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = context.getString(R.string.channel_instant_desc)
            enableVibration(true)
        }

        val digestChannel = NotificationChannel(
            CHANNEL_DAILY_DIGEST,
            context.getString(R.string.channel_digest_name),
            NotificationManager.IMPORTANCE_DEFAULT
        ).apply {
            description = context.getString(R.string.channel_digest_desc)
        }

        manager.createNotificationChannels(listOf(instantChannel, digestChannel))
    }

    @SuppressLint("MissingPermission")
    fun notifyInstantAlert(alert: AlertEntity, watcherTitle: String) {
        if (!canPostNotifications()) return
        ensureChannelsCreated()

        val openAppIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_ALERT_ID, alert.id)
            putExtra(EXTRA_WATCHER_ID, alert.watcherId)
        }
        val contentPendingIntent = PendingIntent.getActivity(
            context,
            alert.id.toInt(),
            openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val builder = NotificationCompat.Builder(context, CHANNEL_INSTANT_ALERTS)
            .setSmallIcon(R.drawable.ic_notification_lighthouse)
            .setColor(CYAN_ACCENT_COLOR)
            .setSubText(watcherTitle)
            .setContentTitle(alert.title)
            .setContentText(alert.summary)
            .setStyle(NotificationCompat.BigTextStyle().bigText(alert.summary))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setAutoCancel(true)
            .setContentIntent(contentPendingIntent)

        val validUrl = alert.sourceUrl?.takeIf {
            it.startsWith("http://") || it.startsWith("https://")
        }
        if (validUrl != null) {
            val browserIntent = Intent(Intent.ACTION_VIEW, Uri.parse(validUrl))
            val browserPendingIntent = PendingIntent.getActivity(
                context,
                (alert.id.toInt() xor 0x5A5A),
                browserIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            builder.addAction(0, "Open Source", browserPendingIntent)
        }

        NotificationManagerCompat.from(context).notify(
            INSTANT_NOTIFICATION_BASE_ID + (alert.id % 100_000).toInt(),
            builder.build()
        )
    }

    @SuppressLint("MissingPermission")
    fun notifyDigest(alerts: List<AlertEntity>) {
        if (alerts.isEmpty() || !canPostNotifications()) return
        ensureChannelsCreated()

        if (alerts.size == 1) {
            notifySingleDigestItem(alerts.first())
            return
        }

        val openAppIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val contentPendingIntent = PendingIntent.getActivity(
            context,
            DIGEST_NOTIFICATION_ID,
            openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val inboxStyle = NotificationCompat.InboxStyle()
            .setBigContentTitle("${alerts.size} new Scout updates")
        alerts.take(6).forEach { alert ->
            inboxStyle.addLine("${alert.title} — ${alert.sourceName}")
        }
        if (alerts.size > 6) {
            inboxStyle.setSummaryText("+${alerts.size - 6} more in Findings")
        }

        val notification = NotificationCompat.Builder(context, CHANNEL_DAILY_DIGEST)
            .setSmallIcon(R.drawable.ic_notification_lighthouse)
            .setColor(CYAN_ACCENT_COLOR)
            .setContentTitle("${alerts.size} new Scout updates")
            .setContentText(alerts.first().title)
            .setStyle(inboxStyle)
            .setNumber(alerts.size)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setAutoCancel(true)
            .setContentIntent(contentPendingIntent)
            .build()

        NotificationManagerCompat.from(context).notify(DIGEST_NOTIFICATION_ID, notification)
    }

    @SuppressLint("MissingPermission")
    private fun notifySingleDigestItem(alert: AlertEntity) {
        val openAppIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_ALERT_ID, alert.id)
            putExtra(EXTRA_WATCHER_ID, alert.watcherId)
        }
        val contentPendingIntent = PendingIntent.getActivity(
            context,
            DIGEST_NOTIFICATION_ID,
            openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification = NotificationCompat.Builder(context, CHANNEL_DAILY_DIGEST)
            .setSmallIcon(R.drawable.ic_notification_lighthouse)
            .setColor(CYAN_ACCENT_COLOR)
            .setSubText("Scout Digest")
            .setContentTitle(alert.title)
            .setContentText(alert.summary)
            .setStyle(NotificationCompat.BigTextStyle().bigText(alert.summary))
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setAutoCancel(true)
            .setContentIntent(contentPendingIntent)
            .build()

        NotificationManagerCompat.from(context).notify(DIGEST_NOTIFICATION_ID, notification)
    }

    fun canPostNotifications(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            NotificationManagerCompat.from(context).areNotificationsEnabled()
        }
    }

    companion object {
        const val CHANNEL_INSTANT_ALERTS = "scout_alerts_high"
        const val CHANNEL_DAILY_DIGEST = "scout_alerts_digest"

        const val EXTRA_ALERT_ID = "extra_alert_id"
        const val EXTRA_WATCHER_ID = "extra_watcher_id"

        private const val CYAN_ACCENT_COLOR = 0xFF22D3EE.toInt()
        private const val DIGEST_NOTIFICATION_ID = 9001
        private const val INSTANT_NOTIFICATION_BASE_ID = 10_000
    }
}
