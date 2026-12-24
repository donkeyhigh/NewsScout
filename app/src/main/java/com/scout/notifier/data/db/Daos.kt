package com.scout.notifier.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface WatcherDao {

    @Query("SELECT * FROM watchers ORDER BY isActive DESC, createdAt DESC")
    fun observeAllWatchers(): Flow<List<WatcherEntity>>

    @Query("SELECT * FROM watchers ORDER BY isActive DESC, createdAt DESC")
    suspend fun getAllWatchers(): List<WatcherEntity>

    @Query("SELECT * FROM watchers WHERE isActive = 1 ORDER BY createdAt DESC")
    fun observeActiveWatchers(): Flow<List<WatcherEntity>>

    @Query("SELECT * FROM watchers WHERE id = :id LIMIT 1")
    fun observeWatcherById(id: Long): Flow<WatcherEntity?>

    @Query("SELECT * FROM watchers WHERE isActive = 1")
    suspend fun getActiveWatchers(): List<WatcherEntity>

    @Query("SELECT * FROM watchers WHERE id = :id LIMIT 1")
    suspend fun getWatcherById(id: Long): WatcherEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertWatcher(watcher: WatcherEntity): Long

    @Update
    suspend fun updateWatcher(watcher: WatcherEntity)

    @Query("UPDATE watchers SET isActive = :isActive, lastError = CASE WHEN :isActive = 1 THEN NULL ELSE lastError END WHERE id = :id")
    suspend fun setWatcherActive(id: Long, isActive: Boolean)

    @Query(
        """
        UPDATE watchers
        SET lastCheckedAt = :checkedAt,
            lastMatchAt = COALESCE(:matchAt, lastMatchAt),
            lastError = :lastError,
            isActive = :isActive
        WHERE id = :id
        """
    )
    suspend fun updateCheckOutcome(
        id: Long,
        checkedAt: Long,
        matchAt: Long?,
        lastError: String?,
        isActive: Boolean
    )

    @Query("UPDATE watchers SET lastError = :error WHERE id = :id")
    suspend fun updateLastError(id: Long, error: String?)

    @Query("DELETE FROM watchers WHERE id = :id")
    suspend fun deleteWatcherById(id: Long)
}

@Dao
interface AlertDao {

    @Query(
        """
        SELECT alerts.*,
               watchers.title AS watcherTitle,
               watchers.searchType AS watcherSearchType
        FROM alerts
        INNER JOIN watchers ON watchers.id = alerts.watcherId
        WHERE alerts.isArchived = 0
        ORDER BY alerts.createdAt DESC
        """
    )
    fun observeInboxAlertsWithWatcher(): Flow<List<AlertWithWatcher>>

    @Query(
        """
        SELECT alerts.*,
               watchers.title AS watcherTitle,
               watchers.searchType AS watcherSearchType
        FROM alerts
        INNER JOIN watchers ON watchers.id = alerts.watcherId
        WHERE alerts.isArchived = 1
        ORDER BY alerts.createdAt DESC
        """
    )
    fun observeArchivedAlertsWithWatcher(): Flow<List<AlertWithWatcher>>

    @Query("SELECT * FROM alerts WHERE watcherId = :watcherId ORDER BY createdAt DESC")
    fun observeAlertsForWatcher(watcherId: Long): Flow<List<AlertEntity>>

    @Query("SELECT COUNT(*) FROM alerts WHERE isRead = 0 AND isArchived = 0")
    fun observeUnreadCount(): Flow<Int>

    @Query("SELECT COUNT(*) FROM alerts WHERE isRead = 0 AND isArchived = 0")
    suspend fun getUnreadCount(): Int

    @Query(
        """
        SELECT alerts.*,
               watchers.title AS watcherTitle,
               watchers.searchType AS watcherSearchType
        FROM alerts
        INNER JOIN watchers ON watchers.id = alerts.watcherId
        WHERE alerts.isArchived = 0
        ORDER BY alerts.createdAt DESC
        LIMIT :limit
        """
    )
    suspend fun getRecentInboxAlertsWithWatcher(limit: Int = 30): List<AlertWithWatcher>

    @Query(
        """
        SELECT alerts.*,
               watchers.title AS watcherTitle,
               watchers.searchType AS watcherSearchType
        FROM alerts
        INNER JOIN watchers ON watchers.id = alerts.watcherId
        WHERE (alerts.feedbackTag IS NULL OR alerts.feedbackTag = '')
        ORDER BY alerts.createdAt DESC
        LIMIT :limit
        """
    )
    suspend fun getRecentFeedAlertsWithWatcher(limit: Int = 60): List<AlertWithWatcher>

