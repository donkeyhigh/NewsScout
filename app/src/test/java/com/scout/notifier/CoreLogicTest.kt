package com.scout.notifier

import com.scout.notifier.data.db.AlertEntity
import com.scout.notifier.data.db.AlertWithWatcher
import com.scout.notifier.data.db.WatcherEntity
import com.scout.notifier.data.gemini.GeminiModelCatalog
import com.scout.notifier.data.gemini.MarketplaceExtractor
import com.scout.notifier.data.gemini.WebSearchRetriever
import com.scout.notifier.data.prefs.AppSettings
import com.scout.notifier.rss.ScoutRssManager
import com.scout.notifier.update.AppUpdateManager
import com.scout.notifier.util.HashUtils
import com.scout.notifier.voice.GeminiLiveWireProtocol
import com.scout.notifier.voice.PcmWavEncoder
import com.scout.notifier.voice.ScoutVoiceSessionManager
import com.scout.notifier.voice.ScoutVoiceToolExecutor
import com.scout.notifier.voice.VoiceLanguageOption
import com.scout.notifier.voice.VoiceTurnVadTracker
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalTime

class CoreLogicTest {

    @Test
    fun `normalizeUrl strips tracking parameters and normalizes host`() {
        val raw = "https://WWW.Example.com/news/item/?utm_source=twitter&id=42&fbclid=abc123"
        val normalized = HashUtils.normalizeUrl(raw)
        assertEquals("https://example.com/news/item?id=42", normalized)
    }

    @Test
    fun `isWithinQuietHours handles overnight and same-day windows`() {
        val overnight = AppSettings(
            quietHoursEnabled = true,
            quietStartHour = 23,
            quietStartMinute = 0,
            quietEndHour = 7,
            quietEndMinute = 0
        )
        assertTrue(overnight.isWithinQuietHours(LocalTime.of(23, 30)))
        assertTrue(overnight.isWithinQuietHours(LocalTime.of(3, 15)))
        assertFalse(overnight.isWithinQuietHours(LocalTime.of(7, 0)))
        assertFalse(overnight.isWithinQuietHours(LocalTime.of(14, 0)))

        val daytime = AppSettings(
            quietHoursEnabled = true,
            quietStartHour = 9,
            quietStartMinute = 0,
            quietEndHour = 17,
            quietEndMinute = 0
        )
        assertTrue(daytime.isWithinQuietHours(LocalTime.of(12, 0)))
        assertFalse(daytime.isWithinQuietHours(LocalTime.of(20, 0)))
    }

    @Test
    fun `marketplace extractor parses structured article cards and prices`() {
        val sampleHtml = """
            <html>
              <head><title>Marketplace Search</title></head>
              <body>
                <article class="ad-card">
                  <h2><a href="https://market.example.com/ad/998877">MacBook Pro M3 Max 36GB</a></h2>
                  <div class="price">24 500 kr</div>
                  <p>Mint condition with box and receipt</p>
                </article>
                <article class="ad-card">
                  <h2><a href="https://market.example.com/ad/112233">MacBook Air M1</a></h2>
                  <div class="price">6 900 kr</div>
                </article>
              </body>
            </html>
        """.trimIndent()

        val extractor = MarketplaceExtractor()
        val doc = Jsoup.parse(sampleHtml, "https://market.example.com/search")
        val listings = extractor.extractListingsFromDocument(doc, "https://market.example.com/search")

        assertEquals(2, listings.size)
        assertEquals("MacBook Pro M3 Max 36GB", listings[0].title)
        assertNotNull(listings[0].price)
        assertTrue(listings[0].price!!.contains("24 500"))
        assertEquals("https://market.example.com/ad/998877", listings[0].url)
    }

