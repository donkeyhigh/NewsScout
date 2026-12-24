package com.scout.notifier.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.view.View
import android.widget.RemoteViews
import com.scout.notifier.MainActivity
import com.scout.notifier.R
import com.scout.notifier.ScoutApp
import com.scout.notifier.data.db.AlertWithWatcher
import com.scout.notifier.data.db.ScoutDatabase
import com.scout.notifier.data.db.WatcherEntity
import com.scout.notifier.data.prefs.AppSettings
import com.scout.notifier.data.prefs.SettingsStore
import com.scout.notifier.notification.NotificationHelper
import com.scout.notifier.ui.util.UiFormatters
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

object ScoutWidgetUpdater {

    const val ACTION_WIDGET_CHECK_ALL = "com.scout.notifier.action.WIDGET_CHECK_ALL"
    const val ACTION_WIDGET_ITEM_TAP = "com.scout.notifier.action.WIDGET_ITEM_TAP"

    const val EXTRA_WIDGET_SECTION = "extra_widget_section"
    const val EXTRA_WIDGET_NEW_WATCH = "extra_widget_new_watch"
    const val EXTRA_WIDGET_START_VOICE = "extra_widget_start_voice"
    const val EXTRA_WIDGET_EXTERNAL_URL = "extra_widget_external_url"

    const val SECTION_FINDINGS = "findings"
    const val SECTION_WATCHES = "watches"

    private val widgetScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun enqueueRefreshAll(context: Context) {
        val appContext = context.applicationContext
        widgetScope.launch {
            runCatching { refreshAllWidgets(appContext) }
        }
    }

    suspend fun refreshAllWidgets(context: Context) {
        val appContext = context.applicationContext
        val manager = AppWidgetManager.getInstance(appContext)

        val compactIds = manager.getAppWidgetIds(
            ComponentName(appContext, ScoutCompactWidgetProvider::class.java)
        )
        val spotlightIds = manager.getAppWidgetIds(
            ComponentName(appContext, ScoutSpotlightWidgetProvider::class.java)
        )
        val feedIds = manager.getAppWidgetIds(
            ComponentName(appContext, ScoutFeedWidgetProvider::class.java)
        )
        val watchersIds = manager.getAppWidgetIds(
            ComponentName(appContext, ScoutWatchersWidgetProvider::class.java)
        )

        if (compactIds.isEmpty() && spotlightIds.isEmpty() && feedIds.isEmpty() && watchersIds.isEmpty()) {
            return
        }

        val db = (appContext as? ScoutApp)?.container?.database ?: ScoutDatabase.getInstance(appContext)
        val settingsStore = (appContext as? ScoutApp)?.container?.settingsStore
            ?: SettingsStore.getInstance(appContext)

        val settings = settingsStore.getSnapshot()
        val watchers = db.watcherDao().getAllWatchers()
        val recentAlerts = db.alertDao().getRecentInboxAlertsWithWatcher(limit = 25)
        val unreadCount = db.alertDao().getUnreadCount()

        val snapshot = WidgetDataSnapshot(
            settings = settings,
            watchers = watchers,
            recentAlerts = recentAlerts,
            unreadCount = unreadCount
        )

        for (widgetId in compactIds) {
            manager.updateAppWidget(widgetId, buildCompactRemoteViews(appContext, snapshot))
        }
        for (widgetId in spotlightIds) {
            manager.updateAppWidget(widgetId, buildSpotlightRemoteViews(appContext, snapshot))
        }
        for (widgetId in feedIds) {
            manager.updateAppWidget(widgetId, buildFeedRemoteViews(appContext, widgetId, snapshot))
        }
        if (feedIds.isNotEmpty()) {
            @Suppress("DEPRECATION")
            manager.notifyAppWidgetViewDataChanged(feedIds, R.id.widget_feed_list)
        }

        for (widgetId in watchersIds) {
            manager.updateAppWidget(widgetId, buildWatchersRemoteViews(appContext, widgetId, snapshot))
        }
        if (watchersIds.isNotEmpty()) {
            @Suppress("DEPRECATION")
            manager.notifyAppWidgetViewDataChanged(watchersIds, R.id.widget_watchers_list)
        }
    }

