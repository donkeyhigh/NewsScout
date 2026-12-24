package com.scout.notifier.ui.util

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import java.text.NumberFormat
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

object UiFormatters {

    private val timelineFormatter = DateTimeFormatter.ofPattern("MMM d • HH:mm", Locale.US)

    fun formatRelativeTime(epochMillis: Long?, emptyLabel: String = "Not checked yet"): String {
        if (epochMillis == null || epochMillis <= 0L) return emptyLabel
        val now = System.currentTimeMillis()
        val diffMs = (now - epochMillis).coerceAtLeast(0L)
        val minutes = diffMs / 60_000L
        val hours = diffMs / 3_600_000L
        val days = diffMs / 86_400_000L

        return when {
            minutes < 1L -> "Just now"
            minutes < 60L -> "${minutes}m ago"
            hours < 24L -> "${hours}h ago"
            days == 1L -> "1 day ago"
            days < 14L -> "$days days ago"
            else -> formatTimelineTimestamp(epochMillis)
        }
    }

    fun formatTimelineTimestamp(epochMillis: Long): String {
        return runCatching {
            Instant.ofEpochMilli(epochMillis)
                .atZone(ZoneId.systemDefault())
                .format(timelineFormatter)
        }.getOrDefault("")
    }

    fun formatFrequencyLabel(hours: Int): String = when (hours) {
        1 -> "Every hour"
        2 -> "Every 2 hours"
        3 -> "Every 3 hours"
        6 -> "Every 6 hours"
        12 -> "Every 12 hours"
        24 -> "Daily"
        48 -> "Every 2 days"
        168 -> "Weekly"
        else -> "Every ${hours}h"
    }

    fun formatFrequencyShort(hours: Int): String = when (hours) {
        1 -> "1h"
        24 -> "Daily"
        168 -> "Weekly"
        else -> "Every ${hours}h"
    }

    fun formatClockTime(hour: Int, minute: Int): String {
        return String.format(Locale.US, "%02d:%02d", hour.coerceIn(0, 23), minute.coerceIn(0, 59))
    }

    fun formatCount(count: Long): String {
        return NumberFormat.getIntegerInstance(Locale.US).format(count)
    }

    fun openExternalUrl(context: Context, rawUrl: String?): Boolean {
        val cleaned = rawUrl?.trim().orEmpty()
        if (!cleaned.startsWith("http://") && !cleaned.startsWith("https://")) return false
        return runCatching {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(cleaned)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            true
        }.getOrDefault(false)
    }

    fun copyToClipboard(context: Context, label: String, text: String): Boolean {
        return runCatching {
            val manager = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                ?: return false
            manager.setPrimaryClip(ClipData.newPlainText(label, text))
            true
        }.getOrDefault(false)
    }

    fun openAppNotificationSettings(context: Context) {
        runCatching {
            val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        }
    }
}