    @Test
    fun `GeminiModelCatalog filters non-text models and ranks modern flash-lite above legacy`() {
        val sampleJson = """
            {
              "models": [
                {
                  "name": "models/gemini-2.5-flash",
                  "displayName": "Gemini 2.5 Flash",
                  "supportedGenerationMethods": ["generateContent"]
                },
                {
                  "name": "models/text-embedding-004",
                  "displayName": "Text Embedding 004",
                  "supportedGenerationMethods": ["embedContent"]
                },
                {
                  "name": "models/gemini-3.5-flash-tts",
                  "displayName": "Gemini TTS",
                  "supportedGenerationMethods": ["generateContent"]
                },
                {
                  "name": "models/gemini-3.8-flash",
                  "displayName": "Gemini 3.8 Flash",
                  "supportedGenerationMethods": ["generateContent", "countTokens"]
                },
                {
                  "name": "models/gemini-3.5-flash-lite",
                  "displayName": "Gemini 3.5 Flash-Lite",
                  "supportedGenerationMethods": ["generateContent", "countTokens"]
                },
                {
                  "name": "models/gemini-3.5-pro",
                  "displayName": "Gemini 3.5 Pro",
                  "supportedGenerationMethods": ["generateContent"]
                }
              ]
            }
        """.trimIndent()

        val ranked = GeminiModelCatalog.parseAndRankModelsResponse(sampleJson)
        val ids = ranked.map { it.id }

        assertFalse(ids.contains("text-embedding-004"))
        assertFalse(ids.contains("gemini-3.5-flash-tts"))
        assertEquals("gemini-3.5-flash-lite", ids.first())
        assertTrue(ids.indexOf("gemini-3.8-flash") < ids.indexOf("gemini-3.5-pro"))
        assertTrue(ids.indexOf("gemini-3.5-pro") < ids.indexOf("gemini-2.5-flash"))
        assertTrue(GeminiModelCatalog.isRetiredLegacyModel("models/gemini-2.5-flash"))
        assertFalse(GeminiModelCatalog.isRetiredLegacyModel("gemini-3.5-flash-lite"))
    }