    private data class WidgetDataSnapshot(
        val settings: AppSettings,
        val watchers: List<WatcherEntity>,
        val recentAlerts: List<AlertWithWatcher>,
        val unreadCount: Int
    ) {
        val activeWatchersCount: Int = watchers.count { it.isActive }
    }

    private fun buildCompactRemoteViews(
        context: Context,
        snapshot: WidgetDataSnapshot
    ): RemoteViews {
        val views = RemoteViews(context.packageName, R.layout.widget_scout_compact)

        val titleText = if (snapshot.unreadCount > 0) {
            "Scout • ${snapshot.unreadCount} new"
        } else {
            "Scout"
        }

        val subtitleText = when {
            snapshot.settings.globalPause -> "Paused • ${snapshot.watchers.size} watches"
            snapshot.unreadCount > 0 -> {
                val latestTitle = snapshot.recentAlerts.firstOrNull()?.alert?.title.orEmpty()
                latestTitle.ifBlank { "${snapshot.activeWatchersCount} active watches" }
            }
            snapshot.activeWatchersCount > 0 -> "All quiet • ${snapshot.activeWatchersCount} active"
            else -> "Tap + Watch to start monitoring"
        }

        views.setTextViewText(R.id.widget_compact_title, titleText)
        views.setTextViewText(R.id.widget_compact_subtitle, subtitleText)

        val targetSection = if (snapshot.unreadCount > 0) SECTION_FINDINGS else SECTION_WATCHES
        views.setOnClickPendingIntent(
            R.id.widget_compact_open_home,
            buildAppPendingIntent(
                context = context,
                uniqueKey = "compact_home",
                section = targetSection
            )
        )
        views.setOnClickPendingIntent(
            R.id.widget_compact_btn_new,
            buildAppPendingIntent(
                context = context,
                uniqueKey = "compact_new",
                section = SECTION_FINDINGS,
                newWatch = true
            )
        )
        views.setOnClickPendingIntent(
            R.id.widget_compact_btn_voice,
            buildAppPendingIntent(
                context = context,
                uniqueKey = "compact_voice",
                section = SECTION_FINDINGS,
                startVoice = true
            )
        )
        views.setOnClickPendingIntent(
            R.id.widget_compact_btn_refresh,
            buildCheckAllBroadcastIntent(context, requestCode = 9101)
        )

        return views
    }

