package com.scout.notifier.data.gemini

import com.scout.notifier.data.db.SeenItemEntity
import com.scout.notifier.data.db.WatcherEntity
import com.scout.notifier.data.model.ChatMessage
import com.scout.notifier.data.model.CompiledWatcherSpec
import com.scout.notifier.data.model.ConfidenceLevel
import com.scout.notifier.data.model.NoiseThreshold
import com.scout.notifier.data.model.SearchType
import com.scout.notifier.data.model.WatcherCheckResponse
import com.scout.notifier.data.model.WatcherMode
import com.scout.notifier.data.prefs.SettingsStore
import com.scout.notifier.util.HashUtils
import com.scout.notifier.voice.ScoutVoiceToolExecutor
import com.scout.notifier.voice.VoiceLanguageOption
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.net.URLEncoder
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Base64
import java.util.concurrent.TimeUnit

data class TokenUsage(
    val promptTokens: Int = 0,
    val candidateTokens: Int = 0,
    val totalTokens: Int = 0
) {
    operator fun plus(other: TokenUsage): TokenUsage = TokenUsage(
        promptTokens = promptTokens + other.promptTokens,
        candidateTokens = candidateTokens + other.candidateTokens,
        totalTokens = totalTokens + other.totalTokens
    )
}

data class ChatTurnResult(
    val reply: String,
    val usage: TokenUsage
)

data class VoiceAssistantTurnResult(
    val spokenReply: String,
    val executedActions: List<String>,
    val usage: TokenUsage
)

data class CompileWatcherResult(
    val spec: CompiledWatcherSpec,
    val usage: TokenUsage
)

data class WatcherCheckOutcome(
    val response: WatcherCheckResponse,
    val usage: TokenUsage,
    val newlySeenItems: List<SeenItemEntity> = emptyList(),
    val diagnosticNote: String = ""
)

data class ApiKeyVerificationSummary(
    val statusMessage: String,
    val activeModel: String,
    val availableModels: List<GeminiModelOption>
)

class GeminiApiException(
    message: String,
    val statusCode: Int? = null
) : IOException(message)

