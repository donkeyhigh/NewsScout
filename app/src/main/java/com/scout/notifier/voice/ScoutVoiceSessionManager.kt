package com.scout.notifier.voice

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.os.Build
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Base64
import androidx.core.content.ContextCompat
import com.scout.notifier.data.gemini.GeminiClient
import com.scout.notifier.data.model.ChatMessage
import com.scout.notifier.data.prefs.AppSettings
import com.scout.notifier.data.prefs.SettingsStore
import com.scout.notifier.data.repository.ScoutRepository
import java.io.ByteArrayOutputStream
import java.net.URLEncoder
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.sqrt
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString

enum class VoiceEngineMode {
    GEMINI_LIVE_WS,
    NATIVE_SPEECH_FALLBACK
}

enum class VoicePhase {
    IDLE,
    CONNECTING,
    LISTENING,
    THINKING,
    SPEAKING,
    MUTED,
    ERROR
}

data class VoiceSessionUiState(
    val isOverlayVisible: Boolean = false,
    val engineMode: VoiceEngineMode = VoiceEngineMode.GEMINI_LIVE_WS,
    val activeModelLabel: String = "",
    val selectedLanguageCode: String = AppSettings.DEFAULT_VOICE_LANGUAGE,
    val phase: VoicePhase = VoicePhase.IDLE,
    val statusText: String = "",
    val audioLevel: Float = 0f,
    val isMuted: Boolean = false,
    val liveUserCaption: String = "",
    val liveModelCaption: String = "",
    val transcript: List<ChatMessage> = emptyList(),
    val actionChips: List<String> = emptyList(),
    val hasCreatedWatchInSession: Boolean = false,
    val isSavingManualWatch: Boolean = false
)

data class PendingVoiceCapture(
    val unansweredText: String?,
    val unansweredWavBytes: ByteArray?,
    val transcript: List<ChatMessage>,
    val hadToolActionInSession: Boolean,
    val hasCreatedWatchInSession: Boolean
)

private sealed interface PlaybackEvent {
    val generation: Int

    data class Audio(
        override val generation: Int,
        val bytes: ByteArray
    ) : PlaybackEvent

    data class TurnFinished(
        override val generation: Int
    ) : PlaybackEvent
}