    private fun buildSpotlightRemoteViews(
        context: Context,
        snapshot: WidgetDataSnapshot
    ): RemoteViews {
        val views = RemoteViews(context.packageName, R.layout.widget_scout_spotlight)
        val latest = snapshot.recentAlerts.firstOrNull()

        views.setOnClickPendingIntent(
            R.id.widget_spotlight_btn_refresh,
            buildCheckAllBroadcastIntent(context, requestCode = 9102)
        )

        if (latest != null) {
            val alert = latest.alert
            val badgeLabel = if (snapshot.unreadCount > 0) {
                "${snapshot.unreadCount} NEW"
            } else {
                "INBOX"
            }
            val meta = buildString {
                append(latest.watcherTitle)
                append(" • ")
                append(alert.sourceName.ifBlank { "Web" })
                append(" • ")
                append(UiFormatters.formatRelativeTime(alert.createdAt, emptyLabel = "Just now"))
            }

            views.setTextViewText(R.id.widget_spotlight_header, "LATEST FINDING")
            views.setTextViewText(R.id.widget_spotlight_badge, badgeLabel)
            views.setTextViewText(R.id.widget_spotlight_meta, meta)
            views.setTextViewText(R.id.widget_spotlight_title, alert.title)
            views.setTextViewText(R.id.widget_spotlight_summary, alert.summary)

            val inboxIntent = buildAppPendingIntent(
                context = context,
                uniqueKey = "spotlight_inbox_${alert.id}",
                section = SECTION_FINDINGS,
                alertId = alert.id
            )
            views.setOnClickPendingIntent(R.id.widget_spotlight_body, inboxIntent)
            views.setOnClickPendingIntent(R.id.widget_spotlight_btn_secondary, inboxIntent)
            views.setTextViewText(R.id.widget_spotlight_btn_secondary, "Open Inbox")

            val sourceUrl = alert.sourceUrl?.trim()
                ?.takeIf { it.startsWith("http://") || it.startsWith("https://") }
            if (sourceUrl != null) {
                views.setTextViewText(R.id.widget_spotlight_btn_primary, "Open Source ↗")
                views.setOnClickPendingIntent(
                    R.id.widget_spotlight_btn_primary,
                    buildAppPendingIntent(
                        context = context,
                        uniqueKey = "spotlight_src_${alert.id}",
                        section = SECTION_FINDINGS,
                        alertId = alert.id,
                        externalUrl = sourceUrl
                    )
                )
            } else {
                views.setTextViewText(R.id.widget_spotlight_btn_primary, "View Finding")
                views.setOnClickPendingIntent(R.id.widget_spotlight_btn_primary, inboxIntent)
            }
        } else {
            val badgeLabel = if (snapshot.settings.globalPause) {
                "PAUSED"
            } else {
                "${snapshot.activeWatchersCount} ACTIVE"
            }
            views.setTextViewText(R.id.widget_spotlight_header, "SCOUT SPOTLIGHT")
            views.setTextViewText(R.id.widget_spotlight_badge, badgeLabel)
            views.setTextViewText(
                R.id.widget_spotlight_meta,
                if (snapshot.activeWatchersCount > 0) "Monitoring quietly in background" else "Ready to watch"
            )
            views.setTextViewText(
                R.id.widget_spotlight_title,
                "No findings in inbox — silence by default"
            )
            views.setTextViewText(
                R.id.widget_spotlight_summary,
                if (snapshot.activeWatchersCount > 0) {
                    "Your ${snapshot.activeWatchersCount} active watches will surface confirmed updates here."
                } else {
                    "Create a custom AI watch for news, releases, or marketplace listings."
                }
            )

            views.setTextViewText(R.id.widget_spotlight_btn_primary, "+ New Watch")
            views.setTextViewText(R.id.widget_spotlight_btn_secondary, "Active Watches")

            val newWatchIntent = buildAppPendingIntent(
                context = context,
                uniqueKey = "spotlight_empty_new",
                section = SECTION_FINDINGS,
                newWatch = true
            )
            val watchesIntent = buildAppPendingIntent(
                context = context,
                uniqueKey = "spotlight_empty_watches",
                section = SECTION_WATCHES
            )
            views.setOnClickPendingIntent(R.id.widget_spotlight_body, watchesIntent)
            views.setOnClickPendingIntent(R.id.widget_spotlight_btn_primary, newWatchIntent)
            views.setOnClickPendingIntent(R.id.widget_spotlight_btn_secondary, watchesIntent)
        }

        return views
    }

