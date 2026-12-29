# Index

Paths under "Code" are relative to `app/src/main/java/com/scout/notifier/`.

## Documentation
- [README.md](README.md): what Scout is, installation and building. Read when setting up.
- [CLAUDE.md](CLAUDE.md): rules, release steps and architecture. Read before changing anything.
- [CHANGELOG.md](CHANGELOG.md): changes per version. Read when releasing or tracing a change.
- [DECISIONS.md](DECISIONS.md): important choices and why. Read before changing a design.
- [GEMINI.md](GEMINI.md): original Antigravity spec, kept as history. Read for the original intent.
- `design_refs/`: icon and UI mockups. Look here when working on the look of the app.

## Code
- `data/db/`: Room entities, DAOs and database. Relevant for stored data and migrations.
- `data/gemini/`: Gemini calls, model selection, web search and marketplace parsing. Relevant for checks and API errors.
- `data/model/`: watcher type definitions. Relevant when adding a watch type or mode.
- `data/prefs/`: settings and encrypted keys. Relevant for new settings.
- `data/repository/`: access layer over the database. Relevant when the UI or workers need data.
- `di/`: `AppContainer`, manual dependency wiring. Relevant when adding a service.
- `notification/`: notification channels and alerts. Relevant for how the user is notified.
- `rss/`: RSS/OPML export and Gist sync. Relevant for external feed readers.
- `ui/`: Compose screens, components, theme and `ScoutViewModel`. Relevant for anything visible.
- `update/`: in-app updater from GitHub Releases. Relevant when changing releases.
- `util/`: API key extraction and hashing. Relevant for key onboarding and deduplication.
- `voice/`: live voice sessions, tools and audio. Relevant for the voice assistant.
- `widget/`: the four home screen widgets. Relevant for widget layout and refresh.
- `worker/`: background checks, digest and scheduling. Relevant for when and how watches run.
- `app/src/test/`: unit tests. Run after every code change.
