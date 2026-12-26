# Xuyan RP Play · 续演

**Conversations that go beyond a question and an answer.**

Xuyan is an independent native Android AI chat client for everyday companionship, long-form writing and immersive roleplay, built on [RikkaHub](https://github.com/rikkahub/rikkahub). Bring your own model provider and define your assistant or character.

[简体中文](README.md) · [繁體中文](README_ZH_TW.md) · [Releases](https://github.com/a01284614505-web/xuyan-public/releases)

## Download

**Current release: 3.3.1 (205).** Download the verified signed APKs and checksum file from [the 205 Release](https://github.com/a01284614505-web/xuyan-public/releases/tag/rp-play-v3.3.1-205-stability). The 204 release is also available. **205 is distributed only through GitHub direct download links, without mirrors; downloads may fail if GitHub or its asset hosts are unreachable.**

- Android 8.0 (API 26) or later. App name: 续演; package: `app.xuyan.rpplay1`.
- Choose ARM64 for most phones; Universal includes ARM64 and x86_64 (not 32-bit ARM).
- Export a local backup before upgrading, and install over the existing RP Play app without uninstalling it. Different packages of earlier Xuyan or upstream RikkaHub do not automatically migrate. Verify the APK using the published SHA256SUMS.

| Version | Highlights | Download / notes |
| --- | --- | --- |
| 3.3.1 (205) · 2026-12-26 | Persistent tool archive, deferred attachments, measured budget, realtime interruptions, rolling summaries, RP styling, glass UI, GitHub device sign-in | [Notes](docs/release-notes/205.md) · [APK download](https://github.com/a01284614505-web/xuyan-public/releases/tag/rp-play-v3.3.1-205-stability) |
| 3.3.1 (204) · 2026-12-25 | Bounded search, one-request approvals, live text/returned reasoning summaries, dedicated companion, experimental persistent reasoning and GPT-Live | [Notes](docs/release-notes/204.md)  · [APK download](https://github.com/a01284614505-web/xuyan-public/releases/tag/rp-play-v3.3.1-204-stability) |
| 3.3.1 (203) · 2026-12-24 | Realtime messaging, per-assistant bubbles, notebook caching, bounded TavernHelper/MVU, refreshed glass and RP UI | [Notes](docs/release-notes/203.md) (historical; APK not migrated) |
| 3.3.1 (202), Dec 23, 2026 | Operit chat import patch | [Notes](docs/release-notes/202.md) (historical; APK not migrated) |
| 3.3.1 (201), Dec 23, 2026 | Proactive companionship, draft recovery, history cleanup, GitHub plugin and creative mode | [Notes](docs/release-notes/201.md) (historical; APK not migrated) |

## 205: A more natural and controlled conversation

- Persistent, bounded tool results with local paged retrieval.
- Last measured context usage, optional strict approvals, and global approval routing.
- Immediate tool-boundary interruptions, rolling public summaries, RP styling and glass UI.
- Device-code authorization before repository selection; public release updates.

[Full bilingual release notes](docs/release-notes/205.md)

## 204: Better conversation, safer requests

- **Bounded search:** Local deterministic source excerpts (no extra AI call); 3/5/10 results, a 1,000-character initial upper bound by default, with 3,000/custom options. Read one result by ID in Unicode-safe pages from a bounded local cache. Total byte limits may shorten previews further; a source URL remains available.
- **One-request approval:** Estimated input threshold 16K/32K/128K/custom (96K default). An oversized foreground request pauses before sending; remove historical searches, completed historical tools, send once if within the declared model context, or cancel. Original local messages remain intact. The estimate is not an account quota.
- **Live text and returned summaries:** Render streaming text and public reasoning summaries progressively. New user messages enter at safe request boundaries without separating a tool call from its result; report actual available usage and response statistics.
- **Dedicated companion:** Explicitly bind an ordinary assistant to a separate persistent conversation, driven by permission-scoped local events such as new facts or decisions. Deduplication, expiry and authorization checks prevent repeated unsolicited requests; without an event, no model request.
- **Experimental persistent reasoning and GPT-Live:** Persistent reasoning is opt-in for explicitly compatible foreground Responses requests; it does not support RP, tools or automatic retries. GPT-Live is a standalone foreground duplex voice call via a trusted self-hosted relay, with its own credentials and no chat-history, memory or tool integration. Real gateways, devices and billing still need verification.
- **GitHub browser authorization:** Project read-only application registration and installation verification, plus manual fine-grained PAT; access remains limited to explicitly authorized repositories.

[Complete bilingual 204 release notes](docs/release-notes/204.md) · [Public-release readiness](docs/public-source-provenance.md)

## Features

- **Multi-provider chat and writing.** Configure OpenAI-, Anthropic- and Google-compatible providers, custom assistants, Markdown, message variants and story branches.
- **Proactive companionship.** Optional scheduled contact and local conversation digests, permission-scoped memory, quiet hours, rate limits, pause and activity log. Background availability depends on Android restrictions; model usage may incur costs.
- **Natural messaging in 203.** Multi-message delivery and realtime mode are per assistant and opt-in. Normally deliver one complete answer; optional multiple bubbles appear individually. Send new messages while the model is working; it can read them at bubble boundaries and choose to continue or wait. Local unsent drafts are not exposed to models. RP multi-message permission is separate and off by default.
- **RP and SillyTavern imports.** Import character-card PNG/JSON or Chat Completion presets, choose openings, configure supported lore entries, and enable RP per conversation. Selecting branches or versions does not mix story state across chats.
- **Bounded TavernHelper scripting and native MVU in 203.** Local script JSON and selected standalone third-party JS/ZIP can be inspected, with explicit enablement per RP chat. Synchronous events, bounded state, read-only messages and native buttons are supported. Static MVU initial variables and selected-tail updates are replayed per branch. Browser DOM, remote imports, Node servers, arbitrary asynchronous code, full Zod/EJS, and many third-party extensions are **not** supported.
- **Notebook cache and draft recovery.** Workspace-scoped cached Markdown with background synchronization and conflict-aware edits; existing cached notes can retain offline drafts. Local message drafts survive process exits. Completed tool/search history can be cleaned separately.
- **Extensions.** A read-only GitHub connector with scoped access; manual PAT support and browser Device Flow with the 204 project-app installation verification; authorizations remain scoped. Opt-in creative mode for a private agent workspace and bounded local Skills/plugins, not arbitrary filesystem or network authority.
- **Own releases.** Xuyan uses its own update integration rather than upstream releases. 205 defaults to the public release source when no preference was saved. For 204 or manually configured sources, select the public repository `a01284614505-web/xuyan-public` without a token in Settings → About → Xuyan app updates. Private source authorization remains a separate option. While the app process is running, optional periodic checks can recommend newer releases. Downloads retain digest, package identity and signing verification. Remote push, background wakeups and mirrors remain future integration work.

## What is different from upstream RikkaHub?

The December 24, 2026 source comparison identifies **46 historical additions or substantive enhancements across six areas**, plus seven 204 stability and interaction enhancements: isolated RP and writing (presets, world books, IF branches, TavernHelper and native MVU); natural dialogue and history management; evidence-based memory, Dreaming and notebooks; proactive companionship and approved background tasks; scoped extensions, Operit import and independent updates; and assistant-centered reading/UI enhancements.

[View the feature comparison](docs/feature-comparison-en.md) · [Detailed matrix (中文)](docs/feature-comparison.md). Inherited multivendor chat, Workspace, Phone Use, Web access, MCP, Skills, Markdown, search and basic character card import remain upstream credits, not original Xuyan features.

## Getting started

1. Install the correct APK. Add your provider using its Base URL, API key and model ID, then select the chat model.
2. Create an assistant and open a normal chat. For RP, open a new blank chat, tap the top-right menu → character/RP settings → import a character card or Chat Completion preset, choose an opening/order, enable RP and save. You do not need to install SillyTavern. Importing does not replace provider credentials.
3. For proactive contact or realtime conversation, open Settings → proactive companion, choose the assistant/models, and enable only the options you need.
4. In 203, import scripts from the RP settings → extensions → Tavern plugin. Review source and compatibility before enabling and saving. An import never runs a script by itself.
5. For Operit 1.12.2 migration (202+), export a small native v2 chat JSON (up to 16 MiB per file), choose Settings → import and backup → local → other apps → Operit chat JSON. Verify imported messages and selected replies before migrating more. Keep the original Operit installation. Credentials, attachments, memory and provider configurations are not transferred.

## Documentation and development

- [RP configuration](docs/rp-lite.md)
- [Companion design](docs/proactive-companion.md) (201 behavior; see 203 notes for updated delivery settings)
- [GitHub authorization](docs/proactive-companion-github.md)
- [Creative mode](docs/creative-mode.md)
- [Bounded Tavern runtime](docs/rp-tavern-runtime.md) and [static native MVU](docs/rp-mvu-native.md)
- [Current UI sync review](docs/ui-upstream-sync-20261224.md)
- [Update distribution interface](docs/update-distribution-interface.md)
- [Release test and signing checklist](docs/next-release-verification.md)

Kotlin, Jetpack Compose, Material 3 Expressive, Koin, Room, DataStore, OkHttp, kotlinx.serialization and QuickJS. Use JDK 21, the repository Gradle wrapper, and Android SDK platform 37.2 with build-tools/NDK/CMake versions specified by the release workflow.

```bash
./gradlew -PxuyanAppId=app.xuyan.rpplay1 :app:assembleGithubDebug
./gradlew -PxuyanAppId=app.xuyan.rpplay1 :app:testGithubDebugUnitTest
```

Release verification additionally includes all 14 JVM modules, schema migration checks, instrumentation compilation and APK signing/metadata verification. Device installation and real model/connector behavior are separate tests. A locally signed APK cannot replace an installed release unless it has the same application ID and certificate. Do not commit keys, tokens, chat data or local configurations.

## Credits and license

Xuyan is an independent fork/development of [RikkaHub (rikkahub/rikkahub)](https://github.com/rikkahub/rikkahub), under [GNU AGPL v3.0](LICENSE). Original upstream resources and work belong to their respective authors. See the repository's component notices and licenses. The Tavern and MVU documents reference the compatible interfaces; no third-party example plugin is bundled.

See [NOTICE](NOTICE.md) for modification dates, upstream and third-party attribution, and the corresponding source. See [source provenance](docs/public-source-provenance.md) for public source provenance; see [205 corresponding source](third_party/CORRESPONDING-SOURCE-205.md) and [204 corresponding source](third_party/CORRESPONDING-SOURCE-204.md). The software is provided subject to the license's warranty disclaimer.

Please report Xuyan-specific issues in this repository, not upstream RikkaHub. Include the version, device/OS, reproduction steps and sanitized logs. Never post chat histories, API keys, tokens, full backups or other private data. See [SECURITY.md](SECURITY.md) and [PRIVACY.md](PRIVACY.md).
