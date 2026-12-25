package com.scout.notifier.voice

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sqrt
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/**
 * Adaptive client-side Voice Activity Detection (VAD) tracker for 16 kHz mono 16-bit PCM chunks.
 * Detects when the user has genuinely spoken and then paused, allowing Scout to flush
 * `audioStreamEnd` reliably even in rooms with ambient background noise.
 */
class VoiceTurnVadTracker(
    private val silenceCommitThresholdMs: Long = 1_050L,
    private val minSpeechFramesToArm: Int = 3
) {
    private var noiseFloor: Float = 0.005f
    private var speechFrameCount: Int = 0
    private var trailingSilenceMs: Long = 0L
    private var serverCaptionObserved: Boolean = false
    private var turnCommitted: Boolean = false

    val hasCapturedSpeech: Boolean
        get() = speechFrameCount >= minSpeechFramesToArm || serverCaptionObserved

    val isTurnCommitted: Boolean
        get() = turnCommitted

    fun onServerInputCaptionObserved() {
        if (!turnCommitted) {
            serverCaptionObserved = true
            trailingSilenceMs = 0L
        }
    }

    /**
     * Evaluates one PCM frame and returns `true` once when the user has spoken and then paused
     * for at least [silenceCommitThresholdMs].
     */
    fun processPcmFrame(
        pcmBytes: ByteArray,
        byteCount: Int,
        frameDurationMs: Long = 100L
    ): Boolean {
        if (turnCommitted || byteCount <= 0) return false

        val rawRms = computeRawPcm16Rms(pcmBytes, byteCount)
        val dynamicThreshold = maxOf(noiseFloor * 2.35f, MIN_RAW_SPEECH_RMS)
        val isSpeech = rawRms >= dynamicThreshold

        if (isSpeech) {
            speechFrameCount++
            trailingSilenceMs = 0L
        } else {
            // Adapt ambient noise floor slowly only during quiet frames
            noiseFloor = (noiseFloor * 0.92f + rawRms * 0.08f).coerceIn(0.002f, 0.065f)
            if (hasCapturedSpeech) {
                trailingSilenceMs += frameDurationMs.coerceAtLeast(10L)
                if (trailingSilenceMs >= silenceCommitThresholdMs) {
                    turnCommitted = true
                    return true
                }
            }
        }
        return false
    }

    fun markCommittedManually(): Boolean {
        if (turnCommitted || !hasCapturedSpeech) return false
        turnCommitted = true
        return true
    }

    fun resetForNextTurn() {
        speechFrameCount = 0
        trailingSilenceMs = 0L
        serverCaptionObserved = false
        turnCommitted = false
    }

    companion object {
        const val MIN_RAW_SPEECH_RMS = 0.0115f

        fun computeRawPcm16Rms(pcmBytes: ByteArray, byteCount: Int): Float {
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
            return sqrt(sumSquares / sampleCount).toFloat()
        }
    }
}

object PcmWavEncoder {

    /**
     * Wraps raw 16-bit little-endian mono PCM bytes in a standard 44-byte RIFF/WAVE header
     * so `generateContent` can process captured spoken audio directly (`audio/wav`).
     */
    fun encodePcm16MonoToWav(
        pcmBytes: ByteArray,
        sampleRate: Int = ScoutVoiceSessionManager.LIVE_INPUT_SAMPLE_RATE
    ): ByteArray {
        val channels = 1
        val bitsPerSample = 16
        val byteRate = sampleRate * channels * (bitsPerSample / 8)
        val blockAlign = (channels * (bitsPerSample / 8)).toShort()
        val dataSize = pcmBytes.size
        val riffChunkSize = 36 + dataSize

        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put('R'.code.toByte())
            put('I'.code.toByte())
            put('F'.code.toByte())
            put('F'.code.toByte())
            putInt(riffChunkSize)
            put('W'.code.toByte())
            put('A'.code.toByte())
            put('V'.code.toByte())
            put('E'.code.toByte())
            put('f'.code.toByte())
            put('m'.code.toByte())
            put('t'.code.toByte())
            put(' '.code.toByte())
            putInt(16) // PCM fmt chunk size
            putShort(1) // AudioFormat = 1 (Linear PCM)
            putShort(channels.toShort())
            putInt(sampleRate)
            putInt(byteRate)
            putShort(blockAlign)
            putShort(bitsPerSample.toShort())
            put('d'.code.toByte())
            put('a'.code.toByte())
            put('t'.code.toByte())
            put('a'.code.toByte())
            putInt(dataSize)
        }.array()

