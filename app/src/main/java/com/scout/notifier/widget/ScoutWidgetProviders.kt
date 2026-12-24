package com.scout.notifier.widget

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.widget.Toast
import com.scout.notifier.worker.WorkScheduler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

abstract class BaseScoutWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray
    ) {
        val pendingResult = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                ScoutWidgetUpdater.refreshAllWidgets(context.applicationContext)
            } finally {
                pendingResult.finish()
            }
        }
    }

    override fun onEnabled(context: Context) {
        super.onEnabled(context)
        ScoutWidgetUpdater.enqueueRefreshAll(context)
    }
}

/** Layout 1: 4x1 Compact Spotlight Bar (Unread count + New Watch + Live Voice + Check Now) */
class ScoutCompactWidgetProvider : BaseScoutWidgetProvider()

/** Layout 2: 4x2 Spotlight Latest Finding Card */
class ScoutSpotlightWidgetProvider : BaseScoutWidgetProvider()

/** Layout 3: 4x3 Scrollable Findings Inbox Feed */
class ScoutFeedWidgetProvider : BaseScoutWidgetProvider()

/** Layout 4: 4x2 / 4x3 Scrollable Active Watches Status Dashboard */
class ScoutWatchersWidgetProvider : BaseScoutWidgetProvider()

class ScoutWidgetActionReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != ScoutWidgetUpdater.ACTION_WIDGET_CHECK_ALL) return
        WorkScheduler.triggerImmediateSweepAll(context.applicationContext)
        Toast.makeText(
            context.applicationContext,
            "Scout: Checking active watches...",
            Toast.LENGTH_SHORT
        ).show()
        ScoutWidgetUpdater.enqueueRefreshAll(context.applicationContext)
    }
}