    @Query("SELECT * FROM alerts WHERE isPendingDigest = 1 AND isArchived = 0 ORDER BY createdAt DESC")
    suspend fun getPendingDigestAlerts(): List<AlertEntity>

    @Query("UPDATE alerts SET isPendingDigest = 0 WHERE id IN (:ids)")
    suspend fun clearPendingDigest(ids: List<Long>)

    @Query("SELECT * FROM alerts WHERE id = :id LIMIT 1")
    suspend fun getAlertById(id: Long): AlertEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAlert(alert: AlertEntity): Long

    @Query("UPDATE alerts SET isRead = :isRead WHERE id = :id")
    suspend fun setRead(id: Long, isRead: Boolean = true)

    @Query("UPDATE alerts SET isRead = 1 WHERE isRead = 0")
    suspend fun markAllRead()

    @Query("UPDATE alerts SET isArchived = :isArchived, isRead = 1, isPendingDigest = 0 WHERE id = :id")
    suspend fun setArchived(id: Long, isArchived: Boolean = true)

    @Query(
        """
        UPDATE alerts
        SET feedbackTag = :feedbackTag,
            isArchived = :archive,
            isRead = 1,
            isPendingDigest = 0
        WHERE id = :id
        """
    )
    suspend fun setFeedback(id: Long, feedbackTag: String?, archive: Boolean)
}

@Dao
interface SeenItemDao {

    @Query(
        """
        SELECT * FROM seen_items
        WHERE watcherId = :watcherId AND negativeFeedback IS NULL
        ORDER BY seenAt DESC
        LIMIT :limit
        """
    )
    suspend fun getRecentSeenItems(watcherId: Long, limit: Int = 10): List<SeenItemEntity>

    @Query(
        """
        SELECT * FROM seen_items
        WHERE watcherId = :watcherId AND negativeFeedback IS NOT NULL
        ORDER BY seenAt DESC
        LIMIT :limit
        """
    )
    suspend fun getNegativeFeedbackItems(watcherId: Long, limit: Int = 15): List<SeenItemEntity>

    @Query("SELECT itemHashOrId FROM seen_items WHERE watcherId = :watcherId")
    suspend fun getSeenHashesForWatcher(watcherId: Long): List<String>

    @Query("SELECT * FROM seen_items WHERE watcherId = :watcherId AND itemHashOrId = :hash LIMIT 1")
    suspend fun getByWatcherAndHash(watcherId: Long, hash: String): SeenItemEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertSeenItem(item: SeenItemEntity): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIgnoreAll(items: List<SeenItemEntity>)

    @Query(
        """
        UPDATE seen_items
        SET negativeFeedback = :feedback, seenAt = :updatedAt
        WHERE watcherId = :watcherId AND itemHashOrId = :hash
        """
    )
    suspend fun updateFeedbackByHash(
        watcherId: Long,
        hash: String,
        feedback: String?,
        updatedAt: Long = System.currentTimeMillis()
    ): Int

    @Query(
        """
        DELETE FROM seen_items
        WHERE watcherId = :watcherId
          AND negativeFeedback IS NULL
          AND id NOT IN (
              SELECT id FROM seen_items
              WHERE watcherId = :watcherId AND negativeFeedback IS NULL
              ORDER BY seenAt DESC
              LIMIT :keepCount
          )
        """
    )
    suspend fun pruneOldSeenItems(watcherId: Long, keepCount: Int = 250)
}

@Dao
interface CheckLogDao {

    @Query("SELECT * FROM check_logs WHERE watcherId = :watcherId ORDER BY checkedAt DESC LIMIT :limit")
    fun observeLogsForWatcher(watcherId: Long, limit: Int = 50): Flow<List<CheckLogEntity>>

    @Query("SELECT * FROM check_logs ORDER BY checkedAt DESC LIMIT :limit")
    fun observeRecentLogs(limit: Int = 100): Flow<List<CheckLogEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertLog(log: CheckLogEntity): Long

    @Query(
        """
        DELETE FROM check_logs
        WHERE watcherId = :watcherId
          AND id NOT IN (
              SELECT id FROM check_logs
              WHERE watcherId = :watcherId
              ORDER BY checkedAt DESC
              LIMIT :keepCount
          )
        """
    )
    suspend fun pruneOldLogs(watcherId: Long, keepCount: Int = 100)
}
