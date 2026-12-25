# Scout — Custom AI Notifier (Android .apk)

## Project Rules & Stack
- **Language:** 100% English for all UI copy, prompts, code, comments, and docs (translate all Norwegian text from `design_refs/`).
- **Platform & UI:** Native Android (Kotlin, Jetpack Compose, Material 3 Dark Mode, deep slate `#0B1117`/`#121A24` + cyan `#22D3EE` accents).
- **Persistence & Background:** Room (SQLite), DataStore/EncryptedSharedPreferences (API key, global pause, quiet hours, digest time, token counter), WorkManager (`PeriodicWorkRequest`, `NetworkType.CONNECTED`), Android `NotificationChannel` (High priority + Digest).
- **Core Philosophy:** Set-and-forget, silence by default (notify ONLY on genuine updates), minimal API cost (`gemini-2.5-flash` / `gemini-2.5-flash-lite`).
- **APK Signing & Seamless Updates:** Always keep `scout-signing.jks` and `keystore.properties` (both gitignored) in the project root, increment `versionCode` by +1 on every new APK build, and publish new builds to GitHub Releases (`donkeyhigh/NewsScout`) with `[build:<versionCode>]` in the release notes so the in-app updater (`AppUpdateManager`) detects, downloads, and installs updates in one tap.

