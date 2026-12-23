package com.scout.notifier.worker

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.scout.notifier.ScoutApp

class DigestWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val container = (applicationContext as ScoutApp).container
        val settings = container.settingsStore.getSnapshot()
        val alertDao = container.database.alertDao()

        return try {
            val pendingAlerts = alertDao.getPendingDigestAlerts()
            if (pendingAlerts.isNotEmpty()) {
                if (settings.isWithinQuietHours()) {
                    // Still inside quiet hours — reschedule right after quiet hours end
                    WorkScheduler.scheduleDeferredDigestDelivery(
                        context = applicationContext,
                        settings = settings,
                        deferredDuringQuietHours = true
                    )
                    return Result.success()
                }
                container.notificationHelper.notifyDigest(pendingAlerts)
                alertDao.clearPendingDigest(pendingAlerts.map { it.id })
            }

            if (settings.digestEnabled) {
                WorkScheduler.scheduleNextDailyDigest(
                    context = applicationContext,
                    hour = settings.digestHour,
                    minute = settings.digestMinute
                )
            }
            Result.success()
        } catch (_: Exception) {
            if (runAttemptCount < 2) Result.retry() else Result.failure()
        }
    }
}