    @Test
    fun `WebSearchRetriever parses RSS items and unwraps DuckDuckGo results`() {
        val retriever = WebSearchRetriever()
        val rssXml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <rss version="2.0">
              <channel>
                <item>
                  <title>Zelda Ocarina of Time Co-op Mod v2.0 Released - ModNews</title>
                  <link>https://modnews.example.com/oot-coop-v2</link>
                  <pubDate>Thu, 18 Dec 2026 08:30:00 GMT</pubDate>
                  <source url="https://modnews.example.com">ModNews</source>
                  <description>&lt;p&gt;Full multiplayer co-op release is now available on GitHub.&lt;/p&gt;</description>
                </item>
              </channel>
            </rss>
        """.trimIndent()

        val rssItems = retriever.parseRssItems(rssXml, "Google News")
        assertEquals(1, rssItems.size)
        assertEquals("Zelda Ocarina of Time Co-op Mod v2.0 Released", rssItems[0].title)
        assertEquals("ModNews", rssItems[0].sourceName)
        assertEquals("https://modnews.example.com/oot-coop-v2", rssItems[0].url)

        val ddgHtml = """
            <html><body>
              <div class="result">
                <a class="result__a" href="//duckduckgo.com/l/?uddg=https%3A%2F%2Fgithub.com%2Fexample%2Foot-coop">OoT Co-op GitHub Repo</a>
                <a class="result__snippet">Official repository and release builds for Ocarina of Time co-op.</a>
              </div>
            </body></html>
        """.trimIndent()

        val ddgItems = retriever.parseDuckDuckGoHtml(ddgHtml)
        assertEquals(1, ddgItems.size)
        assertEquals("https://github.com/example/oot-coop", ddgItems[0].url)
    }

    @Test
    fun `AppUpdateManager parses GitHub release JSON and compares versions accurately`() {
        val sampleReleaseJson = """
            {
              "tag_name": "v1.3.1",
              "name": "Scout v1.3.1 (Build 7)",
              "draft": false,
              "prerelease": false,
              "html_url": "https://github.com/donkeyhigh/NewsScout/releases/tag/v1.3.1",
              "published_at": "2026-12-24T00:40:00Z",
              "body": "- Added one-tap GitHub in-app APK updater\n- [build:7]",
              "assets": [
                {
                  "name": "notes.txt",
                  "size": 120,
                  "browser_download_url": "https://github.com/donkeyhigh/NewsScout/releases/download/v1.3.1/notes.txt"
                },
                {
                  "name": "Scout-v1.3.1.apk",
                  "size": 9437184,
                  "browser_download_url": "https://github.com/donkeyhigh/NewsScout/releases/download/v1.3.1/Scout-v1.3.1.apk"
                }
              ]
            }
        """.trimIndent()

        val parsed = AppUpdateManager.parseLatestReleaseJson(sampleReleaseJson)
        assertEquals("1.3.1", parsed.versionName)
        assertEquals(7, parsed.remoteVersionCode)
        assertEquals("Scout-v1.3.1.apk", parsed.apkFileName)
        assertEquals(
            "https://github.com/donkeyhigh/NewsScout/releases/download/v1.3.1/Scout-v1.3.1.apk",
            parsed.apkDownloadUrl
        )

        assertTrue(
            AppUpdateManager.isRemoteReleaseNewer(
                currentVersionName = "1.3.0",
                currentVersionCode = 6,
                release = parsed
            )
        )
        assertFalse(
            AppUpdateManager.isRemoteReleaseNewer(
                currentVersionName = "1.3.1",
                currentVersionCode = 7,
                release = parsed
            )
        )
        assertFalse(
            AppUpdateManager.isRemoteReleaseNewer(
                currentVersionName = "1.4.0",
                currentVersionCode = 8,
                release = parsed
            )
        )

        // Semver fallback when no explicit build code is present in release metadata
        val semverOnly = parsed.copy(versionName = "1.10.0", remoteVersionCode = null)
        assertTrue(
            AppUpdateManager.isRemoteReleaseNewer(
                currentVersionName = "1.3.0-debug",
                currentVersionCode = 6,
                release = semverOnly
            )
        )
    }

    @Test
    fun `Live voice catalog discovery, locale detection, and tool schema validation`() {
        val sampleModelsJson = """
            {
              "models": [
                {
                  "name": "models/gemini-3.5-flash-lite",
                  "supportedGenerationMethods": ["generateContent"]
                },
                {
                  "name": "models/gemini-2.0-flash-live-001",
                  "supportedGenerationMethods": ["bidiGenerateContent"]
                },
                {
                  "name": "models/gemini-2.5-flash-native-audio-preview-12-2025",
                  "supportedGenerationMethods": ["bidiGenerateContent"]
                }
              ]
            }
        """.trimIndent()

        val liveModels = GeminiModelCatalog.parseAndRankLiveVoiceModels(sampleModelsJson)
        assertEquals(2, liveModels.size)
        assertEquals("gemini-2.5-flash-native-audio-preview-12-2025", liveModels.first())

        assertEquals(
            "nb-NO",
            ScoutVoiceSessionManager.detectSpeechLocale("Jeg har opprettet overvåkningen for deg.").toLanguageTag()
        )
        assertEquals(
            "en-US",
            ScoutVoiceSessionManager.detectSpeechLocale("Created a new daily watch for GTA 6.").toLanguageTag()
        )
        assertEquals(
            "Done! Check link now.",
            ScoutVoiceSessionManager.sanitizeForTts("**Done!** Check https://example.com/a now.")
        )

        val pcmSilence = ByteArray(64)
        assertEquals(0.03f, ScoutVoiceSessionManager.computePcm16RmsNormalized(pcmSilence, pcmSilence.size))

        val declarations = ScoutVoiceToolExecutor.buildFunctionDeclarations()
        assertEquals(8, declarations.size)
        val firstToolObj = declarations[0].jsonObject
        assertNotNull(firstToolObj["parameters"]?.jsonObject?.get("properties"))
        assertEquals(1, ScoutVoiceToolExecutor.buildToolsJsonArray().jsonArray.size)
    }

    @Test
    fun `ScoutRssManager builds valid RSS 2_0, OPML 2_0, and commit-less Gist raw URLs`() {
        val permanentUrl = ScoutRssManager.normalizePermanentGistRawUrl(
            owner = "",
            gistId = "abc123def456",
            fileName = ScoutRssManager.MASTER_FEED_FILENAME,
            fallbackRawUrl = "https://gist.githubusercontent.com/donkeyhigh/abc123def456/raw/0123456789abcdef0123456789abcdef01234567/scout-ai-findings.xml"
        )
        assertEquals(
            "https://gist.githubusercontent.com/donkeyhigh/abc123def456/raw/scout-ai-findings.xml",
            permanentUrl
        )

        val watcher = WatcherEntity(
            id = 5L,
            title = "GTA 6 PC & Steam",
            summary = "Official PC release date announcement",
            criteria = "Notify me only when Rockstar confirms official PC release date on Steam"
        )
        val directRss = ScoutRssManager.buildDirectWatcherRssUrl(watcher)
        assertTrue(directRss.startsWith("https://news.google.com/rss/search?q="))
        assertTrue(directRss.contains("GTA"))

        val directXmlWatcher = watcher.copy(targetUrl = "https://blog.example.com/feed.xml")
        assertEquals(
            "https://blog.example.com/feed.xml",
            ScoutRssManager.buildDirectWatcherRssUrl(directXmlWatcher)
        )

        val sampleAlert = AlertWithWatcher(
            alert = AlertEntity(
                id = 42L,
                watcherId = 5L,
                title = "Rockstar Announces PC Date <Official & Confirmed>",
                summary = "Confirmed launch window & system specs.",
                sourceUrl = "https://rockstargames.com/newswire/pc",
                sourceName = "Rockstar Newswire",
                createdAt = 1_766_530_000_000L
            ),
            watcherTitle = watcher.title,
            watcherSearchType = "news"
        )

        val rssXml = ScoutRssManager.generateRssXml(
            channelTitle = "Scout — AI Findings",
            channelDescription = "Verified updates",
            selfUrl = permanentUrl,
            items = listOf(sampleAlert),
            prefixWatcherTitle = true,
            generatedAtMillis = 1_766_530_000_000L
        )
        assertTrue(rssXml.contains("<rss version=\"2.0\""))
        assertTrue(rssXml.contains("scout-alert-42"))
        assertTrue(rssXml.contains("&lt;Official &amp; Confirmed&gt;"))
        assertTrue(rssXml.contains("https://rockstargames.com/newswire/pc"))

        val connectedSettings = AppSettings(
            hasGithubGistToken = true,
            rssGistId = "abc123def456",
            rssGistOwner = "donkeyhigh",
            rssGistMasterUrl = permanentUrl
        )
        val opmlXml = ScoutRssManager.generateOpmlXml(
            watchers = listOf(watcher),
            settings = connectedSettings,
            generatedAtMillis = 1_766_530_000_000L
        )
        assertTrue(opmlXml.contains("<opml version=\"2.0\">"))
        assertTrue(opmlXml.contains("xmlUrl=\"https://gist.githubusercontent.com/donkeyhigh/abc123def456/raw/scout-ai-findings.xml\""))
        assertTrue(opmlXml.contains("xmlUrl=\"https://gist.githubusercontent.com/donkeyhigh/abc123def456/raw/scout-watcher-5.xml\""))
    }

    @Test
    fun `VoiceTurnVadTracker commits turn after speech followed by trailing silence and ignores pure silence`() {
        val tracker = VoiceTurnVadTracker(
            silenceCommitThresholdMs = 1_000L,
            minSpeechFramesToArm = 3
        )

        val quietChunk = ByteArray(3_200) // 100ms of zero-amplitude PCM
        repeat(15) {
            assertFalse(tracker.processPcmFrame(quietChunk, quietChunk.size, frameDurationMs = 100L))
        }
        assertFalse(tracker.hasCapturedSpeech)

        // Simulate 400ms (4 chunks) of clear spoken voice (~25% full-scale 16-bit PCM)
        val speechChunk = ByteArray(3_200).also { bytes ->
            val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            for (i in 0 until 1_600) {
                val sample = if (i % 2 == 0) 8_000.toShort() else (-8_000).toShort()
                buf.putShort(sample)
            }
        }
        repeat(4) {
            assertFalse(tracker.processPcmFrame(speechChunk, speechChunk.size, frameDurationMs = 100L))
        }
        assertTrue(tracker.hasCapturedSpeech)

        // Brief 400ms mid-sentence pause followed by another word resets silence timer
        repeat(4) {
            assertFalse(tracker.processPcmFrame(quietChunk, quietChunk.size, frameDurationMs = 100L))
        }
        assertFalse(tracker.processPcmFrame(speechChunk, speechChunk.size, frameDurationMs = 100L))

        // Now user finishes speaking: 900ms of silence should not fire yet, 1000ms (10th frame) MUST fire!
        repeat(9) {
            assertFalse(tracker.processPcmFrame(quietChunk, quietChunk.size, frameDurationMs = 100L))
        }
        assertTrue(tracker.processPcmFrame(quietChunk, quietChunk.size, frameDurationMs = 100L))
        assertTrue(tracker.isTurnCommitted)

        // Resetting for next turn clears state cleanly
        tracker.resetForNextTurn()
        assertFalse(tracker.hasCapturedSpeech)
        assertFalse(tracker.isTurnCommitted)
    }

    @Test
    fun `GeminiLiveWireProtocol uses modern realtimeInput audio schema and PcmWavEncoder writes valid RIFF header`() {
        val audioFrame = GeminiLiveWireProtocol.buildRealtimeAudioFrame("AAAA", sampleRate = 16_000)
        assertTrue(audioFrame.contains("\"audio\":{\"mimeType\":\"audio/pcm;rate=16000\",\"data\":\"AAAA\"}"))
        assertFalse(audioFrame.contains("mediaChunks"))

        val endFrame = GeminiLiveWireProtocol.buildAudioStreamEndFrame()
        assertEquals("{\"realtimeInput\":{\"audioStreamEnd\":true}}", endFrame)

        val setupJson = GeminiLiveWireProtocol.buildSetupJson(
            modelId = "gemini-2.5-flash-native-audio-preview-12-2025",
            includeTranscriptions = true,
            includeVadConfig = true,
            voiceLanguageCode = "nb-NO",
            includeSpeechLanguageConfig = true
        ).toString()
        assertTrue(setupJson.contains("\"realtimeInputConfig\""))
        assertTrue(setupJson.contains("\"END_SENSITIVITY_HIGH\""))
        assertTrue(setupJson.contains("\"languageCode\":\"nb-NO\""))
        assertTrue(setupJson.contains("Norwegian Bokmål (nb-NO)"))

        assertEquals("nb-NO", AppSettings.DEFAULT_VOICE_LANGUAGE)
        assertEquals(VoiceLanguageOption.NORWEGIAN, VoiceLanguageOption.fromCode(AppSettings().voiceLanguageCode))
        assertEquals(VoiceLanguageOption.NORWEGIAN, VoiceLanguageOption.fromCode("nb-no"))
        assertEquals(VoiceLanguageOption.ENGLISH_US, VoiceLanguageOption.fromCode("en-US"))
        assertEquals(VoiceLanguageOption.SWEDISH, VoiceLanguageOption.fromCode("sv-SE"))
        assertEquals(VoiceLanguageOption.AUTO, VoiceLanguageOption.fromCode("auto"))
        assertEquals(VoiceLanguageOption.AUTO, VoiceLanguageOption.fromCode("unknown"))

        assertTrue(ScoutVoiceSessionManager.shouldUseStrictLockedSpeechEngine(VoiceLanguageOption.NORWEGIAN))
        assertTrue(ScoutVoiceSessionManager.shouldUseStrictLockedSpeechEngine(VoiceLanguageOption.ENGLISH_US))
        assertFalse(ScoutVoiceSessionManager.shouldUseStrictLockedSpeechEngine(VoiceLanguageOption.AUTO))

        val noTtsCandidates = ScoutVoiceSessionManager.candidateTtsLocalesFor(VoiceLanguageOption.NORWEGIAN)
            .map { it.toLanguageTag() }
        assertTrue(noTtsCandidates.contains("nb-NO"))
        assertTrue(noTtsCandidates.contains("no-NO"))

        val strictNoPrompt = ScoutVoiceToolExecutor.buildLiveVoiceSystemPrompt("nb-NO")
        assertTrue(strictNoPrompt.contains("STRICT LANGUAGE LOCK: Norwegian Bokmål (nb-NO) ONLY"))
        assertTrue(strictNoPrompt.contains("NEVER reply in Swedish"))

        val autoPrompt = ScoutVoiceToolExecutor.buildLiveVoiceSystemPrompt("auto")
        assertTrue(autoPrompt.contains("AUTO LANGUAGE DETECTION"))

        val rawPcm = ByteArray(640) { (it % 127).toByte() }
        val wav = PcmWavEncoder.encodePcm16MonoToWav(rawPcm, sampleRate = 16_000)
        assertEquals(44 + 640, wav.size)
        assertEquals("RIFF", String(wav, 0, 4, Charsets.US_ASCII))
        assertEquals("WAVE", String(wav, 8, 4, Charsets.US_ASCII))
        assertEquals("data", String(wav, 36, 4, Charsets.US_ASCII))
        val encodedDataSize = ByteBuffer.wrap(wav, 40, 4).order(ByteOrder.LITTLE_ENDIAN).int
        assertEquals(640, encodedDataSize)

        assertEquals(
            "Hei! Overvåkning opprettet.",
            ScoutVoiceSessionManager.sanitizeForTts("<ctrl46>Hei! **Overvåkning** opprettet.")
        )
    }
}