        val out = ByteArrayOutputStream(44 + dataSize)
        out.write(header)
        out.write(pcmBytes)
        return out.toByteArray()
    }
}

enum class VoiceLanguageOption(
    val code: String,
    val shortBadge: String,
    val label: String,
    val englishLanguageName: String,
    val bcp47Tag: String?
) {
    AUTO("auto", "Auto", "Auto-detect (Multilingual)", "the exact language the user speaks", null),
    NORWEGIAN("nb-NO", "NO", "Norwegian (Norsk)", "Norwegian (Bokmål)", "nb-NO"),
    ENGLISH_US("en-US", "EN", "English (US)", "English", "en-US"),
    ENGLISH_GB("en-GB", "UK", "English (UK)", "English (UK)", "en-GB"),
    SWEDISH("sv-SE", "SV", "Swedish (Svenska)", "Swedish", "sv-SE"),
    DANISH("da-DK", "DA", "Danish (Dansk)", "Danish", "da-DK"),
    GERMAN("de-DE", "DE", "German (Deutsch)", "German", "de-DE"),
    SPANISH("es-ES", "ES", "Spanish (Español)", "Spanish", "es-ES"),
    FRENCH("fr-FR", "FR", "French (Français)", "French", "fr-FR");

    val isStrictLock: Boolean
        get() = bcp47Tag != null

    val modeSubtitle: String
        get() = if (isStrictLock) {
            "Strict language lock ($code)"
        } else {
            "Multilingual Gemini Live"
        }

    companion object {
        fun fromCode(code: String?): VoiceLanguageOption {
            val clean = code?.trim().orEmpty()
            return entries.firstOrNull { it.code.equals(clean, ignoreCase = true) } ?: AUTO
        }
    }
}

object GeminiLiveWireProtocol {

    fun buildSetupJson(
        modelId: String,
        includeTranscriptions: Boolean,
        includeVadConfig: Boolean,
        voiceLanguageCode: String = "auto",
        includeSpeechLanguageConfig: Boolean = false
    ): JsonObject = buildJsonObject {
        val langOption = VoiceLanguageOption.fromCode(voiceLanguageCode)
        putJsonObject("setup") {
            put("model", "models/${modelId.removePrefix("models/")}")
            putJsonObject("generationConfig") {
                put("responseModalities", JsonArray(listOf(JsonPrimitive("AUDIO"))))
                if (includeSpeechLanguageConfig && langOption.bcp47Tag != null) {
                    putJsonObject("speechConfig") {
                        put("languageCode", langOption.bcp47Tag)
                    }
                }
            }
            putJsonObject("systemInstruction") {
                putJsonArray("parts") {
                    add(
                        buildJsonObject {
                            put(
                                "text",
                                ScoutVoiceToolExecutor.buildLiveVoiceSystemPrompt(langOption.code)
                            )
                        }
                    )
                }
            }
            if (includeVadConfig) {
                putJsonObject("realtimeInputConfig") {
                    putJsonObject("automaticActivityDetection") {
                        put("disabled", false)
                        put("prefixPaddingMs", 200)
                        put("silenceDurationMs", 550)
                        put("startOfSpeechSensitivity", "START_SENSITIVITY_HIGH")
                        put("endOfSpeechSensitivity", "END_SENSITIVITY_HIGH")
                    }
                }
            }
            if (includeTranscriptions) {
                putJsonObject("inputAudioTranscription") {}
                putJsonObject("outputAudioTranscription") {}
            }
            put("tools", ScoutVoiceToolExecutor.buildToolsJsonArray())
        }
    }

    /**
     * Modern non-deprecated `BidiGenerateContent` realtime audio frame (`realtimeInput.audio`).
     */
    fun buildRealtimeAudioFrame(base64Pcm: String, sampleRate: Int = 16_000): String {
        return """{"realtimeInput":{"audio":{"mimeType":"audio/pcm;rate=$sampleRate","data":"$base64Pcm"}}}"""
    }

    /**
     * Flushes Gemini Live's server-side VAD audio buffer when user speech pauses or mutes.
     */
    fun buildAudioStreamEndFrame(): String {
        return """{"realtimeInput":{"audioStreamEnd":true}}"""
    }
}
