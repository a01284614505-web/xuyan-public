<div align="center">

# 续演 · Xuyan RP Play

基于 [RikkaHub](https://github.com/rikkahub/rikkahub) 3.3.1 独立开发的安卓原生 AI 客户端，把原版聊天延伸为能够主动联系、保留长篇故事、追溯记忆与协作创作的助手。

[快速上手](docs/quick-start.md) · [English](README_EN.md) · [繁體中文](README_ZH_TW.md) · [版本下载](https://github.com/a01284614505-web/xuyan-public/releases)

</div>

## 相比 RikkaHub 的新增与扩展

以 RikkaHub 3.3.1 为开发基线，以下介绍最新公开测试版 **4.0 Beta 2（208，世界书热修）** 中可实际体验的功能差异。

### 主动助手与可追溯记忆

- **从被动对话到主动联系**：授权的其他日常会话出现新决定、事项进展或待办时，专属助手可读取对应证据和相关记忆，由判断模型决定是否值得联系，再由表达模型主动发来消息。
- **定时计划与跟进**：助手可提出定时提醒或陪伴跟进草案，经用户批准后作为本地后台任务执行，主动联系另有免打扰、暂停及频率管理。
- **原文可追溯的记忆**：把原版文件式记忆扩展为分类记录、来源证据、原文回看、锁定和遗忘；在授权范围内，同一助手可从不同对话召回相关记忆。
- **人际关联与关系图谱**：关联人物、关系和相关记忆，通过本地关键词与语义混合检索找到对应资料与原文。
- **持续整理**：Dreaming 生成记忆整理草案、保留来源，并支持专属陪伴手记与记忆导入导出。

### RP 独立故事与酒馆兼容

- **会话级故事**：在原版助手人设和消息分支基础上加入独立 RP 会话，角色、用户资料、预设和世界书各自保存，可保留预设换卡、另开故事、选择开场与故事分支。
- **角色卡库**：将基础卡片导入扩展为 SillyTavern PNG/JSON 批量导入、搜索、收藏、标签、预览及角色立绘。
- **酒馆预设与世界书**：新增 Chat Completion 预设组装，按角色、位置、深度及顺序注入提示词；扩展世界书递归、次关键词、优先级和预算，并可预览实际请求。
- **宏、变量与状态续接**：兼容部分酒馆宏、跨轮变量及 MVU/JSONPatch 接口，按所选剧情分支保存和恢复状态。
- **剧情互动与美化**：扩展正则为 RP 美化规则，支持静态 HTML/CSS/SVG、部分酒馆助手脚本、互动剧情选项和状态展示。

### 长篇创作与移动阅读

- **故事与创作互通**：新增聊天中创作或导入角色卡、开独立故事，以及场外讨论、选段回填、手稿阅读和故事分支，让长篇故事更便于延续与修改。
- **书页与玻璃**：在原版布局基础上新增两种阅读风格，布局参考 ChatGPT 与 Claude，独立调整配色、壁纸与阅读体验。
- **长文与 Markdown**：BetterText v0.1.8 扩展折叠、脚注、GitHub Alert、Obsidian Callout 与 VuePress 容器，优化长消息阅读和窄屏输入栏。

### 开发 Agent 与工作区

- **主 Agent 与子 Agent 分工**：在原版 Agent 工具链基础上增加可分配的独立子任务，按成员模型与任务依赖并行执行，显示进度并汇总结果。
- **长任务资料库**：保存工具结果，支持分页和长附件按需读取，降低长会话重复携带全部工具资料的负担，并扩展请求预算管理。
- **创作工作区**：扩展原版工作区，提供 Markdown 笔记本、本地草稿与离线缓存，以及创作模式中的授权文件访问。
- **GitHub 助手**：新增设备授权、选定仓库与只读读取代码/Issue 等资料，也可使用自有 Token。

### 日常多模型对话与媒体

- **更自然的交流**：在原版聊天基础上扩展连续多条回复、双向实时插话、引用回复、独立停止、草稿恢复和消息版本收藏。
- **历史与上下文**：扩展来源回顾、携带摘要的新分支及长对话预算管理。
- **媒体与文件**：扩展图片/视频生成服务接入、文档提取转换、可选视觉 OCR 和 Operit 原生聊天迁移。
- **原版多模型基础**：保留 RikkaHub 的多服务商对话与模型切换，日常聊天可自选 OpenAI 兼容、Anthropic、Gemini 等服务及助手独立参数。

## 最近更新

### 4.0 Beta 2（208） · 2026-12-30

- 优化 RP 换卡、预设隔离、独立故事及请求组装，改进酒馆助手桥接和交互页面状态。
- 新增引用回复、摘要分支、长附件按需读取、记忆导入导出及工作区文件链接。
- 更新 BetterText，改善 Markdown 与长消息阅读。
- 修复 Android 10 的 RP 正则初始化崩溃和普通聊天切换模型时的保存问题。
- **世界书热修**：修复递归窗口计算造成的世界书界面、兼容报告及请求组装崩溃，经过专项回归与维护者真机验证。

### 历史版本

| 版本 | 主要更新 |
| --- | --- |
| [206 RP 预览](https://github.com/a01284614505-web/xuyan-public/releases/tag/rp-play-v3.3.1-206-rp-preview) | 修复多提供商请求提示词缺失，改进角色卡与预设美化，分离书页/玻璃布局配色。 |
| [205 稳定版](docs/release-notes/205.md) | 工具资料库、请求预算、RP 美化、实时插话与 GitHub 设备授权。 |
| [204](docs/release-notes/204.md) · [204 发行页](https://github.com/a01284614505-web/xuyan-public/releases/tag/rp-play-v3.3.1-204-stability) | 专属主动陪伴、长期资料读取、思维摘要与实验性 GPT-Live 前台语音。 |
| [203](docs/release-notes/203.md) | 双向实时对话、连续回复、笔记本缓存、酒馆/MVU 及 RP 界面。 |
| [202](docs/release-notes/202.md) · [201](docs/release-notes/201.md) | Operit 聊天迁移、主动陪伴、草稿与创作模式。 |

[207 历史测试版](https://github.com/a01284614505-web/xuyan-public/releases/tag/rp-play-v4.0.0-207-beta.1-test) · [208 原始测试版归档](https://github.com/a01284614505-web/xuyan-public/releases/tag/rp-play-v4.0.0-208-beta.2-test) · [全部历史版本](https://github.com/a01284614505-web/xuyan-public/releases)

## 下载与安装

| 渠道 | 版本 | 下载 |
| --- | --- | --- |
| 稳定版 | 3.3.1（205） · 2026-12-26 | [下载](https://github.com/a01284614505-web/xuyan-public/releases/tag/rp-play-v3.3.1-205-stability) |
| 最新测试版 | 4.0 Beta 2（208） · 世界书热修 · 2026-12-30 | [ARM64 下载](https://github.com/a01284614505-web/xuyan-public/releases/tag/rp-play-v4.0.0-208-beta.2-world-hotfix-test) |

Android 8.0 及以上；ARM64 适合多数手机，Universal 资产包含 ARM64 与 x86_64（以各 Release 提供的资产为准）。安装包名 `app.xuyan.rpplay1`，正式包同签名覆盖更新，发行页 `SHA256SUMS.txt` 用于校验文件完整性，签名核验见[发布验证](docs/next-release-verification.md)，建议先备份。GitHub Release 为公开分发入口。

[快速上手](docs/quick-start.md)

**内测记录：** 210 为历史内部签名测试版，211/212 属于后续开发与验证阶段，公开下载以本页 205/208 为准。

**兼容范围：** 酒馆脚本、复杂互动 HTML 与旧版 WebView 的支持以对应公开版本和[兼容说明](docs/rp-tavern-runtime.md)为准。

## 功能及源码对照

[**功能及源码对照（Markdown · 105 项）**](docs/feature-comparison-210.md)

这是包含公开 208 与当时内部 210/211 记录的历史开发对照；内部记录不等同于公开版本。208 的公开 ARM64 安装包为 15.60 MiB，较 RikkaHub 3.3.1 净增加 40,149 行生产 Kotlin/Java 源码，详见[208 开发增量明细](docs/development-comparison-4.0-beta.md)及[逐文件差异](docs/development-diff-4.0-beta.tsv)。

## 文档与开发

- 使用帮助：[快速上手](docs/quick-start.md) · [会话级 RP](docs/rp-lite.md) · [主动陪伴](docs/proactive-companion.md) · [创作模式](docs/creative-mode.md) · [GitHub 助手](docs/proactive-companion-github.md)
- 兼容与美化：[酒馆运行时](docs/rp-tavern-runtime.md) · [原生 MVU](docs/rp-mvu-native.md) · [RP 美化](docs/rp-beautification.md)
- 开发资料：[工程约定](AGENTS.md) · [构建与校验记录](docs/ci-workflows/xuyan-205-stability-release.yml) · [更新分发](docs/update-distribution-interface.md) · [发布验证](docs/next-release-verification.md)

技术栈：Kotlin、Jetpack Compose / Material 3 Expressive、Koin、Room、DataStore、OkHttp、kotlinx.serialization 和 QuickJS。

## 致谢与许可

本项目基于 [RikkaHub（rikkahub/rikkahub）](https://github.com/rikkahub/rikkahub) 独立开发，遵循 [GNU Affero General Public License v3.0（AGPL-3.0）](LICENSE)。感谢上游与各组件作者；第三方权利、许可及修改说明见 [NOTICE](NOTICE.md)。酒馆及 MVU 文档参考兼容接口，第三方示例插件不随应用分发。

[公开源码来源](docs/public-source-provenance.md) · [204 对应源码](third_party/CORRESPONDING-SOURCE-204.md) · [205 对应源码](third_party/CORRESPONDING-SOURCE-205.md) · [安全说明](SECURITY.md) · [隐私说明](PRIVACY.md)。续演相关问题请提交至本仓库，反馈时请使用脱敏日志；软件按许可证免责声明提供。