class GeminiClient(
    private val settingsStore: SettingsStore,
    private val marketplaceExtractor: MarketplaceExtractor = MarketplaceExtractor(),
    private val webSearchRetriever: WebSearchRetriever = WebSearchRetriever(),
    private val httpClient: OkHttpClient = defaultGeminiHttpClient()
) {
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
    }

    // Remembers per API-key hash during the current app session if Google's paid `google_search`
    // grounding tool returned 429/400/403 (0 free-tier tool quota), avoiding wasted calls before
    // running Scout's zero-quota live web search fallback.
    @Volatile
    private var nativeSearchUnsupportedKeyHash: String? = null

    /**
     * Discovers all live `generateContent`-capable Gemini models available for the user's API key
     * directly from Google's `/v1beta/models` catalog (0 tokens, future-proof across model releases).
     */
    suspend fun fetchAvailableModels(
        apiKeyOverride: String? = null,
        persistToSettings: Boolean = true
    ): List<GeminiModelOption> = withContext(Dispatchers.IO) {
        val apiKey = (apiKeyOverride ?: settingsStore.getApiKey()).trim()
        if (apiKey.isBlank()) {
            throw GeminiApiException("Missing Gemini API key.")
        }

        val listReq = Request.Builder()
            .url("https://generativelanguage.googleapis.com/v1beta/models?pageSize=100")
            .header("x-goog-api-key", apiKey)
            .get()
            .build()

        var rawBody: String
        var statusCode: Int
        var isOk: Boolean

        httpClient.newCall(listReq).execute().use { resp ->
            rawBody = resp.body?.string().orEmpty()
            statusCode = resp.code
            isOk = resp.isSuccessful
        }

        if (!isOk) {
            // If an `AQ.` key is scoped strictly to Vertex AI Express (which doesn't expose /v1beta/models
            // identically), fall back to probing modern fallback candidates directly.
            if (apiKey.startsWith("AQ.") && statusCode in listOf(400, 401, 403, 404)) {
                return@withContext GeminiModelCatalog.FALLBACK_OPTIONS
            }
            val errMsg = extractApiErrorMessage(rawBody) ?: "Invalid API key or HTTP $statusCode"
            throw GeminiApiException(errMsg, statusCode = statusCode)
        }

        val ranked = GeminiModelCatalog.parseAndRankModelsResponse(rawBody)
            .ifEmpty { GeminiModelCatalog.FALLBACK_OPTIONS }

        if (persistToSettings) {
            settingsStore.saveDiscoveredModels(ranked)
        }
        ranked
    }

    /**
     * Probes a single model with a minimal 1-token `generateContent` call to verify that
     * the model is both active AND has usable quota on the user's current AI Studio plan.
     */
    suspend fun testModelAvailability(
        modelId: String,
        apiKeyOverride: String? = null
    ): String = withContext(Dispatchers.IO) {
        val cleanModel = modelId.trim().removePrefix("models/")
        require(cleanModel.isNotEmpty()) { "Model name cannot be empty." }
        val apiKey = (apiKeyOverride ?: settingsStore.getApiKey()).trim()
        if (apiKey.isBlank()) {
            throw GeminiApiException("Missing Gemini API key.")
        }

        val probePayload = buildJsonObject {
            putJsonArray("contents") {
                add(
                    buildJsonObject {
                        put("role", "user")
                        putJsonArray("parts") {
                            add(buildJsonObject { put("text", "ok") })
                        }
                    }
                )
            }
            putJsonObject("generationConfig") {
                put("maxOutputTokens", 4)
                put("temperature", 0.0)
            }
        }

        val outcome = executeSingleHttpGenerateCall(
            apiKey = apiKey,
            cleanModel = cleanModel,
            payloadString = probePayload.toString()
        )
        if (!outcome.isOk) {
            val apiMsg = extractApiErrorMessage(outcome.rawBody) ?: "HTTP ${outcome.statusCode}"
            throw GeminiApiException(apiMsg, statusCode = outcome.statusCode)
        }
        cleanModel
    }

    /**
     * Model-agnostic API key verification + automatic working-model selection:
     * 1. Queries `GET /v1beta/models` (never breaks when old models like `gemini-2.5-flash` are retired).
     * 2. Probes top ranked Flash-Lite / Flash models to lock onto one with active quota on this key.
     */
    suspend fun verifyApiKey(candidateKey: String): ApiKeyVerificationSummary = withContext(Dispatchers.IO) {
        val cleaned = candidateKey.trim()
        if (cleaned.isBlank()) {
            throw GeminiApiException("API key is empty.")
        }

        val discovered = fetchAvailableModels(
            apiKeyOverride = cleaned,
            persistToSettings = false
        )

        val candidatesToProbe = buildList {
            discovered.take(4).forEach { add(it.id) }
            GeminiModelCatalog.FALLBACK_OPTIONS.forEach { opt ->
                if (opt.id !in this && size < 5) add(opt.id)
            }
        }

        var verifiedModel: String? = null
        var lastProbeError: GeminiApiException? = null

        for (candidateModel in candidatesToProbe) {
            try {
                verifiedModel = testModelAvailability(
                    modelId = candidateModel,
                    apiKeyOverride = cleaned
                )
                break
            } catch (e: GeminiApiException) {
                lastProbeError = e
                // If the key itself was rejected (401/403 invalid key), stop immediately
                if (e.statusCode == 401 || isInvalidApiKeyMessage(e.message)) {
                    throw e
                }
            }
        }

        val chosenModel = verifiedModel ?: discovered.firstOrNull()?.id ?: GeminiModelCatalog.DEFAULT_MODERN_MODEL
        settingsStore.saveDiscoveredModels(
            models = discovered,
            verifiedActiveModel = chosenModel
        )

        if (verifiedModel != null) {
            ApiKeyVerificationSummary(
                statusMessage = "Verified — active model: $verifiedModel (${discovered.size} models available)",
                activeModel = verifiedModel,
                availableModels = discovered
            )
        } else {
            // If `/v1beta/models` succeeded with 200 OK (non-Vertex fallback), the key itself is valid
            // even if all probed models are temporarily rate-limited right now.
            if (!cleaned.startsWith("AQ.") || lastProbeError?.statusCode == 429) {
                ApiKeyVerificationSummary(
                    statusMessage = "Key verified! Selected $chosenModel (${discovered.size} models found). Note: ${lastProbeError?.message?.take(110) ?: "rate limit cooling down"}",
                    activeModel = chosenModel,
                    availableModels = discovered
                )
            } else {
                throw lastProbeError ?: GeminiApiException("Could not verify API key.")
            }
        }
    }

    /**
     * Optional multi-turn conversational refinement before compiling & saving a watcher.
     */
    suspend fun chatTurn(
        messages: List<ChatMessage>,
        modelOverride: String? = null
    ): ChatTurnResult {
        require(messages.isNotEmpty()) { "Conversation messages cannot be empty." }
        val settings = settingsStore.getSnapshot()
        val model = modelOverride ?: settings.liteModel

        val contents = buildJsonArray {
            for (msg in messages) {
                add(
                    buildJsonObject {
                        put(
                            "role",
                            if (msg.role == ChatMessage.ROLE_MODEL) "model" else "user"
                        )
                        putJsonArray("parts") {
                            add(buildJsonObject { put("text", msg.text) })
                        }
                    }
                )
            }
        }

        val payload = buildJsonObject {
            putJsonObject("systemInstruction") {
                putJsonArray("parts") {
                    add(buildJsonObject { put("text", CHAT_SYSTEM_PROMPT) })
                }
            }
            put("contents", contents)
            putJsonObject("generationConfig") {
                put("temperature", 0.3)
                put("maxOutputTokens", 350)
            }
        }

        val rawResponse = executeGenerateContent(model = model, payload = payload)
        settingsStore.recordTokenUsage(
            promptTokens = rawResponse.usage.promptTokens,
            candidateTokens = rawResponse.usage.candidateTokens,
            totalTokens = rawResponse.usage.totalTokens,
            incrementCheckCount = false
        )
        return ChatTurnResult(
            reply = rawResponse.text.trim(),
            usage = rawResponse.usage
        )
    }

    /**
     * Discovers `bidiGenerateContent`-capable Gemini Live models for this API key.
     * Returns an empty list immediately if the key is scoped exclusively to Vertex AI Express
     * (HTTP 400/401/403 on `generativelanguage.googleapis.com`), enabling instant zero-delay
     * fallback to continuous hands-free Speech + Tool-Calling Voice mode.
     */
    suspend fun discoverLiveVoiceModels(): List<String> = withContext(Dispatchers.IO) {
        val apiKey = settingsStore.getApiKey().trim()
        if (apiKey.isBlank()) return@withContext emptyList()

        val listReq = Request.Builder()
            .url("https://generativelanguage.googleapis.com/v1beta/models?pageSize=100")
            .header("x-goog-api-key", apiKey)
            .get()
            .build()

        runCatching {
            httpClient.newCall(listReq).execute().use { resp ->
                if (!resp.isSuccessful) {
                    return@withContext emptyList()
                }
                val body = resp.body?.string().orEmpty()
                val discovered = GeminiModelCatalog.parseAndRankLiveVoiceModels(body)
                (discovered + GeminiModelCatalog.FALLBACK_LIVE_VOICE_MODELS).distinct()
            }
        }.getOrDefault(GeminiModelCatalog.FALLBACK_LIVE_VOICE_MODELS)
    }

    /**
     * Executes a full voice-assistant turn with live Scout tool calling (`create_watch`,
     * `get_recent_findings`, `list_watches`, `set_watch_active`, etc.) over standard HTTPS
     * (supporting both Google AI Studio keys and `AQ.` Vertex AI Express keys).
     */
    suspend fun runVoiceAssistantTurn(
        conversation: List<ChatMessage>,
        toolExecutor: ScoutVoiceToolExecutor,
        onToolAction: (String) -> Unit = {}
    ): VoiceAssistantTurnResult = withContext(Dispatchers.IO) {
        require(conversation.isNotEmpty()) { "Voice conversation cannot be empty." }
        val settings = settingsStore.getSnapshot()
        val targetModel = settings.preferredModel
        val systemPrompt = ScoutVoiceToolExecutor.buildLiveVoiceSystemPrompt(settings.voiceLanguageCode)

        val workingContents = ArrayList<JsonObject>()
        for (msg in conversation.takeLast(16)) {
            workingContents += buildJsonObject {
                put("role", if (msg.role == ChatMessage.ROLE_MODEL) "model" else "user")
                putJsonArray("parts") {
                    add(buildJsonObject { put("text", msg.text) })
                }
            }
        }

        val executedChips = ArrayList<String>()
        var accumulatedUsage = TokenUsage()
        var finalSpokenText = ""

        for (round in 0 until 4) {
            val payload = buildJsonObject {
                putJsonObject("systemInstruction") {
                    putJsonArray("parts") {
                        add(buildJsonObject { put("text", systemPrompt) })
                    }
                }
                put("contents", JsonArray(workingContents))
                put("tools", ScoutVoiceToolExecutor.buildToolsJsonArray())
                putJsonObject("generationConfig") {
                    put("temperature", 0.35)
                    put("maxOutputTokens", 380)
                }
            }

            val root = executeGenerateContentJsonRoot(
                model = targetModel,
                payload = payload
            )

            val usageObj = root["usageMetadata"]?.jsonObject
            val pTok = usageObj?.get("promptTokenCount")?.jsonPrimitive?.intOrNull ?: 0
            val cTok = usageObj?.get("candidatesTokenCount")?.jsonPrimitive?.intOrNull ?: 0
            val tTok = usageObj?.get("totalTokenCount")?.jsonPrimitive?.intOrNull ?: (pTok + cTok)
            accumulatedUsage += TokenUsage(pTok, cTok, tTok)

            val firstCandidate = root["candidates"]?.jsonArray?.firstOrNull()?.jsonObject
                ?: break
            val modelContentObj = firstCandidate["content"]?.jsonObject ?: break
            val parts = modelContentObj["parts"]?.jsonArray.orEmpty()

            val functionCallParts = parts.mapNotNull { it.jsonObject["functionCall"]?.jsonObject }
            val textChunks = parts.mapNotNull { partObj ->
                val isThought = partObj.jsonObject["thought"]?.jsonPrimitive?.contentOrNull == "true" ||
                    partObj.jsonObject["thought"]?.toString() == "true"
                if (isThought) null else partObj.jsonObject["text"]?.jsonPrimitive?.contentOrNull
            }

            if (functionCallParts.isEmpty()) {
                finalSpokenText = textChunks.joinToString(" ").trim()
                break
            }

            // Preserve modelContentObj verbatim so Gemini 3.x thoughtSignature fields remain intact
            workingContents += modelContentObj

            val responseParts = ArrayList<JsonObject>()
            for (fnCall in functionCallParts) {
                val fnName = fnCall["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val fnArgs = fnCall["args"]?.jsonObject ?: buildJsonObject {}
                val execResult = toolExecutor.executeTool(
                    name = fnName,
                    args = fnArgs,
                    recentTranscript = conversation
                )
                execResult.actionSummaryChip?.let { chip ->
                    executedChips += chip
                    onToolAction(chip)
                }
                responseParts += buildJsonObject {
                    putJsonObject("functionResponse") {
                        put("name", fnName)
                        putJsonObject("response") {
                            put("result", execResult.responseJson)
                        }
                    }
                }
            }

            workingContents += buildJsonObject {
                put("role", "user")
                put("parts", JsonArray(responseParts))
            }
        }

        if (accumulatedUsage.totalTokens > 0) {
            settingsStore.recordTokenUsage(
                promptTokens = accumulatedUsage.promptTokens,
                candidateTokens = accumulatedUsage.candidateTokens,
                totalTokens = accumulatedUsage.totalTokens,
                incrementCheckCount = false
            )
        }

        if (finalSpokenText.isBlank()) {
            finalSpokenText = if (executedChips.isNotEmpty()) {
                executedChips.last()
            } else {
                "Done."
            }
        }

        VoiceAssistantTurnResult(
            spokenReply = finalSpokenText,
            executedActions = executedChips,
            usage = accumulatedUsage
        )
    }

    /**
     * Processes a captured spoken audio utterance (`audio/wav` 16 kHz mono PCM) directly with
     * standard Gemini Flash / Flash-Lite + all 8 Scout tools. Used seamlessly whenever a Live
     * WebSocket preview model stalls, drops, or when the user taps "End Live" right after speaking.
     */
    suspend fun runVoiceAssistantAudioTurn(
        wavBytes: ByteArray,
        priorConversation: List<ChatMessage>,
        toolExecutor: ScoutVoiceToolExecutor,
        onToolAction: (String) -> Unit = {}
    ): VoiceAssistantTurnResult = withContext(Dispatchers.IO) {
        require(wavBytes.size > 44) { "Captured voice audio is empty." }
        val settings = settingsStore.getSnapshot()
        val targetModel = settings.preferredModel
        val langOption = VoiceLanguageOption.fromCode(settings.voiceLanguageCode)
        val systemPrompt = ScoutVoiceToolExecutor.buildLiveVoiceSystemPrompt(langOption.code)
        val languageHint = when (langOption) {
            VoiceLanguageOption.AUTO ->
                "Listen to the user's spoken audio message above and answer naturally in the exact same language the user spoke (if Norwegian, reply strictly in Norwegian Bokmål nb-NO and never in Swedish)."
            VoiceLanguageOption.NORWEGIAN ->
                "The user is speaking Norwegian Bokmål (nb-NO), NOT Swedish or Danish. Understand the audio strictly as Norwegian Bokmål and answer 100% in natural Norwegian Bokmål (nb-NO) — never reply in Swedish."
            else ->
                "The user is speaking ${langOption.englishLanguageName} (${langOption.code}). Understand the audio strictly as ${langOption.englishLanguageName} and answer 100% in natural ${langOption.englishLanguageName}."
        }
        val base64Wav = Base64.getEncoder().encodeToString(wavBytes)

        val workingContents = ArrayList<JsonObject>()
        for (msg in priorConversation.takeLast(12)) {
            workingContents += buildJsonObject {
                put("role", if (msg.role == ChatMessage.ROLE_MODEL) "model" else "user")
                putJsonArray("parts") {
                    add(buildJsonObject { put("text", msg.text) })
                }
            }
        }

        workingContents += buildJsonObject {
            put("role", "user")
            putJsonArray("parts") {
                add(
                    buildJsonObject {
                        putJsonObject("inlineData") {
                            put("mimeType", "audio/wav")
                            put("data", base64Wav)
                        }
                    }
                )
                add(
                    buildJsonObject {
                        put(
                            "text",
                            "$languageHint Execute any appropriate Scout tool immediately (such as create_watch, " +
                                "list_watches, get_recent_findings, update_watch, set_watch_active, delete_watch, " +
                                "trigger_watch_check, or mark_findings_read)."
                        )
                    }
                )
            }
        }

        val executedChips = ArrayList<String>()
        var accumulatedUsage = TokenUsage()
        var finalSpokenText = ""

        for (round in 0 until 4) {
            val payload = buildJsonObject {
                putJsonObject("systemInstruction") {
                    putJsonArray("parts") {
                        add(buildJsonObject { put("text", systemPrompt) })
                    }
                }
                put("contents", JsonArray(workingContents))
                put("tools", ScoutVoiceToolExecutor.buildToolsJsonArray())
                putJsonObject("generationConfig") {
                    put("temperature", 0.3)
                    put("maxOutputTokens", 380)
                }
            }

            val root = executeGenerateContentJsonRoot(
                model = targetModel,
                payload = payload
            )

            val usageObj = root["usageMetadata"]?.jsonObject
            val pTok = usageObj?.get("promptTokenCount")?.jsonPrimitive?.intOrNull ?: 0
            val cTok = usageObj?.get("candidatesTokenCount")?.jsonPrimitive?.intOrNull ?: 0
            val tTok = usageObj?.get("totalTokenCount")?.jsonPrimitive?.intOrNull ?: (pTok + cTok)
            accumulatedUsage += TokenUsage(pTok, cTok, tTok)

            val firstCandidate = root["candidates"]?.jsonArray?.firstOrNull()?.jsonObject
                ?: break
            val modelContentObj = firstCandidate["content"]?.jsonObject ?: break
            val parts = modelContentObj["parts"]?.jsonArray.orEmpty()

            val functionCallParts = parts.mapNotNull { it.jsonObject["functionCall"]?.jsonObject }
            val textChunks = parts.mapNotNull { partObj ->
                val isThought = partObj.jsonObject["thought"]?.jsonPrimitive?.contentOrNull == "true" ||
                    partObj.jsonObject["thought"]?.toString() == "true"
                if (isThought) null else partObj.jsonObject["text"]?.jsonPrimitive?.contentOrNull
            }

            if (functionCallParts.isEmpty()) {
                finalSpokenText = textChunks.joinToString(" ").trim()
                break
            }

            workingContents += modelContentObj

            val responseParts = ArrayList<JsonObject>()
            for (fnCall in functionCallParts) {
                val fnName = fnCall["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val fnArgs = fnCall["args"]?.jsonObject ?: buildJsonObject {}
                val execResult = toolExecutor.executeTool(
                    name = fnName,
                    args = fnArgs,
                    recentTranscript = priorConversation
                )
                execResult.actionSummaryChip?.let { chip ->
                    executedChips += chip
                    onToolAction(chip)
                }
                responseParts += buildJsonObject {
                    putJsonObject("functionResponse") {
                        put("name", fnName)
                        putJsonObject("response") {
                            put("result", execResult.responseJson)
                        }
                    }
                }
            }

            workingContents += buildJsonObject {
                put("role", "user")
                put("parts", JsonArray(responseParts))
            }
        }

        if (accumulatedUsage.totalTokens > 0) {
            settingsStore.recordTokenUsage(
                promptTokens = accumulatedUsage.promptTokens,
                candidateTokens = accumulatedUsage.candidateTokens,
                totalTokens = accumulatedUsage.totalTokens,
                incrementCheckCount = false
            )
        }

        if (finalSpokenText.isBlank()) {
            finalSpokenText = if (executedChips.isNotEmpty()) {
                executedChips.last()
            } else {
                "Done."
            }
        }

        VoiceAssistantTurnResult(
            spokenReply = finalSpokenText,
            executedActions = executedChips,
            usage = accumulatedUsage
        )
    }

    /**
     * Compiles a single-turn or multi-turn conversation into a clean structured Watcher configuration.
     */
    suspend fun compileWatcherFromConversation(
        messages: List<ChatMessage>,
        modelOverride: String? = null
    ): CompileWatcherResult {
        require(messages.isNotEmpty()) { "Cannot compile watcher from empty conversation." }
        val settings = settingsStore.getSnapshot()
        val model = modelOverride ?: settings.preferredModel

        val transcript = messages.joinToString("\n") { msg ->
            val speaker = if (msg.role == ChatMessage.ROLE_MODEL) "Assistant" else "User"
            "$speaker: ${msg.text.trim()}"
        }

        val payload = buildJsonObject {
            putJsonObject("systemInstruction") {
                putJsonArray("parts") {
                    add(buildJsonObject { put("text", COMPILE_SYSTEM_PROMPT) })
                }
            }
            putJsonArray("contents") {
                add(
                    buildJsonObject {
                        put("role", "user")
                        putJsonArray("parts") {
                            add(
                                buildJsonObject {
                                    put(
                                        "text",
                                        "Compile this conversation into a Scout watcher configuration JSON:\n\n$transcript"
                                    )
                                }
                            )
                        }
                    }
                )
            }
            putJsonObject("generationConfig") {
                put("temperature", 0.1)
                put("responseMimeType", "application/json")
                put("responseSchema", compileResponseSchema())
            }
        }

        val rawResponse = executeGenerateContent(model = model, payload = payload)
        settingsStore.recordTokenUsage(
            promptTokens = rawResponse.usage.promptTokens,
            candidateTokens = rawResponse.usage.candidateTokens,
            totalTokens = rawResponse.usage.totalTokens,
            incrementCheckCount = false
        )

        val jsonText = extractFirstJsonObject(rawResponse.text) ?: rawResponse.text
        val parsed = json.decodeFromString<CompiledWatcherSpec>(jsonText)
        val normalizedSpec = parsed.copy(
            title = parsed.title.trim().ifEmpty { "Custom Watch" },
            summary = parsed.summary.trim().ifEmpty { parsed.criteria.trim() },
            searchType = SearchType.normalize(parsed.searchType),
            targetUrl = parsed.targetUrl?.trim()?.takeIf {
                it.startsWith("http://") || it.startsWith("https://")
            },
            checkFrequencyHours = parsed.checkFrequencyHours.coerceIn(1, 168),
            criteria = parsed.criteria.trim(),
            noiseThreshold = NoiseThreshold.normalize(parsed.noiseThreshold),
            mode = WatcherMode.normalize(parsed.mode)
        )

        return CompileWatcherResult(
            spec = normalizedSpec,
            usage = rawResponse.usage
        )
    }

    /**
     * Evaluates a watcher for genuine unseen updates:
     * - `news`: Tries native Google Search grounding first, and if the user's Free Tier key has 0
     *   quota for Google's paid `google_search` tool (HTTP 429/400/403), transparently switches to
     *   Scout's built-in zero-quota live web & news retriever + free-tier Gemini JSON evaluation.
     * - `marketplace`: Fetches target URL HTML, filters out already-seen listing IDs (0 tokens if no new items),
     *   and evaluates only new unseen listings against the watcher criteria.
     */
    suspend fun checkWatcher(
        watcher: WatcherEntity,
        seenItems: List<SeenItemEntity>,
        negativeFeedback: List<SeenItemEntity>,
        allSeenHashes: Set<String> = emptySet(),
        modelOverride: String? = null
    ): WatcherCheckOutcome {
        val settings = settingsStore.getSnapshot()
        val isMarketplaceWithUrl =
            watcher.searchType == SearchType.MARKETPLACE && !watcher.targetUrl.isNullOrBlank()

        return if (isMarketplaceWithUrl) {
            checkMarketplaceWatcher(
                watcher = watcher,
                seenItems = seenItems,
                negativeFeedback = negativeFeedback,
                allSeenHashes = allSeenHashes,
                model = modelOverride ?: settings.preferredModel
            )
        } else {
            checkNewsWatcherHybrid(
                watcher = watcher,
                seenItems = seenItems,
                negativeFeedback = negativeFeedback,
                model = modelOverride ?: settings.preferredModel,
                liteModel = settings.liteModel
            )
        }
    }

    private suspend fun checkNewsWatcherHybrid(
        watcher: WatcherEntity,
        seenItems: List<SeenItemEntity>,
        negativeFeedback: List<SeenItemEntity>,
        model: String,
        liteModel: String
    ): WatcherCheckOutcome {
        val currentKeyHash = HashUtils.sha256Short(settingsStore.getApiKey())
        val shouldTryNativeTool = nativeSearchUnsupportedKeyHash != currentKeyHash

        if (shouldTryNativeTool) {
            try {
                return checkNewsWatcherWithNativeGrounding(
                    watcher = watcher,
                    seenItems = seenItems,
                    negativeFeedback = negativeFeedback,
                    model = model,
                    liteModel = liteModel
                )
            } catch (e: GeminiApiException) {
                // On Free Tier Google AI Studio keys, attaching `tools: [{"google_search": {}}]`
                // fails with 429 ("You exceeded your current quota") or 400/403 ("not supported")
                // even when standard text generation has full free quota. Fall back seamlessly!
                if (e.statusCode in listOf(400, 403, 404, 429)) {
                    nativeSearchUnsupportedKeyHash = currentKeyHash
                } else {
                    throw e
                }
            }
        }

        return checkNewsWatcherWithDirectWebSearch(
            watcher = watcher,
            seenItems = seenItems,
            negativeFeedback = negativeFeedback,
            model = model
        )
    }

    private suspend fun checkNewsWatcherWithNativeGrounding(
        watcher: WatcherEntity,
        seenItems: List<SeenItemEntity>,
        negativeFeedback: List<SeenItemEntity>,
        model: String,
        liteModel: String
    ): WatcherCheckOutcome {
        val nowIso = formatIsoUtc(System.currentTimeMillis())
        val lastCheckedContext = buildTimingWindowPrompt(watcher, nowIso)
        val seenBlock = formatSeenContext(seenItems)
        val feedbackBlock = formatNegativeFeedbackContext(negativeFeedback)
        val thresholdRule = buildThresholdRule(watcher)

        val userPrompt = buildString {
            appendLine("Current UTC time: $nowIso")
            appendLine("Watcher Title: ${watcher.title}")
            appendLine("Summary: ${watcher.summary}")
            appendLine("Exact Criteria: ${watcher.criteria}")
            appendLine("Watch Mode: ${watcher.mode}")
            if (!watcher.targetUrl.isNullOrBlank()) {
                appendLine("Preferred Source / Reference URL: ${watcher.targetUrl}")
            }
            appendLine("Timing Window: $lastCheckedContext")
            appendLine("Noise Filter: $thresholdRule")
            appendLine()
            appendLine(seenBlock)
            appendLine(feedbackBlock)
            appendLine()
            appendLine(
                """
                Use Google Search to check the latest real-world status.
                Respond ONLY with a single raw JSON object (no markdown fences, no commentary) matching this exact schema:
                {
                  "has_update": boolean,
                  "title": "concise headline in English if has_update is true, else empty string",
                  "summary": "1-3 crisp sentences explaining what changed and why it matches, else empty string",
                  "url": "direct source URL for the update, else empty string",
                  "source_name": "publisher or site name, else empty string",
                  "confidence": "high" | "medium" | "low",
                  "reason": "brief internal note explaining why has_update is true or false"
                }
                """.trimIndent()
            )
        }

        val payload = buildJsonObject {
            putJsonObject("systemInstruction") {
                putJsonArray("parts") {
                    add(buildJsonObject { put("text", NEWS_CHECK_SYSTEM_PROMPT) })
                }
            }
            putJsonArray("tools") {
                add(buildJsonObject { putJsonObject("google_search") {} })
            }
            putJsonArray("contents") {
                add(
                    buildJsonObject {
                        put("role", "user")
                        putJsonArray("parts") {
                            add(buildJsonObject { put("text", userPrompt) })
                        }
                    }
                )
            }
            putJsonObject("generationConfig") {
                put("temperature", 0.1)
                put("maxOutputTokens", 600)
            }
        }

        // Disable multi-model failover while `google_search` tool is attached so free-tier keys
        // switch immediately to Scout's built-in live web retriever instead of burning extra calls.
        val rawResponse = executeGenerateContent(
            model = model,
            payload = payload,
            allowModelFailover = false
        )
        var totalUsage = rawResponse.usage

        val parsedCheck = parseCheckResponseOrRepair(
            rawText = rawResponse.text,
            liteModel = liteModel
        ) { repairUsage ->
            totalUsage += repairUsage
        }

        val primaryGroundChunk = rawResponse.groundingSources.firstOrNull()
        val resolvedUrl = parsedCheck.url?.trim()?.takeIf {
            it.startsWith("http://") || it.startsWith("https://")
        } ?: if (parsedCheck.hasUpdate) primaryGroundChunk?.uri else null

        val resolvedSource = parsedCheck.sourceName?.trim()?.takeIf { it.isNotEmpty() }
            ?: primaryGroundChunk?.title?.takeIf { it.isNotBlank() }
            ?: HashUtils.extractSourceName(resolvedUrl, "Google Search")

        return finalizeNewsCheckOutcome(
            watcher = watcher,
            parsedCheck = parsedCheck,
            resolvedUrl = resolvedUrl,
            resolvedSource = resolvedSource,
            totalUsage = totalUsage,
            defaultNoMatchNote = "Checked via Google Search — no new qualifying updates."
        )
    }

    /**
     * Free-Tier compatible live web search check:
     * Fetches fresh news & web search results directly over HTTPS (0 tool quota) and evaluates
     * them in a single structured-JSON Gemini request.
     */
    private suspend fun checkNewsWatcherWithDirectWebSearch(
        watcher: WatcherEntity,
        seenItems: List<SeenItemEntity>,
        negativeFeedback: List<SeenItemEntity>,
        model: String
    ): WatcherCheckOutcome {
        val liveSnippets = webSearchRetriever.searchLiveWeb(
            title = watcher.title,
            criteria = watcher.criteria,
            preferredUrl = watcher.targetUrl
        )

        if (liveSnippets.isEmpty()) {
            return WatcherCheckOutcome(
                response = WatcherCheckResponse(hasUpdate = false),
                usage = TokenUsage(0, 0, 0),
                newlySeenItems = emptyList(),
                diagnosticNote = "Scanned live web feeds — 0 new search results found (0 tokens spent)."
            )
        }

        val nowIso = formatIsoUtc(System.currentTimeMillis())
        val lastCheckedContext = buildTimingWindowPrompt(watcher, nowIso)
        val seenBlock = formatSeenContext(seenItems)
        val feedbackBlock = formatNegativeFeedbackContext(negativeFeedback)
        val thresholdRule = buildThresholdRule(watcher)

        val formattedResults = liveSnippets.mapIndexed { index, item ->
            buildString {
                append("${index + 1}. Title: ${item.title}")
                append(" | Source: ${item.sourceName}")
                if (!item.publishedAt.isNullOrBlank()) append(" | Published: ${item.publishedAt}")
                append(" | URL: ${item.url}")
                if (!item.snippet.isNullOrBlank()) append("\n   Snippet: ${item.snippet}")
            }
        }.joinToString("\n")

        val prompt = buildString {
            appendLine("Current UTC time: $nowIso")
            appendLine("Watcher Title: ${watcher.title}")
            appendLine("Summary: ${watcher.summary}")
            appendLine("Exact Criteria: ${watcher.criteria}")
            appendLine("Watch Mode: ${watcher.mode}")
            if (!watcher.targetUrl.isNullOrBlank()) {
                appendLine("Preferred Source / Reference URL: ${watcher.targetUrl}")
            }
            appendLine("Timing Window: $lastCheckedContext")
            appendLine("Noise Filter: $thresholdRule")
            appendLine()
            appendLine(seenBlock)
            appendLine(feedbackBlock)
            appendLine()
            appendLine("LIVE WEB & NEWS SEARCH RESULTS (${liveSnippets.size}):")
            appendLine(formattedResults)
            appendLine()
            appendLine(
                "Evaluate ONLY the live web & news search results above. " +
                    "Set `has_update` = true ONLY if one of these results proves a genuine, unseen update satisfying the exact criteria and timing window. " +
                    "Use the exact `url` and `source_name` from the matching result."
            )
        }

        val payload = buildJsonObject {
            putJsonObject("systemInstruction") {
                putJsonArray("parts") {
                    add(buildJsonObject { put("text", NEWS_CHECK_SYSTEM_PROMPT) })
                }
            }
            putJsonArray("contents") {
                add(
                    buildJsonObject {
                        put("role", "user")
                        putJsonArray("parts") {
                            add(buildJsonObject { put("text", prompt) })
                        }
                    }
                )
            }
            putJsonObject("generationConfig") {
                put("temperature", 0.1)
                put("maxOutputTokens", 500)
                put("responseMimeType", "application/json")
                put("responseSchema", checkResponseSchema())
            }
        }

        val rawResponse = executeGenerateContent(
            model = model,
            payload = payload,
            allowModelFailover = true
        )
        val jsonText = extractFirstJsonObject(rawResponse.text) ?: rawResponse.text
        val parsedCheck = json.decodeFromString<WatcherCheckResponse>(jsonText)

        val matchedSnippet = liveSnippets.firstOrNull {
            !parsedCheck.url.isNullOrBlank() && it.url == parsedCheck.url
        } ?: liveSnippets.firstOrNull {
            parsedCheck.title.isNotBlank() &&
                it.title.contains(parsedCheck.title.take(24), ignoreCase = true)
        }

        val resolvedUrl = parsedCheck.url?.trim()?.takeIf {
            it.startsWith("http://") || it.startsWith("https://")
        } ?: if (parsedCheck.hasUpdate) matchedSnippet?.url else null

        val resolvedSource = parsedCheck.sourceName?.trim()?.takeIf { it.isNotEmpty() }
            ?: matchedSnippet?.sourceName
            ?: HashUtils.extractSourceName(resolvedUrl, "Web Search")

        return finalizeNewsCheckOutcome(
            watcher = watcher,
            parsedCheck = parsedCheck,
            resolvedUrl = resolvedUrl,
            resolvedSource = resolvedSource,
            totalUsage = rawResponse.usage,
            defaultNoMatchNote = "Checked ${liveSnippets.size} live web sources — no new qualifying updates."
        )
    }

    private fun buildTimingWindowPrompt(watcher: WatcherEntity, nowIso: String): String {
        return watcher.lastCheckedAt?.let {
            "Last checked at: ${formatIsoUtc(it)}. Focus strictly on developments published or confirmed AFTER this time (or major newly surfaced confirmation not in the already-seen list)."
        } ?: "First check for this watcher (current UTC time: $nowIso). Trigger has_update=true ONLY if the user's requested event/condition has genuinely ALREADY occurred and is not yet in the seen list. If it is still upcoming, unannounced, or rumored, return has_update=false."
    }

    private fun buildThresholdRule(watcher: WatcherEntity): String {
        return if (watcher.noiseThreshold == NoiseThreshold.CONFIRMED_ONLY) {
            "STRICT CONFIRMED-ONLY MODE: Reject rumors, leaks, analyst predictions, 'expected to', 'could', 'reportedly', countdowns, or rehashed background articles. Require official confirmation or primary reporting from reputable sources."
        } else {
            "ALL-RELEVANT MODE: Allow credible, concrete developments or substantive updates directly matching the criteria, while rejecting clickbait, SEO rewrites, and duplicate coverage."
        }
    }

    private fun finalizeNewsCheckOutcome(
        watcher: WatcherEntity,
        parsedCheck: WatcherCheckResponse,
        resolvedUrl: String?,
        resolvedSource: String,
        totalUsage: TokenUsage,
        defaultNoMatchNote: String
    ): WatcherCheckOutcome {
        val normalizedResponse = parsedCheck.copy(
            url = resolvedUrl,
            sourceName = resolvedSource,
            confidence = ConfidenceLevel.normalize(parsedCheck.confidence)
        )

        val newlySeen = if (normalizedResponse.hasUpdate && normalizedResponse.title.isNotBlank()) {
            listOf(
                SeenItemEntity(
                    watcherId = watcher.id,
                    itemHashOrId = HashUtils.computeItemHash(
                        normalizedResponse.url,
                        normalizedResponse.title
                    ),
                    title = normalizedResponse.title.trim(),
                    url = normalizedResponse.url,
                    seenAt = System.currentTimeMillis()
                )
            )
        } else {
            emptyList()
        }

        val note = when {
            normalizedResponse.hasUpdate -> "Confirmed match: ${normalizedResponse.title}"
            !normalizedResponse.reason.isNullOrBlank() -> normalizedResponse.reason.take(180)
            else -> defaultNoMatchNote
        }

        return WatcherCheckOutcome(
            response = normalizedResponse,
            usage = totalUsage,
            newlySeenItems = newlySeen,
            diagnosticNote = note
        )
    }

    private suspend fun checkMarketplaceWatcher(
        watcher: WatcherEntity,
        seenItems: List<SeenItemEntity>,
        negativeFeedback: List<SeenItemEntity>,
        allSeenHashes: Set<String>,
        model: String
    ): WatcherCheckOutcome {
        val targetUrl = watcher.targetUrl?.trim()
            ?: throw IllegalArgumentException("Marketplace watcher requires a non-empty targetUrl.")

        val fetchResult = marketplaceExtractor.fetchAndExtract(targetUrl)
        if (fetchResult.listings.isEmpty()) {
            return WatcherCheckOutcome(
                response = WatcherCheckResponse(hasUpdate = false),
                usage = TokenUsage(0, 0, 0),
                newlySeenItems = emptyList(),
                diagnosticNote = "Fetched marketplace page (${fetchResult.pageTitle.ifEmpty { "no title" }}), 0 parseable listings found."
            )
        }

        val knownHashes = buildSet {
            addAll(allSeenHashes)
            seenItems.forEach { add(it.itemHashOrId) }
            negativeFeedback.forEach { add(it.itemHashOrId) }
        }

        val unseenListings = fetchResult.listings.filter { it.idHash !in knownHashes }

        // Zero-token fast path when no new listings appeared on the marketplace URL
        if (unseenListings.isEmpty()) {
            return WatcherCheckOutcome(
                response = WatcherCheckResponse(hasUpdate = false),
                usage = TokenUsage(0, 0, 0),
                newlySeenItems = emptyList(),
                diagnosticNote = "Scanned ${fetchResult.listings.size} listings — 0 new items (0 tokens spent)."
            )
        }

        val batchToEvaluate = unseenListings.take(MAX_MARKETPLACE_EVAL_BATCH)
        val nowMillis = System.currentTimeMillis()

        val listingsFormatted = batchToEvaluate.mapIndexed { idx, item ->
            buildString {
                append("${idx + 1}. [id=${item.idHash}] Title: ${item.title}")
                if (!item.price.isNullOrBlank()) append(" | Price: ${item.price}")
                append(" | URL: ${item.url}")
                if (!item.snippet.isNullOrBlank()) append(" | Details: ${item.snippet}")
            }
        }.joinToString("\n")

        val prompt = buildString {
            appendLine("Marketplace Watch Title: ${watcher.title}")
            appendLine("Target Marketplace URL: ${fetchResult.finalUrl}")
            appendLine("Exact Criteria: ${watcher.criteria}")
            appendLine(
                "Strictness: ${
                    if (watcher.noiseThreshold == NoiseThreshold.CONFIRMED_ONLY) {
                        "High precision — match ONLY if the listing clearly satisfies price, model/condition, and exclusions."
                    } else {
                        "Include strong matches and close relevant listings matching the user's intent."
                    }
                }"
            )
            appendLine()
            appendLine(formatSeenContext(seenItems.take(8)))
            appendLine(formatNegativeFeedbackContext(negativeFeedback))
            appendLine()
            appendLine("NEW UNSEEN LISTINGS (${batchToEvaluate.size}):")
            appendLine(listingsFormatted)
            appendLine()
            appendLine(
                "Evaluate whether ANY of the new unseen listings above match the watcher criteria. " +
                    "If multiple match, pick the single best match as primary `url`/`matched_item_id` and mention the count or runner-up concisely in `summary`."
            )
        }

        val payload = buildJsonObject {
            putJsonObject("systemInstruction") {
                putJsonArray("parts") {
                    add(buildJsonObject { put("text", MARKETPLACE_CHECK_SYSTEM_PROMPT) })
                }
            }
            putJsonArray("contents") {
                add(
                    buildJsonObject {
                        put("role", "user")
                        putJsonArray("parts") {
                            add(buildJsonObject { put("text", prompt) })
                        }
                    }
                )
            }
            putJsonObject("generationConfig") {
                put("temperature", 0.1)
                put("responseMimeType", "application/json")
                put("responseSchema", checkResponseSchema())
            }
        }

        val rawResponse = executeGenerateContent(model = model, payload = payload)
        val jsonText = extractFirstJsonObject(rawResponse.text) ?: rawResponse.text
        val parsed = json.decodeFromString<WatcherCheckResponse>(jsonText)

        val matchedListing = batchToEvaluate.firstOrNull {
            it.idHash == parsed.matchedItemId || (!parsed.url.isNullOrBlank() && it.url == parsed.url)
        }
        val finalUrl = matchedListing?.url
            ?: parsed.url?.takeIf { it.startsWith("http://") || it.startsWith("https://") }
            ?: targetUrl
        val finalSourceName = parsed.sourceName?.trim()?.takeIf { it.isNotEmpty() }
            ?: HashUtils.extractSourceName(finalUrl, "Marketplace")

        val normalized = parsed.copy(
            url = if (parsed.hasUpdate) finalUrl else null,
            sourceName = finalSourceName,
            confidence = ConfidenceLevel.normalize(parsed.confidence)
        )

        val itemsToRecordSeen = (if (watcher.lastCheckedAt == null) unseenListings else batchToEvaluate)
            .map { listing ->
                SeenItemEntity(
                    watcherId = watcher.id,
                    itemHashOrId = listing.idHash,
                    title = listing.title,
                    url = listing.url,
                    seenAt = nowMillis
                )
            }

        val note = if (normalized.hasUpdate) {
            "Matched 1+ of ${batchToEvaluate.size} new listings: ${normalized.title}"
        } else {
            "Evaluated ${batchToEvaluate.size} new listings — none matched criteria."
        }

        return WatcherCheckOutcome(
            response = normalized,
            usage = rawResponse.usage,
            newlySeenItems = itemsToRecordSeen,
            diagnosticNote = note
        )
    }

    private suspend fun parseCheckResponseOrRepair(
        rawText: String,
        liteModel: String,
        onExtraUsage: (TokenUsage) -> Unit
    ): WatcherCheckResponse {
        val extracted = extractFirstJsonObject(rawText)
        if (extracted != null) {
            runCatching {
                return json.decodeFromString<WatcherCheckResponse>(extracted)
            }
        }

        val repairPayload = buildJsonObject {
            putJsonArray("contents") {
                add(
                    buildJsonObject {
                        put("role", "user")
                        putJsonArray("parts") {
                            add(
                                buildJsonObject {
                                    put(
                                        "text",
                                        "Convert the following watcher check result into the exact required JSON schema:\n\n$rawText"
                                    )
                                }
                            )
                        }
                    }
                )
            }
            putJsonObject("generationConfig") {
                put("temperature", 0.0)
                put("responseMimeType", "application/json")
                put("responseSchema", checkResponseSchema())
            }
        }

        val repaired = executeGenerateContent(model = liteModel, payload = repairPayload)
        onExtraUsage(repaired.usage)
        val repairedJson = extractFirstJsonObject(repaired.text) ?: repaired.text
        return json.decodeFromString<WatcherCheckResponse>(repairedJson)
    }

    private data class GroundingSource(val uri: String, val title: String?)

    private data class RawGeminiResponse(
        val text: String,
        val usage: TokenUsage,
        val groundingSources: List<GroundingSource>
    )

    private data class HttpCallOutcome(
        val rawBody: String,
        val statusCode: Int,
        val isOk: Boolean
    )

    private fun executeSingleHttpGenerateCall(
        apiKey: String,
        cleanModel: String,
        payloadString: String
    ): HttpCallOutcome {
        val url = "https://generativelanguage.googleapis.com/v1beta/models/$cleanModel:generateContent"
        val primaryRequest = Request.Builder()
            .url(url)
            .header("x-goog-api-key", apiKey)
            .header("Content-Type", "application/json")
            .post(payloadString.toRequestBody(JSON_MEDIA_TYPE))
            .build()

        var rawBody: String
        var statusCode: Int
        var isOk: Boolean

        httpClient.newCall(primaryRequest).execute().use { response ->
            rawBody = response.body?.string().orEmpty()
            statusCode = response.code
            isOk = response.isSuccessful
        }

        // Fallback to Vertex AI Express endpoint if an `AQ.` key is scoped to aiplatform.googleapis.com
        if (!isOk && apiKey.startsWith("AQ.") && statusCode in listOf(400, 401, 403)) {
            val encodedKey = URLEncoder.encode(apiKey, "UTF-8")
            val vertexUrl =
                "https://aiplatform.googleapis.com/v1beta1/publishers/google/models/$cleanModel:generateContent?key=$encodedKey"
            val vertexReq = Request.Builder()
                .url(vertexUrl)
                .header("Content-Type", "application/json")
                .post(payloadString.toRequestBody(JSON_MEDIA_TYPE))
                .build()
            httpClient.newCall(vertexReq).execute().use { vertexResp ->
                if (vertexResp.isSuccessful) {
                    rawBody = vertexResp.body?.string().orEmpty()
                    statusCode = vertexResp.code
                    isOk = true
                }
            }
        }

        return HttpCallOutcome(rawBody = rawBody, statusCode = statusCode, isOk = isOk)
    }

    private suspend fun executeGenerateContent(
        model: String,
        payload: JsonObject,
        allowModelFailover: Boolean = true
    ): RawGeminiResponse {
        val root = executeGenerateContentJsonRoot(
            model = model,
            payload = payload,
            allowModelFailover = allowModelFailover
        )
        return parseRawGeminiRoot(root)
    }

    private suspend fun executeGenerateContentJsonRoot(
        model: String,
        payload: JsonObject,
        allowModelFailover: Boolean = true
    ): JsonObject = withContext(Dispatchers.IO) {
        val apiKey = settingsStore.getApiKey()
        if (apiKey.isBlank()) {
            throw GeminiApiException("Missing Gemini API key. Add your API key in Scout Settings.")
        }

        val settings = settingsStore.getSnapshot()
        val initialModel = model.trim().removePrefix("models/").let { candidate ->
            if (GeminiModelCatalog.isRetiredLegacyModel(candidate)) {
                settings.availableModels.firstOrNull()?.id ?: GeminiModelCatalog.DEFAULT_MODERN_MODEL
            } else {
                candidate
            }
        }

        val payloadString = payload.toString()
        var outcome = executeSingleHttpGenerateCall(
            apiKey = apiKey,
            cleanModel = initialModel,
            payloadString = payloadString
        )

        val initialErrorMsg = if (!outcome.isOk) extractApiErrorMessage(outcome.rawBody) else null
        val shouldAttemptFailover = !outcome.isOk &&
            allowModelFailover &&
            !isInvalidApiKeyMessage(initialErrorMsg) &&
            (outcome.statusCode in listOf(404, 429, 503) || isModelRetiredOrUnsupported(outcome.statusCode, initialErrorMsg))

        if (shouldAttemptFailover) {
            // Refresh live model catalog from Google so future model renames self-heal automatically
            val liveCatalog = runCatching {
                fetchAvailableModels(apiKeyOverride = apiKey, persistToSettings = true)
            }.getOrDefault(settings.availableModels)

            val fallbackModels = buildList {
                liveCatalog.forEach { opt ->
                    if (opt.id != initialModel && !GeminiModelCatalog.isRetiredLegacyModel(opt.id)) {
                        add(opt.id)
                    }
                }
                GeminiModelCatalog.FALLBACK_OPTIONS.forEach { opt ->
                    if (opt.id != initialModel && opt.id !in this) {
                        add(opt.id)
                    }
                }
            }.take(3)

            if (outcome.statusCode == 429) {
                // Brief pause in case a rapid back-to-back compile + immediate check tripped per-minute burst cap
                delay(1_400)
                val retrySame = executeSingleHttpGenerateCall(
                    apiKey = apiKey,
                    cleanModel = initialModel,
                    payloadString = payloadString
                )
                if (retrySame.isOk) {
                    outcome = retrySame
                }
            }

            if (!outcome.isOk) {
                for (altModel in fallbackModels) {
                    val altOutcome = executeSingleHttpGenerateCall(
                        apiKey = apiKey,
                        cleanModel = altModel,
                        payloadString = payloadString
                    )
                    if (altOutcome.isOk) {
                        outcome = altOutcome
                        // Persist self-healed model when Auto mode is active or previous model was retired
                        if (settings.autoSelectModel ||
                            isModelRetiredOrUnsupported(outcome.statusCode, initialErrorMsg) ||
                            initialErrorMsg?.contains("no longer available", ignoreCase = true) == true
                        ) {
                            settingsStore.setModels(altModel, altModel)
                        }
                        break
                    }
                }
            }
        }

        if (!outcome.isOk) {
            val rawApiMessage = extractApiErrorMessage(outcome.rawBody) ?: "Gemini HTTP ${outcome.statusCode}"
            val friendlyMessage = if (outcome.statusCode == 429) {
                "Google AI Studio API free-tier quota/rate limit reached on '$initialModel' (AI Studio API keys have separate limits from regular Gemini Chat). Wait ~1 min or tap another model in Scout Settings."
            } else {
                rawApiMessage
            }
            throw GeminiApiException(friendlyMessage, statusCode = outcome.statusCode)
        }

        json.parseToJsonElement(outcome.rawBody).jsonObject
    }

    private fun parseRawGeminiRoot(root: JsonObject): RawGeminiResponse {
        val candidates = root["candidates"]?.jsonArray
        if (candidates.isNullOrEmpty()) {
            val blockReason = root["promptFeedback"]
                ?.jsonObject
                ?.get("blockReason")
                ?.jsonPrimitive
                ?.contentOrNull
            throw GeminiApiException(
                blockReason?.let { "Gemini blocked prompt: $it" }
                    ?: "Gemini returned no candidates."
            )
        }

        val firstCandidate = candidates[0].jsonObject
        val parts = firstCandidate["content"]
            ?.jsonObject
            ?.get("parts")
            ?.jsonArray
            .orEmpty()

        val combinedText = parts.mapNotNull { part ->
            part.jsonObject["text"]?.jsonPrimitive?.contentOrNull
        }.joinToString("\n").trim()

        val usageObj = root["usageMetadata"]?.jsonObject
        val promptTokens = usageObj?.get("promptTokenCount")?.jsonPrimitive?.intOrNull ?: 0
        val candidateTokens = usageObj?.get("candidatesTokenCount")?.jsonPrimitive?.intOrNull ?: 0
        val totalTokens = usageObj?.get("totalTokenCount")?.jsonPrimitive?.intOrNull
            ?: (promptTokens + candidateTokens)

        val groundingSources = extractGroundingSources(firstCandidate)

        return RawGeminiResponse(
            text = combinedText,
            usage = TokenUsage(
                promptTokens = promptTokens,
                candidateTokens = candidateTokens,
                totalTokens = totalTokens
            ),
            groundingSources = groundingSources
        )
    }

    private fun isModelRetiredOrUnsupported(statusCode: Int, message: String?): Boolean {
        if (statusCode == 404) return true
        val lower = message?.lowercase().orEmpty()
        return lower.contains("no longer available") ||
            lower.contains("not found") ||
            lower.contains("deprecated") ||
            lower.contains("is not supported") ||
            lower.contains("please update your code to use")
    }

    private fun isInvalidApiKeyMessage(message: String?): Boolean {
        val lower = message?.lowercase().orEmpty()
        return lower.contains("api key not valid") ||
            lower.contains("api_key_invalid") ||
            lower.contains("invalid api key")
    }

    private fun extractGroundingSources(candidate: JsonObject): List<GroundingSource> {
        val chunks = candidate["groundingMetadata"]
            ?.jsonObject
            ?.get("groundingChunks")
            ?.jsonArray
            ?: return emptyList()

        return chunks.mapNotNull { chunk ->
            val web = chunk.jsonObject["web"]?.jsonObject ?: return@mapNotNull null
            val uri = web["uri"]?.jsonPrimitive?.contentOrNull?.trim()
                ?.takeIf { it.startsWith("http://") || it.startsWith("https://") }
                ?: return@mapNotNull null
            val title = web["title"]?.jsonPrimitive?.contentOrNull?.trim()
            GroundingSource(uri = uri, title = title)
        }
    }

    private fun extractApiErrorMessage(rawBody: String): String? {
        if (rawBody.isBlank()) return null
        return runCatching {
            val root = json.parseToJsonElement(rawBody).jsonObject
            root["error"]?.jsonObject?.get("message")?.jsonPrimitive?.contentOrNull
        }.getOrNull()
    }

    internal fun extractFirstJsonObject(text: String): String? {
        val cleaned = text.trim()
        val startIdx = cleaned.indexOf('{')
        if (startIdx == -1) return null

        var depth = 0
        var inString = false
        var escape = false

        for (i in startIdx until cleaned.length) {
            val c = cleaned[i]
            if (escape) {
                escape = false
                continue
            }
            if (c == '\\' && inString) {
                escape = true
                continue
            }
            if (c == '"') {
                inString = !inString
                continue
            }
            if (!inString) {
                if (c == '{') depth++
                else if (c == '}') {
                    depth--
                    if (depth == 0) {
                        return cleaned.substring(startIdx, i + 1)
                    }
                }
            }
        }
        return null
    }

    private fun formatSeenContext(seenItems: List<SeenItemEntity>): String {
        if (seenItems.isEmpty()) return "Previously Seen Updates: None yet."
        return buildString {
            appendLine("Previously Seen Updates (DO NOT alert again on these or duplicate coverage of the same event):")
            seenItems.take(10).forEach { item ->
                append("- ").append(item.title)
                if (!item.url.isNullOrBlank()) append(" (").append(item.url).append(")")
                appendLine()
            }
        }
    }

    private fun formatNegativeFeedbackContext(negativeFeedback: List<SeenItemEntity>): String {
        if (negativeFeedback.isEmpty()) return "Dismissed / Negative User Feedback: None."
        return buildString {
            appendLine("User Negative Feedback (CRITICAL — strictly respect these exclusions):")
            negativeFeedback.take(12).forEach { item ->
                val reasonLabel = when (item.negativeFeedback) {
                    "too_early" -> "TOO EARLY (user wants a later, more concrete milestone than this)"
                    else -> "NOT THIS (irrelevant angle/item — exclude similar items)"
                }
                append("- [").append(reasonLabel).append("] ").append(item.title)
                if (!item.url.isNullOrBlank()) append(" (").append(item.url).append(")")
                appendLine()
            }
        }
    }

    private fun formatIsoUtc(epochMillis: Long): String {
        return DateTimeFormatter.ISO_INSTANT.format(
            Instant.ofEpochMilli(epochMillis).atOffset(ZoneOffset.UTC)
        )
    }

    private fun compileResponseSchema(): JsonObject = buildJsonObject {
        put("type", "OBJECT")
        putJsonObject("properties") {
            putJsonObject("title") {
                put("type", "STRING")
                put("description", "Short, scannable English title (3-7 words)")
            }
            putJsonObject("summary") {
                put("type", "STRING")
                put("description", "Clean one-sentence summary of what is being tracked")
            }
            putJsonObject("search_type") {
                put("type", "STRING")
                put("enum", JsonArray(listOf(JsonPrimitive("news"), JsonPrimitive("marketplace"))))
            }
            putJsonObject("target_url") {
                put("type", "STRING")
                put("nullable", true)
                put("description", "Target marketplace or specific page URL if provided, otherwise null")
            }
            putJsonObject("check_frequency_hours") {
                put("type", "INTEGER")
                put("description", "Check interval in hours: 1, 2, 3, 6, 12, or 24")
            }
            putJsonObject("criteria") {
                put("type", "STRING")
                put("description", "Precise, unambiguous matching criteria and exclusions in English")
            }
            putJsonObject("noise_threshold") {
                put("type", "STRING")
                put(
                    "enum",
                    JsonArray(listOf(JsonPrimitive("confirmed_only"), JsonPrimitive("all_relevant")))
                )
            }
            putJsonObject("mode") {
                put("type", "STRING")
                put("enum", JsonArray(listOf(JsonPrimitive("one_shot"), JsonPrimitive("continuous"))))
            }
        }
        put(
            "required",
            JsonArray(
                listOf(
                    JsonPrimitive("title"),
                    JsonPrimitive("summary"),
                    JsonPrimitive("search_type"),
                    JsonPrimitive("check_frequency_hours"),
                    JsonPrimitive("criteria"),
                    JsonPrimitive("noise_threshold"),
                    JsonPrimitive("mode")
                )
            )
        )
    }

    private fun checkResponseSchema(): JsonObject = buildJsonObject {
        put("type", "OBJECT")
        putJsonObject("properties") {
            putJsonObject("has_update") { put("type", "BOOLEAN") }
            putJsonObject("title") { put("type", "STRING") }
            putJsonObject("summary") { put("type", "STRING") }
            putJsonObject("url") {
                put("type", "STRING")
                put("nullable", true)
            }
            putJsonObject("source_name") {
                put("type", "STRING")
                put("nullable", true)
            }
            putJsonObject("confidence") {
                put("type", "STRING")
                put(
                    "enum",
                    JsonArray(
                        listOf(
                            JsonPrimitive("high"),
                            JsonPrimitive("medium"),
                            JsonPrimitive("low")
                        )
                    )
                )
            }
            putJsonObject("matched_item_id") {
                put("type", "STRING")
                put("nullable", true)
            }
            putJsonObject("reason") {
                put("type", "STRING")
                put("nullable", true)
            }
        }
        put(
            "required",
            JsonArray(
                listOf(
                    JsonPrimitive("has_update"),
                    JsonPrimitive("title"),
                    JsonPrimitive("summary"),
                    JsonPrimitive("confidence")
                )
            )
        )
    }

    companion object {
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private const val MAX_MARKETPLACE_EVAL_BATCH = 25

        private val CHAT_SYSTEM_PROMPT = """
            You are Scout, a concise AI watch assistant inside an Android background notifier app.
            Always reply in 100% clear, concise English (2-4 short sentences max).
            Your job is to help the user define a "set-and-forget" alert watcher (either a general web/news event via web search, or a specific marketplace search URL).
            Rules:
            1. If the user's request is already clear enough to track, briefly confirm what Scout will watch for (e.g. confirmed-only vs all updates, one-shot vs ongoing) and tell them they can tap "Save / Done" right away or add extra constraints.
            2. If they want to monitor a marketplace (e.g. FINN, eBay, Craigslist, store listings) and haven't pasted a search URL yet, ask for the pre-filtered search URL or offer to track it via web search.
            3. Ask at most 1-2 short clarifying questions ONLY if critical details are ambiguous. Never be chatty or verbose.
        """.trimIndent()

        private val COMPILE_SYSTEM_PROMPT = """
            You compile a user conversation into a structured Scout background watcher configuration in 100% English.
            Strip all conversational fluff. Translate any non-English user input into crisp English while preserving exact product names, proper nouns, prices, currencies, and URLs verbatim.
            Guidelines:
            - `search_type`: Use "marketplace" ONLY when a concrete `target_url` pointing to a listings/store/page is provided; otherwise use "news".
            - `mode`: Use "one_shot" for singular milestones (e.g. release date announced, specific product drops, ticket sales open). Use "continuous" for ongoing feeds, recurring news, or marketplace bargain hunting.
            - `noise_threshold`: Default to "confirmed_only" unless the user explicitly asks for rumors, leaks, or broad topic updates ("all_relevant").
            - `check_frequency_hours`: Default to 2 for marketplace URLs, 6 for time-sensitive news/releases, or 12-24 for slow-moving topics unless the user requested a specific interval.
        """.trimIndent()

        private val NEWS_CHECK_SYSTEM_PROMPT = """
            You are Scout's background verification engine. Your core philosophy is SILENCE BY DEFAULT.
            You ONLY set "has_update": true when there is a genuine, verifiable, unseen update that strictly satisfies the user's criteria.
            If there is no new qualifying development, or only recycled articles, speculation, teasers, or already-seen news, you MUST return "has_update": false.
            All output fields must be in 100% English. Output ONLY valid JSON.
        """.trimIndent()

        private val MARKETPLACE_CHECK_SYSTEM_PROMPT = """
            You are Scout's marketplace listing evaluator. Your core philosophy is SILENCE BY DEFAULT.
            Inspect ONLY the provided new unseen listings against the watcher's criteria and negative feedback exclusions.
            Set "has_update": true ONLY if at least one unseen listing genuinely meets the criteria (model, condition, price cap, exclusions).
            When "has_update" is true, populate `matched_item_id` and `url` from the best matching listing and write a crisp English `title` and `summary` (including price if known).
            Otherwise set "has_update": false.
        """.trimIndent()

        fun defaultGeminiHttpClient(): OkHttpClient {
            return OkHttpClient.Builder()
                .connectTimeout(20, TimeUnit.SECONDS)
                .readTimeout(45, TimeUnit.SECONDS)
                .writeTimeout(20, TimeUnit.SECONDS)
                .build()
        }
    }
}
