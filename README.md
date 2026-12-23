# Scout — Silent AI Notifier for Android

Scout is a native Android app (Kotlin + Jetpack Compose + Material 3 Dark) that quietly monitors custom news topics, software releases, and marketplace listings in the background using Google Gemini and WorkManager — notifying you **only** when genuine updates happen.

## Highlights
- **Silence by default:** Set-and-forget watches with `Confirmed Only` and `One-Shot` modes, Quiet Hours, and Daily Digest bundling.
- **Spotlight Watch Builder:** Create or refine watches in natural language or save immediately in one tap.
- **Future-Proof Gemini Engine:** Live `/v1beta/models` catalog discovery, automatic quota failover, and free-tier RSS/web search grounding fallback.
- **One-Tap In-App Updates:** Checks [GitHub Releases](https://github.com/donkeyhigh/NewsScout/releases/latest), downloads new signed `.apk` builds, and installs seamlessly in-place without losing watch data.

## Installing & Updating
1. Download the latest `.apk` from [**Releases**](https://github.com/donkeyhigh/NewsScout/releases/latest) and install it once on your Android device (Android 8.0+).
2. Future releases appear automatically inside Scout (**Home** banner or **Settings → App Updates**) for one-tap in-place installation.
