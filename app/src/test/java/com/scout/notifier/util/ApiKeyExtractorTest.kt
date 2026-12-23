package com.scout.notifier.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ApiKeyExtractorTest {

    @Test
    fun extractsNewAqAuthorizationKeyFromPlainAndSharedText() {
        val aqKey = listOf("AQ", "UnitTestSyntheticFixtureKey1234567890abcdefXYZ").joinToString(".")
        assertEquals(aqKey, ApiKeyExtractor.extractGeminiKey("  $aqKey  "))

        val sharedSentence = "My new Google AI Studio auth key is $aqKey. Keep it safe!"
        assertEquals(aqKey, ApiKeyExtractor.extractGeminiKey(sharedSentence))
    }

    @Test
    fun extractsLegacyAiZaKeyForBackwardsCompatibility() {
        val legacyKey = listOf("AI", "zaUnitTestSyntheticFixture1234567890abcdeFG").joinToString("")
        assertEquals(legacyKey, ApiKeyExtractor.extractGeminiKey("  $legacyKey  "))
    }

    @Test
    fun extractsAnyFuturePrefixFromDotEnvAndManualPaste() {
        val futureKey = "GK.FutureFormat_9876543210abcdefghijklmnop"
        val envText = """
            # Google AI Studio credentials
            GEMINI_API_KEY="$futureKey"
        """.trimIndent()
        assertEquals(futureKey, ApiKeyExtractor.extractGeminiKey(envText))
        assertEquals(futureKey, ApiKeyExtractor.extractOrAcceptManualKey(futureKey))
    }

    @Test
    fun rejectsUrlsAndEmptyStrings() {
        assertNull(ApiKeyExtractor.extractGeminiKey(""))
        assertNull(ApiKeyExtractor.extractGeminiKey("https://aistudio.google.com/app/apikey"))
        assertNull(ApiKeyExtractor.extractOrAcceptManualKey("https://aistudio.google.com/app/apikey"))
    }
}
