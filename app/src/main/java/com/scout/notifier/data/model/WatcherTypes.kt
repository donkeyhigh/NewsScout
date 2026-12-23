package com.scout.notifier.data.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

object SearchType {
    const val NEWS = "news"
    const val MARKETPLACE = "marketplace"

    fun normalize(raw: String?): String = when (raw?.trim()?.lowercase()) {
        MARKETPLACE -> MARKETPLACE
        else -> NEWS
    }
}

object NoiseThreshold {
    const val CONFIRMED_ONLY = "confirmed_only"
    const val ALL_RELEVANT = "all_relevant"

    fun normalize(raw: String?): String = when (raw?.trim()?.lowercase()) {
        ALL_RELEVANT -> ALL_RELEVANT
        else -> CONFIRMED_ONLY
    }
}

object WatcherMode {
    const val ONE_SHOT = "one_shot"
    const val CONTINUOUS = "continuous"

    fun normalize(raw: String?): String = when (raw?.trim()?.lowercase()) {
        ONE_SHOT -> ONE_SHOT
        else -> CONTINUOUS
    }
}

object FeedbackTag {
    const val NOT_THIS = "not_this"
    const val TOO_EARLY = "too_early"
}

object ConfidenceLevel {
    const val HIGH = "high"
    const val MEDIUM = "medium"
    const val LOW = "low"

    fun normalize(raw: String?): String = when (raw?.trim()?.lowercase()) {
        HIGH -> HIGH
        LOW -> LOW
        else -> MEDIUM
    }
}

@Serializable
data class ChatMessage(
    val role: String,
    val text: String,
    val timestamp: Long = System.currentTimeMillis()
) {
    companion object {
        const val ROLE_USER = "user"
        const val ROLE_MODEL = "model"
    }
}

@Serializable
data class CompiledWatcherSpec(
    val title: String,
    val summary: String,
    @SerialName("search_type") val searchType: String = SearchType.NEWS,
    @SerialName("target_url") val targetUrl: String? = null,
    @SerialName("check_frequency_hours") val checkFrequencyHours: Int = 6,
    val criteria: String,
    @SerialName("noise_threshold") val noiseThreshold: String = NoiseThreshold.CONFIRMED_ONLY,
    val mode: String = WatcherMode.CONTINUOUS
)

@Serializable
data class WatcherCheckResponse(
    @SerialName("has_update") val hasUpdate: Boolean = false,
    val title: String = "",
    val summary: String = "",
    val url: String? = null,
    @SerialName("source_name") val sourceName: String? = null,
    val confidence: String = ConfidenceLevel.MEDIUM,
    @SerialName("matched_item_id") val matchedItemId: String? = null,
    val reason: String? = null
)
