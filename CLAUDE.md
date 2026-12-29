# CLAUDE.md: Scout (Android AI notifier)

Read [INDEX.md](INDEX.md) first and open only the parts you need. Machine-specific paths live in `CLAUDE.local.md` (gitignored).

## 1. Project Snapshot
- **Repository:** `https://github.com/donkeyhigh/NewsScout`. It must stay public: the in-app updater reads its releases without a token.
- **Latest release:** v1.8.0 (`versionCode = 11`). See [CHANGELOG.md](CHANGELOG.md).
- **Stack:** `com.scout.notifier` (debug suffix `.debug`), `minSdk = 26`, `targetSdk = 35`, `compileSdk = 35`, Kotlin, Jetpack Compose, Material 3, KSP, Room, WorkManager, OkHttp, Jsoup, Kotlinx Serialization.
- **Origin:** Built in Antigravity up to v1.8.0, then continued in Claude Code. Do not edit the old Antigravity copy. `GEMINI.md` is its original spec; this file wins where they differ.

## 2. Rules & Conventions
1. **Language Policy:** Keep **100% English** for all UI copy, code, comments, database/watcher titles & criteria, and docs (the `design_refs/` mockups contain Norwegian text; translate it). *(Exception: the user chats in Norwegian, and the Voice Assistant speaks/listens in the user's selected `VoiceLanguageOption`, defaulting to locked Norwegian `nb-NO`, while still writing compiled watch `title` and `criteria` in clear English.)*
2. **Design & Philosophy:**
   - **Silence by default / Set-and-forget:** Notify ONLY on genuine unseen updates that satisfy criteria (`Confirmed Only` & `One-Shot` toggles, Quiet Hours, Daily Digest bundling, 0-token unseen marketplace fast-path).
   - **Material 3 Dark Palette:** Deep slate backgrounds `#0B1117` / `#121A24`, cyan `#22D3EE` accents, Adaptive Launcher Icon (`foreground`, `background`, `monochrome`) derived from `design_refs/icon_lighthouse.jpg`.
3. **Git Workflow:** Never work directly on `main`. Use one branch per task and short, single-line imperative commit messages. Merge to `main` only when the user asks.
4. **Secrets:** Never commit `scout-signing.jks`, `keystore.properties`, `local.properties` or API keys.
5. **Signing (CRITICAL):** Never delete or regenerate `scout-signing.jks` or `keystore.properties`. Every release must use this keystore, or Android refuses to update the installed app in place.
6. **Database (CRITICAL):** `ScoutDatabase` uses `fallbackToDestructiveMigration()`. Raising `version` without a Room `Migration` deletes all watches and findings on update, so always add a migration with a schema change.

## 3. Build, Test & Release (Windows)
`JAVA_HOME` (JDK 21) and `ANDROID_HOME` are set per machine in `CLAUDE.local.md`. If `PATH` contains a stray `"`, Gradle's test worker fails with `ClassNotFoundException`, so strip it first.

```powershell
$env:PATH = "$env:JAVA_HOME\bin;" + $env:PATH.Replace('"', '')
.\gradlew.bat testDebugUnitTest assembleRelease
```

Release only when the user asks:
1. Raise `versionCode` by 1 (next is `12`) and `versionName` in `app/build.gradle.kts`, and update `CHANGELOG.md`.
2. Run the build above, then copy `app\build\outputs\apk\release\app-release.apk` to the release folder in `CLAUDE.local.md` as `Scout-v<versionName>.apk`.
3. Publish it with `[build:<versionCode>]` in the notes, which the in-app updater uses to compare builds:

```powershell
gh release create v<versionName> <path-to-apk> --repo donkeyhigh/NewsScout --title "Scout v<versionName> (Build <versionCode>)" --notes "Summary`n`n[build:<versionCode>]"
```

## 4. Architecture & Complete File Map (`app/src/main/java/com/scout/notifier/`)

### A. Data Layer (`data/`)
- `db/Entities.kt`, `db/Daos.kt`, `db/ScoutDatabase.kt`:
  - `WatcherEntity`: `id`, `title`, `summary`, `searchType` (`news`|`marketplace`), `targetUrl`, `checkFrequencyHours`, `criteria`, `noiseThreshold` (`confirmed_only`|`all_relevant`), `mode` (`one_shot`|`continuous`), `isActive`, `createdAt`, `lastCheckedAt`, `lastMatchAt`, `lastError`, `staleMonthsThreshold`, `conversationJson`.
  - `AlertEntity`: `id`, `watcherId`, `title`, `summary`, `sourceUrl`, `sourceName`, `confidence`, `createdAt`, `isRead`, `isArchived`, `feedbackTag` (`not_this`|`too_early`|null), `isPendingDigest`.
  - `SeenItemEntity`: Deduplication hashes + negative feedback memory injected into check prompts.
  - `CheckLogEntity`: Timestamped audit trail + token telemetry per check.
- `prefs/SettingsStore.kt`:
  - `DataStore` (`scout_settings`) for pause, quiet hours, digest schedule, cached live Gemini model catalog, auto-select model toggle, token counters, RSS Gist metadata, and `voiceLanguageCode` (defaults to `"nb-NO"`).
  - `EncryptedSharedPreferences` (`scout_secure_secrets`, AES256-GCM) for `gemini_api_key` and `github_gist_token`.
- `repository/ScoutRepository.kt`: Clean reactive `Flow` + suspend facade over Room DAOs and JSON conversation serialization.

### B. Gemini AI, Dynamic Model Failover & Search (`data/gemini/`)
- `GeminiModelCatalog.kt`: Queries `/v1beta/models`, filters out non-text/TTS/embedding models, ranks modern `flash-lite` / `flash` models above retired legacy models (e.g. `gemini-2.5-flash`), and discovers `bidiGenerateContent`-capable Live Voice models.
- `GeminiClient.kt`:
  - Supports both standard Google AI Studio keys (`AIza...`) and Vertex AI Express keys (`AQ....`).
  - `verifyApiKey`, `fetchAvailableModels`, `testModelAvailability`.
  - `chatTurn` & `compileWatcherFromConversation` (strict JSON schema output).
  - `checkWatcher`: Tries native `google_search` grounding first for `news`; if the key is on AI Studio Free Tier with 0 tool quota (HTTP 400/403/404/429), transparently switches to `WebSearchRetriever` + standard Gemini JSON evaluation. For `marketplace`, uses `MarketplaceExtractor` and skips Gemini (0 tokens) if no unseen listing hashes exist.
  - `runVoiceAssistantTurn` (text + 8 tools) & `runVoiceAssistantAudioTurn` (multimodal `audio/wav` + 8 tools).
- `WebSearchRetriever.kt`: Zero-quota live news/web retriever (Google News RSS, Bing News RSS, DuckDuckGo HTML unwrap).
- `MarketplaceExtractor.kt`: JSON-LD + semantic DOM card/price extractor via Jsoup.

### C. Background Workers & Notifications (`worker/`, `notification/`)
- `WatcherCheckEngine.kt`, `WatcherCheckWorker.kt`, `DigestWorker.kt`, `WorkScheduler.kt`, `BootReceiver.kt`: Periodic WorkManager sweep (`NetworkType.CONNECTED`), due-time filtering, one-shot auto-pause on match, quiet-hours deferral, and boot rescheduling.
- `NotificationHelper.kt`: High-priority Instant Alerts channel + low-noise Daily Digest channel.

### D. Live Voice Assistant (`voice/`)
- `VoiceAudioUtils.kt`:
  - `VoiceLanguageOption`: 9 selectable options (`AUTO` `"auto"`, `NORWEGIAN` `"nb-NO"`, `ENGLISH_US`, `ENGLISH_GB`, `SWEDISH`, `DANISH`, `GERMAN`, `SPANISH`, `FRENCH`).
  - `VoiceTurnVadTracker`: Adaptive noise-floor RMS VAD for 16 kHz PCM chunks.
  - `PcmWavEncoder`: 44-byte RIFF/WAVE wrapper for 16 kHz mono 16-bit PCM.
  - `GeminiLiveWireProtocol`: Modern `BidiGenerateContent` `realtimeInput.audio` + `audioStreamEnd` + `realtimeInputConfig.automaticActivityDetection`.
- `ScoutVoiceSessionManager.kt`:
  - **Strict Language Lock Mode (`option.isStrictLock == true`, default `nb-NO`):** Routes directly to strictly locale-locked Android `SpeechRecognizer` (`EXTRA_LANGUAGE`, `EXTRA_LANGUAGE_PREFERENCE`, `EXTRA_ONLY_RETURN_LANGUAGE_PREFERENCE = true`) + Gemini tool-calling + multi-tag TTS (`nb-NO`/`no-NO`) so Norwegian is never misrecognized as Swedish by Gemini Live's language-agnostic audio transcriber.
  - **Multilingual Auto Mode (`option == AUTO`):** Connects to Gemini Live WebSocket (16 kHz PCM mic with hardware AEC/NS -> 24 kHz PCM `AudioTrack` output + instant orb-tap barge-in + 4.5s stalled-turn WAV fallback), falling back to native STT/TTS if WebSocket is unavailable.
  - **Hot-Swap & Lifecycle:** Supports live mid-session language switching, auto-closes Voice and navigates to `Watches` once a new watch is created, and preserves/executes any unanswered spoken utterance in the background when the user taps **End Live**.
- `ScoutVoiceTools.kt`: 8 live tools (`create_watch`, `get_recent_findings`, `list_watches`, `update_watch`, `set_watch_active`, `delete_watch`, `trigger_watch_check`, `mark_findings_read`) + strict anti-Swedish/Danish prompt guardrails.

### E. Home Widgets, External RSS/OPML & In-App Updater (`widget/`, `rss/`, `update/`)
- `ScoutWidgetProviders.kt`, `ScoutWidgetServices.kt`, `ScoutWidgetUpdater.kt`: 4 home-screen widgets (`4×1` Compact Bar, `4×2` Spotlight Card, `4×3` Scrollable Findings Feed, `4×2` Scrollable Active Watches).
- `ScoutRssManager.kt`: Generates RSS 2.0 & OPML 2.0 for external readers (e.g. Beaky News) — supports both zero-setup direct watch RSS feeds and auto-synced private GitHub Gist AI-filtered feeds (`scout-ai-findings.xml` + per-watch feeds using commit-less permanent raw URLs).
- `AppUpdateManager.kt`: Checks `donkeyhigh/NewsScout/releases/latest`, downloads signed APKs with progress, handles `REQUEST_INSTALL_PACKAGES` permission resume on window focus, and launches Android package installer via `FileProvider`.

### F. Jetpack Compose UI (`ui/`)
- `MainActivity.kt`, `ScoutApp.kt`, `di/AppContainer.kt`, `ScoutViewModel.kt`
- `screens/HomeScreen.kt`: Findings inbox cards (source badge, Open Source, Archive, `"Not this"` / `"Too early"` negative-feedback training), Active Watches tab with filter chips, top update banner, and bottom `SpotlightDock`.
- `screens/WatcherDetailScreen.kt`: Confirmed-only & One-shot toggles, frequency chips, criteria/URL editor, Check Now, check/match timeline, conversation history, and bottom AI refinement command bar.
- `screens/SettingsScreen.kt`: In-app updater card, automatic clipboard/file/share API key onboarding (`ApiKeySetupComponents.kt` + `ApiKeyExtractor.kt`), live Gemini model selector with 1-tap quota probe, Voice language selector (`LOCKED` / `AUTO`), Beaky News RSS/Gist/OPML & Widgets card, Notifications/Quiet Hours/Digest pickers, and token telemetry.
- `components/SpotlightDock.kt` & `components/VoiceConversationOverlay.kt`: Multi-turn watch builder with instant `Save Watch` + full-screen animated Gemini Live Voice orb overlay.
