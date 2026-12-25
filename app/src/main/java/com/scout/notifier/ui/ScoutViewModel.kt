package com.scout.notifier.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.scout.notifier.data.db.AlertEntity
import com.scout.notifier.data.db.AlertWithWatcher
import com.scout.notifier.data.db.CheckLogEntity
import com.scout.notifier.data.db.WatcherEntity
import com.scout.notifier.data.model.ChatMessage
import com.scout.notifier.data.model.NoiseThreshold
import com.scout.notifier.data.model.SearchType
import com.scout.notifier.data.model.WatcherMode
import com.scout.notifier.data.prefs.AppSettings
import com.scout.notifier.di.AppContainer
import com.scout.notifier.update.ReleaseUpdateInfo
import com.scout.notifier.util.ApiKeyExtractor
import com.scout.notifier.ui.util.UiFormatters
import com.scout.notifier.voice.VoiceLanguageOption
import com.scout.notifier.voice.VoiceSessionUiState
import com.scout.notifier.widget.ScoutWidgetUpdater
import com.scout.notifier.worker.WorkScheduler
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class HomeSection {
    FINDINGS,
    WATCHES
}

enum class FindingsFilter {
    INBOX,
    ARCHIVED
}

enum class WatchFilter {
    ALL,
    ACTIVE,
    NEWS,
    MARKETPLACE,
    PAUSED
}

data class SpotlightSessionState(
    val isExpanded: Boolean = false,
    val draftInput: String = "",
    val messages: List<ChatMessage> = emptyList(),
    val isSendingTurn: Boolean = false,
    val isCompilingAndSaving: Boolean = false,
    val errorMessage: String? = null,
    val presetDaily: Boolean = false,
    val presetConfirmedOnly: Boolean = true
)

data class ApiKeyOnboardingState(
    val isDialogOpen: Boolean = false,
    val awaitingAiStudioReturn: Boolean = false,
    val isVerifying: Boolean = false,
    val statusMessage: String? = null,
    val isStatusError: Boolean = false,
    val keySyncVersion: Int = 0
)

data class ModelManagementState(
    val isRefreshingList: Boolean = false,
    val testingModelId: String? = null,
    val statusMessage: String? = null,
    val isStatusError: Boolean = false
)

data class AppUpdateUiState(
    val isChecking: Boolean = false,
    val isDownloading: Boolean = false,
    val downloadProgress: Int = 0,
    val availableUpdate: ReleaseUpdateInfo? = null,
    val latestCheckedVersion: String? = null,
    val downloadedApkPath: String? = null,
    val awaitingInstallPermission: Boolean = false,
    val statusMessage: String? = null,
    val isStatusError: Boolean = false,
    val lastCheckedAt: Long? = null
)

data class RssSyncUiState(
    val isSyncing: Boolean = false,
    val statusMessage: String? = null,
    val isStatusError: Boolean = false
)

