# Xuyan RP Play · 续演

**Conversations that go beyond a question and an answer.**

A native Android AI client for everyday conversations, companionship, immersive roleplay, long-form writing and agent workflows. Choose your own models and define the assistants and characters you want to talk to.

[简体中文](README.md) · [繁體中文](README_ZH_TW.md) · [Releases](https://github.com/a01284614505-web/xuyan-public/releases)

Xuyan is independently developed from [RikkaHub](https://github.com/rikkahub/rikkahub) 3.3.1. Thanks to the upstream project and its contributors.

## Download

| Channel | Version | Download |
| --- | --- | --- |
| Stable | 3.3.1 (205), Dec 26, 2026 | [Release](https://github.com/a01284614505-web/xuyan-public/releases/tag/rp-play-v3.3.1-205-stability) |
| Latest test build | 4.0 Beta 2 (208), worldbook hotfix, Dec 30, 2026 | [ARM64 release](https://github.com/a01284614505-web/xuyan-public/releases/tag/rp-play-v4.0.0-208-beta.2-world-hotfix-test) |

- Android 8.0 or later. ARM64 suits most modern phones; Universal includes ARM64 and x86_64.
- Downloads are distributed via GitHub Release; access to GitHub and its asset hosts is required.
- Export a backup before updating, then install over the existing RP Play app with the same package and signature (`app.xuyan.rpplay1`). Verify downloads with the release's `SHA256SUMS.txt`.
- App updates: Settings → About → Xuyan updates. 205 defaults to the public source; older or manually configured installations can select `a01284614505-web/xuyan-public`.

## Features

Features below describe the 208 worldbook hotfix test build.

### Roleplay and writing

- **Independent stories:** configure characters, presets, worldbooks and RP per conversation; change characters while keeping a preset, or start a separate save with the same settings.
- **Character library:** SillyTavern PNG/JSON imports, batch import, search, favorites, tags, previews, alternate greetings and character portraits.
- **Presets and lore:** Chat Completion presets with ordered and depth-based prompts, supported persistent macros, worldbook triggers, constant entries, recursion, scan depth, budget and request preview.
- **Styling and interactive stories:** imported regex rules with toggles and ordering, static HTML/CSS/SVG, compatible TavernHelper scripts, selected MVU/JSONPatch and Zod interfaces, choices and story state.
- **Long-form creation:** out-of-character discussion, selected content returned to the story, manuscript reading, regeneration, separate branches and state restoration.

### Chat and companionship

- Per-assistant multi-message replies, live interruptions, quoted replies, independent stop controls, draft recovery and versioned favorites.
- Categorized memories with source tracking, graph, hybrid retrieval, locking, forgetting, Dreaming and per-assistant memory import/export.
- A dedicated companion with event-driven outreach from authorized chats, configurable decision and expression models, quiet hours, rate controls and background tasks.
- Rolling public reasoning summaries, history retrieval and branching from a compressed summary.

### Agents and workspace

- Multi-agent task delegation with independent assignments, member model routing, parallel work, dependencies, progress and result aggregation.
- Persistent tool archive, paged search results and on-demand attachments; context budget controls and optional strict, cross-conversation approval.
- Markdown notebooks, local drafts, offline cache, workspace file access and creative mode.
- Read-only GitHub integration with device sign-in and repository selection, plus manual tokens.
- Operit chat import, PDF/DOCX/Markdown/TXT text extraction and document conversion, and optional visual OCR.

### Interface and reading

- Original, reading and glass layouts with independent palettes, custom wallpapers and text contrast.
- Adaptive composer, floating controls, compact screen layouts and RP settings.
- GitHub alerts, Obsidian callouts, VuePress containers, collapsible blocks and footnotes; BetterText v0.1.8.

## Recent updates

### 4.0 Beta 2 (208), Dec 30, 2026

- Improved RP character switching, preset isolation, independent saves and prompt assembly.
- Improved TavernHelper bridge and interactive page state handling.
- Added quoted replies and branching from a conversation summary.
- Added on-demand long attachment reading, memory import/export and workspace file links.
- Updated BetterText and improved Markdown and long-content reading.
- Fixed RP regex initialization crashes on Android 10 and saving issues when switching models in ordinary chats.
- **Worldbook hotfix:** fixed recursive window calculation crashes in the worldbook interface, compatibility report and request assembly. Focused regression tests passed and the maintainer confirmed the fix on a physical device.

[208 worldbook hotfix test release](https://github.com/a01284614505-web/xuyan-public/releases/tag/rp-play-v4.0.0-208-beta.2-world-hotfix-test)

### 3.3.1 (206), RP and UI preview

- Fixed missing system prompts in Responses, Anthropic Messages and Gemini requests, preserving characterization, writing constraints and preset instructions.
- Improved import and rendering of preset and character-card styling rules.
- Separated the reading and glass layouts from their individually saved palettes.

[206 preview](https://github.com/a01284614505-web/xuyan-public/releases/tag/rp-play-v3.3.1-206-rp-preview)

### 3.3.1 (205), Dec 26, 2026

- Added persistent tool archives and on-demand attachment retrieval with paging and configurable storage.
- Improved context budget controls, turn-based approval, independent RP settings and cross-assistant approval.
- Improved live interruptions, public reasoning summaries, RP styling and glass layout.
- Added GitHub device-code authorization with repository selection and a separate public update source.

[Full release notes](docs/release-notes/205.md) · [Download](https://github.com/a01284614505-web/xuyan-public/releases/tag/rp-play-v3.3.1-205-stability)

### 3.3.1 (204), Dec 25, 2026

- Added local search excerpts, paged result retrieval and confirmation for long requests.
- Improved live text and public reasoning summaries.
- Introduced the dedicated event-driven companion.
- Added experimental persistent reasoning and foreground GPT-Live voice mode, requiring compatible services and a trusted relay.

[Full release notes](docs/release-notes/204.md) · [Download](https://github.com/a01284614505-web/xuyan-public/releases/tag/rp-play-v3.3.1-204-stability)

### Earlier versions

| Version | Highlights |
| --- | --- |
| [4.0 Beta 1 (207)](https://github.com/a01284614505-web/xuyan-public/releases/tag/rp-play-v4.0.0-207-beta.1-test) | Historical test candidate; use the 208 hotfix for testing. |
| [3.3.1 (203), Dec 24](docs/release-notes/203.md) | Live messaging, multiple replies per assistant, notebook cache, TavernHelper/MVU compatibility and RP UI. |
| [3.3.1 (202), Dec 23](docs/release-notes/202.md) | Operit chat import. |
| [3.3.1 (201), Dec 23](docs/release-notes/201.md) | Proactive companion, drafts, history cleanup, GitHub and creative mode. |

[All releases](https://github.com/a01284614505-web/xuyan-public/releases) · [Original 208 test archive](https://github.com/a01284614505-web/xuyan-public/releases/tag/rp-play-v4.0.0-208-beta.2-test)

## Getting started

1. Install the APK, add a provider in Settings and enter its Base URL, API key and model ID.
2. Create an assistant and chat, select a model and start talking.
3. For RP, open an empty chat → ⋮ → Character & RP settings; import a card or preset, select the opening, confirm prompt order, enable RP and save.
4. For companionship, go to Settings → Proactive companion and select your assistant, model and preferences.
5. To migrate Operit chats, export its native chat JSON (up to 16 MiB per file) and select Operit chat import under Settings → Import & backup → Local.

## Development notes

As of Dec 30, 2026, the 208 hotfix adds a net **40,149 lines of production Kotlin/Java** compared with RikkaHub 3.3.1. The ARM64 APK is **15.60 MiB**. Source locations, upstream comparisons, compatibility details and verification records are in the linked developer documentation.

| Topic | Documentation |
| --- | --- |
| Source and feature comparison | [4.0 Beta development comparison](docs/development-comparison-4.0-beta.md) · [File-by-file diff](docs/development-diff-4.0-beta.tsv) · [Historical comparison](docs/feature-comparison-en.md) |
| RP setup | [Lightweight RP](docs/rp-lite.md) |
| Companion | [Proactive companion](docs/proactive-companion.md) |
| GitHub | [GitHub plugin](docs/proactive-companion-github.md) |
| Creative mode | [Creative mode](docs/creative-mode.md) |
| Tavern and MVU | [Tavern runtime](docs/rp-tavern-runtime.md) · [Native MVU](docs/rp-mvu-native.md) |
| UI | [UI synchronization](docs/ui-upstream-sync-20261224.md) |
| Releases | [Update distribution](docs/update-distribution-interface.md) · [Release verification](docs/next-release-verification.md) |

Back up before trying test builds. Older WebView interactive pages and complex third-party Tavern extensions remain under compatibility testing. See the corresponding release and developer documentation for details.

## Build

Kotlin, Jetpack Compose / Material 3 Expressive, Koin, Room, DataStore, OkHttp, kotlinx.serialization and QuickJS. Modules include `app`, `ai`, `workspace`, `document` and `ui`.

Use JDK 21, the Gradle wrapper and Android SDK (compile platform Android 37.2; see the relevant CI workflow for toolchain versions).

```bash
./gradlew -PxuyanAppId=app.xuyan.rpplay1 :app:assembleGithubDebug
./gradlew -PxuyanAppId=app.xuyan.rpplay1 :app:testGithubDebugUnitTest
```

See the [archived release workflow](docs/ci-workflows/xuyan-205-stability-release.yml) for verification and signing. Use a separate test device or application ID when building without the original release key. Keep credentials, chat data and local configuration out of the repository.

## Feature comparison with RikkaHub

The [complete 102-item source-based feature comparison in the Chinese README](README.md#与-rikkahub-原版的功能对照) also covers detailed compatibility improvements, import formats, GPT-Live, persistent reasoning, media generation and UI refinements. The following table summarizes the main areas.

Xuyan builds on RikkaHub 3.3.1 and also references 3.5.0. This table summarizes Xuyan's additions and improvements through **4.0 Beta 2 (208 worldbook hotfix)** alongside corresponding upstream features.

| Feature | RikkaHub (3.3.1 / 3.5.0) | Xuyan additions and improvements |
| --- | --- | --- |
| Roleplay | Assistant personas and basic card import | **Per-chat RP:** separate characters, presets and stories, with RP memory isolation. |
| Character library | Basic card import | **Character library:** batch import, search, favorites, tags, alternate greetings, preset-preserving character changes and separate saves. |
| Tavern presets | Custom prompts and assistant settings | **SillyTavern preset compatibility:** ordering, roles, depth, supported macros and persistent variables, and request previews. |
| Worldbooks | Assistant prompts and character data | **Worldbook engine:** embedded and standalone books, triggers, constant entries, recursion, depth, priority and budget. |
| TavernHelper | General agents and tools | **Tavern script compatibility layer:** isolated scripts, preset access, selected Slash commands and interactive buttons. |
| Interactive stories and MVU | Model tools and reply versions | **Story state:** selected MVU, JSONPatch and Zod interfaces, persistent variables, interactive HTML and branch state restoration. |
| Long-form writing and styling | Markdown, reply versions and media generation | **Writing tools:** OOC discussion, selected content returned to the story, manuscript reading, portraits, regex and static HTML/CSS/SVG styling. |
| Chat experience | Streaming replies, cancellation and message versions | **Live communication:** per-assistant multi-message replies, bidirectional interruptions, independent stop controls, drafts and versioned favorites. |
| Quoting and branches | 3.5.0 adds quoting and summary-based branches | **Quoting and story branches:** structured replies, summary-only saves, RP variable checkpoints and selected versions. |
| Context and tool archive | Search and context compression; 3.5.0 reads long attachments on demand | **Archive and budget:** persistent tool results, paged reads, deferred attachments, cross-chat approvals and separate RP budget settings. |
| Long-term memory | File-based memory; 3.5.0 adds import/export | **Structured memory:** categories, evidence, hybrid retrieval, graphs, locking/forgetting, Dreaming, companion notes and per-assistant import/export. |
| Proactive companionship | Ordinary assistants and agent tools | **Dedicated companion:** event-triggered contact, separate decision and expression models, quiet hours, rate limits, reminders and background activity history. |
| Multi-agent collaboration | Agents, workspaces, MCP and Skills | **Subagents:** task delegation, independent context, member model routing, parallel work, dependencies, progress, approvals and aggregation. |
| Workspace and creative mode | Local/SSH workspaces, proot, MCP and Skills; 3.5.0 adds cloud sandboxes | **Creative workflow:** Markdown notebooks, offline cache, authorized creative mode, workspace file access and read-only GitHub. |
| Documents and migration | Basic document attachments and chat import | **Document and migration tools:** PDF/DOCX/MD/TXT extraction, DOCX conversion, optional visual OCR and native Operit chat import. |
| Themes and reading | Material 3, Markdown and math; 3.5.0 updates BetterText | **Custom UI:** original, reading and glass layouts with independent palettes, wallpaper contrast, adaptive composer and additional Markdown styling. |
| Models and updates | Multiple providers, custom configuration and upstream updates | **Independent releases:** official direct provider catalog, custom gateways, GitHub updates, stable/test channels and APK verification. |
| Reliability | Core chat, database and provider interfaces | **Reliability improvements:** import preflight, session lifecycle, draft persistence, model switching, stale callback isolation, database migrations and narrow-screen regression coverage. |

[Detailed source comparison and statistics](docs/development-comparison-4.0-beta.md) · [File-by-file diff](docs/development-diff-4.0-beta.tsv)

## Credits and license

Xuyan is an independent fork/development of [RikkaHub (rikkahub/rikkahub)](https://github.com/rikkahub/rikkahub), under [GNU AGPL v3.0](LICENSE). Original upstream resources and work belong to their respective authors. See the repository's component notices and licenses. The Tavern and MVU documents reference the compatible interfaces; no third-party example plugin is bundled.

See [NOTICE](NOTICE.md) for modification dates, upstream and third-party attribution, and the corresponding source. See [source provenance](docs/public-source-provenance.md) for public source provenance; see [205 corresponding source](third_party/CORRESPONDING-SOURCE-205.md) and [204 corresponding source](third_party/CORRESPONDING-SOURCE-204.md). The software is provided subject to the license's warranty disclaimer.

Please report Xuyan-specific issues in this repository, not upstream RikkaHub. Include the version, device/OS, reproduction steps and sanitized logs. Never post chat histories, API keys, tokens, full backups or other private data. See [SECURITY.md](SECURITY.md) and [PRIVACY.md](PRIVACY.md).
