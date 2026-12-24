package com.scout.notifier.data.gemini

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

@Serializable
data class GeminiModelOption(
    val id: String,
    val displayName: String,
    val description: String = "",
    val tierHint: String = ""
)

object GeminiModelCatalog {

    const val DEFAULT_MODERN_MODEL = "gemini-3.5-flash-lite"

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    private val VERSION_REGEX = Regex("^gemini-(\\d+(?:\\.\\d+)?)", RegexOption.IGNORE_CASE)
    private val DATED_SUFFIX_REGEX = Regex("-(?:\\d{3}|\\d{2}-\\d{2}|\\d{4,8})$")

    private val EXCLUDED_KEYWORDS = listOf(
        "embedding",
        "imagen",
        "veo",
        "aqa",
        "-tts",
        "tts-",
        "-image",
        "image-generation",
        "native-audio",
        "-audio",
        "-live",
        "live-",
        "robotics",
        "computer-use",
        "learnlm",
        "medlm"
    )

    val FALLBACK_OPTIONS: List<GeminiModelOption> = listOf(
        GeminiModelOption(
            id = "gemini-3.5-flash-lite",
            displayName = "Gemini 3.5 Flash-Lite",
            tierHint = "Free-tier friendly • Fast & low cost"
        ),
        GeminiModelOption(
            id = "gemini-3.8-flash",
            displayName = "Gemini 3.8 Flash",
            tierHint = "Free-tier friendly • Balanced"
        ),
        GeminiModelOption(
            id = "gemini-3.5-flash",
            displayName = "Gemini 3.5 Flash",
            tierHint = "Balanced"
        ),
        GeminiModelOption(
            id = "gemini-flash-lite-latest",
            displayName = "Gemini Flash-Lite (Latest)",
            tierHint = "Rolling latest Lite alias"
        ),
        GeminiModelOption(
            id = "gemini-flash-latest",
            displayName = "Gemini Flash (Latest)",
            tierHint = "Rolling latest Flash alias"
        )
    )

    val FALLBACK_LIVE_VOICE_MODELS: List<String> = listOf(
        "gemini-2.5-flash-native-audio-preview-12-2025",
        "gemini-live-2.5-flash-preview",
        "gemini-2.5-flash-native-audio-preview-09-2025",
        "gemini-2.0-flash-live-001"
    )

    /**
     * Extracts and ranks models supporting real-time bidirectional voice (`bidiGenerateContent`)
     * from Google's `/v1beta/models` catalog response.
     */
    fun parseAndRankLiveVoiceModels(rawBody: String): List<String> {
        if (rawBody.isBlank()) return emptyList()
        val root = runCatching { json.parseToJsonElement(rawBody).jsonObject }.getOrNull()
            ?: return emptyList()
        val modelsArray = root["models"]?.jsonArray ?: return emptyList()

        val candidates = ArrayList<Pair<String, Double>>()
        for (element in modelsArray) {
            val obj = element.jsonObject
            val id = obj["name"]?.jsonPrimitive?.contentOrNull
                ?.trim()
                ?.removePrefix("models/")
                ?.trim()
                .orEmpty()
            if (id.isEmpty()) continue
            val methods = obj["supportedGenerationMethods"]?.jsonArray
                ?.mapNotNull { it.jsonPrimitive.contentOrNull }
                .orEmpty()
            if ("bidiGenerateContent" !in methods) continue

            val lower = id.lowercase()
            val version = extractVersion(lower) ?: 2.5
            var score = version * 100.0
            if (lower.contains("native-audio")) score += 80.0
            if (lower.contains("live")) score += 65.0
            if (lower.contains("flash")) score += 30.0
            if (lower.contains("thinking")) score -= 75.0
            if (lower.contains("dialog")) score -= 50.0
            if (lower.contains("duplex")) score -= 120.0
            if (lower.contains("-exp")) score -= 45.0
            candidates += id to score
        }

        return candidates
            .sortedWith(compareByDescending<Pair<String, Double>> { it.second }.thenBy { it.first })
            .map { it.first }
            .distinct()
    }

    fun isRetiredLegacyModel(modelId: String?): Boolean {
        val clean = modelId?.trim()?.removePrefix("models/")?.lowercase().orEmpty()
        if (clean.isEmpty()) return true
        return clean.startsWith("gemini-1.") ||
            clean.startsWith("gemini-2.0") ||
            clean == "gemini-2.5-flash" ||
            clean == "gemini-2.5-flash-lite" ||
            clean.startsWith("gemini-2.5-flash-preview")
    }

