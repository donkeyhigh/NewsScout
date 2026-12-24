package com.scout.notifier.worker

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.scout.notifier.ScoutApp

class WatcherCheckWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val container = (applicationContext as ScoutApp).container
        val targetWatcherId = inputData.getLong(KEY_WATCHER_ID, -1L)
        val forceManual = inputData.getBoolean(KEY_FORCE_MANUAL, false)

        return try {
            if (targetWatcherId > 0L) {
                val summary = container.checkEngine.runSingleWatcherCheck(
                    watcherId = targetWatcherId,
                    forceManual = forceManual
                )
                if (summary?.error != null && !forceManual && runAttemptCount < 2) {
                    Result.retry()
                } else {
                    Result.success()
                }
            } else if (forceManual) {
                container.checkEngine.runManualSweepAll()
                Result.success()
            } else {
                container.checkEngine.runPeriodicSweep()
                Result.success()
            }
        } catch (_: Exception) {
            if (runAttemptCount < 2) Result.retry() else Result.failure()
        }
    }

    companion object {
        const val KEY_WATCHER_ID = "watcher_id"
        const val KEY_FORCE_MANUAL = "force_manual"
    }
}
