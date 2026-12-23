package com.scout.notifier.data.db

import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import com.scout.notifier.data.model.ConfidenceLevel
import com.scout.notifier.data.model.NoiseThreshold
import com.scout.notifier.data.model.SearchType
import com.scout.notifier.data.model.WatcherMode

@Entity(
    tableName = "watchers",
    indices = [
        Index(value = ["isActive"]),
        Index(value = ["lastCheckedAt"])
    ]
)
data class WatcherEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    val title: String,
    val summary: String,
    val searchType: String = SearchType.NEWS,
    val targetUrl: String? = null,
    val checkFrequencyHours: Int = 6,
    val criteria: String,
    val noiseThreshold: String = NoiseThreshold.CONFIRMED_ONLY,
    val mode: String = WatcherMode.CONTINUOUS,
    val isActive: Boolean = true,
    val createdAt: Long = System.currentTimeMillis(),
    val lastCheckedAt: Long? = null,
    val lastMatchAt: Long? = null,
    val lastError: String? = null,
    val staleMonthsThreshold: Int = 6,
    val conversationJson: String = "[]"
)

@Entity(
    tableName = "alerts",
    foreignKeys = [
        ForeignKey(
            entity = WatcherEntity::class,
            parentColumns = ["id"],
            childColumns = ["watcherId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [
        Index(value = ["watcherId"]),
        Index(value = ["isArchived", "createdAt"]),
        Index(value = ["isPendingDigest"])
    ]
)
data class AlertEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    val watcherId: Long,
    val title: String,
    val summary: String,
    val sourceUrl: String? = null,
    val sourceName: String = "Web",
    val confidence: String = ConfidenceLevel.HIGH,
    val createdAt: Long = System.currentTimeMillis(),
    val isRead: Boolean = false,
    val isArchived: Boolean = false,
    val feedbackTag: String? = null,
    val isPendingDigest: Boolean = false
)

@Entity(
    tableName = "seen_items",
    foreignKeys = [
        ForeignKey(
            entity = WatcherEntity::class,
            parentColumns = ["id"],
            childColumns = ["watcherId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [
        Index(value = ["watcherId"]),
        Index(value = ["watcherId", "itemHashOrId"], unique = true),
        Index(value = ["seenAt"])
    ]
)
data class SeenItemEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    val watcherId: Long,
    val itemHashOrId: String,
    val title: String,
    val url: String? = null,
    val negativeFeedback: String? = null,
    val seenAt: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "check_logs",
    foreignKeys = [
        ForeignKey(
            entity = WatcherEntity::class,
            parentColumns = ["id"],
            childColumns = ["watcherId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [
        Index(value = ["watcherId", "checkedAt"])
    ]
)
data class CheckLogEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    val watcherId: Long,
    val checkedAt: Long = System.currentTimeMillis(),
    val hadUpdate: Boolean,
    val note: String,
    val error: String? = null,
    val tokensUsed: Int = 0
)

data class AlertWithWatcher(
    @Embedded val alert: AlertEntity,
    val watcherTitle: String,
    val watcherSearchType: String
)
