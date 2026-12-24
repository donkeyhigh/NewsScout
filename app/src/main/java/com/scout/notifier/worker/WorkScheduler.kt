package com.scout.notifier.worker

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.Data
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import com.scout.notifier.data.prefs.AppSettings
import java.time.Duration
import java.time.LocalDateTime
import java.time.LocalTime
import java.util.UUID
import java.util.concurrent.TimeUnit

object WorkScheduler {

    const val UNIQUE_PERIODIC_SWEEP_WORK = "scout_periodic_watcher_sweep"
    const val UNIQUE_DIGEST_DELIVERY_WORK = "scout_digest_delivery"
    private const val TAG_MANUAL_CHECK = "scout_manual_check"

    fun schedulePeriodicWatcherSweep(
        context: Context,
        replaceExisting: Boolean = false
    ) {
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()

        val request = PeriodicWorkRequestBuilder<WatcherCheckWorker>(1, TimeUnit.HOURS)
            .setConstraints(constraints)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.MINUTES)
            .build()

        val policy = if (replaceExisting) {
            ExistingPeriodicWorkPolicy.UPDATE
        } else {
            ExistingPeriodicWorkPolicy.KEEP
        }

        WorkManager.getInstance(context).enqueueUniquePeriodicWork(
            UNIQUE_PERIODIC_SWEEP_WORK,
            policy,
            request
        )
    }

    fun cancelPeriodicWatcherSweep(context: Context) {
        WorkManager.getInstance(context).cancelUniqueWork(UNIQUE_PERIODIC_SWEEP_WORK)
    }

    fun triggerImmediateCheck(
        context: Context,
        watcherId: Long,
        forceManual: Boolean = true
    ): UUID {
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()

        val input = Data.Builder()
            .putLong(WatcherCheckWorker.KEY_WATCHER_ID, watcherId)
            .putBoolean(WatcherCheckWorker.KEY_FORCE_MANUAL, forceManual)
            .build()

        val request = OneTimeWorkRequestBuilder<WatcherCheckWorker>()
            .setConstraints(constraints)
            .setInputData(input)
            .addTag(TAG_MANUAL_CHECK)
            .addTag("watcher_$watcherId")
            .build()

        WorkManager.getInstance(context).enqueueUniqueWork(
            "scout_check_watcher_$watcherId",
            ExistingWorkPolicy.REPLACE,
            request
        )
        return request.id
    }

    fun triggerImmediateSweepAll(context: Context): UUID {
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()

        val input = Data.Builder()
            .putLong(WatcherCheckWorker.KEY_WATCHER_ID, -1L)
            .putBoolean(WatcherCheckWorker.KEY_FORCE_MANUAL, true)
            .build()

        val request = OneTimeWorkRequestBuilder<WatcherCheckWorker>()
            .setConstraints(constraints)
            .setInputData(input)
            .addTag(TAG_MANUAL_CHECK)
            .build()

        WorkManager.getInstance(context).enqueueUniqueWork(
            "scout_manual_sweep_all",
            ExistingWorkPolicy.REPLACE,
            request
        )
        return request.id
    }

    fun scheduleNextDailyDigest(
        context: Context,
        hour: Int,
        minute: Int
    ) {
        val delayMs = computeDelayUntilTimeMillis(hour, minute)
        val request = OneTimeWorkRequestBuilder<DigestWorker>()
            .setInitialDelay(delayMs, TimeUnit.MILLISECONDS)
            .build()

        WorkManager.getInstance(context).enqueueUniqueWork(
            UNIQUE_DIGEST_DELIVERY_WORK,
            ExistingWorkPolicy.REPLACE,
            request
        )
    }

    fun scheduleDeferredDigestDelivery(
        context: Context,
        settings: AppSettings,
        deferredDuringQuietHours: Boolean
    ) {
        val (targetHour, targetMinute) = if (settings.digestEnabled) {
            settings.digestHour to settings.digestMinute
        } else if (deferredDuringQuietHours && settings.quietHoursEnabled) {
            settings.quietEndHour to settings.quietEndMinute
        } else {
            settings.digestHour to settings.digestMinute
        }

        val delayMs = computeDelayUntilTimeMillis(targetHour, targetMinute)
        val request = OneTimeWorkRequestBuilder<DigestWorker>()
            .setInitialDelay(delayMs, TimeUnit.MILLISECONDS)
            .build()

        WorkManager.getInstance(context).enqueueUniqueWork(
            UNIQUE_DIGEST_DELIVERY_WORK,
            ExistingWorkPolicy.KEEP,
            request
        )
    }

    fun cancelDigestSchedule(context: Context) {
        WorkManager.getInstance(context).cancelUniqueWork(UNIQUE_DIGEST_DELIVERY_WORK)
    }

    internal fun computeDelayUntilTimeMillis(targetHour: Int, targetMinute: Int): Long {
        val now = LocalDateTime.now()
        val targetTime = LocalTime.of(targetHour.coerceIn(0, 23), targetMinute.coerceIn(0, 59))
        var nextTrigger = now.with(targetTime)
        if (!nextTrigger.isAfter(now.plusSeconds(30))) {
            nextTrigger = nextTrigger.plusDays(1)
        }
        return Duration.between(now, nextTrigger).toMillis().coerceAtLeast(60_000L)
    }
}