class ScoutViewModel(
    private val appContext: Context,
    private val container: AppContainer
) : ViewModel() {

    private val repository = container.repository
    private val settingsStore = container.settingsStore
    private val geminiClient = container.geminiClient
    private val checkEngine = container.checkEngine
    private val rssManager = container.rssManager
    private val appUpdateManager = container.appUpdateManager
    private val voiceSessionManager = container.voiceSessionManager

    val voiceState: StateFlow<VoiceSessionUiState> = voiceSessionManager.state

    val settings: StateFlow<AppSettings> = settingsStore.settingsFlow.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = AppSettings(hasApiKey = settingsStore.getApiKey().isNotBlank())
    )

    val allWatchers: StateFlow<List<WatcherEntity>> = repository.observeAllWatchers().stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = emptyList()
    )

    val inboxAlerts: StateFlow<List<AlertWithWatcher>> = repository.observeInboxAlerts().stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = emptyList()
    )

    val archivedAlerts: StateFlow<List<AlertWithWatcher>> = repository.observeArchivedAlerts().stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = emptyList()
    )

    val unreadCount: StateFlow<Int> = repository.observeUnreadAlertCount().stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = 0
    )

    private val _homeSection = MutableStateFlow(HomeSection.FINDINGS)
    val homeSection: StateFlow<HomeSection> = _homeSection.asStateFlow()

    private val _findingsFilter = MutableStateFlow(FindingsFilter.INBOX)
    val findingsFilter: StateFlow<FindingsFilter> = _findingsFilter.asStateFlow()

    private val _watchFilter = MutableStateFlow(WatchFilter.ALL)
    val watchFilter: StateFlow<WatchFilter> = _watchFilter.asStateFlow()

    private val _spotlight = MutableStateFlow(SpotlightSessionState())
    val spotlight: StateFlow<SpotlightSessionState> = _spotlight.asStateFlow()

    private val _checkingWatcherIds = MutableStateFlow<Set<Long>>(emptySet())
    val checkingWatcherIds: StateFlow<Set<Long>> = _checkingWatcherIds.asStateFlow()

    private val _refiningWatcherIds = MutableStateFlow<Set<Long>>(emptySet())
    val refiningWatcherIds: StateFlow<Set<Long>> = _refiningWatcherIds.asStateFlow()

    private val _apiKeyOnboarding = MutableStateFlow(
        ApiKeyOnboardingState(
            isDialogOpen = settingsStore.getApiKey().isBlank()
        )
    )
    val apiKeyOnboarding: StateFlow<ApiKeyOnboardingState> = _apiKeyOnboarding.asStateFlow()

    private val _modelManagement = MutableStateFlow(ModelManagementState())
    val modelManagement: StateFlow<ModelManagementState> = _modelManagement.asStateFlow()

    private val _appUpdate = MutableStateFlow(AppUpdateUiState())
    val appUpdate: StateFlow<AppUpdateUiState> = _appUpdate.asStateFlow()

    private val _rssSync = MutableStateFlow(RssSyncUiState())
    val rssSync: StateFlow<RssSyncUiState> = _rssSync.asStateFlow()

    private var lastAutoIgnoredOrImportedClipboardKey: String? = null

    private val _snackbarEvents = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val snackbarEvents: SharedFlow<String> = _snackbarEvents.asSharedFlow()

    init {
        if (settingsStore.getApiKey().isNotBlank()) {
            viewModelScope.launch {
                runCatching {
                    geminiClient.fetchAvailableModels(persistToSettings = true)
                }
            }
        }
        checkForAppUpdates(silent = true)
        ScoutWidgetUpdater.enqueueRefreshAll(appContext)
    }

    fun openSpotlightComposer() {
        _homeSection.value = HomeSection.FINDINGS
        _spotlight.update {
            it.copy(
                isExpanded = true,
                errorMessage = null
            )
        }
    }

    fun setHomeSection(section: HomeSection) {
        _homeSection.value = section
    }

    fun setFindingsFilter(filter: FindingsFilter) {
        _findingsFilter.value = filter
    }

    fun setWatchFilter(filter: WatchFilter) {
        _watchFilter.value = filter
    }

    // --- Spotlight Multi-Turn Creation & Instant Save ---

    fun updateSpotlightInput(text: String) {
        _spotlight.update { it.copy(draftInput = text, errorMessage = null) }
    }

    fun toggleSpotlightPresetDaily() {
        _spotlight.update { it.copy(presetDaily = !it.presetDaily) }
    }

    fun toggleSpotlightPresetConfirmedOnly() {
        _spotlight.update { it.copy(presetConfirmedOnly = !it.presetConfirmedOnly) }
    }

    fun applyPromptSuggestion(template: String) {
        _spotlight.update {
            it.copy(
                draftInput = template,
                isExpanded = true,
                errorMessage = null
            )
        }
    }

    fun dismissSpotlightSession() {
        _spotlight.update {
            if (it.isCompilingAndSaving) it
            else SpotlightSessionState(
                presetDaily = it.presetDaily,
                presetConfirmedOnly = it.presetConfirmedOnly
            )
        }
    }

    fun sendSpotlightMessage() {
        val current = _spotlight.value
        val trimmed = current.draftInput.trim()
        if (trimmed.isEmpty() || current.isSendingTurn || current.isCompilingAndSaving) return

        val decoratedFirstTurn = if (current.messages.isEmpty()) {
            buildFirstTurnText(trimmed, current.presetDaily, current.presetConfirmedOnly)
        } else {
            trimmed
        }

        val updatedMessages = current.messages + ChatMessage(
            role = ChatMessage.ROLE_USER,
            text = decoratedFirstTurn
        )

        _spotlight.update {
            it.copy(
                isExpanded = true,
                draftInput = "",
                messages = updatedMessages,
                isSendingTurn = true,
                errorMessage = null
            )
        }

        viewModelScope.launch {
            runCatching {
                geminiClient.chatTurn(updatedMessages)
            }.onSuccess { turn ->
                val withReply = updatedMessages + ChatMessage(
                    role = ChatMessage.ROLE_MODEL,
                    text = turn.reply
                )
                _spotlight.update {
                    it.copy(
                        messages = withReply,
                        isSendingTurn = false,
                        errorMessage = null
                    )
                }
            }.onFailure { err ->
                _spotlight.update {
                    it.copy(
                        isSendingTurn = false,
                        errorMessage = err.message ?: "Could not reach Gemini. You can still retry or check your API key."
                    )
                }
            }
        }
    }

    /**
     * Compiles and saves the watcher immediately from the active Spotlight conversation
     * (including any unsent text currently typed in the draft box).
     */
    fun compileAndSaveSpotlightWatcher(onWatcherCreated: ((Long) -> Unit)? = null) {
        val current = _spotlight.value
        if (current.isCompilingAndSaving) return

        val pendingDraft = current.draftInput.trim()
        val finalMessages = buildList {
            addAll(current.messages)
            if (pendingDraft.isNotEmpty()) {
                val text = if (isEmpty()) {
                    buildFirstTurnText(pendingDraft, current.presetDaily, current.presetConfirmedOnly)
                } else {
                    pendingDraft
                }
                add(ChatMessage(role = ChatMessage.ROLE_USER, text = text))
            }
        }

        if (finalMessages.isEmpty()) return

        _spotlight.update {
            it.copy(
                isExpanded = true,
                draftInput = "",
                messages = finalMessages,
                isCompilingAndSaving = true,
                errorMessage = null
            )
        }

        viewModelScope.launch {
            runCatching {
                val compiled = geminiClient.compileWatcherFromConversation(finalMessages)
                val adjustedSpec = compiled.spec.copy(
                    checkFrequencyHours = if (current.presetDaily && current.messages.size <= 1) {
                        24
                    } else {
                        compiled.spec.checkFrequencyHours
                    },
                    noiseThreshold = if (current.presetConfirmedOnly && current.messages.size <= 1) {
                        NoiseThreshold.CONFIRMED_ONLY
                    } else {
                        compiled.spec.noiseThreshold
                    }
                )
                val newId = repository.createWatcherFromCompiledSpec(
                    spec = adjustedSpec,
                    conversation = finalMessages
                )
                if (!settings.value.globalPause) {
                    WorkScheduler.schedulePeriodicWatcherSweep(appContext)
                    WorkScheduler.triggerImmediateCheck(appContext, newId, forceManual = false)
                }
                newId to adjustedSpec.title
            }.onSuccess { (newId, title) ->
                _spotlight.value = SpotlightSessionState()
                _homeSection.value = HomeSection.WATCHES
                ScoutWidgetUpdater.enqueueRefreshAll(appContext)
                viewModelScope.launch { rssManager.syncGistFeedsBestEffort() }
                _snackbarEvents.tryEmit("Now watching: $title")
                onWatcherCreated?.invoke(newId)
            }.onFailure { err ->
                _spotlight.update {
                    it.copy(
                        isCompilingAndSaving = false,
                        errorMessage = err.message ?: "Failed to compile watcher. Check your API key in Settings."
                    )
                }
            }
        }
    }

    private fun buildFirstTurnText(
        rawText: String,
        presetDaily: Boolean,
        presetConfirmedOnly: Boolean
    ): String {
        val hints = mutableListOf<String>()
        if (presetDaily) hints += "Check daily (every 24h)"
        if (presetConfirmedOnly) hints += "Confirmed updates only (no rumors)"
        return if (hints.isEmpty()) rawText else "$rawText\n[Preferences: ${hints.joinToString(", ")}]"
    }

    // --- Alerts & Findings Actions ---

    fun markAlertRead(alertId: Long) {
        viewModelScope.launch {
            repository.markAlertRead(alertId, isRead = true)
            ScoutWidgetUpdater.enqueueRefreshAll(appContext)
        }
    }

    fun markAllAlertsRead() {
        viewModelScope.launch {
            repository.markAllAlertsRead()
            ScoutWidgetUpdater.enqueueRefreshAll(appContext)
            _snackbarEvents.tryEmit("All updates marked as read")
        }
    }

    fun setAlertArchived(alertId: Long, archived: Boolean) {
        viewModelScope.launch {
            repository.markAlertRead(alertId, isRead = true)
            repository.archiveAlert(alertId, archived = archived)
            ScoutWidgetUpdater.enqueueRefreshAll(appContext)
            _snackbarEvents.tryEmit(if (archived) "Archived finding" else "Moved back to inbox")
        }
    }

    fun submitAlertFeedback(alertId: Long, feedbackTag: String) {
        viewModelScope.launch {
            repository.applyAlertFeedback(
                alertId = alertId,
                feedbackTag = feedbackTag,
                archiveAlert = true
            )
            ScoutWidgetUpdater.enqueueRefreshAll(appContext)
            rssManager.syncGistFeedsBestEffort()
            val label = if (feedbackTag == "too_early") "Too early" else "Not this"
            _snackbarEvents.tryEmit("Feedback saved ($label) — future checks will filter similar items")
        }
    }

    // --- Watcher Actions & Detail Observers ---

    fun observeWatcher(watcherId: Long): Flow<WatcherEntity?> =
        repository.observeWatcherById(watcherId)

    fun observeWatcherLogs(watcherId: Long): Flow<List<CheckLogEntity>> =
        repository.observeLogsForWatcher(watcherId, limit = 50)

    fun observeWatcherAlerts(watcherId: Long): Flow<List<AlertEntity>> =
        repository.observeAlertsForWatcher(watcherId)

    fun decodeConversation(jsonText: String): List<ChatMessage> =
        repository.decodeConversation(jsonText)

    fun setWatcherActive(watcherId: Long, active: Boolean) {
        viewModelScope.launch {
            repository.setWatcherActive(watcherId, active)
            if (active && !settings.value.globalPause) {
                WorkScheduler.schedulePeriodicWatcherSweep(appContext)
            }
            ScoutWidgetUpdater.enqueueRefreshAll(appContext)
            _snackbarEvents.tryEmit(if (active) "Watch resumed" else "Watch paused")
        }
    }

    fun deleteWatcher(watcherId: Long, onDeleted: (() -> Unit)? = null) {
        viewModelScope.launch {
            repository.deleteWatcher(watcherId)
            ScoutWidgetUpdater.enqueueRefreshAll(appContext)
            rssManager.syncGistFeedsBestEffort()
            _snackbarEvents.tryEmit("Watch deleted")
            onDeleted?.invoke()
        }
    }

    fun updateWatcherConfirmedOnly(watcher: WatcherEntity, confirmedOnly: Boolean) {
        val threshold = if (confirmedOnly) NoiseThreshold.CONFIRMED_ONLY else NoiseThreshold.ALL_RELEVANT
        viewModelScope.launch {
            repository.updateWatcher(watcher.copy(noiseThreshold = threshold))
        }
    }

    fun updateWatcherOneShot(watcher: WatcherEntity, oneShot: Boolean) {
        val nextMode = if (oneShot) WatcherMode.ONE_SHOT else WatcherMode.CONTINUOUS
        viewModelScope.launch {
            repository.updateWatcher(watcher.copy(mode = nextMode))
        }
    }

    fun updateWatcherFrequency(watcher: WatcherEntity, hours: Int) {
        viewModelScope.launch {
            repository.updateWatcher(watcher.copy(checkFrequencyHours = hours.coerceIn(1, 168)))
            ScoutWidgetUpdater.enqueueRefreshAll(appContext)
            _snackbarEvents.tryEmit("Check interval updated")
        }
    }

    fun updateWatcherCriteriaAndSource(
        watcher: WatcherEntity,
        title: String,
        criteria: String,
        targetUrl: String?,
        searchType: String
    ) {
        val cleanUrl = targetUrl?.trim()?.takeIf { it.isNotEmpty() }
        val normalizedType = SearchType.normalize(searchType)
        viewModelScope.launch {
            repository.updateWatcher(
                watcher.copy(
                    title = title.trim().ifEmpty { watcher.title },
                    criteria = criteria.trim().ifEmpty { watcher.criteria },
                    summary = criteria.trim().ifEmpty { watcher.summary },
                    targetUrl = cleanUrl,
                    searchType = normalizedType
                )
            )
            ScoutWidgetUpdater.enqueueRefreshAll(appContext)
            rssManager.syncGistFeedsBestEffort()
            _snackbarEvents.tryEmit("Watch criteria updated")
        }
    }

    fun checkWatcherNow(watcherId: Long) {
        if (watcherId in _checkingWatcherIds.value) return
        _checkingWatcherIds.update { it + watcherId }

        viewModelScope.launch {
            try {
                val summary = checkEngine.runSingleWatcherCheck(
                    watcherId = watcherId,
                    forceManual = true
                )
                val message = when {
                    summary == null -> "Watch not found"
                    summary.error != null -> "Check failed: ${summary.error}"
                    summary.hadUpdate -> "New update spotted!"
                    else -> "Checked — no new qualifying updates"
                }
                _snackbarEvents.tryEmit(message)
            } finally {
                _checkingWatcherIds.update { it - watcherId }
            }
        }
    }

    fun refineWatcherWithCommand(watcher: WatcherEntity, commandText: String) {
        val cleanCommand = commandText.trim()
        if (cleanCommand.isEmpty() || watcher.id in _refiningWatcherIds.value) return

        _refiningWatcherIds.update { it + watcher.id }
        viewModelScope.launch {
            try {
                val priorConversation = repository.decodeConversation(watcher.conversationJson)
                val seedContext = if (priorConversation.isEmpty()) {
                    listOf(
                        ChatMessage(
                            role = ChatMessage.ROLE_USER,
                            text = "Current watch: ${watcher.title}. Criteria: ${watcher.criteria}. " +
                                "Type: ${watcher.searchType}. URL: ${watcher.targetUrl ?: "none"}. " +
                                "Interval: ${watcher.checkFrequencyHours}h. " +
                                "Noise: ${watcher.noiseThreshold}. Mode: ${watcher.mode}."
                        )
                    )
                } else {
                    priorConversation
                }
                val updatedHistory = seedContext + ChatMessage(
                    role = ChatMessage.ROLE_USER,
                    text = "Update instruction: $cleanCommand"
                )
                val compiled = geminiClient.compileWatcherFromConversation(updatedHistory)
                val spec = compiled.spec
                val finalHistory = updatedHistory + ChatMessage(
                    role = ChatMessage.ROLE_MODEL,
                    text = "Updated watch: ${spec.summary} (every ${spec.checkFrequencyHours}h)."
                )
                repository.updateWatcher(
                    watcher.copy(
                        title = spec.title.ifBlank { watcher.title },
                        summary = spec.summary.ifBlank { watcher.summary },
                        searchType = SearchType.normalize(spec.searchType),
                        targetUrl = spec.targetUrl ?: watcher.targetUrl,
                        checkFrequencyHours = spec.checkFrequencyHours.coerceIn(1, 168),
                        criteria = spec.criteria.ifBlank { watcher.criteria },
                        noiseThreshold = NoiseThreshold.normalize(spec.noiseThreshold),
                        mode = WatcherMode.normalize(spec.mode),
                        conversationJson = repository.encodeConversation(finalHistory)
                    )
                )
                ScoutWidgetUpdater.enqueueRefreshAll(appContext)
                rssManager.syncGistFeedsBestEffort()
                _snackbarEvents.tryEmit("Watch updated via Gemini")
            } catch (e: Exception) {
                _snackbarEvents.tryEmit(e.message ?: "Could not apply command")
            } finally {
                _refiningWatcherIds.update { it - watcher.id }
            }
        }
    }

    // --- Global Settings & Automatic API Key Onboarding ---

    fun readCurrentApiKey(): String = settingsStore.getApiKey()

    fun openApiKeyOnboardingDialog() {
        _apiKeyOnboarding.update {
            it.copy(isDialogOpen = true, statusMessage = null, isStatusError = false)
        }
    }

    fun closeApiKeyOnboardingDialog() {
        _apiKeyOnboarding.update {
            if (it.isVerifying) it else it.copy(isDialogOpen = false, awaitingAiStudioReturn = false)
        }
    }

    /**
     * Launches Google AI Studio (where Chrome uses the user's existing Google/Gmail sign-in)
     * and arms automatic clipboard key capture when the user returns to Scout.
     */
    fun startGoogleAiStudioFlow(context: Context) {
        _apiKeyOnboarding.update {
            it.copy(
                awaitingAiStudioReturn = true,
                statusMessage = "Opened Google AI Studio. Tap 'Create API key' → 'Copy', then switch back to Scout for automatic import.",
                isStatusError = false
            )
        }
        UiFormatters.openExternalUrl(context, GOOGLE_AI_STUDIO_KEYS_URL)
    }

    /**
     * Triggered when MainActivity gains window focus (`onWindowFocusChanged(true)`).
     * Automatically detects and imports a copied `AIza...` key when returning from Google AI Studio
     * or during initial setup when no key is saved yet.
     */
    fun onAppWindowFocused() {
        val updateSnap = _appUpdate.value
        if (updateSnap.awaitingInstallPermission && !updateSnap.downloadedApkPath.isNullOrBlank()) {
            val apkFile = File(updateSnap.downloadedApkPath)
            if (apkFile.exists() && appUpdateManager.canInstallPackages()) {
                triggerApkInstall(apkFile)
            }
        }

        val onboarding = _apiKeyOnboarding.value
        val existingKey = settingsStore.getApiKey()
        if (!onboarding.awaitingAiStudioReturn && existingKey.isNotBlank()) {
            return
        }

        viewModelScope.launch {
            // Brief settle delay ensures Android 12-15 foreground window focus is fully registered for ClipboardManager
            delay(160)
            val detectedKey = ApiKeyExtractor.readKeyFromClipboard(appContext) ?: return@launch
            if (detectedKey == existingKey || detectedKey == lastAutoIgnoredOrImportedClipboardKey) {
                return@launch
            }
            lastAutoIgnoredOrImportedClipboardKey = detectedKey
            applyAndVerifyKey(
                rawCandidate = detectedKey,
                sourceLabel = "automatically from clipboard",
                autoCloseDialogOnSuccess = true
            )
        }
    }

    fun importApiKeyFromClipboardManual() {
        val detectedKey = ApiKeyExtractor.readKeyFromClipboard(
            context = appContext,
            allowGenericSingleToken = true
        )
        if (detectedKey == null) {
            val msg = "No valid Gemini API key (e.g. 'AQ....') found on clipboard."
            _apiKeyOnboarding.update { it.copy(statusMessage = msg, isStatusError = true) }
            _snackbarEvents.tryEmit(msg)
            return
        }
        lastAutoIgnoredOrImportedClipboardKey = detectedKey
        applyAndVerifyKey(
            rawCandidate = detectedKey,
            sourceLabel = "from clipboard",
            autoCloseDialogOnSuccess = true
        )
    }

    fun importApiKeyFromFileUri(uri: Uri?) {
        if (uri == null) return
        viewModelScope.launch {
            val detectedKey = ApiKeyExtractor.readKeyFromUri(appContext, uri)
            if (detectedKey == null) {
                val msg = "No valid Gemini API key (e.g. 'AQ....') found in selected file."
                _apiKeyOnboarding.update { it.copy(statusMessage = msg, isStatusError = true) }
                _snackbarEvents.tryEmit(msg)
                return@launch
            }
            lastAutoIgnoredOrImportedClipboardKey = detectedKey
            applyAndVerifyKey(
                rawCandidate = detectedKey,
                sourceLabel = "from file",
                autoCloseDialogOnSuccess = true
            )
        }
    }

    /**
     * Handles text or deep-link URIs shared into Scout via Android Share Sheet (e.g. from Gmail,
     * Google Keep, Notes, Chrome) or `scout://apikey?key=AQ....`.
     */
    fun handleIncomingSharedPayload(rawPayload: String) {
        val extractedKey = ApiKeyExtractor.extractGeminiKey(rawPayload)
            ?: ApiKeyExtractor.extractOrAcceptManualKey(rawPayload)
        if (extractedKey != null) {
            lastAutoIgnoredOrImportedClipboardKey = extractedKey
            applyAndVerifyKey(
                rawCandidate = extractedKey,
                sourceLabel = "from shared text",
                autoCloseDialogOnSuccess = true
            )
        } else if (rawPayload.isNotBlank()) {
            applyPromptSuggestion("Watch ${rawPayload.trim()}")
            _snackbarEvents.tryEmit("Loaded shared link/topic into Spotlight")
        }
    }

    fun saveApiKey(rawKey: String) {
        val trimmed = rawKey.trim()
        if (trimmed.isEmpty()) {
            settingsStore.setApiKey("")
            _apiKeyOnboarding.update {
                it.copy(
                    awaitingAiStudioReturn = false,
                    isVerifying = false,
                    statusMessage = "Gemini API key cleared.",
                    isStatusError = false,
                    keySyncVersion = it.keySyncVersion + 1
                )
            }
            _snackbarEvents.tryEmit("Gemini API key cleared")
            return
        }

        val normalizedKey = ApiKeyExtractor.extractOrAcceptManualKey(trimmed) ?: trimmed
        lastAutoIgnoredOrImportedClipboardKey = normalizedKey
        applyAndVerifyKey(
            rawCandidate = normalizedKey,
            sourceLabel = "and saved",
            autoCloseDialogOnSuccess = false
        )
    }

    private fun applyAndVerifyKey(
        rawCandidate: String,
        sourceLabel: String,
        autoCloseDialogOnSuccess: Boolean
    ) {
        val cleanKey = rawCandidate.trim()
        settingsStore.setApiKey(cleanKey)
        if (!settings.value.globalPause) {
            WorkScheduler.schedulePeriodicWatcherSweep(appContext)
        }

        _apiKeyOnboarding.update {
            it.copy(
                awaitingAiStudioReturn = false,
                isVerifying = true,
                statusMessage = "Key imported $sourceLabel — verifying with Google Gemini...",
                isStatusError = false,
                keySyncVersion = it.keySyncVersion + 1
            )
        }

        viewModelScope.launch {
            runCatching {
                geminiClient.verifyApiKey(cleanKey)
            }.onSuccess { summary ->
                val okMsg = "API key imported $sourceLabel — ${summary.statusMessage}"
                _apiKeyOnboarding.update { state ->
                    state.copy(
                        isVerifying = false,
                        statusMessage = okMsg,
                        isStatusError = false,
                        isDialogOpen = if (autoCloseDialogOnSuccess) false else state.isDialogOpen
                    )
                }
                _snackbarEvents.tryEmit("Connected! Active model: ${summary.activeModel}")
            }.onFailure { err ->
                val warnMsg = "Key saved, but verification failed: ${err.message ?: "Check key or internet connection"}"
                _apiKeyOnboarding.update { state ->
                    state.copy(
                        isVerifying = false,
                        statusMessage = warnMsg,
                        isStatusError = true
                    )
                }
                _snackbarEvents.tryEmit(warnMsg)
            }
        }
    }

    fun setGlobalPause(paused: Boolean) {
        viewModelScope.launch {
            settingsStore.setGlobalPause(paused)
            if (paused) {
                WorkScheduler.cancelPeriodicWatcherSweep(appContext)
                _snackbarEvents.tryEmit("Background checks paused")
            } else {
                WorkScheduler.schedulePeriodicWatcherSweep(appContext, replaceExisting = true)
                _snackbarEvents.tryEmit("Background checks active")
            }
            ScoutWidgetUpdater.enqueueRefreshAll(appContext)
        }
    }

    fun updateQuietHours(
        enabled: Boolean,
        startHour: Int,
        startMinute: Int,
        endHour: Int,
        endMinute: Int
    ) {
        viewModelScope.launch {
            settingsStore.setQuietHours(enabled, startHour, startMinute, endHour, endMinute)
        }
    }

    fun updateDigestSettings(enabled: Boolean, hour: Int, minute: Int) {
        viewModelScope.launch {
            settingsStore.setDigestSettings(enabled, hour, minute)
            if (enabled) {
                WorkScheduler.scheduleNextDailyDigest(appContext, hour, minute)
            } else {
                WorkScheduler.cancelDigestSchedule(appContext)
            }
        }
    }

    fun setAutoSelectModel(enabled: Boolean) {
        viewModelScope.launch {
            settingsStore.setAutoSelectModel(enabled)
            if (enabled) {
                val key = settingsStore.getApiKey()
                if (key.isNotBlank()) {
                    _modelManagement.update {
                        it.copy(
                            isRefreshingList = true,
                            statusMessage = "Auto-selecting best working Gemini model...",
                            isStatusError = false
                        )
                    }
                    runCatching { geminiClient.verifyApiKey(key) }
                        .onSuccess { summary ->
                            _modelManagement.update {
                                it.copy(
                                    isRefreshingList = false,
                                    statusMessage = "Auto-selected & verified: ${summary.activeModel}",
                                    isStatusError = false
                                )
                            }
                            _snackbarEvents.tryEmit("Auto-selected ${summary.activeModel}")
                        }
                        .onFailure { err ->
                            _modelManagement.update {
                                it.copy(
                                    isRefreshingList = false,
                                    statusMessage = err.message ?: "Auto-select enabled (will resolve on next check)",
                                    isStatusError = true
                                )
                            }
                        }
                } else {
                    _snackbarEvents.tryEmit("Automatic model selection enabled")
                }
            } else {
                _modelManagement.update {
                    it.copy(
                        statusMessage = "Manual model mode active — tap any model below to select & test.",
                        isStatusError = false
                    )
                }
            }
        }
    }

    fun refreshAvailableModels() {
        if (_modelManagement.value.isRefreshingList) return
        val key = settingsStore.getApiKey()
        if (key.isBlank()) {
            val msg = "Connect your Gemini API key first to load your account's live model list."
            _modelManagement.update { it.copy(statusMessage = msg, isStatusError = true) }
            _snackbarEvents.tryEmit(msg)
            return
        }

        _modelManagement.update {
            it.copy(
                isRefreshingList = true,
                statusMessage = "Fetching live models from Google Gemini...",
                isStatusError = false
            )
        }

        viewModelScope.launch {
            runCatching {
                geminiClient.fetchAvailableModels(persistToSettings = true)
            }.onSuccess { list ->
                val msg = "Loaded ${list.size} live models available on your API key."
                _modelManagement.update {
                    it.copy(
                        isRefreshingList = false,
                        statusMessage = msg,
                        isStatusError = false
                    )
                }
                _snackbarEvents.tryEmit(msg)
            }.onFailure { err ->
                val msg = "Could not refresh model list: ${err.message ?: "Network error"}"
                _modelManagement.update {
                    it.copy(
                        isRefreshingList = false,
                        statusMessage = msg,
                        isStatusError = true
                    )
                }
                _snackbarEvents.tryEmit(msg)
            }
        }
    }

    fun selectAndTestModel(modelId: String) {
        val clean = modelId.trim().removePrefix("models/")
        if (clean.isEmpty()) return

        _modelManagement.update {
            it.copy(
                testingModelId = clean,
                statusMessage = "Testing '$clean' with your API key...",
                isStatusError = false
            )
        }

        viewModelScope.launch {
            settingsStore.setModels(
                preferredModel = clean,
                liteModel = clean,
                autoSelect = false
            )
            if (settingsStore.getApiKey().isBlank()) {
                _modelManagement.update {
                    it.copy(
                        testingModelId = null,
                        statusMessage = "Selected '$clean' (add API key above to test quota).",
                        isStatusError = false
                    )
                }
                return@launch
            }

            runCatching {
                geminiClient.testModelAvailability(clean)
            }.onSuccess {
                val msg = "Active & verified: '$clean' has working quota on your key!"
                _modelManagement.update {
                    it.copy(
                        testingModelId = null,
                        statusMessage = msg,
                        isStatusError = false
                    )
                }
                _snackbarEvents.tryEmit("Switched to $clean (verified)")
            }.onFailure { err ->
                val msg = "'$clean' returned an error: ${err.message ?: "Unavailable"}. Try another model from the list or enable Auto-select."
                _modelManagement.update {
                    it.copy(
                        testingModelId = null,
                        statusMessage = msg,
                        isStatusError = true
                    )
                }
                _snackbarEvents.tryEmit("Test failed for $clean")
            }
        }
    }

    fun updateModels(preferredModel: String, liteModel: String) {
        val cleanPref = preferredModel.trim().removePrefix("models/")
        val cleanLite = liteModel.trim().removePrefix("models/").ifEmpty { cleanPref }
        if (cleanPref.isEmpty()) return
        viewModelScope.launch {
            settingsStore.setModels(cleanPref, cleanLite, autoSelect = false)
            selectAndTestModel(cleanPref)
        }
    }

    fun resetTokenCounters() {
        viewModelScope.launch {
            settingsStore.resetTokenCounters()
            _snackbarEvents.tryEmit("Token & check counters reset")
        }
    }

    // --- In-App GitHub Release Updater ---

    fun checkForAppUpdates(silent: Boolean = false) {
        val current = _appUpdate.value
        if (current.isChecking || current.isDownloading) return

        _appUpdate.update {
            it.copy(
                isChecking = true,
                statusMessage = if (silent) it.statusMessage else "Checking GitHub for updates...",
                isStatusError = false
            )
        }

        viewModelScope.launch {
            runCatching {
                appUpdateManager.checkForUpdates()
            }.onSuccess { result ->
                val now = System.currentTimeMillis()
                if (result.isUpdateAvailable) {
                    val rel = result.latestRelease
                    val msg = "Update available: Scout v${rel.versionName}"
                    _appUpdate.update { state ->
                        val keepDownloaded = state.downloadedApkPath?.takeIf { path ->
                            path.contains(rel.versionName) && File(path).exists()
                        }
                        state.copy(
                            isChecking = false,
                            availableUpdate = rel,
                            latestCheckedVersion = rel.versionName,
                            downloadedApkPath = keepDownloaded,
                            statusMessage = msg,
                            isStatusError = false,
                            lastCheckedAt = now
                        )
                    }
                    if (!silent) {
                        _snackbarEvents.tryEmit(msg)
                    }
                } else {
                    val msg = "You're up to date — Scout v${result.currentVersionName} (Build ${result.currentVersionCode})"
                    _appUpdate.update {
                        it.copy(
                            isChecking = false,
                            availableUpdate = null,
                            latestCheckedVersion = result.latestRelease.versionName,
                            downloadedApkPath = null,
                            awaitingInstallPermission = false,
                            statusMessage = msg,
                            isStatusError = false,
                            lastCheckedAt = now
                        )
                    }
                    if (!silent) {
                        _snackbarEvents.tryEmit("Scout is up to date (v${result.currentVersionName})")
                    }
                }
            }.onFailure { err ->
                if (silent) {
                    _appUpdate.update { it.copy(isChecking = false) }
                } else {
                    val msg = err.message ?: "Could not check GitHub Releases."
                    _appUpdate.update {
                        it.copy(
                            isChecking = false,
                            statusMessage = msg,
                            isStatusError = true
                        )
                    }
                    _snackbarEvents.tryEmit(msg)
                }
            }
        }
    }

    fun downloadAndInstallAppUpdate() {
        val snapshot = _appUpdate.value
        val release = snapshot.availableUpdate ?: return
        if (snapshot.isDownloading) return

        val readyFile = snapshot.downloadedApkPath?.let(::File)?.takeIf { it.exists() && it.length() > 0L }
        if (readyFile != null) {
            triggerApkInstall(readyFile)
            return
        }

        _appUpdate.update {
            it.copy(
                isDownloading = true,
                downloadProgress = 0,
                awaitingInstallPermission = false,
                statusMessage = "Downloading Scout v${release.versionName}...",
                isStatusError = false
            )
        }

        viewModelScope.launch {
            runCatching {
                appUpdateManager.downloadUpdateApk(release) { progress ->
                    _appUpdate.update { state ->
                        if (state.downloadProgress == progress) state
                        else state.copy(
                            downloadProgress = progress,
                            statusMessage = "Downloading Scout v${release.versionName}... $progress%"
                        )
                    }
                }
            }.onSuccess { apkFile ->
                _appUpdate.update {
                    it.copy(
                        isDownloading = false,
                        downloadProgress = 100,
                        downloadedApkPath = apkFile.absolutePath,
                        statusMessage = "Downloaded Scout v${release.versionName}. Launching installer...",
                        isStatusError = false
                    )
                }
                triggerApkInstall(apkFile)
            }.onFailure { err ->
                val msg = "Update download failed: ${err.message ?: "Network error"}"
                _appUpdate.update {
                    it.copy(
                        isDownloading = false,
                        statusMessage = msg,
                        isStatusError = true
                    )
                }
                _snackbarEvents.tryEmit(msg)
            }
        }
    }

    private fun triggerApkInstall(apkFile: File) {
        runCatching {
            if (!appUpdateManager.canInstallPackages()) {
                _appUpdate.update {
                    it.copy(
                        awaitingInstallPermission = true,
                        statusMessage = "Enable 'Allow from this source' for Scout, then tap Back — installer opens automatically.",
                        isStatusError = false
                    )
                }
                _snackbarEvents.tryEmit("Allow 'Install unknown apps' for Scout to finish update")
                appUpdateManager.openUnknownSourcesSettings()
                return
            }

            _appUpdate.update {
                it.copy(
                    awaitingInstallPermission = false,
                    statusMessage = "Installer ready — tap Update in the Android dialog.",
                    isStatusError = false
                )
            }
            appUpdateManager.launchApkInstaller(apkFile)
        }.onFailure { err ->
            val msg = err.message ?: "Could not launch Android package installer."
            _appUpdate.update {
                it.copy(
                    statusMessage = msg,
                    isStatusError = true
                )
            }
            _snackbarEvents.tryEmit(msg)
        }
    }

    // --- Live Voice Conversation (Gemini Live WebSocket + Native Voice Fallback) ---

    fun startVoiceConversation() {
        voiceSessionManager.startSession(
            onMissingApiKey = {
                openApiKeyOnboardingDialog()
                _snackbarEvents.tryEmit("Connect your Gemini API key first to start Live Voice")
            },
            onWatchCreatedAutoClose = { summaryChip ->
                _homeSection.value = HomeSection.WATCHES
                ScoutWidgetUpdater.enqueueRefreshAll(appContext)
                viewModelScope.launch { rssManager.syncGistFeedsBestEffort() }
                _snackbarEvents.tryEmit(summaryChip)
            }
        )
    }

    fun setVoiceLanguage(languageCode: String) {
        val opt = VoiceLanguageOption.fromCode(languageCode)
        voiceSessionManager.selectVoiceLanguage(opt.code)
        _snackbarEvents.tryEmit("Voice language: ${opt.label}")
    }

    fun stopVoiceConversation() {
        val pending = voiceSessionManager.stopSessionAndExtractPendingCapture()
        val hasUnansweredSpeech = !pending.unansweredText.isNullOrBlank() || pending.unansweredWavBytes != null
        val hasUnhandledTranscript = !pending.hadToolActionInSession &&
            !pending.hasCreatedWatchInSession &&
            pending.transcript.any { it.role == ChatMessage.ROLE_USER } &&
            pending.transcript.lastOrNull()?.role == ChatMessage.ROLE_USER

        if (!hasUnansweredSpeech && !hasUnhandledTranscript) {
            return
        }

        _snackbarEvents.tryEmit("Processing your voice command...")

        viewModelScope.launch {
            var createdWatch = false
            runCatching {
                when {
                    !pending.unansweredText.isNullOrBlank() -> {
                        val combined = pending.transcript + ChatMessage(
                            role = ChatMessage.ROLE_USER,
                            text = pending.unansweredText
                        )
                        geminiClient.runVoiceAssistantTurn(
                            conversation = combined,
                            toolExecutor = voiceSessionManager.toolExecutor,
                            onToolAction = { chip ->
                                if (chip.startsWith("Watch created:", ignoreCase = true)) {
                                    createdWatch = true
                                }
                            }
                        )
                    }
                    pending.unansweredWavBytes != null -> {
                        geminiClient.runVoiceAssistantAudioTurn(
                            wavBytes = pending.unansweredWavBytes,
                            priorConversation = pending.transcript,
                            toolExecutor = voiceSessionManager.toolExecutor,
                            onToolAction = { chip ->
                                if (chip.startsWith("Watch created:", ignoreCase = true)) {
                                    createdWatch = true
                                }
                            }
                        )
                    }
                    else -> {
                        geminiClient.runVoiceAssistantTurn(
                            conversation = pending.transcript,
                            toolExecutor = voiceSessionManager.toolExecutor,
                            onToolAction = { chip ->
                                if (chip.startsWith("Watch created:", ignoreCase = true)) {
                                    createdWatch = true
                                }
                            }
                        )
                    }
                }
            }.onSuccess { turnResult ->
                if (createdWatch) {
                    _homeSection.value = HomeSection.WATCHES
                    viewModelScope.launch { rssManager.syncGistFeedsBestEffort() }
                }
                ScoutWidgetUpdater.enqueueRefreshAll(appContext)

                val summaryMessage = turnResult.executedActions.lastOrNull()
                    ?: turnResult.spokenReply.take(140)
                if (summaryMessage.isNotBlank()) {
                    _snackbarEvents.tryEmit(summaryMessage)
                }
            }.onFailure { err ->
                _snackbarEvents.tryEmit(
                    err.message ?: "Could not finish voice command. Check your API key or network."
                )
            }
        }
    }

    fun toggleVoiceMute() {
        voiceSessionManager.toggleMute()
    }

    fun onVoiceOrbTapped() {
        voiceSessionManager.onOrbTapped()
    }

    fun saveWatchFromVoiceTranscript() {
        val snapshot = voiceState.value
        val fullTranscript = buildList<ChatMessage> {
            addAll(snapshot.transcript)
            val liveCaption = snapshot.liveUserCaption.trim()
            if (liveCaption.isNotEmpty() && lastOrNull()?.text != liveCaption) {
                add(ChatMessage(role = ChatMessage.ROLE_USER, text = liveCaption))
            }
        }
        if (fullTranscript.isEmpty() || snapshot.isSavingManualWatch) return

        voiceSessionManager.markSavingManualWatch(true)
        viewModelScope.launch {
            runCatching {
                val compiled = geminiClient.compileWatcherFromConversation(fullTranscript)
                val newId = repository.createWatcherFromCompiledSpec(
                    spec = compiled.spec,
                    conversation = fullTranscript
                )
                if (!settings.value.globalPause) {
                    WorkScheduler.schedulePeriodicWatcherSweep(appContext)
                    WorkScheduler.triggerImmediateCheck(appContext, newId, forceManual = false)
                }
                compiled.spec.title
            }.onSuccess { title ->
                voiceSessionManager.markSavingManualWatch(false)
                voiceSessionManager.stopSession()
                _homeSection.value = HomeSection.WATCHES
                ScoutWidgetUpdater.enqueueRefreshAll(appContext)
                viewModelScope.launch { rssManager.syncGistFeedsBestEffort() }
                _snackbarEvents.tryEmit("Now watching: $title")
            }.onFailure { err ->
                voiceSessionManager.markSavingManualWatch(false)
                _snackbarEvents.tryEmit(err.message ?: "Could not compile watch from voice session")
            }
        }
    }

    // --- RSS Feed Sync (Secret GitHub Gist), OPML Export & Home Widgets ---

    fun readCurrentGithubGistToken(): String = settingsStore.getGithubGistToken()

    fun saveAndSyncGithubGistToken(rawToken: String) {
        val cleaned = rawToken.trim()
        if (cleaned.isBlank()) {
            val msg = "Paste a GitHub Personal Access Token (with 'gist' permission) first."
            _rssSync.update { it.copy(statusMessage = msg, isStatusError = true) }
            _snackbarEvents.tryEmit(msg)
            return
        }
        settingsStore.setGithubGistToken(cleaned)
        syncRssGistNow(autoCopyUrl = true)
    }

    fun syncRssGistNow(autoCopyUrl: Boolean = false) {
        if (_rssSync.value.isSyncing) return
        if (settingsStore.getGithubGistToken().isBlank()) {
            val msg = "Connect a GitHub token (with 'gist' permission) first."
            _rssSync.update { it.copy(statusMessage = msg, isStatusError = true) }
            _snackbarEvents.tryEmit(msg)
            return
        }

        _rssSync.update {
            it.copy(
                isSyncing = true,
                statusMessage = "Syncing private RSS XML feed to GitHub Gist...",
                isStatusError = false
            )
        }

        viewModelScope.launch {
            runCatching {
                rssManager.syncGistFeeds()
            }.onSuccess { summary ->
                if (autoCopyUrl) {
                    UiFormatters.copyToClipboard(
                        appContext,
                        "Scout AI RSS Feed URL",
                        summary.masterRawUrl
                    )
                }
                val msg = if (autoCopyUrl) {
                    "AI RSS feed ready & copied to clipboard (${summary.itemCount} findings)"
                } else {
                    "Synced ${summary.itemCount} AI findings across ${summary.watcherCount} watches"
                }
                _rssSync.update {
                    it.copy(
                        isSyncing = false,
                        statusMessage = msg,
                        isStatusError = false
                    )
                }
                _snackbarEvents.tryEmit(msg)
            }.onFailure { err ->
                val msg = err.message ?: "Failed to sync GitHub Gist RSS feed."
                _rssSync.update {
                    it.copy(
                        isSyncing = false,
                        statusMessage = msg,
                        isStatusError = true
                    )
                }
                _snackbarEvents.tryEmit(msg)
            }
        }
    }

    fun disconnectRssGist() {
        settingsStore.setGithubGistToken("")
        viewModelScope.launch {
            settingsStore.clearRssGistMetadata()
            _rssSync.value = RssSyncUiState(
                statusMessage = "Disconnected GitHub Gist RSS sync.",
                isStatusError = false
            )
            _snackbarEvents.tryEmit("GitHub Gist RSS token cleared")
        }
    }

    fun saveOpmlToDocumentUri(targetUri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val opmlXml = rssManager.buildOpmlForCurrentWatchers()
                appContext.contentResolver.openOutputStream(targetUri)?.use { out ->
                    out.write(opmlXml.toByteArray(Charsets.UTF_8))
                    out.flush()
                } ?: error("Could not write OPML file.")
            }.onSuccess {
                _snackbarEvents.tryEmit("Saved scout-feeds.opml — ready to import in Beaky News")
            }.onFailure { err ->
                _snackbarEvents.tryEmit("OPML save failed: ${err.message ?: "File error"}")
            }
        }
    }

    fun shareOpmlExportFile(activityContext: Context) {
        viewModelScope.launch {
            runCatching {
                val opmlFile = rssManager.writeOpmlExportFile()
                val uri = FileProvider.getUriForFile(
                    appContext,
                    "${appContext.packageName}.fileprovider",
                    opmlFile
                )
                val shareIntent = Intent(Intent.ACTION_SEND).apply {
                    type = "text/xml"
                    putExtra(Intent.EXTRA_STREAM, uri)
                    putExtra(Intent.EXTRA_SUBJECT, "Scout RSS Feeds (OPML)")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                activityContext.startActivity(
                    Intent.createChooser(shareIntent, "Export Scout OPML Feeds")
                )
            }.onFailure { err ->
                _snackbarEvents.tryEmit("Could not share OPML file: ${err.message ?: "Error"}")
            }
        }
    }

    fun refreshHomeWidgetsNow() {
        ScoutWidgetUpdater.enqueueRefreshAll(appContext)
        _snackbarEvents.tryEmit("Refreshed Scout home screen widgets")
    }

    fun emitSnackbar(message: String) {
        _snackbarEvents.tryEmit(message)
    }

    override fun onCleared() {
        voiceSessionManager.stopSession()
        super.onCleared()
    }

    class Factory(
        private val appContext: Context,
        private val container: AppContainer
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return ScoutViewModel(appContext.applicationContext, container) as T
        }
    }

    companion object {
        const val GOOGLE_AI_STUDIO_KEYS_URL = "https://aistudio.google.com/app/apikey"
        const val GITHUB_NEW_GIST_TOKEN_URL =
            "https://github.com/settings/tokens/new?scopes=gist&description=Scout+AI+RSS"
    }
}
