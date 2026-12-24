package com.scout.notifier.worker

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.scout.notifier.ScoutApp
import com.scout.notifier.widget.ScoutWidgetUpdater
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class BootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_MY_PACKAGE_REPLACED) {
            return
        }

        val pendingResult = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                val app = context.applicationContext as? ScoutApp ?: return@launch
                val settings = app.container.settingsStore.getSnapshot()
                if (!settings.globalPause) {
                    WorkScheduler.schedulePeriodicWatcherSweep(context)
                }
                if (settings.digestEnabled) {
                    WorkScheduler.scheduleNextDailyDigest(
                        context = context,
                        hour = settings.digestHour,
                        minute = settings.digestMinute
                    )
                }
                ScoutWidgetUpdater.refreshAllWidgets(context)
            } finally {
                pendingResult.finish()
            }
        }
    }
}
