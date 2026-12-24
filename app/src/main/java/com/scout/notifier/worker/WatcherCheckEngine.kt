package com.scout.notifier.worker

import android.content.Context
import com.scout.notifier.data.db.AlertEntity
import com.scout.notifier.data.db.CheckLogEntity
import com.scout.notifier.data.db.ScoutDatabase
import com.scout.notifier.data.db.WatcherEntity
import com.scout.notifier.data.gemini.GeminiClient
import com.scout.notifier.data.model.ConfidenceLevel
import com.scout.notifier.data.model.SearchType
import com.scout.notifier.data.model.WatcherMode
import com.scout.notifier.data.prefs.AppSettings
import com.scout.notifier.data.prefs.SettingsStore
import com.scout.notifier.notification.NotificationHelper
import com.scout.notifier.rss.ScoutRssManager
import com.scout.notifier.util.HashUtils
import com.scout.notifier.widget.ScoutWidgetUpdater

data class SingleCheckSummary(
    val watcherId: Long,
    val hadUpdate: Boolean,
    val alertId: Long? = null,
    val note: String,
    val error: String? = null,
    val tokensUsed: Int = 0
)

class WatcherCheckEngine(
    private val appContext: Context,
    private val db: ScoutDatabase,
    private val settingsStore: SettingsStore,
    private val geminiClient: GeminiClient,
    private val notificationHelper: NotificationHelper,
    private val rssManager: ScoutRssManager? = null
) {
    private val watcherDao = db.watcherDao()
    private val alertDao = db.alertDao()
    private val seenItemDao = db.seenItemDao()
    private val checkLogDao = db.checkLogDao()

    suspend fun runPeriodicSweep(): List<SingleCheckSummary> {
        val settings = settingsStore.getSnapshot()
        if (settings.globalPause || !settings.hasApiKey) {
            return emptyList()
        }

        val now = System.currentTimeMillis()
        val activeWatchers = watcherDao.getActiveWatchers()
        val summaries = mutableListOf<SingleCheckSummary>()

        for (watcher in activeWatchers) {
            if (expireWatcherIfStale(watcher, now)) {
                continue
            }
            if (isWatcherDue(watcher, now)) {
                summaries += executeWatcherCheck(watcher, settings, notifyOnMatch = true)
            }
        }
        if (summaries.any { it.hadUpdate }) {
            rssManager?.syncGistFeedsBestEffort()
        }
        ScoutWidgetUpdater.refreshAllWidgets(appContext)
        return summaries
    }

    suspend fun runManualSweepAll(): List<SingleCheckSummary> {
        val settings = settingsStore.getSnapshot()
        if (!settings.hasApiKey) {
            return emptyList()
        }
        val activeWatchers = watcherDao.getActiveWatchers()
        val summaries = mutableListOf<SingleCheckSummary>()
        for (watcher in activeWatchers) {
            summaries += executeWatcherCheck(watcher, settings, notifyOnMatch = true)
        }
        if (summaries.any { it.hadUpdate }) {
            rssManager?.syncGistFeedsBestEffort()
        }
        ScoutWidgetUpdater.refreshAllWidgets(appContext)
        return summaries
    }

    suspend fun runSingleWatcherCheck(
        watcherId: Long,
        forceManual: Boolean = true
    ): SingleCheckSummary? {
        val watcher = watcherDao.getWatcherById(watcherId) ?: return null
        val settings = settingsStore.getSnapshot()
        if (!forceManual && (settings.globalPause || !watcher.isActive)) {
            return null
        }
        val summary = executeWatcherCheck(watcher, settings, notifyOnMatch = true)
        if (summary.hadUpdate) {
            rssManager?.syncGistFeedsBestEffort()
        }
        ScoutWidgetUpdater.refreshAllWidgets(appContext)
        return summary
    }

    private suspend fun expireWatcherIfStale(watcher: WatcherEntity, now: Long): Boolean {
        val months = watcher.staleMonthsThreshold
        if (months <= 0) return false
        val anchorTime = watcher.lastMatchAt ?: watcher.createdAt
        val thresholdMs = months.toLong() * THIRTY_DAYS_MS
        if (now - anchorTime < thresholdMs) return false

        val note = "Auto-paused after $months months with no matching updates."
        watcherDao.updateCheckOutcome(
            id = watcher.id,
            checkedAt = watcher.lastCheckedAt ?: now,
            matchAt = null,
            lastError = note,
            isActive = false
        )
        checkLogDao.insertLog(
            CheckLogEntity(
                watcherId = watcher.id,
                checkedAt = now,
                hadUpdate = false,
                note = note,
                tokensUsed = 0
            )
        )
        return true
    }

    private fun isWatcherDue(watcher: WatcherEntity, now: Long): Boolean {
        val lastChecked = watcher.lastCheckedAt ?: return true
        val intervalMs = watcher.checkFrequencyHours.coerceAtLeast(1) * ONE_HOUR_MS
        return (now - lastChecked) >= (intervalMs - DUE_GRACE_WINDOW_MS)
    }

    private suspend fun executeWatcherCheck(
        watcher: WatcherEntity,
        settings: AppSettings,
        notifyOnMatch: Boolean
    ): SingleCheckSummary {
        val now = System.currentTimeMillis()
        return try {
            val recentSeen = seenItemDao.getRecentSeenItems(watcher.id, limit = 10)
            val negativeFeedback = seenItemDao.getNegativeFeedbackItems(watcher.id, limit = 15)
            val allSeenHashes = seenItemDao.getSeenHashesForWatcher(watcher.id).toSet()

            val outcome = geminiClient.checkWatcher(
                watcher = watcher,
                seenItems = recentSeen,
                negativeFeedback = negativeFeedback,
                allSeenHashes = allSeenHashes
            )

            settingsStore.recordTokenUsage(
                promptTokens = outcome.usage.promptTokens,
                candidateTokens = outcome.usage.candidateTokens,
                totalTokens = outcome.usage.totalTokens,
                incrementCheckCount = true
            )

            val checkResponse = outcome.response
            val candidateHash = checkResponse.matchedItemId
                ?: HashUtils.computeItemHash(checkResponse.url, checkResponse.title)

            // Guard against duplicate alerts on news stories already recorded in seen_items
            val isDuplicateNewsMatch = checkResponse.hasUpdate &&
                watcher.searchType == SearchType.NEWS &&
                candidateHash in allSeenHashes

            if (outcome.newlySeenItems.isNotEmpty()) {
                seenItemDao.insertIgnoreAll(outcome.newlySeenItems)
                seenItemDao.pruneOldSeenItems(watcher.id, keepCount = 250)
            }

            if (checkResponse.hasUpdate && !isDuplicateNewsMatch && checkResponse.title.isNotBlank()) {
                val isQuietNow = settings.isWithinQuietHours()
                val deferToDigest = isQuietNow ||
                    (settings.digestEnabled && checkResponse.confidence != ConfidenceLevel.HIGH)

                val alertToInsert = AlertEntity(
                    watcherId = watcher.id,
                    title = checkResponse.title.trim(),
                    summary = checkResponse.summary.trim().ifEmpty { watcher.summary },
                    sourceUrl = checkResponse.url,
                    sourceName = checkResponse.sourceName?.takeIf { it.isNotBlank() }
                        ?: HashUtils.extractSourceName(checkResponse.url),
                    confidence = ConfidenceLevel.normalize(checkResponse.confidence),
                    createdAt = now,
                    isRead = false,
                    isArchived = false,
                    feedbackTag = null,
                    isPendingDigest = deferToDigest
                )

                val insertedAlertId = alertDao.insertAlert(alertToInsert)
                val insertedAlert = alertToInsert.copy(id = insertedAlertId)

                val nextIsActive = if (watcher.mode == WatcherMode.ONE_SHOT) false else watcher.isActive
                watcherDao.updateCheckOutcome(
                    id = watcher.id,
                    checkedAt = now,
                    matchAt = now,
                    lastError = null,
                    isActive = nextIsActive
                )

                val matchNote = buildString {
                    append(outcome.diagnosticNote.ifBlank { "Update found: ${insertedAlert.title}" })
                    if (!nextIsActive && watcher.isActive) {
                        append(" (One-shot completed)")
                    }
                }

                checkLogDao.insertLog(
                    CheckLogEntity(
                        watcherId = watcher.id,
                        checkedAt = now,
                        hadUpdate = true,
                        note = matchNote,
                        error = null,
                        tokensUsed = outcome.usage.totalTokens
                    )
                )
                checkLogDao.pruneOldLogs(watcher.id)

                if (notifyOnMatch) {
                    if (!deferToDigest) {
                        notificationHelper.notifyInstantAlert(insertedAlert, watcher.title)
                    } else {
                        WorkScheduler.scheduleDeferredDigestDelivery(
                            context = appContext,
                            settings = settings,
                            deferredDuringQuietHours = isQuietNow
                        )
                    }
                }

                SingleCheckSummary(
                    watcherId = watcher.id,
                    hadUpdate = true,
                    alertId = insertedAlertId,
                    note = matchNote,
                    tokensUsed = outcome.usage.totalTokens
                )
            } else {
                val silentNote = if (isDuplicateNewsMatch) {
                    "Suppressed duplicate story already in seen history."
                } else {
                    outcome.diagnosticNote.ifBlank { "No new qualifying updates." }
                }

                watcherDao.updateCheckOutcome(
                    id = watcher.id,
                    checkedAt = now,
                    matchAt = null,
                    lastError = null,
                    isActive = watcher.isActive
                )

                checkLogDao.insertLog(
                    CheckLogEntity(
                        watcherId = watcher.id,
                        checkedAt = now,
                        hadUpdate = false,
                        note = silentNote,
                        error = null,
                        tokensUsed = outcome.usage.totalTokens
                    )
                )
                checkLogDao.pruneOldLogs(watcher.id)

                SingleCheckSummary(
                    watcherId = watcher.id,
                    hadUpdate = false,
                    note = silentNote,
                    tokensUsed = outcome.usage.totalTokens
                )
            }
        } catch (e: Exception) {
            val cleanError = (e.message ?: e::class.java.simpleName).take(240)
            watcherDao.updateLastError(watcher.id, cleanError)
            checkLogDao.insertLog(
                CheckLogEntity(
                    watcherId = watcher.id,
                    checkedAt = now,
                    hadUpdate = false,
                    note = "Check failed",
                    error = cleanError,
                    tokensUsed = 0
                )
            )
            checkLogDao.pruneOldLogs(watcher.id)

            SingleCheckSummary(
                watcherId = watcher.id,
                hadUpdate = false,
                note = "Check failed",
                error = cleanError,
                tokensUsed = 0
            )
        }
    }

    companion object {
        private const val ONE_HOUR_MS = 3_600_000L
        private const val DUE_GRACE_WINDOW_MS = 5 * 60_000L
        private const val THIRTY_DAYS_MS = 30L * 24L * ONE_HOUR_MS
    }
}
