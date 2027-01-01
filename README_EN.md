# Xuyan RP Play · 续演

An independent native Android AI client based on [RikkaHub](https://github.com/rikkahub/rikkahub) 3.3.1, combining everyday chat, Tavern roleplay, long-term memory, proactive companionship and multi-agent workflows with your choice of model services.

[Quick start](docs/quick-start-en.md) · [简体中文](README.md) · [繁體中文](README_ZH_TW.md) · [Releases](https://github.com/a01284614505-web/xuyan-public/releases)

## Features

The overview describes the latest public test build, **4.0 Beta 2 (208, worldbook hotfix)**.

### Everyday multi-model chat

- **Model choice:** supports OpenAI-compatible, Anthropic and Gemini services, with independent model and parameter settings per assistant.
- **Live conversations:** multiple replies, live interruptions, quoted replies, independent stop controls and draft recovery.
- **Chat management:** message-version favorites, history retrieval, context budgets and new branches carrying a summary.

### RP and creative writing

- **Independent stories:** per-chat characters, presets, worldbooks and RP state, with character switching that preserves presets and separate story saves.
- **Character library:** batch import, preview, search, favorites, labels, alternate greetings and portraits for SillyTavern PNG/JSON character cards.
- **Tavern presets and worldbooks:** Chat Completion presets, role/depth/order controls, selected macros and variables, constant/keyword/recursive worldbook triggers and request previews.
- **Styling and interaction:** regex styling, static HTML/CSS/SVG, selected TavernHelper scripts and MVU/JSONPatch interfaces, plus interactive story status.
- **Long-form writing:** out-of-character discussion, returned story content, manuscript reading, branches and state restoration.

### Companionship and memory

- **Long-term memory:** categorized records, source excerpts, relationship graphs, local hybrid keyword/semantic retrieval, locking, forgetting and import/export.
- **Dreaming:** memory-consolidation drafts, source checks and dedicated companion notes.
- **Proactive companion:** a dedicated assistant can initiate contact from authorized chats, with separate decision/expression models, quiet hours, frequency and background task history.

### Developer agents and workspace

- **Multi-agent collaboration:** separate assignments and contexts, member model routing, parallel work, dependencies and result aggregation.
- **Tools and workspace:** MCP, Skills, workspace file access, Markdown notebooks, local drafts and creative mode.
- **Tool archive:** persistent tool results, paged retrieval, on-demand attachments and request-budget controls.
- **GitHub assistant:** device authorization, selected repositories and read-only access, with optional personal tokens.

### Mobile reading and media

- **Personalized interface:** original, reading and glass layouts with separate palettes and wallpapers, plus improved narrow-screen layout and composer.
- **Reading:** BetterText v0.1.8 expands Markdown with collapsible sections, footnotes, GitHub alerts, Obsidian callouts and VuePress containers.
- **Media creation:** image and video generation through compatible services, voice services, document extraction/conversion and optional visual OCR.
- **Migration:** native Operit chat import, backup and restore.

## Recent updates

### 4.0 Beta 2 (208) · Dec 30, 2026

- Improved RP character switching, preset isolation, independent stories and request assembly, along with TavernHelper bridge and interactive page state handling.
- Added quoted replies, summary branches, deferred long attachments, memory import/export and workspace file links.
- Updated BetterText and improved Markdown and long-message reading.
- Fixed RP regex initialization crashes on Android 10 and saving issues when switching models in ordinary chats.
- **Worldbook hotfix:** fixed recursive-window crashes in the worldbook interface, compatibility report and request assembly, verified by focused regression and the maintainer's physical-device test.

### Earlier versions

| Version | Highlights |
| --- | --- |
| [206 RP preview](https://github.com/a01284614505-web/xuyan-public/releases/tag/rp-play-v3.3.1-206-rp-preview) | Fixed missing multi-provider request prompts; improved card/preset styling and separated reading/glass palettes. |
| [205 stable](docs/release-notes/205.md) | Tool archives, request budgets, RP styling, live interruptions and GitHub device authorization. |
| [204](docs/release-notes/204.md) · [204 release](https://github.com/a01284614505-web/xuyan-public/releases/tag/rp-play-v3.3.1-204-stability) | Dedicated proactive companion, long attachment retrieval, reasoning summaries and experimental foreground GPT-Live voice. |
| [203](docs/release-notes/203.md) | Bidirectional live chat, multiple replies, notebook cache, Tavern/MVU and RP UI. |
| [202](docs/release-notes/202.md) · [201](docs/release-notes/201.md) | Operit migration, proactive companionship, drafts and creative mode. |

[207 historical test release](https://github.com/a01284614505-web/xuyan-public/releases/tag/rp-play-v4.0.0-207-beta.1-test) · [Original 208 test archive](https://github.com/a01284614505-web/xuyan-public/releases/tag/rp-play-v4.0.0-208-beta.2-test) · [All releases](https://github.com/a01284614505-web/xuyan-public/releases)

## Downloads

| Channel | Version | Download |
| --- | --- | --- |
| Stable | 3.3.1 (205) · Dec 26, 2026 | [Download](https://github.com/a01284614505-web/xuyan-public/releases/tag/rp-play-v3.3.1-205-stability) |
| Latest test build | 4.0 Beta 2 (208) · Worldbook hotfix · Dec 30, 2026 | [ARM64 download](https://github.com/a01284614505-web/xuyan-public/releases/tag/rp-play-v4.0.0-208-beta.2-world-hotfix-test) |

Android 8.0 or later; ARM64 suits most phones, and Universal assets cover ARM64 and x86_64 where offered. Package ID: `app.xuyan.rpplay1`. Updates require the same package and signing key; use `SHA256SUMS.txt` to verify file integrity and the [release verification notes](docs/next-release-verification.md) for signing details. A backup is recommended. Public downloads are distributed via GitHub Releases.

[Quick start](docs/quick-start-en.md)

**Internal development:** 210 was a historical signed internal test; 211/212 are subsequent development and verification stages. The public downloads remain 205/208 above.

**Compatibility:** see the corresponding public release and [Tavern runtime notes](docs/rp-tavern-runtime.md) for third-party scripts, complex interactive HTML and older WebView versions.

## Feature and source comparison

[**Feature and source comparison (Markdown · 105 items, Chinese)**](docs/feature-comparison-210.md)

This historical comparison covers public 208 and internal 210/211 records at the time; internal features are distinct from the public release. The public 208 ARM64 APK is 15.60 MiB, with a net 40,149 additional production Kotlin/Java lines compared with RikkaHub 3.3.1. See [208 development comparison](docs/development-comparison-4.0-beta.md) and the [file-by-file diff](docs/development-diff-4.0-beta.tsv).

## Documentation and development

- Help: [Quick start](docs/quick-start-en.md) · [Per-chat RP](docs/rp-lite.md) · [Proactive companion](docs/proactive-companion.md) · [Creative mode](docs/creative-mode.md) · [GitHub assistant](docs/proactive-companion-github.md)
- Compatibility and styling: [Tavern runtime](docs/rp-tavern-runtime.md) · [Native MVU](docs/rp-mvu-native.md) · [RP styling](docs/rp-beautification.md)
- Development: [Repository guidelines](AGENTS.md) · [Build and verification record](docs/ci-workflows/xuyan-205-stability-release.yml) · [Update distribution](docs/update-distribution-interface.md) · [Release verification](docs/next-release-verification.md)

Technology stack: Kotlin, Jetpack Compose / Material 3 Expressive, Koin, Room, DataStore, OkHttp, kotlinx.serialization and QuickJS.

## Credits and license

Xuyan is an independent development of [RikkaHub (rikkahub/rikkahub)](https://github.com/rikkahub/rikkahub), licensed under the [GNU Affero General Public License v3.0 (AGPL-3.0)](LICENSE). Thanks to upstream and component authors; third-party rights, licenses and modifications are described in [NOTICE](NOTICE.md). Tavern and MVU documents reference compatible interfaces; third-party example plugins are not distributed with the app.

[Public source provenance](docs/public-source-provenance.md) · [204 corresponding source](third_party/CORRESPONDING-SOURCE-204.md) · [205 corresponding source](third_party/CORRESPONDING-SOURCE-205.md) · [Security](SECURITY.md) · [Privacy](PRIVACY.md). Please report Xuyan-specific issues in this repository using sanitized logs. The software is provided subject to the license's warranty disclaimer.
