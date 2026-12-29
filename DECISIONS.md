# Decisions

Taken from the Antigravity handover and the code, unless dated.

- **Silence by default:** Scout notifies only about unseen updates that meet the criteria, because noisy alerts get ignored.
- **Public repository:** The in-app updater reads GitHub Releases without a token, so a private repository would break updates.
- **One permanent signing key:** Android only updates an app in place when the signature matches. Losing the key means reinstalling and losing watch data.
- **Search fallback:** Google Search grounding is tried first. Free-tier keys often lack quota for it, so Scout then uses RSS and DuckDuckGo results with a normal Gemini call.
- **No Gemini call without new listings:** Marketplace checks compare listing hashes first, which saves tokens.
- **Voice locked to Norwegian by default:** Gemini Live could mistake Norwegian for Swedish, so a fixed language uses Android speech recognition instead.
- **Machine paths outside git (2026-12-29):** The repository is public, so local paths belong in `CLAUDE.local.md`.