## Reference Assets (`design_refs/`)
- `icon_lighthouse.jpg`: App icon & brand logo ("Search Lighthouse" #9 Editorial Beam) -> Adaptive Icon (`foreground`, `background`, `monochrome`).
- `ui_updates_findings.jpg` & `ui_overview_feed.jpg`: Findings inbox cards (cyan highlight border, source badge, Open Source, Archive, "Not this" / "Too early" feedback) + bottom Spotlight chat bar.
- `ui_active_watches.jpg`: Active Watchers list (status badge, clean summary, last checked, interval, active toggle, delete, quick filter chips).
- `ui_details_settings.jpg`: Watcher Detail screen (Confirmed-only toggle, One-shot toggle, Frequency selector, Criteria/Sources, Match/Check log, Conversation transcript, bottom command bar + Check Now).

## Data Schema (Room)
1. **Watcher:** `id`, `title`, `summary`, `searchType` (`news`|`marketplace`), `targetUrl`, `checkFrequencyHours`, `criteria`, `noiseThreshold` (`confirmed_only`|`all_relevant`), `mode` (`one_shot`|`continuous`), `isActive`, `createdAt`, `lastCheckedAt`, `lastMatchAt`, `lastError`, `staleMonthsThreshold`, `conversationJson`.
2. **Alert:** `id`, `watcherId`, `title`, `summary`, `sourceUrl`, `sourceName`, `confidence`, `createdAt`, `isRead`, `isArchived`, `feedbackTag` (`not_this`|`too_early`|null), `isPendingDigest`.
3. **SeenItem:** `id`, `watcherId`, `itemHashOrId`, `title`, `url`, `negativeFeedback`, `seenAt` (pass last 5–10 + dismissed feedback into check prompts).
4. **CheckLog:** `id`, `watcherId`, `checkedAt`, `hadUpdate`, `note`, `error`, `tokensUsed`.

## Gemini API Contracts
- `chatTurn(messages)`: Optional multi-turn refinement before saving; user can tap **Save / Done** anytime.
- `compileWatcherFromConversation(messages)`: Strips fluff -> outputs JSON (`title`, `summary`, `search_type`, `target_url`, `check_frequency_hours`, `criteria`, `noise_threshold`, `mode`).
- `checkWatcher(watcher, seenItems, negativeFeedback)`:
  - `news`: Gemini REST API with Google Search grounding (`google_search` tool) relative to `lastCheckedAt`.
  - `marketplace`: Fetch target URL HTML, extract unseen listing IDs/titles/prices, evaluate new items via Gemini.
  - Enforced JSON output: `{"has_update": true, "title": "...", "summary": "...", "url": "...", "confidence": "high"}`.

## Split & Progress Status
- **Done (`Scout 0 - Handover & Design Spec`):** Architecture, DB schema, Gemini contracts, and all 5 visual/icon assets saved to `design_refs/`.
- **Done (`Scout 1 - Core, DB & Gemini Worker` / `SESSION_CORE.md`):** Android Gradle scaffold (`com.scout.notifier`), Room DB + DAOs + `ScoutRepository`, encrypted `SettingsStore`, `MarketplaceExtractor` + `GeminiClient` (chat, compile, Search grounding, 0-token unseen marketplace check), `NotificationHelper`, `WatcherCheckEngine`, `WatcherCheckWorker`, `DigestWorker`, `WorkScheduler`, and `BootReceiver`.
- **Done (`Scout 2 - Compose UI, Icon & APK` / `SESSION_UI.md`):** Material 3 Dark UI (`#0B1117`/`#121A24` + `#22D3EE`), Adaptive Launcher Icon (`foreground`, `background`, `monochrome`) + brand badge from `icon_lighthouse.jpg`, Home feed (`Updates & Findings` + `Active Watches`), multi-turn `SpotlightDock` with instant `Save Watch`, `WatcherDetailScreen`, `SettingsScreen`, unit tests, and signed R8-minified `.apk` (`Scout-v1.0.0.apk`).
- **Done (`Scout 3 - Live Model Failover, Free-Tier Search & In-App GitHub Updater`):** Live `/v1beta/models` catalog + quota failover (`GeminiModelCatalog`), free-tier RSS/DuckDuckGo fallback (`WebSearchRetriever`), and one-tap GitHub Releases APK updater (`AppUpdateManager` + `FileProvider` + `HomeScreen` banner & `SettingsScreen` card) published to `https://github.com/donkeyhigh/NewsScout/releases` (`Scout-v1.3.0.apk`, `versionCode = 6`).
- **Done (`Scout 4 - Gemini Live Voice Assistant`):** Real-time bilateral voice conversation (`ScoutVoiceSessionManager` + `VoiceConversationOverlay`) using Gemini Live WebSocket (`BidiGenerateContent` 16 kHz PCM input with hardware AEC/NS -> 24 kHz PCM output + instant barge-in) with automatic continuous Android Speech/TTS fallback and 8 live Scout voice tools (`ScoutVoiceToolExecutor`) (`Scout-v1.4.0.apk`, `versionCode = 7`).
- **Done (`Scout 5 - 4 Home Screen Widgets & Beaky News RSS/OPML Sync`):** 4 native Android home-screen widgets (`ScoutCompactWidgetProvider` 4×1, `ScoutSpotlightWidgetProvider` 4×2, `ScoutFeedWidgetProvider` 4×3 scrollable inbox, `ScoutWatchersWidgetProvider` 4×2 scrollable status) + external RSS 2.0 & OPML 2.0 integration for Beaky News (`ScoutRssManager`: zero-setup direct watch RSS URLs, `.opml` export/share, and private GitHub Gist auto-synced AI-filtered HTTPS RSS feeds) (`Scout-v1.5.0.apk`, `versionCode = 8`).
- **Done (`Scout 6 - Live Voice VAD, Audio Turn Flush & End-Live Auto-Execution`):** Fixed Gemini Live WebSocket audio streaming (`realtimeInput.audio` + `realtimeInputConfig.automaticActivityDetection` + client-side `VoiceTurnVadTracker` `audioStreamEnd` flush + `PlaybackEvent.TurnFinished` queue sync), added 4.5s stalled-stream WAV audio fallback (`PcmWavEncoder` + `GeminiClient.runVoiceAssistantAudioTurn`), salvaged Android STT partial transcripts on `ERROR_NO_MATCH`, and ensured tapping **End Live** automatically executes any unanswered spoken voice request in the background (`Scout-v1.6.0.apk`, `versionCode = 9`).
- **Done (`Scout 7 - Selectable Voice Language & Auto-Close After Adding Watch`):** Added persistent 9-option spoken language selector (`VoiceLanguageOption`: Auto, Norwegian, English US/UK, Swedish, Danish, German, Spanish, French) right inside `VoiceConversationOverlay` and `SettingsScreen` (driving Live WebSocket `speechConfig`/system prompt, multimodal WAV audio turns, Android STT `EXTRA_LANGUAGE`, and TTS locale), plus automatic Voice shutdown & navigation to `Watches` as soon as a new watch is created (`Scout-v1.7.0.apk`, `versionCode = 10`).
- **Done (`Scout 8 - Strict Voice Language Lock vs. Switchable Auto-Detect`):** Defaulted spoken voice language to locked Norwegian (`nb-NO`) while allowing instant switching to `Auto-detect (Multilingual)` (`auto`) or any specific language in `SettingsScreen` and `VoiceConversationOverlay`; routed fixed language choices through strictly locale-locked Android `SpeechRecognizer` (`EXTRA_LANGUAGE` + `EXTRA_ONLY_RETURN_LANGUAGE_PREFERENCE`), multi-tag Norwegian TTS fallback (`nb-NO`/`no-NO`), and explicit anti-Swedish/Danish Gemini prompts so Norwegian speech is never misrecognized as Swedish (`Scout-v1.8.0.apk`, `versionCode = 11`).