    fun parseAndRankModelsResponse(rawBody: String): List<GeminiModelOption> {
        if (rawBody.isBlank()) return emptyList()
        val root = runCatching { json.parseToJsonElement(rawBody).jsonObject }.getOrNull()
            ?: return emptyList()
        val modelsArray = root["models"]?.jsonArray ?: return emptyList()

        val parsed = LinkedHashMap<String, Pair<GeminiModelOption, Double>>()

        for (element in modelsArray) {
            val obj = element.jsonObject
            val rawName = obj["name"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val id = rawName.removePrefix("models/").trim()
            if (id.isEmpty()) continue

            val lowerId = id.lowercase()
            if (!lowerId.startsWith("gemini-")) continue
            if (EXCLUDED_KEYWORDS.any { lowerId.contains(it) }) continue

            val methods = obj["supportedGenerationMethods"]?.jsonArray
                ?.mapNotNull { it.jsonPrimitive.contentOrNull }
                .orEmpty()
            if (methods.isNotEmpty() && "generateContent" !in methods) continue

            // Skip retired <=2.0 models completely from picker clutter
            val version = extractVersion(lowerId)
            if (version != null && version <= 2.0) continue

            val displayName = obj["displayName"]?.jsonPrimitive?.contentOrNull
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?: formatHumanModelName(id)
            val description = obj["description"]?.jsonPrimitive?.contentOrNull
                ?.trim()
                .orEmpty()
                .take(140)

            val tierHint = buildTierHint(lowerId, version)
            val score = scoreModelForScout(lowerId, version)

            parsed[id] = GeminiModelOption(
                id = id,
                displayName = displayName,
                description = description,
                tierHint = tierHint
            ) to score
        }

        return parsed.values
            .sortedWith(
                compareByDescending<Pair<GeminiModelOption, Double>> { it.second }
                    .thenBy { it.first.id }
            )
            .map { it.first }
    }

    internal fun scoreModelForScout(lowerId: String, versionOverride: Double? = null): Double {
        val version = versionOverride ?: extractVersion(lowerId)
        val isFlashLite = lowerId.contains("flash-lite") || lowerId.contains("lite")
        val isFlash = !isFlashLite && (lowerId.contains("flash") || lowerId.contains("hydrogen"))
        val isPro = lowerId.contains("pro") || lowerId.contains("ultra") || lowerId.contains("carbon")
        val isPreview = lowerId.contains("preview")
        val isExp = lowerId.contains("-exp") || lowerId.contains("experimental")
        val isLatestAlias = lowerId.endsWith("-latest")
        val isDatedSnapshot = DATED_SUFFIX_REGEX.containsMatchIn(lowerId)

        var score = when {
            isFlashLite -> 520.0
            isFlash -> 470.0
            isPro -> 190.0
            else -> 280.0
        }

        if (version != null) {
            if (version <= 2.5) {
                score -= 260.0
            } else {
                score += version * 45.0
            }
        } else if (isLatestAlias) {
            // Rolling -latest aliases are ~equivalent to 3.5+ generation
            score += 3.45 * 45.0
        }

        if (isPreview) score -= 30.0
        if (isExp) score -= 110.0
        if (isDatedSnapshot) score -= 40.0

        return score
    }

    private fun extractVersion(lowerId: String): Double? {
        return VERSION_REGEX.find(lowerId)?.groupValues?.getOrNull(1)?.toDoubleOrNull()
    }

    private fun buildTierHint(lowerId: String, version: Double?): String {
        val isFlashLite = lowerId.contains("flash-lite") || lowerId.contains("lite")
        val isFlash = !isFlashLite && (lowerId.contains("flash") || lowerId.contains("hydrogen"))
        val isPro = lowerId.contains("pro") || lowerId.contains("carbon")
        val isExp = lowerId.contains("-exp") || lowerId.contains("experimental")
        val isPreview = lowerId.contains("preview")

        return when {
            version != null && version <= 2.5 -> "Legacy generation (may be restricted)"
            isFlashLite && !isExp -> "Recommended • Free-tier friendly & lowest cost"
            isFlash && !isExp && !isPreview -> "Free-tier friendly • High accuracy"
            isFlash && isPreview -> "Preview Flash model"
            isPro -> "Pro model • Paid billing tier often required"
            isExp -> "Experimental • Strict rate limits"
            else -> "General Gemini model"
        }
    }

    private fun formatHumanModelName(id: String): String {
        return id.split('-')
            .joinToString(" ") { part ->
                part.replaceFirstChar { ch -> ch.uppercase() }
            }
    }

    fun encodeCachedList(options: List<GeminiModelOption>): String {
        return runCatching { json.encodeToString(options) }.getOrDefault("[]")
    }

    fun decodeCachedList(rawJson: String): List<GeminiModelOption> {
        if (rawJson.isBlank()) return FALLBACK_OPTIONS
        return runCatching {
            json.decodeFromString<List<GeminiModelOption>>(rawJson)
                .ifEmpty { FALLBACK_OPTIONS }
        }.getOrDefault(FALLBACK_OPTIONS)
    }
}
