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
import com.scout.notifier.data.prefs.SettingsStore
import com.scout.notifier.data.repository.ScoutRepository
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
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import java.net.URLEncoder
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.sqrt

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

private data class PcmChunk(
    val generation: Int,
    val bytes: ByteArray
)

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

    private val toolExecutor = ScoutVoiceToolExecutor(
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
    private var ttsPulseJob: Job? = null
    private var nativeTurnJob: Job? = null

    private var activeWebSocket: WebSocket? = null
    private var pcmPlaybackChannel: Channel<PcmChunk>? = null
    private var activeAudioTrack: AudioTrack? = null

    private var speechRecognizer: SpeechRecognizer? = null
    private var textToSpeech: TextToSpeech? = null
    private var isTtsReady = false

    private var previousAudioMode: Int? = null
    private var previousSpeakerphoneOn: Boolean? = null
    private var activeAudioFocusRequest: AudioFocusRequest? = null

    private val userCaptionAccumulator = StringBuilder()
    private val modelCaptionAccumulator = StringBuilder()

    fun hasMicPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
    }

    fun startSession(onMissingApiKey: () -> Unit) {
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
        sessionActive.set(true)
        userCaptionAccumulator.clear()
        modelCaptionAccumulator.clear()

        _state.value = VoiceSessionUiState(
            isOverlayVisible = true,
            engineMode = VoiceEngineMode.GEMINI_LIVE_WS,
            phase = VoicePhase.CONNECTING,
            statusText = "Connecting to Scout Live..."
        )

        connectJob = scope.launch {
            val connectedLive = tryStartGeminiLiveWebSocket(apiKey)
            if (!connectedLive && sessionActive.get()) {
                startNativeSpeechFallbackSession()
            }
        }
    }

    fun stopSession() {
        sessionActive.set(false)
        playbackGeneration.incrementAndGet()

        connectJob?.cancel()
        connectJob = null
        micStreamJob?.cancel()
        micStreamJob = null
        playbackJob?.cancel()
        playbackJob = null
        ttsPulseJob?.cancel()
        ttsPulseJob = null
        nativeTurnJob?.cancel()
        nativeTurnJob = null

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

        scope.launch(Dispatchers.Main.immediate) {
            tearDownNativeSpeechAndTts()
        }

        restoreAudioMode()
        userCaptionAccumulator.clear()
        modelCaptionAccumulator.clear()

        _state.value = VoiceSessionUiState(isOverlayVisible = false)
    }

    fun toggleMute() {
        if (!sessionActive.get()) return
        val nextMuted = !_state.value.isMuted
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
                    "Listening..."
                }
            )
        }

        if (_state.value.engineMode == VoiceEngineMode.NATIVE_SPEECH_FALLBACK) {
            scope.launch(Dispatchers.Main.immediate) {
                if (nextMuted) {
                    runCatching { speechRecognizer?.cancel() }
                } else if (textToSpeech?.isSpeaking != true && nativeTurnJob?.isActive != true) {
                    startNativeListeningTurn()
                }
            }
        }
    }

    /**
     * Tapping the central Live Orb immediately interrupts Scout if speaking (barge-in)
     * or un-mutes / re-arms listening.
     */
    fun onOrbTapped() {
        if (!sessionActive.get()) return
        if (_state.value.isMuted) {
            toggleMute()
            return
        }

        when (_state.value.engineMode) {
            VoiceEngineMode.GEMINI_LIVE_WS -> {
                if (_state.value.phase == VoicePhase.SPEAKING) {
                    interruptLivePlayback()
                    _state.update {
                        it.copy(
                            phase = VoicePhase.LISTENING,
                            statusText = "Interrupted — listening..."
                        )
                    }
                }
            }
            VoiceEngineMode.NATIVE_SPEECH_FALLBACK -> {
                scope.launch(Dispatchers.Main.immediate) {
                    if (textToSpeech?.isSpeaking == true || _state.value.phase == VoicePhase.SPEAKING) {
                        ttsPulseJob?.cancel()
                        runCatching { textToSpeech?.stop() }
                        delay(120)
                        startNativeListeningTurn()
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

    // =========================================================================
    // 1. REAL-TIME GEMINI LIVE WEBSOCKET (`BidiGenerateContent` 16kHz -> 24kHz)
    // =========================================================================

    private suspend fun tryStartGeminiLiveWebSocket(apiKey: String): Boolean {
        val candidateModels = geminiClient.discoverLiveVoiceModels().take(3)
        if (candidateModels.isEmpty()) {
            return false
        }

        for (modelId in candidateModels) {
            if (!sessionActive.get()) return false
            // First try with live audio transcriptions enabled; if rejected with 1007 on an older model, retry plain
            val connectedWithCaptions = attemptSingleLiveModelConnection(
                apiKey = apiKey,
                modelId = modelId,
                includeTranscriptions = true
            )
            if (connectedWithCaptions) return true

            if (!sessionActive.get()) return false
            val connectedPlain = attemptSingleLiveModelConnection(
                apiKey = apiKey,
                modelId = modelId,
                includeTranscriptions = false
            )
            if (connectedPlain) return true
        }
        return false
    }

    private suspend fun attemptSingleLiveModelConnection(
        apiKey: String,
        modelId: String,
        includeTranscriptions: Boolean
    ): Boolean = withContext(Dispatchers.IO) {
        val handshake = CompletableDeferred<Boolean>()
        val encodedKey = URLEncoder.encode(apiKey, "UTF-8")
        val wsUrl =
            "https://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent?key=$encodedKey"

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
                val setupPayload = buildLiveSetupJson(
                    modelId = modelId,
                    includeTranscriptions = includeTranscriptions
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
                webSocket.close(code, reason)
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
        configureVoiceCommunicationAudioMode()
        startLivePcmPlaybackWorker()
        startLiveMicCaptureWorker(ws)

        _state.update {
            it.copy(
                engineMode = VoiceEngineMode.GEMINI_LIVE_WS,
                activeModelLabel = modelId,
                phase = if (it.isMuted) VoicePhase.MUTED else VoicePhase.LISTENING,
                statusText = "Gemini Live connected — speak naturally (Norwegian or English)"
            )
        }
        true
    }

    private fun buildLiveSetupJson(
        modelId: String,
        includeTranscriptions: Boolean
    ): JsonObject = buildJsonObject {
        putJsonObject("setup") {
            put("model", "models/${modelId.removePrefix("models/")}")
            putJsonObject("generationConfig") {
                put("responseModalities", JsonArray(listOf(JsonPrimitive("AUDIO"))))
            }
            putJsonObject("systemInstruction") {
                putJsonArray("parts") {
                    add(buildJsonObject { put("text", ScoutVoiceToolExecutor.LIVE_VOICE_SYSTEM_PROMPT) })
                }
            }
            if (includeTranscriptions) {
                putJsonObject("inputAudioTranscription") {}
                putJsonObject("outputAudioTranscription") {}
            }
            put("tools", ScoutVoiceToolExecutor.buildToolsJsonArray())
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

        if (root.containsKey("error")) {
            if (!handshake.isCompleted) {
                handshake.complete(false)
            }
            return
        }

        root["serverContent"]?.jsonObject?.let { serverContent ->
            val wasInterrupted = serverContent["interrupted"]?.jsonPrimitive?.booleanOrNull == true
            if (wasInterrupted) {
                interruptLivePlayback()
                commitPendingCaptionsToTranscript()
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
                if (chunk.isNotEmpty()) {
                    synchronized(userCaptionAccumulator) {
                        userCaptionAccumulator.append(chunk)
                        val textNow = userCaptionAccumulator.toString().trim()
                        _state.update { it.copy(liveUserCaption = textNow) }
                    }
                }
            }

            val outputTranscriptObj = serverContent["outputTranscription"]?.jsonObject
                ?: serverContent["outputAudioTranscription"]?.jsonObject
            outputTranscriptObj?.get("text")?.jsonPrimitive?.contentOrNull?.let { chunk ->
                if (chunk.isNotEmpty()) {
                    synchronized(modelCaptionAccumulator) {
                        modelCaptionAccumulator.append(chunk)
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
                            pcmPlaybackChannel?.trySend(PcmChunk(generation = gen, bytes = pcmBytes))
                        }
                    }
                } else if (outputTranscriptObj == null) {
                    val isThought = part["thought"]?.toString() == "true"
                    val partText = if (isThought) null else part["text"]?.jsonPrimitive?.contentOrNull
                    if (!partText.isNullOrBlank()) {
                        synchronized(modelCaptionAccumulator) {
                            modelCaptionAccumulator.append(partText)
                            _state.update {
                                it.copy(liveModelCaption = modelCaptionAccumulator.toString().trim())
                            }
                        }
                    }
                }
            }

            val turnComplete = serverContent["turnComplete"]?.jsonPrimitive?.booleanOrNull == true
            if (turnComplete) {
                commitPendingCaptionsToTranscript()
                _state.update { current ->
                    val nextPhase = if (current.isMuted) VoicePhase.MUTED else VoicePhase.LISTENING
                    current.copy(
                        phase = nextPhase,
                        audioLevel = 0.04f,
                        statusText = if (current.isMuted) "Microphone muted" else "Listening..."
                    )
                }
            }
        }

        root["toolCall"]?.jsonObject?.get("functionCalls")?.jsonArray?.let { calls ->
            if (calls.isNotEmpty()) {
                handleLiveToolCalls(webSocket, calls)
            }
        }
    }

    private fun handleLiveToolCalls(webSocket: WebSocket, calls: JsonArray) {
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
        runCatching {
            activeAudioTrack?.pause()
            activeAudioTrack?.flush()
            activeAudioTrack?.play()
        }
    }

    private fun startLivePcmPlaybackWorker() {
        val channel = Channel<PcmChunk>(capacity = Channel.UNLIMITED)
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
                for (chunk in channel) {
                    if (!isActive || !sessionActive.get()) break
                    if (chunk.generation != playbackGeneration.get()) continue

                    val rms = computePcm16RmsNormalized(chunk.bytes, chunk.bytes.size)
                    _state.update { current ->
                        current.copy(
                            phase = VoicePhase.SPEAKING,
                            audioLevel = (0.18f + rms * 0.82f).coerceIn(0.15f, 1f),
                            statusText = "Scout is speaking — speak anytime or tap orb to interrupt"
                        )
                    }
                    track.write(chunk.bytes, 0, chunk.bytes.size)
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

            val recorder = AudioRecord(
                MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                LIVE_INPUT_SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                minBuf * 2
            )

            if (recorder.state != AudioRecord.STATE_INITIALIZED) {
                recorder.release()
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
                    if (snapshot.isMuted) {
                        continue
                    }

                    if (snapshot.phase == VoicePhase.LISTENING) {
                        val micRms = computePcm16RmsNormalized(chunkBuffer, read)
                        _state.update { it.copy(audioLevel = micRms) }
                    }

                    val slice = if (read == chunkBuffer.size) chunkBuffer else chunkBuffer.copyOf(read)
                    val base64Audio = Base64.encodeToString(slice, Base64.NO_WRAP)
                    val frame = """{"realtimeInput":{"mediaChunks":[{"mimeType":"audio/pcm;rate=16000","data":"$base64Audio"}]}}"""
                    if (!webSocket.send(frame)) {
                        break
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

    private fun handleUnexpectedLiveDisconnect(reason: String?) {
        if (!sessionActive.get()) return
        scope.launch(Dispatchers.Main.immediate) {
            micStreamJob?.cancelAndJoin()
            playbackJob?.cancelAndJoin()
            pcmPlaybackChannel?.close()
            pcmPlaybackChannel = null
            activeWebSocket = null
            restoreAudioMode()

            if (sessionActive.get()) {
                startNativeSpeechFallbackSession(fallbackNote = reason)
            }
        }
    }

    // =========================================================================
    // 2. AUTOMATIC ANDROID NATIVE CONTINUOUS VOICE FALLBACK (STT + Tools + TTS)
    // =========================================================================

    private suspend fun startNativeSpeechFallbackSession(fallbackNote: String? = null) =
        withContext(Dispatchers.Main.immediate) {
            if (!sessionActive.get()) return@withContext

            if (!SpeechRecognizer.isRecognitionAvailable(appContext)) {
                _state.update {
                    it.copy(
                        engineMode = VoiceEngineMode.NATIVE_SPEECH_FALLBACK,
                        phase = VoicePhase.ERROR,
                        statusText = "Voice recognition service is unavailable on this device."
                    )
                }
                return@withContext
            }

            val modelLabel = settingsStore.getSnapshot().preferredModel
            _state.update {
                it.copy(
                    engineMode = VoiceEngineMode.NATIVE_SPEECH_FALLBACK,
                    activeModelLabel = modelLabel,
                    phase = if (it.isMuted) VoicePhase.MUTED else VoicePhase.LISTENING,
                    statusText = if (fallbackNote != null) {
                        "Switched to continuous Scout Voice ($modelLabel) — listening..."
                    } else {
                        "Scout Voice active ($modelLabel) — speak naturally"
                    }
                )
            }

            ensureTtsInitialized()
            ensureSpeechRecognizerInitialized()

            if (!_state.value.isMuted) {
                startNativeListeningTurn()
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
        scope.launch(Dispatchers.Main.immediate) {
            if (!sessionActive.get() || _state.value.engineMode != VoiceEngineMode.NATIVE_SPEECH_FALLBACK) {
                return@launch
            }
            delay(220)
            if (!sessionActive.get()) return@launch
            if (_state.value.isMuted) {
                _state.update {
                    it.copy(
                        phase = VoicePhase.MUTED,
                        audioLevel = 0f,
                        statusText = "Microphone muted"
                    )
                }
            } else {
                startNativeListeningTurn()
            }
        }
    }

    private fun ensureSpeechRecognizerInitialized() {
        if (speechRecognizer != null) return
        val recognizer = SpeechRecognizer.createSpeechRecognizer(appContext)
        recognizer.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {
                if (!sessionActive.get() || _state.value.isMuted) return
                _state.update {
                    it.copy(
                        phase = VoicePhase.LISTENING,
                        statusText = "Listening... speak naturally"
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
                    _state.update { it.copy(liveUserCaption = partial) }
                }
            }

            override fun onEvent(eventType: Int, params: Bundle?) {}
        })
        speechRecognizer = recognizer
    }

    private fun startNativeListeningTurn() {
        if (!sessionActive.get() || _state.value.isMuted) return
        ensureSpeechRecognizerInitialized()
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(
                RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                RecognizerIntent.LANGUAGE_MODEL_FREE_FORM
            )
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
        }
        _state.update {
            it.copy(
                phase = VoicePhase.LISTENING,
                liveUserCaption = "",
                statusText = "Listening..."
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
        val tts = textToSpeech
        if (tts == null || !isTtsReady || text.isBlank()) {
            stopSyntheticSpeakingPulseAndResumeListening()
            return
        }
        val preferredLocale = detectSpeechLocale(text)
        val langResult = tts.isLanguageAvailable(preferredLocale)
        if (langResult >= TextToSpeech.LANG_AVAILABLE) {
            tts.language = preferredLocale
        }
        tts.speak(
            text,
            TextToSpeech.QUEUE_FLUSH,
            null,
            "scout_voice_${UUID.randomUUID()}"
        )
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

        private val NORWEGIAN_HINT_REGEX = Regex(
            pattern = """[æøåÆØÅ]|\b(jeg|har|det|ikke|skal|kan|overvåk\w*|varsl\w*|opprett\w*|funn|sjekk\w*|lagr\w*)\b""",
            option = RegexOption.IGNORE_CASE
        )

        fun detectSpeechLocale(text: String): Locale {
            return if (NORWEGIAN_HINT_REGEX.containsMatchIn(text)) {
                Locale.forLanguageTag("nb-NO")
            } else {
                Locale.US
            }
        }

        fun sanitizeForTts(raw: String): String {
            return raw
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
