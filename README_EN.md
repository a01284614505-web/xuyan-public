# Xuyan RP Play · 续演

An independent native Android AI client based on [RikkaHub](https://github.com/rikkahub/rikkahub) 3.3.1, extending its chat experience into proactive contact, persistent stories, traceable memories and collaborative creation.

[Quick start](docs/quick-start-en.md) · [简体中文](README.md) · [繁體中文](README_ZH_TW.md) · [Releases](https://github.com/a01284614505-web/xuyan-public/releases)

## Additions and extensions to RikkaHub

Built on RikkaHub 3.3.1, the following differences are available in the latest public test build, **4.0 Beta 2 (208, worldbook hotfix)**.

### Proactive assistant and traceable memory

- **From reactive chat to proactive contact:** when authorized everyday chats contain new decisions, progress or to-do items, a dedicated assistant can retrieve related evidence and memories, decide whether contact is worthwhile, and compose a message through its expression model.
- **Scheduling and follow-up:** the assistant can propose timed reminders or companion follow-ups for user approval, with local background execution and separate quiet hours, pause and frequency controls for proactive contact.
- **Traceable memory:** extends upstream file-based memory into categorized records, source evidence, original excerpts, locking and forgetting; an assistant can recall related memories across its authorized conversations.
- **Interpersonal links and relationship graphs:** associate people, relationships and related memories, using local hybrid keyword/semantic retrieval to find material and original excerpts.
- **Ongoing consolidation:** Dreaming produces memory-consolidation drafts with provenance and dedicated companion notes, with memory import/export.

### Independent RP stories and Tavern compatibility

- **Per-chat stories:** adds independent RP sessions to upstream assistant personas and reply branches, recording characters, user data, presets and worldbooks, with preset-preserving character switching, separate saves, greetings and story branches.
- **Character library:** extends basic card import with SillyTavern PNG/JSON batch import, search, favorites, labels, previews and portraits.
- **Tavern presets and worldbooks:** adds Chat Completion prompt assembly by role, position, depth and order; extends worldbook recursion, secondary keywords, priority and budgets, with actual request preview.
- **Macros, variables and story continuity:** supports selected Tavern macros, cross-turn variables and MVU/JSONPatch interfaces, saving and restoring state along selected story branches.
- **Interactive styling:** extends regex into RP styling rules, static HTML/CSS/SVG, selected TavernHelper scripts, interactive choices and story state display.

### Long-form creation and mobile reading

- **Stories and writing together:** adds creating/importing cards in chats, starting independent stories, out-of-character discussion, returned excerpts, manuscript reading and story branches for ongoing long-form work.
- **Reading and glass:** adds two reading layouts alongside the original interface, drawing on ChatGPT and Claude, with independent palettes, wallpapers and reading preferences.
- **Long messages and Markdown:** BetterText v0.1.8 expands collapsible blocks, footnotes, GitHub alerts, Obsidian callouts and VuePress containers, alongside improved narrow-screen composer and long-message reading.

### Developer agents and workspace

- **Main agent and subagent collaboration:** extends upstream agent tools with independent delegated tasks, member model routing, dependency-aware parallel work, progress and result aggregation.
- **Long-task archive:** persists tool results for paged and on-demand retrieval, reducing repeated inclusion of long tool attachments and extending request-budget management.
- **Creative workspace:** extends upstream workspaces with Markdown notebooks, local drafts, offline cache and authorized file access in creative mode.
- **GitHub assistant:** adds device authorization and repository selection for read-only code and issue retrieval, with optional personal tokens.

### Everyday multi-model chat and media

- **More natural exchanges:** extends upstream chat with multi-message replies, bidirectional live interruptions, quoted replies, independent stops, draft recovery and message-version favorites.
- **History and context:** adds source-oriented history retrieval, new branches carrying summaries and extended long-conversation budget management.
- **Media and documents:** expands image/video generation services, document extraction and conversion, optional visual OCR and native Operit chat migration.
- **Upstream multi-provider foundation:** retains RikkaHub's multi-provider chat and model switching, with your choice of OpenAI-compatible, Anthropic and Gemini services and independent assistant settings.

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
