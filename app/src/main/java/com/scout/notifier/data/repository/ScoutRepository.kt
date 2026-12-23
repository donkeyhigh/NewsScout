package com.scout.notifier.data.repository

import com.scout.notifier.data.db.AlertEntity
import com.scout.notifier.data.db.AlertWithWatcher
import com.scout.notifier.data.db.CheckLogEntity
import com.scout.notifier.data.db.ScoutDatabase
import com.scout.notifier.data.db.SeenItemEntity
import com.scout.notifier.data.db.WatcherEntity
import com.scout.notifier.data.model.ChatMessage
import com.scout.notifier.data.model.CompiledWatcherSpec
import com.scout.notifier.data.model.NoiseThreshold
import com.scout.notifier.data.model.SearchType
import com.scout.notifier.data.model.WatcherMode
import com.scout.notifier.util.HashUtils
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

class ScoutRepository(private val db: ScoutDatabase) {

    private val watcherDao = db.watcherDao()
    private val alertDao = db.alertDao()
    private val seenItemDao = db.seenItemDao()
    private val checkLogDao = db.checkLogDao()

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    // --- Watchers ---

    fun observeAllWatchers(): Flow<List<WatcherEntity>> = watcherDao.observeAllWatchers()

    fun observeActiveWatchers(): Flow<List<WatcherEntity>> = watcherDao.observeActiveWatchers()

    fun observeWatcherById(id: Long): Flow<WatcherEntity?> = watcherDao.observeWatcherById(id)

    suspend fun getWatcherById(id: Long): WatcherEntity? = watcherDao.getWatcherById(id)

    suspend fun getActiveWatchers(): List<WatcherEntity> = watcherDao.getActiveWatchers()

    suspend fun createWatcherFromCompiledSpec(
        spec: CompiledWatcherSpec,
        conversation: List<ChatMessage>,
        staleMonthsThreshold: Int = 6
    ): Long {
        val normalizedSearchType = SearchType.normalize(
            if (!spec.targetUrl.isNullOrBlank() && spec.searchType == SearchType.MARKETPLACE) {
                SearchType.MARKETPLACE
            } else {
                spec.searchType
            }
        )
        val clampedFreq = spec.checkFrequencyHours.coerceIn(1, 168)
        val entity = WatcherEntity(
            title = spec.title.trim().ifEmpty { "Untitled Watch" },
            summary = spec.summary.trim().ifEmpty { spec.criteria.trim() },
            searchType = normalizedSearchType,
            targetUrl = spec.targetUrl?.trim()?.takeIf { it.isNotEmpty() },
            checkFrequencyHours = clampedFreq,
            criteria = spec.criteria.trim(),
            noiseThreshold = NoiseThreshold.normalize(spec.noiseThreshold),
            mode = WatcherMode.normalize(spec.mode),
            isActive = true,
            createdAt = System.currentTimeMillis(),
            staleMonthsThreshold = staleMonthsThreshold.coerceIn(1, 36),
            conversationJson = encodeConversation(conversation)
        )
        return watcherDao.insertWatcher(entity)
    }

    suspend fun updateWatcher(watcher: WatcherEntity) = watcherDao.updateWatcher(watcher)

    suspend fun setWatcherActive(id: Long, isActive: Boolean) = watcherDao.setWatcherActive(id, isActive)

    suspend fun deleteWatcher(id: Long) = watcherDao.deleteWatcherById(id)

    fun decodeConversation(conversationJson: String): List<ChatMessage> {
        if (conversationJson.isBlank()) return emptyList()
        return try {
            json.decodeFromString<List<ChatMessage>>(conversationJson)
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun encodeConversation(messages: List<ChatMessage>): String {
        return json.encodeToString(messages)
    }

    // --- Alerts & Feedback ---

    fun observeInboxAlerts(): Flow<List<AlertWithWatcher>> = alertDao.observeInboxAlertsWithWatcher()

    fun observeArchivedAlerts(): Flow<List<AlertWithWatcher>> = alertDao.observeArchivedAlertsWithWatcher()

    fun observeAlertsForWatcher(watcherId: Long): Flow<List<AlertEntity>> =
        alertDao.observeAlertsForWatcher(watcherId)

    fun observeUnreadAlertCount(): Flow<Int> = alertDao.observeUnreadCount()

    suspend fun markAlertRead(alertId: Long, isRead: Boolean = true) = alertDao.setRead(alertId, isRead)

    suspend fun markAllAlertsRead() = alertDao.markAllRead()

    suspend fun archiveAlert(alertId: Long, archived: Boolean = true) =
        alertDao.setArchived(alertId, archived)

    /**
     * Records negative feedback ("not_this" or "too_early") on an alert, optionally archives it,
     * and propagates that feedback into `seen_items` so future Gemini checks steer away from it.
     */
    suspend fun applyAlertFeedback(
        alertId: Long,
        feedbackTag: String?,
        archiveAlert: Boolean = true
    ) {
        val alert = alertDao.getAlertById(alertId) ?: return
        alertDao.setFeedback(alertId, feedbackTag, archiveAlert)

        val itemHash = HashUtils.computeItemHash(alert.sourceUrl, alert.title)
        val updatedRows = seenItemDao.updateFeedbackByHash(
            watcherId = alert.watcherId,
            hash = itemHash,
            feedback = feedbackTag
        )
        if (updatedRows == 0 && feedbackTag != null) {
            seenItemDao.upsertSeenItem(
                SeenItemEntity(
                    watcherId = alert.watcherId,
                    itemHashOrId = itemHash,
                    title = alert.title,
                    url = alert.sourceUrl,
                    negativeFeedback = feedbackTag,
                    seenAt = System.currentTimeMillis()
                )
            )
        }
    }

    // --- Check Logs ---

    fun observeLogsForWatcher(watcherId: Long, limit: Int = 50): Flow<List<CheckLogEntity>> =
        checkLogDao.observeLogsForWatcher(watcherId, limit)

    fun observeRecentLogs(limit: Int = 100): Flow<List<CheckLogEntity>> =
        checkLogDao.observeRecentLogs(limit)
}
