package com.scout.notifier

import android.app.Application
import com.scout.notifier.di.AppContainer
import com.scout.notifier.worker.WorkScheduler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class ScoutApp : Application() {

    lateinit var container: AppContainer
        private set

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        container.notificationHelper.ensureChannelsCreated()

        appScope.launch {
            val settings = container.settingsStore.getSnapshot()
            if (!settings.globalPause) {
                WorkScheduler.schedulePeriodicWatcherSweep(this@ScoutApp)
            }
            if (settings.digestEnabled) {
                WorkScheduler.scheduleNextDailyDigest(
                    context = this@ScoutApp,
                    hour = settings.digestHour,
                    minute = settings.digestMinute
                )
            }
        }
    }
}