    private fun buildFeedRemoteViews(
        context: Context,
        appWidgetId: Int,
        snapshot: WidgetDataSnapshot
    ): RemoteViews {
        val views = RemoteViews(context.packageName, R.layout.widget_scout_feed)

        val badgeText = when {
            snapshot.unreadCount > 0 -> "${snapshot.unreadCount} new"
            snapshot.recentAlerts.isNotEmpty() -> "${snapshot.recentAlerts.size}"
            else -> "Quiet"
        }
        views.setTextViewText(R.id.widget_feed_badge, badgeText)

        views.setOnClickPendingIntent(
            R.id.widget_feed_open_inbox,
            buildAppPendingIntent(
                context = context,
                uniqueKey = "feed_header_$appWidgetId",
                section = SECTION_FINDINGS
            )
        )
        views.setOnClickPendingIntent(
            R.id.widget_feed_btn_add,
            buildAppPendingIntent(
                context = context,
                uniqueKey = "feed_add_$appWidgetId",
                section = SECTION_FINDINGS,
                newWatch = true
            )
        )
        views.setOnClickPendingIntent(
            R.id.widget_feed_btn_refresh,
            buildCheckAllBroadcastIntent(context, requestCode = 9200 + appWidgetId)
        )

        val serviceIntent = Intent(context, ScoutFeedRemoteViewsService::class.java).apply {
            putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
            data = Uri.parse(toUri(Intent.URI_INTENT_SCHEME))
        }
        views.setRemoteAdapter(R.id.widget_feed_list, serviceIntent)
        views.setEmptyView(R.id.widget_feed_list, R.id.widget_feed_empty)

        views.setPendingIntentTemplate(
            R.id.widget_feed_list,
            buildCollectionItemTemplatePendingIntent(context, requestCode = 9400 + appWidgetId)
        )

        return views
    }

    private fun buildWatchersRemoteViews(
        context: Context,
        appWidgetId: Int,
        snapshot: WidgetDataSnapshot
    ): RemoteViews {
        val views = RemoteViews(context.packageName, R.layout.widget_scout_watchers)

        val badgeText = if (snapshot.settings.globalPause) {
            "Paused"
        } else {
            "${snapshot.activeWatchersCount} active"
        }
        views.setTextViewText(R.id.widget_watchers_badge, badgeText)

        views.setOnClickPendingIntent(
            R.id.widget_watchers_open_list,
            buildAppPendingIntent(
                context = context,
                uniqueKey = "watchers_header_$appWidgetId",
                section = SECTION_WATCHES
            )
        )
        views.setOnClickPendingIntent(
            R.id.widget_watchers_btn_add,
            buildAppPendingIntent(
                context = context,
                uniqueKey = "watchers_add_$appWidgetId",
                section = SECTION_FINDINGS,
                newWatch = true
            )
        )
        views.setOnClickPendingIntent(
            R.id.widget_watchers_btn_refresh,
            buildCheckAllBroadcastIntent(context, requestCode = 9600 + appWidgetId)
        )

        val serviceIntent = Intent(context, ScoutWatchersRemoteViewsService::class.java).apply {
            putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
            data = Uri.parse(toUri(Intent.URI_INTENT_SCHEME))
        }
        views.setRemoteAdapter(R.id.widget_watchers_list, serviceIntent)
        views.setEmptyView(R.id.widget_watchers_list, R.id.widget_watchers_empty)

        views.setPendingIntentTemplate(
            R.id.widget_watchers_list,
            buildCollectionItemTemplatePendingIntent(context, requestCode = 9800 + appWidgetId)
        )

        return views
    }