class ScoutVoiceSessionManager(
    private val appContext: Context,
    private val geminiClient: GeminiClient,
    private val repository: ScoutRepository,
    private val settingsStore: SettingsStore
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    val toolExecutor = ScoutVoiceToolExecutor(
        appContext = appContext,
        repository = repository,
        settingsStore = settingsStore
    )

    private val liveWsHttpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .pingInterval(20, TimeUnit.SECONDS)
            .build()
    }

    private val _state = MutableStateFlow(VoiceSessionUiState())
    val state: StateFlow<VoiceSessionUiState> = _state.asStateFlow()

    private val sessionActive = AtomicBoolean(false)
    private val playbackGeneration = AtomicInteger(0)

    private var connectJob: Job? = null
    private var micStreamJob: Job? = null
    private var playbackJob: Job? = null
    private var liveTurnWatchdogJob: Job? = null
    private var ttsPulseJob: Job? = null
    private var ttsSafetyAutoCloseJob: Job? = null
    private var nativeTurnJob: Job? = null

    private var activeWebSocket: WebSocket? = null
    private var pcmPlaybackChannel: Channel<PlaybackEvent>? = null
    private var activeAudioTrack: AudioTrack? = null

    private var speechRecognizer: SpeechRecognizer? = null
    private var textToSpeech: TextToSpeech? = null
    private var isTtsReady = false
    private var pendingTtsUtterance: String? = null
    private var lastNativePartialSpeech: String = ""

    private var previousAudioMode: Int? = null
    private var previousSpeakerphoneOn: Boolean? = null
    private var activeAudioFocusRequest: AudioFocusRequest? = null

    private val userCaptionAccumulator = StringBuilder()
    private val modelCaptionAccumulator = StringBuilder()

    private val turnAudioLock = Any()
    private val turnPcmBuffer = ByteArrayOutputStream(64_000)
    private val vadTracker = VoiceTurnVadTracker(
        silenceCommitThresholdMs = 1_050L,
        minSpeechFramesToArm = 3
    )

    @Volatile
    private var hadToolActionInSession: Boolean = false

    @Volatile
    private var sawAudioInCurrentLiveServerTurn: Boolean = false

    @Volatile
    private var pendingAutoCloseAfterWatchCreated: Boolean = false

    @Volatile
    private var latestCreatedWatchChip: String? = null

    private var onWatchCreatedAutoCloseCallback: ((String) -> Unit)? = null

    fun hasMicPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
    }

    fun startSession(
        onMissingApiKey: () -> Unit,
        onWatchCreatedAutoClose: ((String) -> Unit)? = null
    ) {
        val apiKey = settingsStore.getApiKey().trim()
        if (apiKey.isBlank()) {
            onMissingApiKey()
            return
        }
        if (!hasMicPermission()) {
            _state.update {
                it.copy(
                    isOverlayVisible = true,
                    phase = VoicePhase.ERROR,
                    statusText = "Microphone permission is required for voice conversation."
                )
            }
            return
        }

        if (sessionActive.get()) return
        onWatchCreatedAutoCloseCallback = onWatchCreatedAutoClose
        sessionActive.set(true)
        hadToolActionInSession = false
        sawAudioInCurrentLiveServerTurn = false
        pendingAutoCloseAfterWatchCreated = false
        latestCreatedWatchChip = null
        pendingTtsUtterance = null
        lastNativePartialSpeech = ""
        synchronized(userCaptionAccumulator) { userCaptionAccumulator.clear() }
        synchronized(modelCaptionAccumulator) { modelCaptionAccumulator.clear() }
        clearCapturedTurnBuffer()

        connectJob = scope.launch {
            val langCode = settingsStore.getSnapshot().voiceLanguageCode
            val langOpt = VoiceLanguageOption.fromCode(langCode)
            val preferStrictNativeLock = shouldUseStrictLockedSpeechEngine(langOpt) &&
                SpeechRecognizer.isRecognitionAvailable(appContext)

            _state.value = VoiceSessionUiState(
                isOverlayVisible = true,
                engineMode = if (preferStrictNativeLock) {
                    VoiceEngineMode.NATIVE_SPEECH_FALLBACK
                } else {
                    VoiceEngineMode.GEMINI_LIVE_WS
                },
                selectedLanguageCode = langOpt.code,
                phase = VoicePhase.CONNECTING,
                statusText = if (preferStrictNativeLock) {
                    "Locking voice language to ${langOpt.label}..."
                } else {
                    "Connecting to Scout Live..."
                }
            )

            if (preferStrictNativeLock) {
                startNativeSpeechFallbackSession()
            } else {
                val connectedLive = tryStartGeminiLiveWebSocket(apiKey, langOpt.code)
                if (!connectedLive && sessionActive.get()) {
                    startNativeSpeechFallbackSession()
                }
            }
        }
    }

    /**
     * Persists a new voice language choice and hot-reloads the active voice session if open.
     */
    fun selectVoiceLanguage(languageCode: String) {
        val option = VoiceLanguageOption.fromCode(languageCode)
        scope.launch {
            settingsStore.setVoiceLanguage(option.code)
            _state.update { it.copy(selectedLanguageCode = option.code) }

            if (!sessionActive.get()) return@launch
            val apiKey = settingsStore.getApiKey().trim()
            if (apiKey.isBlank()) return@launch

            val preservedTranscript = _state.value.transcript
            val preservedChips = _state.value.actionChips
            val preservedCreated = _state.value.hasCreatedWatchInSession
            val wasMuted = _state.value.isMuted

            // Tear down current live/native transport while keeping overlay & history intact
            connectJob?.cancelAndJoin()
            liveTurnWatchdogJob?.cancel()
            ttsPulseJob?.cancel()
            ttsSafetyAutoCloseJob?.cancel()
            nativeTurnJob?.cancel()
            val oldWs = activeWebSocket
            activeWebSocket = null
            runCatching { oldWs?.close(1000, "Switching language") }
            micStreamJob?.cancelAndJoin()
            playbackJob?.cancelAndJoin()
            pcmPlaybackChannel?.close()
            pcmPlaybackChannel = null
            restoreAudioMode()
            tearDownNativeSpeechAndTts()
            clearCapturedTurnBuffer()
            synchronized(userCaptionAccumulator) { userCaptionAccumulator.clear() }
            synchronized(modelCaptionAccumulator) { modelCaptionAccumulator.clear() }

            val preferStrictNativeLock = shouldUseStrictLockedSpeechEngine(option) &&
                SpeechRecognizer.isRecognitionAvailable(appContext)

            _state.update {
                it.copy(
                    engineMode = if (preferStrictNativeLock) {
                        VoiceEngineMode.NATIVE_SPEECH_FALLBACK
                    } else {
                        VoiceEngineMode.GEMINI_LIVE_WS
                    },
                    selectedLanguageCode = option.code,
                    phase = VoicePhase.CONNECTING,
                    liveUserCaption = "",
                    liveModelCaption = "",
                    audioLevel = 0f,
                    statusText = "Switching voice language to ${option.label}...",
                    transcript = preservedTranscript,
                    actionChips = preservedChips,
                    hasCreatedWatchInSession = preservedCreated,
                    isMuted = wasMuted
                )
            }

            connectJob = scope.launch {
                if (preferStrictNativeLock) {
                    startNativeSpeechFallbackSession()
                } else {
                    val connectedLive = tryStartGeminiLiveWebSocket(apiKey, option.code)
                    if (!connectedLive && sessionActive.get()) {
                        startNativeSpeechFallbackSession()
                    }
                }
            }
        }
    }

    private fun triggerAutoCloseAfterWatchCreated() {
        if (!sessionActive.get()) return
        val summary = latestCreatedWatchChip ?: "Watch created"
        val callback = onWatchCreatedAutoCloseCallback
        pendingAutoCloseAfterWatchCreated = false
        latestCreatedWatchChip = null
        onWatchCreatedAutoCloseCallback = null
        stopSession()
        callback?.invoke(summary)
    }

    fun stopSession() {
        stopSessionAndExtractPendingCapture()
    }

    /**
     * Ends the live audio session immediately while preserving any unanswered spoken utterance
     * (caption text or 16 kHz PCM audio) so Scout can still execute the user's request on exit.
     */
    fun stopSessionAndExtractPendingCapture(): PendingVoiceCapture {
        val snapshot = _state.value
        val bufferedCaption = synchronized(userCaptionAccumulator) {
            userCaptionAccumulator.toString().trim()
        }
        val effectiveUnansweredText = listOf(
            bufferedCaption,
            snapshot.liveUserCaption.trim(),
            lastNativePartialSpeech.trim()
        ).firstOrNull { it.isNotEmpty() }

        val rawUnansweredPcm = extractCapturedSpeechPcmIfValid()
        val unansweredWav = if (effectiveUnansweredText.isNullOrBlank() && rawUnansweredPcm != null) {
            PcmWavEncoder.encodePcm16MonoToWav(rawUnansweredPcm)
        } else {
            null
        }

        val capture = PendingVoiceCapture(
            unansweredText = effectiveUnansweredText,
            unansweredWavBytes = unansweredWav,
            transcript = snapshot.transcript,
            hadToolActionInSession = hadToolActionInSession,
            hasCreatedWatchInSession = snapshot.hasCreatedWatchInSession
        )

        sessionActive.set(false)
        playbackGeneration.incrementAndGet()

        connectJob?.cancel()
        connectJob = null
        liveTurnWatchdogJob?.cancel()
        liveTurnWatchdogJob = null
        micStreamJob?.cancel()
        micStreamJob = null
        playbackJob?.cancel()
        playbackJob = null
        ttsPulseJob?.cancel()
        ttsPulseJob = null
        ttsSafetyAutoCloseJob?.cancel()
        ttsSafetyAutoCloseJob = null
        nativeTurnJob?.cancel()
        nativeTurnJob = null
        pendingAutoCloseAfterWatchCreated = false
        latestCreatedWatchChip = null
        onWatchCreatedAutoCloseCallback = null

        runCatching { activeWebSocket?.close(1000, "User ended session") }
        activeWebSocket = null

        pcmPlaybackChannel?.close()
        pcmPlaybackChannel = null

        runCatching {
            activeAudioTrack?.pause()
            activeAudioTrack?.flush()
            activeAudioTrack?.release()
        }
        activeAudioTrack = null

        pendingTtsUtterance = null
        lastNativePartialSpeech = ""
        scope.launch(Dispatchers.Main.immediate) {
            tearDownNativeSpeechAndTts()
        }

        restoreAudioMode()
        synchronized(userCaptionAccumulator) { userCaptionAccumulator.clear() }
        synchronized(modelCaptionAccumulator) { modelCaptionAccumulator.clear() }
        clearCapturedTurnBuffer()

        _state.value = VoiceSessionUiState(isOverlayVisible = false)
        return capture
    }

    fun toggleMute() {
        if (!sessionActive.get()) return
        val nextMuted = !_state.value.isMuted

        if (nextMuted && _state.value.engineMode == VoiceEngineMode.GEMINI_LIVE_WS) {
            val ws = activeWebSocket
            val hasPendingSpeech = hasPendingUncommittedUserSpeech()
            if (ws != null && hasPendingSpeech && _state.value.phase == VoicePhase.LISTENING) {
                // Flush pending speech when user mutes after speaking
                _state.update { it.copy(isMuted = true, audioLevel = 0f) }
                commitLiveUserAudioTurn(ws, manualTrigger = true)
                return
            } else if (ws != null) {
                runCatching { ws.send(GeminiLiveWireProtocol.buildAudioStreamEndFrame()) }
            }
        }

        _state.update { current ->
            current.copy(
                isMuted = nextMuted,
                audioLevel = if (nextMuted) 0f else current.audioLevel,
                phase = when {
                    nextMuted -> VoicePhase.MUTED
                    current.phase == VoicePhase.MUTED -> VoicePhase.LISTENING
                    else -> current.phase
                },
                statusText = if (nextMuted) {
                    "Microphone muted — tap Unmute to continue"
                } else {
                    "Listening — pause briefly when done or tap orb to send"
                }
            )
        }

        if (_state.value.engineMode == VoiceEngineMode.NATIVE_SPEECH_FALLBACK) {
            scope.launch(Dispatchers.Main.immediate) {
                if (nextMuted) {
                    runCatching { speechRecognizer?.stopListening() }
                } else if (textToSpeech?.isSpeaking != true && nativeTurnJob?.isActive != true) {
                    startNativeListeningTurn()
                }
            }
        }
    }

    /**
     * Tapping the central Live Orb:
     * - If muted: unmutes microphone.
     * - If Scout is speaking: interrupts playback immediately (barge-in).
     * - If listening and user has spoken: immediately commits & sends the spoken turn.
     * - If error / idle in fallback: restarts listening.
     */
    fun onOrbTapped() {
        if (!sessionActive.get()) return
        if (_state.value.isMuted) {
            toggleMute()
            return
        }

        when (_state.value.engineMode) {
            VoiceEngineMode.GEMINI_LIVE_WS -> {
                when (_state.value.phase) {
                    VoicePhase.SPEAKING -> {
                        interruptLivePlayback()
                        clearCapturedTurnBuffer()
                        _state.update {
                            it.copy(
                                phase = VoicePhase.LISTENING,
                                statusText = "Interrupted — listening..."
                            )
                        }
                    }
                    VoicePhase.LISTENING -> {
                        val ws = activeWebSocket
                        if (ws != null && hasPendingUncommittedUserSpeech()) {
                            commitLiveUserAudioTurn(ws, manualTrigger = true)
                        }
                    }
                    VoicePhase.ERROR -> {
                        scope.launch {
                            startNativeSpeechFallbackSession()
                        }
                    }
                    else -> Unit
                }
            }
            VoiceEngineMode.NATIVE_SPEECH_FALLBACK -> {
                scope.launch(Dispatchers.Main.immediate) {
                    if (textToSpeech?.isSpeaking == true || _state.value.phase == VoicePhase.SPEAKING) {
                        ttsPulseJob?.cancel()
                        runCatching { textToSpeech?.stop() }
                        delay(120)
                        startNativeListeningTurn()
                    } else if (_state.value.phase == VoicePhase.LISTENING && lastNativePartialSpeech.isNotBlank()) {
                        val captured = lastNativePartialSpeech.trim()
                        lastNativePartialSpeech = ""
                        runCatching { speechRecognizer?.cancel() }
                        processNativeSpokenUserTurn(captured)
                    } else if (_state.value.phase != VoicePhase.THINKING) {
                        startNativeListeningTurn()
                    }
                }
            }
        }
    }

    fun markSavingManualWatch(saving: Boolean) {
        _state.update { it.copy(isSavingManualWatch = saving) }
    }

    private fun clearCapturedTurnBuffer() {
        synchronized(turnAudioLock) {
            turnPcmBuffer.reset()
            vadTracker.resetForNextTurn()
        }
    }

    private fun hasPendingUncommittedUserSpeech(): Boolean {
        val hasCaption = synchronized(userCaptionAccumulator) {
            userCaptionAccumulator.isNotEmpty()
        } || _state.value.liveUserCaption.isNotBlank()
        val hasVadSpeech = synchronized(turnAudioLock) {
            vadTracker.hasCapturedSpeech && turnPcmBuffer.size() >= MIN_MEANINGFUL_PCM_BYTES
        }
        return hasCaption || hasVadSpeech
    }

    private fun extractCapturedSpeechPcmIfValid(): ByteArray? {
        synchronized(turnAudioLock) {
            if (!vadTracker.hasCapturedSpeech || turnPcmBuffer.size() < MIN_MEANINGFUL_PCM_BYTES) {
                return null
            }
            return turnPcmBuffer.toByteArray()
        }
    }

    private fun takeAndResetCurrentTurnSpeech(): Pair<String, ByteArray?> {
        val caption = synchronized(userCaptionAccumulator) {
            userCaptionAccumulator.toString().trim().also { userCaptionAccumulator.clear() }
        }.ifEmpty { _state.value.liveUserCaption.trim() }

        val pcm = synchronized(turnAudioLock) {
            val bytes = if (vadTracker.hasCapturedSpeech && turnPcmBuffer.size() >= MIN_MEANINGFUL_PCM_BYTES) {
                turnPcmBuffer.toByteArray()
            } else {
                null
            }
            turnPcmBuffer.reset()
            vadTracker.resetForNextTurn()
            bytes
        }
        return caption to pcm
    }

    // =========================================================================
    // 1. REAL-TIME GEMINI LIVE WEBSOCKET (`BidiGenerateContent` 16kHz -> 24kHz)
    // =========================================================================

    private suspend fun tryStartGeminiLiveWebSocket(
        apiKey: String,
        voiceLanguageCode: String
    ): Boolean {
        val candidateModels = geminiClient.discoverLiveVoiceModels().take(3)
        if (candidateModels.isEmpty()) {
            return false
        }
        val langOpt = VoiceLanguageOption.fromCode(voiceLanguageCode)

        for (modelId in candidateModels) {
            if (!sessionActive.get()) return false

            // 1. If a specific language was chosen, try native speechConfig.languageCode + VAD + transcriptions first
            if (langOpt.bcp47Tag != null) {
                if (attemptSingleLiveModelConnection(
                        apiKey = apiKey,
                        modelId = modelId,
                        voiceLanguageCode = langOpt.code,
                        includeTranscriptions = true,
                        includeVadConfig = true,
                        includeSpeechLanguageConfig = true
                    )
                ) {
                    return true
                }
            }

            if (!sessionActive.get()) return false
            // 2. Full modern setup (systemInstruction language lock + realtimeInputConfig VAD + live transcriptions)
            if (attemptSingleLiveModelConnection(
                    apiKey = apiKey,
                    modelId = modelId,
                    voiceLanguageCode = langOpt.code,
                    includeTranscriptions = true,
                    includeVadConfig = true,
                    includeSpeechLanguageConfig = false
                )
            ) {
                return true
            }

            if (!sessionActive.get()) return false
            // 3. Minimal fallback setup for older live models
            if (attemptSingleLiveModelConnection(
                    apiKey = apiKey,
                    modelId = modelId,
                    voiceLanguageCode = langOpt.code,
                    includeTranscriptions = false,
                    includeVadConfig = false,
                    includeSpeechLanguageConfig = false
                )
            ) {
                return true
            }
        }
        return false
    }

    private suspend fun attemptSingleLiveModelConnection(
        apiKey: String,
        modelId: String,
        voiceLanguageCode: String,
        includeTranscriptions: Boolean,
        includeVadConfig: Boolean,
        includeSpeechLanguageConfig: Boolean
    ): Boolean = withContext(Dispatchers.IO) {
        val handshake = CompletableDeferred<Boolean>()
        val encodedKey = URLEncoder.encode(apiKey, "UTF-8")
        val wsUrl =
            "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent?key=$encodedKey"

        val request = Request.Builder()
            .url(wsUrl)
            .build()

        val listener = object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                if (!sessionActive.get()) {
                    webSocket.close(1000, "Cancelled")
                    handshake.complete(false)
                    return
                }
                val setupPayload = GeminiLiveWireProtocol.buildSetupJson(
                    modelId = modelId,
                    includeTranscriptions = includeTranscriptions,
                    includeVadConfig = includeVadConfig,
                    voiceLanguageCode = voiceLanguageCode,
                    includeSpeechLanguageConfig = includeSpeechLanguageConfig
                )
                webSocket.send(setupPayload.toString())
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                handleLiveServerFrame(webSocket, text, handshake)
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                handleLiveServerFrame(webSocket, bytes.utf8(), handshake)
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                runCatching { webSocket.close(code, reason) }
                if (!handshake.isCompleted) {
                    handshake.complete(false)
                } else if (sessionActive.get() && webSocket === activeWebSocket) {
                    handleUnexpectedLiveDisconnect(reason)
                }
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (!handshake.isCompleted) {
                    handshake.complete(false)
                } else if (sessionActive.get() && webSocket === activeWebSocket) {
                    handleUnexpectedLiveDisconnect(reason)
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (!handshake.isCompleted) {
                    handshake.complete(false)
                } else if (sessionActive.get() && webSocket === activeWebSocket) {
                    handleUnexpectedLiveDisconnect(t.message)
                }
            }
        }

        val ws = liveWsHttpClient.newWebSocket(request, listener)
        val ok = withTimeoutOrNull(4_500L) { handshake.await() } == true
        if (!ok) {
            runCatching { ws.close(1000, "Setup failed") }
            return@withContext false
        }

        activeWebSocket = ws
        sawAudioInCurrentLiveServerTurn = false
        clearCapturedTurnBuffer()
        configureVoiceCommunicationAudioMode()
        startLivePcmPlaybackWorker()
        startLiveMicCaptureWorker(ws)

        val langLabel = VoiceLanguageOption.fromCode(voiceLanguageCode).label
        _state.update {
            it.copy(
                engineMode = VoiceEngineMode.GEMINI_LIVE_WS,
                activeModelLabel = modelId,
                selectedLanguageCode = voiceLanguageCode,
                phase = if (it.isMuted) VoicePhase.MUTED else VoicePhase.LISTENING,
                statusText = "Gemini Live ($langLabel) — speak naturally, then pause briefly"
            )
        }
        true
    }

    private fun commitLiveUserAudioTurn(
        webSocket: WebSocket,
        manualTrigger: Boolean = false
    ) {
        if (!sessionActive.get()) return
        synchronized(turnAudioLock) {
            if (!manualTrigger && !vadTracker.isTurnCommitted) {
                vadTracker.markCommittedManually()
            }
        }

        runCatching {
            webSocket.send(GeminiLiveWireProtocol.buildAudioStreamEndFrame())
        }

        _state.update { current ->
            if (current.phase == VoicePhase.SPEAKING) current
            else current.copy(
                phase = VoicePhase.THINKING,
                audioLevel = 0.14f,
                statusText = "Scout is thinking..."
            )
        }

        liveTurnWatchdogJob?.cancel()
        liveTurnWatchdogJob = scope.launch {
            delay(LIVE_RESPONSE_WATCHDOG_MS)
            if (sessionActive.get() &&
                _state.value.engineMode == VoiceEngineMode.GEMINI_LIVE_WS &&
                _state.value.phase == VoicePhase.THINKING
            ) {
                handleUnexpectedLiveDisconnect("Live audio turn timed out — completing via Scout Voice")
            }
        }
    }

    private fun handleLiveServerFrame(
        webSocket: WebSocket,
        rawJson: String,
        handshake: CompletableDeferred<Boolean>
    ) {
        val root = runCatching { json.parseToJsonElement(rawJson).jsonObject }.getOrNull() ?: return

        if (root.containsKey("setupComplete")) {
            handshake.complete(true)
            return
        }

        if (root.containsKey("error") || root.containsKey("goAway")) {
            if (!handshake.isCompleted) {
                handshake.complete(false)
            } else if (sessionActive.get() && webSocket === activeWebSocket) {
                val errMsg = root["error"]?.jsonObject?.get("message")?.jsonPrimitive?.contentOrNull
                    ?: "Live stream closed by server"
                handleUnexpectedLiveDisconnect(errMsg)
            }
            return
        }

        root["serverContent"]?.jsonObject?.let { serverContent ->
            val wasInterrupted = serverContent["interrupted"]?.jsonPrimitive?.booleanOrNull == true
            if (wasInterrupted) {
                liveTurnWatchdogJob?.cancel()
                sawAudioInCurrentLiveServerTurn = false
                interruptLivePlayback()
                commitPendingCaptionsToTranscript()
                clearCapturedTurnBuffer()
                _state.update {
                    it.copy(
                        phase = if (it.isMuted) VoicePhase.MUTED else VoicePhase.LISTENING,
                        statusText = "Listening..."
                    )
                }
            }

            val inputTranscriptObj = serverContent["inputTranscription"]?.jsonObject
                ?: serverContent["inputAudioTranscription"]?.jsonObject
            inputTranscriptObj?.get("text")?.jsonPrimitive?.contentOrNull?.let { chunk ->
                val cleanedChunk = stripControlTokens(chunk)
                if (cleanedChunk.isNotEmpty()) {
                    synchronized(turnAudioLock) {
                        vadTracker.onServerInputCaptionObserved()
                    }
                    synchronized(userCaptionAccumulator) {
                        userCaptionAccumulator.append(cleanedChunk)
                        val textNow = userCaptionAccumulator.toString().trim()
                        _state.update { it.copy(liveUserCaption = textNow) }
                    }
                }
            }

            val outputTranscriptObj = serverContent["outputTranscription"]?.jsonObject
                ?: serverContent["outputAudioTranscription"]?.jsonObject
            outputTranscriptObj?.get("text")?.jsonPrimitive?.contentOrNull?.let { chunk ->
                val cleanedChunk = stripControlTokens(chunk)
                if (cleanedChunk.isNotEmpty()) {
                    liveTurnWatchdogJob?.cancel()
                    clearCapturedTurnBuffer()
                    synchronized(modelCaptionAccumulator) {
                        modelCaptionAccumulator.append(cleanedChunk)
                        val textNow = modelCaptionAccumulator.toString().trim()
                        _state.update { it.copy(liveModelCaption = textNow) }
                    }
                }
            }

            val parts = serverContent["modelTurn"]?.jsonObject?.get("parts")?.jsonArray.orEmpty()
            val gen = playbackGeneration.get()
            for (partEl in parts) {
                val part = partEl.jsonObject
                val inlineData = part["inlineData"]?.jsonObject
                if (inlineData != null) {
                    val mime = inlineData["mimeType"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val b64 = inlineData["data"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    if (mime.startsWith("audio/pcm") && b64.isNotEmpty()) {
                        val pcmBytes = runCatching { Base64.decode(b64, Base64.DEFAULT) }.getOrNull()
                        if (pcmBytes != null && pcmBytes.isNotEmpty()) {
                            liveTurnWatchdogJob?.cancel()
                            clearCapturedTurnBuffer()
                            sawAudioInCurrentLiveServerTurn = true
                            pcmPlaybackChannel?.trySend(
                                PlaybackEvent.Audio(generation = gen, bytes = pcmBytes)
                            )
                        }
                    }
                } else if (outputTranscriptObj == null) {
                    val isThought = part["thought"]?.toString() == "true"
                    val partText = if (isThought) null else part["text"]?.jsonPrimitive?.contentOrNull
                    val cleanedPart = partText?.let(::stripControlTokens).orEmpty()
                    if (cleanedPart.isNotBlank()) {
                        liveTurnWatchdogJob?.cancel()
                        clearCapturedTurnBuffer()
                        synchronized(modelCaptionAccumulator) {
                            modelCaptionAccumulator.append(cleanedPart)
                            _state.update {
                                it.copy(liveModelCaption = modelCaptionAccumulator.toString().trim())
                            }
                        }
                    }
                }
            }

            val turnComplete = serverContent["turnComplete"]?.jsonPrimitive?.booleanOrNull == true ||
                serverContent["generationComplete"]?.jsonPrimitive?.booleanOrNull == true
            if (turnComplete && serverContent["turnComplete"]?.jsonPrimitive?.booleanOrNull == true) {
                liveTurnWatchdogJob?.cancel()
                commitPendingCaptionsToTranscript()
                clearCapturedTurnBuffer()

                if (sawAudioInCurrentLiveServerTurn) {
                    sawAudioInCurrentLiveServerTurn = false
                    // Let playbackJob switch phase -> LISTENING (or auto-close if watch created) after final PCM plays out
                    pcmPlaybackChannel?.trySend(PlaybackEvent.TurnFinished(generation = gen))
                } else if (pendingAutoCloseAfterWatchCreated) {
                    scope.launch(Dispatchers.Main.immediate) {
                        delay(650)
                        if (sessionActive.get() && pendingAutoCloseAfterWatchCreated) {
                            triggerAutoCloseAfterWatchCreated()
                        }
                    }
                } else {
                    _state.update { current ->
                        val nextPhase = if (current.isMuted) VoicePhase.MUTED else VoicePhase.LISTENING
                        current.copy(
                            phase = nextPhase,
                            audioLevel = 0.04f,
                            statusText = if (current.isMuted) {
                                "Microphone muted"
                            } else {
                                "Listening — speak naturally"
                            }
                        )
                    }
                }
            }
        }

        root["toolCall"]?.jsonObject?.get("functionCalls")?.jsonArray?.let { calls ->
            if (calls.isNotEmpty()) {
                liveTurnWatchdogJob?.cancel()
                clearCapturedTurnBuffer()
                handleLiveToolCalls(webSocket, calls)
            }
        }
    }

    private fun handleLiveToolCalls(webSocket: WebSocket, calls: JsonArray) {
        hadToolActionInSession = true
        _state.update {
            it.copy(
                phase = VoicePhase.THINKING,
                statusText = "Executing Scout action..."
            )
        }

        scope.launch(Dispatchers.IO) {
            commitPendingCaptionsToTranscript()
            val responses = ArrayList<JsonObject>()

            for (callEl in calls) {
                val callObj = callEl.jsonObject
                val callId = callObj["id"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val fnName = callObj["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val fnArgs = callObj["args"]?.jsonObject ?: buildJsonObject {}

                val result = toolExecutor.executeTool(
                    name = fnName,
                    args = fnArgs,
                    recentTranscript = _state.value.transcript
                )

                result.actionSummaryChip?.let { chip ->
                    recordActionChip(chip, createdWatch = result.createdWatcherId != null)
                }

                responses += buildJsonObject {
                    if (callId.isNotEmpty()) {
                        put("id", callId)
                    }
                    put("name", fnName)
                    putJsonObject("response") {
                        put("result", result.responseJson)
                    }
                }
            }

            val toolResponsePayload = buildJsonObject {
                putJsonObject("toolResponse") {
                    put("functionResponses", JsonArray(responses))
                }
            }
            if (sessionActive.get()) {
                webSocket.send(toolResponsePayload.toString())
                liveTurnWatchdogJob?.cancel()
                liveTurnWatchdogJob = scope.launch {
                    val waitMs = if (pendingAutoCloseAfterWatchCreated) 3_600L else 5_000L
                    delay(waitMs)
                    if (!sessionActive.get() || _state.value.engineMode != VoiceEngineMode.GEMINI_LIVE_WS) {
                        return@launch
                    }
                    if (pendingAutoCloseAfterWatchCreated && _state.value.phase != VoicePhase.SPEAKING) {
                        triggerAutoCloseAfterWatchCreated()
                    } else if (_state.value.phase == VoicePhase.THINKING) {
                        _state.update { current ->
                            current.copy(
                                phase = if (current.isMuted) VoicePhase.MUTED else VoicePhase.LISTENING,
                                audioLevel = 0.04f,
                                statusText = "Done — listening..."
                            )
                        }
                    }
                }
            }
        }
    }

    private fun commitPendingCaptionsToTranscript() {
        val userTurn: String
        synchronized(userCaptionAccumulator) {
            userTurn = userCaptionAccumulator.toString().trim()
            userCaptionAccumulator.clear()
        }
        val modelTurn: String
        synchronized(modelCaptionAccumulator) {
            modelTurn = modelCaptionAccumulator.toString().trim()
            modelCaptionAccumulator.clear()
        }

        if (userTurn.isEmpty() && modelTurn.isEmpty()) return

        _state.update { current ->
            val updated = buildList {
                addAll(current.transcript)
                if (userTurn.isNotEmpty()) {
                    add(ChatMessage(role = ChatMessage.ROLE_USER, text = userTurn))
                }
                if (modelTurn.isNotEmpty()) {
                    add(ChatMessage(role = ChatMessage.ROLE_MODEL, text = modelTurn))
                }
            }
            current.copy(
                transcript = updated,
                liveUserCaption = "",
                liveModelCaption = ""
            )
        }
    }

    private fun interruptLivePlayback() {
        playbackGeneration.incrementAndGet()
        sawAudioInCurrentLiveServerTurn = false
        runCatching {
            activeAudioTrack?.pause()
            activeAudioTrack?.flush()
            activeAudioTrack?.play()
        }
    }

    private fun startLivePcmPlaybackWorker() {
        val channel = Channel<PlaybackEvent>(capacity = Channel.UNLIMITED)
        pcmPlaybackChannel = channel

        playbackJob = scope.launch(Dispatchers.IO) {
            val minBuf = AudioTrack.getMinBufferSize(
                LIVE_OUTPUT_SAMPLE_RATE,
                AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(4_800)

            val track = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(LIVE_OUTPUT_SAMPLE_RATE)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setBufferSizeInBytes(minBuf * 2)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()

            activeAudioTrack = track
            track.play()

            try {
                for (event in channel) {
                    if (!isActive || !sessionActive.get()) break
                    if (event.generation != playbackGeneration.get()) continue

                    when (event) {
                        is PlaybackEvent.Audio -> {
                            val rms = computePcm16RmsNormalized(event.bytes, event.bytes.size)
                            _state.update { current ->
                                current.copy(
                                    phase = VoicePhase.SPEAKING,
                                    audioLevel = (0.18f + rms * 0.82f).coerceIn(0.15f, 1f),
                                    statusText = "Scout is speaking — tap orb anytime to interrupt"
                                )
                            }
                            track.write(event.bytes, 0, event.bytes.size)
                        }
                        is PlaybackEvent.TurnFinished -> {
                            // Brief cushion for AudioTrack hardware ring buffer to finish last ~140ms
                            delay(180)
                            if (event.generation == playbackGeneration.get() && sessionActive.get()) {
                                if (pendingAutoCloseAfterWatchCreated) {
                                    delay(300)
                                    withContext(Dispatchers.Main.immediate) {
                                        if (sessionActive.get() && pendingAutoCloseAfterWatchCreated) {
                                            triggerAutoCloseAfterWatchCreated()
                                        }
                                    }
                                } else {
                                    clearCapturedTurnBuffer()
                                    _state.update { current ->
                                        val nextPhase = if (current.isMuted) VoicePhase.MUTED else VoicePhase.LISTENING
                                        current.copy(
                                            phase = nextPhase,
                                            audioLevel = 0.04f,
                                            statusText = if (current.isMuted) {
                                                "Microphone muted"
                                            } else {
                                                "Listening — speak naturally"
                                            }
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            } finally {
                runCatching {
                    track.pause()
                    track.flush()
                    track.release()
                }
                if (activeAudioTrack === track) {
                    activeAudioTrack = null
                }
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun startLiveMicCaptureWorker(webSocket: WebSocket) {
        micStreamJob = scope.launch(Dispatchers.IO) {
            if (!hasMicPermission()) return@launch

            val minBuf = AudioRecord.getMinBufferSize(
                LIVE_INPUT_SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(3_200)

            val recorder = createBestAudioRecord(minBuf * 2)
            if (recorder == null) {
                handleUnexpectedLiveDisconnect("AudioRecord unavailable")
                return@launch
            }

            val aec = runCatching {
                if (AcousticEchoCanceler.isAvailable()) {
                    AcousticEchoCanceler.create(recorder.audioSessionId)?.apply { enabled = true }
                } else null
            }.getOrNull()

            val ns = runCatching {
                if (NoiseSuppressor.isAvailable()) {
                    NoiseSuppressor.create(recorder.audioSessionId)?.apply { enabled = true }
                } else null
            }.getOrNull()

            // 100ms chunks at 16kHz 16-bit mono = 3200 bytes
            val chunkBuffer = ByteArray(3_200)

            try {
                recorder.startRecording()
                while (isActive && sessionActive.get()) {
                    val read = recorder.read(chunkBuffer, 0, chunkBuffer.size)
                    if (read <= 0) {
                        delay(20)
                        continue
                    }

                    val snapshot = _state.value
                    // Pause upstream mic transmission while muted, while Scout is speaking, or while
                    // waiting on a flushed THINKING turn (prevents room noise from cancelling VAD flush).
                    if (snapshot.isMuted || snapshot.phase != VoicePhase.LISTENING) {
                        continue
                    }

                    val micRms = computePcm16RmsNormalized(chunkBuffer, read)
                    val slice = if (read == chunkBuffer.size) chunkBuffer else chunkBuffer.copyOf(read)
                    val frameDurationMs = ((read * 1000L) / (LIVE_INPUT_SAMPLE_RATE * 2)).coerceAtLeast(20L)

                    val (hasActiveSpeech, shouldCommitTurn) = synchronized(turnAudioLock) {
                        if (turnPcmBuffer.size() + slice.size <= MAX_TURN_PCM_BYTES) {
                            turnPcmBuffer.write(slice)
                        }
                        val commit = vadTracker.processPcmFrame(
                            pcmBytes = slice,
                            byteCount = slice.size,
                            frameDurationMs = frameDurationMs
                        )
                        vadTracker.hasCapturedSpeech to commit
                    }

                    _state.update { current ->
                        if (current.phase != VoicePhase.LISTENING) current
                        else current.copy(
                            audioLevel = micRms,
                            statusText = if (hasActiveSpeech) {
                                "Hearing you — pause briefly when done (or tap orb to send)"
                            } else {
                                current.statusText
                            }
                        )
                    }

                    val base64Audio = Base64.encodeToString(slice, Base64.NO_WRAP)
                    val frame = GeminiLiveWireProtocol.buildRealtimeAudioFrame(
                        base64Pcm = base64Audio,
                        sampleRate = LIVE_INPUT_SAMPLE_RATE
                    )
                    if (!webSocket.send(frame)) {
                        break
                    }

                    if (shouldCommitTurn) {
                        commitLiveUserAudioTurn(webSocket, manualTrigger = false)
                    }
                }
            } finally {
                runCatching { aec?.release() }
                runCatching { ns?.release() }
                runCatching {
                    recorder.stop()
                    recorder.release()
                }
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun createBestAudioRecord(bufferSizeInBytes: Int): AudioRecord? {
        val sources = intArrayOf(
            MediaRecorder.AudioSource.VOICE_COMMUNICATION,
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            MediaRecorder.AudioSource.MIC
        )
        for (source in sources) {
            val candidate = runCatching {
                AudioRecord(
                    source,
                    LIVE_INPUT_SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    bufferSizeInBytes
                )
            }.getOrNull()
            if (candidate != null && candidate.state == AudioRecord.STATE_INITIALIZED) {
                return candidate
            }
            runCatching { candidate?.release() }
        }
        return null
    }

    private fun handleUnexpectedLiveDisconnect(reason: String?) {
        if (!sessionActive.get()) return
        val (capturedCaption, capturedPcm) = takeAndResetCurrentTurnSpeech()

        scope.launch(Dispatchers.Main.immediate) {
            liveTurnWatchdogJob?.cancel()
            liveTurnWatchdogJob = null
            val wsToClose = activeWebSocket
            activeWebSocket = null
            runCatching { wsToClose?.close(1000, "Switching to fallback") }

            micStreamJob?.cancelAndJoin()
            playbackJob?.cancelAndJoin()
            pcmPlaybackChannel?.close()
            pcmPlaybackChannel = null
            restoreAudioMode()

            if (!sessionActive.get()) return@launch

            startNativeSpeechFallbackSession(
                fallbackNote = reason,
                autoStartListening = capturedCaption.isBlank() && capturedPcm == null
            )

            if (capturedCaption.isNotBlank()) {
                processNativeSpokenUserTurn(capturedCaption)
            } else if (capturedPcm != null) {
                processCapturedAudioTurnInFallback(capturedPcm)
            }
        }
    }

    // =========================================================================
    // 2. AUTOMATIC ANDROID NATIVE CONTINUOUS VOICE FALLBACK (STT + Tools + TTS)
    // =========================================================================

    private suspend fun startNativeSpeechFallbackSession(
        fallbackNote: String? = null,
        autoStartListening: Boolean = true
    ) = withContext(Dispatchers.Main.immediate) {
        if (!sessionActive.get()) return@withContext

        val settingsSnap = settingsStore.getSnapshot()
        val modelLabel = settingsSnap.preferredModel
        val langOpt = VoiceLanguageOption.fromCode(settingsSnap.voiceLanguageCode)
        ensureTtsInitialized()

        val recognizerAvailable = SpeechRecognizer.isRecognitionAvailable(appContext)
        if (!recognizerAvailable && autoStartListening) {
            _state.update {
                it.copy(
                    engineMode = VoiceEngineMode.NATIVE_SPEECH_FALLBACK,
                    activeModelLabel = modelLabel,
                    selectedLanguageCode = langOpt.code,
                    phase = VoicePhase.ERROR,
                    statusText = "Voice recognition service is unavailable on this device."
                )
            }
            return@withContext
        }

        _state.update {
            it.copy(
                engineMode = VoiceEngineMode.NATIVE_SPEECH_FALLBACK,
                activeModelLabel = modelLabel,
                selectedLanguageCode = langOpt.code,
                phase = when {
                    !autoStartListening -> VoicePhase.THINKING
                    it.isMuted -> VoicePhase.MUTED
                    else -> VoicePhase.LISTENING
                },
                statusText = when {
                    !autoStartListening -> "Scout is processing what you just said..."
                    langOpt.isStrictLock -> "Locked to ${langOpt.label} — speak naturally"
                    fallbackNote != null -> "Scout Voice (${langOpt.label}) — speak naturally"
                    else -> "Scout Voice (${langOpt.label}) — speak naturally"
                }
            )
        }

        if (recognizerAvailable) {
            ensureSpeechRecognizerInitialized()
            if (autoStartListening && !_state.value.isMuted) {
                startNativeListeningTurn()
            }
        }
    }

    private fun processCapturedAudioTurnInFallback(pcmBytes: ByteArray) {
        _state.update {
            it.copy(
                liveUserCaption = "(Voice message captured)",
                liveModelCaption = "",
                phase = VoicePhase.THINKING,
                audioLevel = 0.15f,
                statusText = "Scout is processing your voice request..."
            )
        }

        nativeTurnJob?.cancel()
        nativeTurnJob = scope.launch {
            runCatching {
                val wavBytes = PcmWavEncoder.encodePcm16MonoToWav(pcmBytes)
                geminiClient.runVoiceAssistantAudioTurn(
                    wavBytes = wavBytes,
                    priorConversation = _state.value.transcript,
                    toolExecutor = toolExecutor,
                    onToolAction = { chip ->
                        hadToolActionInSession = true
                        recordActionChip(
                            chip = chip,
                            createdWatch = chip.startsWith("Watch created:", ignoreCase = true)
                        )
                    }
                )
            }.onSuccess { result ->
                if (!sessionActive.get()) return@onSuccess
                val cleanSpeech = sanitizeForTts(result.spokenReply)
                val updatedHistory = _state.value.transcript +
                    ChatMessage(role = ChatMessage.ROLE_USER, text = "(Spoken audio request)") +
                    ChatMessage(role = ChatMessage.ROLE_MODEL, text = cleanSpeech)

                _state.update {
                    it.copy(
                        transcript = updatedHistory,
                        liveUserCaption = "",
                        liveModelCaption = cleanSpeech,
                        phase = VoicePhase.SPEAKING,
                        statusText = "Scout is speaking — tap orb to interrupt"
                    )
                }
                speakViaTts(cleanSpeech)
            }.onFailure { err ->
                if (!sessionActive.get()) return@onFailure
                _state.update {
                    it.copy(
                        phase = VoicePhase.ERROR,
                        audioLevel = 0f,
                        statusText = err.message ?: "Could not reach Gemini. Tap orb to retry."
                    )
                }
            }
        }
    }

    private fun ensureTtsInitialized() {
        if (textToSpeech != null) return
        var ttsInstance: TextToSpeech? = null
        ttsInstance = TextToSpeech(appContext) { status ->
            if (status == TextToSpeech.SUCCESS) {
                isTtsReady = true
                ttsInstance?.setSpeechRate(1.04f)
                ttsInstance?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) {
                        startSyntheticSpeakingPulse()
                    }

                    override fun onDone(utteranceId: String?) {
                        stopSyntheticSpeakingPulseAndResumeListening()
                    }

                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) {
                        stopSyntheticSpeakingPulseAndResumeListening()
                    }

                    override fun onError(utteranceId: String?, errorCode: Int) {
                        stopSyntheticSpeakingPulseAndResumeListening()
                    }
                })
                val queued = pendingTtsUtterance
                pendingTtsUtterance = null
                if (!queued.isNullOrBlank() && sessionActive.get()) {
                    scope.launch(Dispatchers.Main.immediate) {
                        speakViaTts(queued)
                    }
                }
            } else {
                isTtsReady = false
                pendingTtsUtterance = null
                if (_state.value.phase == VoicePhase.SPEAKING) {
                    stopSyntheticSpeakingPulseAndResumeListening()
                }
            }
        }
        textToSpeech = ttsInstance
    }

    private fun startSyntheticSpeakingPulse() {
        ttsPulseJob?.cancel()
        ttsPulseJob = scope.launch(Dispatchers.Main.immediate) {
            var tick = 0
            while (isActive && sessionActive.get() && _state.value.phase == VoicePhase.SPEAKING) {
                val wave = 0.28f + 0.55f * kotlin.math.abs(kotlin.math.sin(tick * 0.42)).toFloat()
                _state.update { it.copy(audioLevel = wave) }
                tick++
                delay(70)
            }
        }
    }

    private fun stopSyntheticSpeakingPulseAndResumeListening() {
        ttsPulseJob?.cancel()
        ttsSafetyAutoCloseJob?.cancel()
        scope.launch(Dispatchers.Main.immediate) {
            if (!sessionActive.get() || _state.value.engineMode != VoiceEngineMode.NATIVE_SPEECH_FALLBACK) {
                return@launch
            }
            delay(260)
            if (!sessionActive.get()) return@launch
            if (pendingAutoCloseAfterWatchCreated) {
                triggerAutoCloseAfterWatchCreated()
                return@launch
            }
            if (_state.value.isMuted) {
                _state.update {
                    it.copy(
                        phase = VoicePhase.MUTED,
                        audioLevel = 0f,
                        statusText = "Microphone muted"
                    )
                }
            } else if (SpeechRecognizer.isRecognitionAvailable(appContext)) {
                startNativeListeningTurn()
            } else {
                _state.update {
                    it.copy(
                        phase = VoicePhase.IDLE,
                        audioLevel = 0f,
                        statusText = "Done"
                    )
                }
            }
        }
    }

    private fun ensureSpeechRecognizerInitialized() {
        if (speechRecognizer != null) return
        val recognizer = SpeechRecognizer.createSpeechRecognizer(appContext)
        recognizer.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {
                if (!sessionActive.get() || _state.value.isMuted) return
                val activeLang = VoiceLanguageOption.fromCode(_state.value.selectedLanguageCode)
                _state.update {
                    it.copy(
                        phase = VoicePhase.LISTENING,
                        statusText = if (activeLang.isStrictLock) {
                            "Locked to ${activeLang.label} — speak naturally"
                        } else {
                            "Listening (Auto-detect)... speak naturally"
                        }
                    )
                }
            }

            override fun onBeginningOfSpeech() {}

            override fun onRmsChanged(rmsdB: Float) {
                if (!sessionActive.get() || _state.value.phase != VoicePhase.LISTENING) return
                val normalized = ((rmsdB + 2f) / 12f).coerceIn(0.04f, 1f)
                _state.update { it.copy(audioLevel = normalized) }
            }

            override fun onBufferReceived(buffer: ByteArray?) {}

            override fun onEndOfSpeech() {
                if (!sessionActive.get()) return
                _state.update { it.copy(audioLevel = 0.05f) }
            }

            override fun onError(error: Int) {
                if (!sessionActive.get() || _state.value.isMuted) return

                // Preserve partial recognition if Android STT caught speech before returning NO_MATCH
                val salvaged = lastNativePartialSpeech.trim()
                if (salvaged.length >= 3 &&
                    (error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT)
                ) {
                    lastNativePartialSpeech = ""
                    processNativeSpokenUserTurn(salvaged)
                    return
                }

                when (error) {
                    SpeechRecognizer.ERROR_NO_MATCH,
                    SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> {
                        scope.launch(Dispatchers.Main.immediate) {
                            delay(320)
                            if (sessionActive.get() &&
                                !_state.value.isMuted &&
                                _state.value.phase != VoicePhase.THINKING &&
                                _state.value.phase != VoicePhase.SPEAKING
                            ) {
                                startNativeListeningTurn()
                            }
                        }
                    }
                    SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> {
                        scope.launch(Dispatchers.Main.immediate) {
                            delay(600)
                            if (sessionActive.get() && !_state.value.isMuted) {
                                runCatching { speechRecognizer?.cancel() }
                                delay(150)
                                startNativeListeningTurn()
                            }
                        }
                    }
                    else -> {
                        _state.update {
                            it.copy(
                                phase = VoicePhase.LISTENING,
                                audioLevel = 0f,
                                statusText = "Tap the orb to continue speaking"
                            )
                        }
                    }
                }
            }

            override fun onResults(results: Bundle?) {
                val spoken = results
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()
                    ?.trim()
                    .orEmpty()
                    .ifEmpty { lastNativePartialSpeech.trim() }

                lastNativePartialSpeech = ""

                if (spoken.isEmpty()) {
                    if (sessionActive.get() && !_state.value.isMuted) {
                        startNativeListeningTurn()
                    }
                    return
                }
                processNativeSpokenUserTurn(spoken)
            }

            override fun onPartialResults(partialResults: Bundle?) {
                val partial = partialResults
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()
                    ?.trim()
                    .orEmpty()
                if (partial.isNotEmpty()) {
                    lastNativePartialSpeech = partial
                    _state.update {
                        it.copy(
                            liveUserCaption = partial,
                            statusText = "Hearing you — pause briefly when done (or tap orb to send)"
                        )
                    }
                }
            }

            override fun onEvent(eventType: Int, params: Bundle?) {}
        })
        speechRecognizer = recognizer
    }

    private fun startNativeListeningTurn() {
        if (!sessionActive.get() || _state.value.isMuted) return
        ensureSpeechRecognizerInitialized()
        lastNativePartialSpeech = ""
        val langOpt = VoiceLanguageOption.fromCode(_state.value.selectedLanguageCode)
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(
                RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                RecognizerIntent.LANGUAGE_MODEL_FREE_FORM
            )
            if (langOpt.bcp47Tag != null) {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, langOpt.bcp47Tag)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, langOpt.bcp47Tag)
                putExtra(RecognizerIntent.EXTRA_ONLY_RETURN_LANGUAGE_PREFERENCE, true)
            }
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1100L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 900L)
        }
        _state.update {
            it.copy(
                phase = VoicePhase.LISTENING,
                liveUserCaption = "",
                statusText = if (langOpt.isStrictLock) {
                    "Locked to ${langOpt.label} — listening..."
                } else {
                    "Listening (${langOpt.shortBadge})..."
                }
            )
        }
        runCatching { speechRecognizer?.startListening(intent) }
    }

    private fun processNativeSpokenUserTurn(spokenText: String) {
        val updatedHistory = _state.value.transcript + ChatMessage(
            role = ChatMessage.ROLE_USER,
            text = spokenText
        )
        _state.update {
            it.copy(
                transcript = updatedHistory,
                liveUserCaption = "",
                liveModelCaption = "",
                phase = VoicePhase.THINKING,
                audioLevel = 0.12f,
                statusText = "Scout is thinking..."
            )
        }

        nativeTurnJob?.cancel()
        nativeTurnJob = scope.launch {
            runCatching {
                geminiClient.runVoiceAssistantTurn(
                    conversation = updatedHistory,
                    toolExecutor = toolExecutor,
                    onToolAction = { chip ->
                        hadToolActionInSession = true
                        recordActionChip(
                            chip = chip,
                            createdWatch = chip.startsWith("Watch created:", ignoreCase = true)
                        )
                    }
                )
            }.onSuccess { result ->
                if (!sessionActive.get()) return@onSuccess
                val cleanSpeech = sanitizeForTts(result.spokenReply)
                val withReply = _state.value.transcript + ChatMessage(
                    role = ChatMessage.ROLE_MODEL,
                    text = cleanSpeech
                )
                _state.update {
                    it.copy(
                        transcript = withReply,
                        liveModelCaption = cleanSpeech,
                        phase = VoicePhase.SPEAKING,
                        statusText = "Scout is speaking — tap orb to interrupt"
                    )
                }
                speakViaTts(cleanSpeech)
            }.onFailure { err ->
                if (!sessionActive.get()) return@onFailure
                _state.update {
                    it.copy(
                        phase = VoicePhase.ERROR,
                        audioLevel = 0f,
                        statusText = err.message ?: "Could not reach Gemini. Tap orb to retry."
                    )
                }
            }
        }
    }

    private fun speakViaTts(text: String) {
        if (text.isBlank()) {
            stopSyntheticSpeakingPulseAndResumeListening()
            return
        }
        if (pendingAutoCloseAfterWatchCreated) {
            ttsSafetyAutoCloseJob?.cancel()
            ttsSafetyAutoCloseJob = scope.launch(Dispatchers.Main.immediate) {
                delay(7_500L)
                if (sessionActive.get() && pendingAutoCloseAfterWatchCreated) {
                    triggerAutoCloseAfterWatchCreated()
                }
            }
        }
        val tts = textToSpeech
        if (tts == null || !isTtsReady) {
            pendingTtsUtterance = text
            ensureTtsInitialized()
            return
        }
        val langOpt = VoiceLanguageOption.fromCode(_state.value.selectedLanguageCode)
        val candidates = candidateTtsLocalesFor(langOpt, text)
        val bestSupportedLocale = candidates.firstOrNull { candidate ->
            runCatching { tts.isLanguageAvailable(candidate) >= TextToSpeech.LANG_AVAILABLE }
                .getOrDefault(false)
        } ?: candidates.first()
        runCatching { tts.language = bestSupportedLocale }
        val speakCode = tts.speak(
            text,
            TextToSpeech.QUEUE_FLUSH,
            null,
            "scout_voice_${UUID.randomUUID()}"
        )
        if (speakCode == TextToSpeech.ERROR) {
            stopSyntheticSpeakingPulseAndResumeListening()
        }
    }

    private fun tearDownNativeSpeechAndTts() {
        runCatching {
            speechRecognizer?.cancel()
            speechRecognizer?.destroy()
        }
        speechRecognizer = null

        runCatching {
            textToSpeech?.stop()
            textToSpeech?.shutdown()
        }
        textToSpeech = null
        isTtsReady = false
    }

    // =========================================================================
    // 3. AUDIO FOCUS, HARDWARE AEC ROUTING & HELPERS
    // =========================================================================

    private fun configureVoiceCommunicationAudioMode() {
        runCatching {
            val am = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
            if (previousAudioMode == null) {
                previousAudioMode = am.mode
            }

            val focusReq = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                .build()
            activeAudioFocusRequest = focusReq
            am.requestAudioFocus(focusReq)

            am.mode = AudioManager.MODE_IN_COMMUNICATION

            // Route to speakerphone unless a Bluetooth or wired headset is connected
            val hasExternalHeadset = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { dev ->
                dev.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                    dev.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                    dev.type == AudioDeviceInfo.TYPE_BLE_HEADSET ||
                    dev.type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                    dev.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
                    dev.type == AudioDeviceInfo.TYPE_USB_HEADSET
            }

            if (!hasExternalHeadset) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    val speaker = am.availableCommunicationDevices.firstOrNull {
                        it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
                    }
                    if (speaker != null) {
                        am.setCommunicationDevice(speaker)
                    }
                } else {
                    @Suppress("DEPRECATION")
                    if (previousSpeakerphoneOn == null) {
                        previousSpeakerphoneOn = am.isSpeakerphoneOn
                    }
                    @Suppress("DEPRECATION")
                    am.isSpeakerphoneOn = true
                }
            }
        }
    }

    private fun restoreAudioMode() {
        runCatching {
            val am = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                am.clearCommunicationDevice()
            } else {
                previousSpeakerphoneOn?.let { prev ->
                    @Suppress("DEPRECATION")
                    am.isSpeakerphoneOn = prev
                }
                previousSpeakerphoneOn = null
            }
            previousAudioMode?.let { am.mode = it }
            previousAudioMode = null

            activeAudioFocusRequest?.let { am.abandonAudioFocusRequest(it) }
            activeAudioFocusRequest = null
        }
    }

    private fun recordActionChip(chip: String, createdWatch: Boolean) {
        if (createdWatch) {
            pendingAutoCloseAfterWatchCreated = true
            latestCreatedWatchChip = chip
        }
        _state.update { current ->
            val updatedChips = (current.actionChips + chip).takeLast(6)
            current.copy(
                actionChips = updatedChips,
                hasCreatedWatchInSession = current.hasCreatedWatchInSession || createdWatch
            )
        }
    }

    companion object {
        const val LIVE_INPUT_SAMPLE_RATE = 16_000
        const val LIVE_OUTPUT_SAMPLE_RATE = 24_000
        private const val LIVE_RESPONSE_WATCHDOG_MS = 4_500L
        private const val MIN_MEANINGFUL_PCM_BYTES = 16_000 * 2 / 2 // 0.5s of 16kHz 16-bit mono
        private const val MAX_TURN_PCM_BYTES = 16_000 * 2 * 25 // 25s cap (~800 KB)

        private val CONTROL_TOKEN_REGEX = Regex("""<ctrl\d+>""", RegexOption.IGNORE_CASE)

        private val NORWEGIAN_HINT_REGEX = Regex(
            pattern = """[æøåÆØÅ]|\b(jeg|har|det|ikke|skal|kan|overvåk\w*|varsl\w*|opprett\w*|funn|sjekk\w*|lagr\w*)\b""",
            option = RegexOption.IGNORE_CASE
        )

        internal fun stripControlTokens(raw: String): String {
            return raw.replace(CONTROL_TOKEN_REGEX, "")
        }

        fun shouldUseStrictLockedSpeechEngine(option: VoiceLanguageOption): Boolean {
            return option.isStrictLock
        }

        fun candidateTtsLocalesFor(
            option: VoiceLanguageOption,
            fallbackText: String = ""
        ): List<Locale> {
            if (option == VoiceLanguageOption.NORWEGIAN) {
                return listOf(
                    Locale.forLanguageTag("nb-NO"),
                    Locale.forLanguageTag("no-NO"),
                    Locale.forLanguageTag("nb"),
                    Locale.forLanguageTag("no")
                )
            }
            val tag = option.bcp47Tag
            if (tag != null) {
                val primary = Locale.forLanguageTag(tag)
                return listOf(primary, Locale(primary.language)).distinct()
            }
            val detected = detectSpeechLocale(fallbackText)
            return if (detected.language in setOf("nb", "nn", "no")) {
                listOf(
                    Locale.forLanguageTag("nb-NO"),
                    Locale.forLanguageTag("no-NO"),
                    Locale.forLanguageTag("nb")
                )
            } else {
                listOf(detected, Locale.US).distinct()
            }
        }

        fun detectSpeechLocale(text: String): Locale {
            return if (NORWEGIAN_HINT_REGEX.containsMatchIn(text)) {
                Locale.forLanguageTag("nb-NO")
            } else {
                Locale.US
            }
        }

        fun sanitizeForTts(raw: String): String {
            return stripControlTokens(raw)
                .replace("**", "")
                .replace("*", "")
                .replace("`", "")
                .replace(Regex("""https?://\S+"""), "link")
                .replace(Regex("""\s+"""), " ")
                .trim()
        }

        fun computePcm16RmsNormalized(pcmBytes: ByteArray, byteCount: Int): Float {
            val sampleCount = byteCount / 2
            if (sampleCount <= 0) return 0f
            val shortBuf = ByteBuffer.wrap(pcmBytes, 0, sampleCount * 2)
                .order(ByteOrder.LITTLE_ENDIAN)
                .asShortBuffer()

            var sumSquares = 0.0
            for (i in 0 until sampleCount) {
                val sample = shortBuf.get(i).toDouble() / 32768.0
                sumSquares += sample * sample
            }
            val rms = sqrt(sumSquares / sampleCount)
            return (rms.toFloat() * 4.2f).coerceIn(0.03f, 1.0f)
        }
    }
}
