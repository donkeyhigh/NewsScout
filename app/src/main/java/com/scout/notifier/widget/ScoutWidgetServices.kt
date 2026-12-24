package com.scout.notifier.widget

import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import android.widget.RemoteViewsService
import com.scout.notifier.R
import com.scout.notifier.ScoutApp
import com.scout.notifier.data.db.AlertWithWatcher
import com.scout.notifier.data.db.ScoutDatabase
import com.scout.notifier.data.db.WatcherEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking

class ScoutFeedRemoteViewsService : RemoteViewsService() {
    override fun onGetViewFactory(intent: Intent): RemoteViewsFactory {
        return FindingsRemoteViewsFactory(applicationContext)
    }
}

class ScoutWatchersRemoteViewsService : RemoteViewsService() {
    override fun onGetViewFactory(intent: Intent): RemoteViewsFactory {
        return WatchersRemoteViewsFactory(applicationContext)
    }
}

private class FindingsRemoteViewsFactory(
    private val appContext: Context
) : RemoteViewsService.RemoteViewsFactory {

    private var items: List<AlertWithWatcher> = emptyList()

    override fun onCreate() = Unit

    override fun onDataSetChanged() {
        val db = (appContext as? ScoutApp)?.container?.database
            ?: ScoutDatabase.getInstance(appContext)
        items = runBlocking(Dispatchers.IO) {
            runCatching { db.alertDao().getRecentInboxAlertsWithWatcher(limit = 25) }
                .getOrDefault(emptyList())
        }
    }

    override fun onDestroy() {
        items = emptyList()
    }

    override fun getCount(): Int = items.size

    override fun getViewAt(position: Int): RemoteViews? {
        val entry = items.getOrNull(position) ?: return null
        val row = RemoteViews(appContext.packageName, R.layout.widget_item_finding)
        ScoutWidgetUpdater.bindFindingRow(row, entry)
        return row
    }

    override fun getLoadingView(): RemoteViews? = null

    override fun getViewTypeCount(): Int = 1

    override fun getItemId(position: Int): Long = items.getOrNull(position)?.alert?.id ?: position.toLong()

    override fun hasStableIds(): Boolean = true
}

private class WatchersRemoteViewsFactory(
    private val appContext: Context
) : RemoteViewsService.RemoteViewsFactory {

    private var watchers: List<WatcherEntity> = emptyList()

    override fun onCreate() = Unit

    override fun onDataSetChanged() {
        val db = (appContext as? ScoutApp)?.container?.database
            ?: ScoutDatabase.getInstance(appContext)
        watchers = runBlocking(Dispatchers.IO) {
            runCatching { db.watcherDao().getAllWatchers() }
                .getOrDefault(emptyList())
        }
    }

    override fun onDestroy() {
        watchers = emptyList()
    }

    override fun getCount(): Int = watchers.size

    override fun getViewAt(position: Int): RemoteViews? {
        val watcher = watchers.getOrNull(position) ?: return null
        val row = RemoteViews(appContext.packageName, R.layout.widget_item_watcher)
        ScoutWidgetUpdater.bindWatcherRow(row, watcher)
        return row
    }

    override fun getLoadingView(): RemoteViews? = null

    override fun getViewTypeCount(): Int = 1

    override fun getItemId(position: Int): Long = watchers.getOrNull(position)?.id ?: position.toLong()

    override fun hasStableIds(): Boolean = true
}