    private fun buildAppPendingIntent(
        context: Context,
        uniqueKey: String,
        section: String? = null,
        newWatch: Boolean = false,
        startVoice: Boolean = false,
        alertId: Long? = null,
        watcherId: Long? = null,
        externalUrl: String? = null
    ): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            action = "com.scout.notifier.WIDGET_NAV_$uniqueKey"
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            if (!section.isNullOrBlank()) {
                putExtra(EXTRA_WIDGET_SECTION, section)
            }
            if (newWatch) {
                putExtra(EXTRA_WIDGET_NEW_WATCH, true)
            }
            if (startVoice) {
                putExtra(EXTRA_WIDGET_START_VOICE, true)
            }
            if (alertId != null && alertId > 0L) {
                putExtra(NotificationHelper.EXTRA_ALERT_ID, alertId)
            }
            if (watcherId != null && watcherId > 0L) {
                putExtra(NotificationHelper.EXTRA_WATCHER_ID, watcherId)
            }
            if (!externalUrl.isNullOrBlank()) {
                putExtra(EXTRA_WIDGET_EXTERNAL_URL, externalUrl)
            }
        }

        return PendingIntent.getActivity(
            context,
            uniqueKey.hashCode(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    /**
     * Explicit-component mutable PendingIntent required by Android 12–16 (`targetSdk = 35`)
     * for ListView collection `fillInIntent` item clicks.
     */
    private fun buildCollectionItemTemplatePendingIntent(
        context: Context,
        requestCode: Int
    ): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            action = ACTION_WIDGET_ITEM_TAP
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
        } else {
            PendingIntent.FLAG_UPDATE_CURRENT
        }
        return PendingIntent.getActivity(context, requestCode, intent, flags)
    }

    private fun buildCheckAllBroadcastIntent(
        context: Context,
        requestCode: Int
    ): PendingIntent {
        val intent = Intent(context, ScoutWidgetActionReceiver::class.java).apply {
            action = ACTION_WIDGET_CHECK_ALL
        }
        return PendingIntent.getBroadcast(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    internal fun bindFindingRow(row: RemoteViews, entry: AlertWithWatcher) {
        val alert = entry.alert
        row.setViewVisibility(
            R.id.widget_finding_unread_dot,
            if (alert.isRead) View.GONE else View.VISIBLE
        )
        row.setTextViewText(R.id.widget_finding_watcher, entry.watcherTitle)
        val sourceAndTime = buildString {
            append(alert.sourceName.ifBlank { "Web" })
            append(" • ")
            append(UiFormatters.formatRelativeTime(alert.createdAt, emptyLabel = "Just now"))
        }
        row.setTextViewText(R.id.widget_finding_meta, sourceAndTime)
        row.setTextViewText(R.id.widget_finding_title, alert.title)
        row.setTextViewText(R.id.widget_finding_summary, alert.summary)

        val fillIn = Intent().apply {
            putExtra(NotificationHelper.EXTRA_ALERT_ID, alert.id)
            putExtra(EXTRA_WIDGET_SECTION, SECTION_FINDINGS)
        }
        row.setOnClickFillInIntent(R.id.widget_finding_item_root, fillIn)
    }

    internal fun bindWatcherRow(row: RemoteViews, watcher: WatcherEntity) {
        val dotRes = when {
            !watcher.lastError.isNullOrBlank() -> R.drawable.dot_widget_coral
            watcher.isActive -> R.drawable.dot_widget_green
            else -> R.drawable.dot_widget_muted
        }
        row.setImageViewResource(R.id.widget_watcher_dot, dotRes)
        row.setTextViewText(R.id.widget_watcher_title, watcher.title)
        row.setTextViewText(
            R.id.widget_watcher_freq,
            if (watcher.isActive) UiFormatters.formatFrequencyShort(watcher.checkFrequencyHours) else "Paused"
        )
        row.setTextViewText(
            R.id.widget_watcher_summary,
            watcher.summary.ifBlank { watcher.criteria }
        )

        val metaText = when {
            !watcher.lastError.isNullOrBlank() -> "Issue: ${watcher.lastError}"
            watcher.lastCheckedAt != null -> {
                val checkedLabel = UiFormatters.formatRelativeTime(watcher.lastCheckedAt)
                val matchSuffix = watcher.lastMatchAt?.let {
                    " • Match ${UiFormatters.formatRelativeTime(it)}"
                }.orEmpty()
                "Checked $checkedLabel$matchSuffix"
            }
            else -> "Waiting for first check"
        }
        row.setTextViewText(R.id.widget_watcher_meta, metaText)

        val fillIn = Intent().apply {
            putExtra(NotificationHelper.EXTRA_WATCHER_ID, watcher.id)
        }
        row.setOnClickFillInIntent(R.id.widget_watcher_item_root, fillIn)
    }
}
