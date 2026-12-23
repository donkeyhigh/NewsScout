package com.scout.notifier.util

import android.content.ClipboardManager
import android.content.Context
import android.net.Uri

object ApiKeyExtractor {

    // 1. New Google AI Studio / Google Cloud authorization keys ("AQ.", e.g. "AQ.Ab8RN6...", ~53 chars)
    private val AQ_AUTH_KEY_REGEX = Regex("""AQ\.[0-9A-Za-z._\-]{20,160}""")

    // 2. Legacy Google API keys ("AIza...", ~39 chars)
    private val LEGACY_AIZA_KEY_REGEX = Regex("""AIza[0-9A-Za-z_\-]{30,60}""")

    // 3. Explicit .env / config variable assignment regardless of future Google key prefixes
    private val ENV_ASSIGNMENT_REGEX = Regex(
        """(?:GEMINI_API_KEY|GOOGLE_API_KEY|API_KEY)\s*[:=]\s*["']?([A-Za-z0-9._\-]{16,200})["']?""",
        RegexOption.IGNORE_CASE
    )

    // 4. Generic single-token key candidate for explicit manual paste (never blocks new prefixes)
    private val SINGLE_TOKEN_CANDIDATE_REGEX = Regex("""^[A-Za-z0-9._\-]{16,220}$""")

    /**
     * Automatically extracts a recognized Gemini key (`AQ....`, legacy `AIza...`, or `GEMINI_API_KEY=...`)
     * from clipboard text, shared emails/notes, `.env` files, or deep links.
     */
    fun extractGeminiKey(rawText: String?): String? {
        if (rawText.isNullOrBlank()) return null

        AQ_AUTH_KEY_REGEX.find(rawText)?.value?.trim()?.trimEnd('.')?.let {
            if (it.length >= 23) return it
        }

        LEGACY_AIZA_KEY_REGEX.find(rawText)?.value?.trim()?.let {
            return it
        }

        ENV_ASSIGNMENT_REGEX.find(rawText)?.groupValues?.getOrNull(1)?.trim()?.let {
            if (it.isNotEmpty()) return it
        }

        return null
    }

    /**
     * Liberal extraction for explicit user paste / manual input:
     * Prefers structured `AQ.` / `AIza` / `.env` extraction when embedded in surrounding text,
     * otherwise accepts any clean token without client-side prefix rejection.
     */
    fun extractOrAcceptManualKey(rawText: String?): String? {
        if (rawText.isNullOrBlank()) return null
        extractGeminiKey(rawText)?.let { return it }

        val cleaned = rawText.trim().removeSurrounding("\"").removeSurrounding("'").trim()
        if (cleaned.startsWith("http://", ignoreCase = true) ||
            cleaned.startsWith("https://", ignoreCase = true)
        ) {
            return null
        }
        return cleaned.takeIf { SINGLE_TOKEN_CANDIDATE_REGEX.matches(it) }
    }

    /**
     * Reads the current foreground clipboard.
     * @param allowGenericSingleToken When true (explicit user tap on "Paste Clipboard"), accepts any
     *   plausible API key token even if Google changes prefixes again. When false (automatic background
     *   window-focus check), matches `AQ....`, `AIza...`, or `GEMINI_API_KEY=...` so normal copied text
     *   is never mistaken for an API key.
     */
    fun readKeyFromClipboard(
        context: Context,
        allowGenericSingleToken: Boolean = false
    ): String? {
        return runCatching {
            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                ?: return null
            val clip = clipboard.primaryClip ?: return null
            if (clip.itemCount <= 0) return null
            for (i in 0 until clip.itemCount) {
                val item = clip.getItemAt(i)
                val candidates = listOfNotNull(
                    item.text?.toString(),
                    item.coerceToText(context)?.toString()
                )
                for (text in candidates) {
                    val matched = if (allowGenericSingleToken) {
                        extractOrAcceptManualKey(text)
                    } else {
                        extractGeminiKey(text)
                    }
                    if (matched != null) return matched
                }
            }
            null
        }.getOrNull()
    }

    /**
     * Reads text from a picked `.env`, `.txt`, or `.json` file URI and extracts a Gemini API key.
     */
    fun readKeyFromUri(context: Context, uri: Uri): String? {
        return runCatching {
            context.contentResolver.openInputStream(uri)?.use { stream ->
                val bytes = stream.readBytes()
                val cappedText = bytes.decodeToString(
                    startIndex = 0,
                    endIndex = bytes.size.coerceAtMost(65_536),
                    throwOnInvalidSequence = false
                )
                extractOrAcceptManualKey(cappedText)
            }
        }.getOrNull()
    }
}
