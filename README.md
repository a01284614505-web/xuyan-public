<div align="center">

# 续演 · Xuyan RP Play

**让对话不止于一问一答。**

面向日常 AI 对话、陪伴、沉浸式角色扮演、长篇创作与 Agent 工作流的原生 Android 客户端。自己选择模型、设定助手与角色，建立可以自然延续的对话空间。

[English](README_EN.md) · [繁體中文](README_ZH_TW.md) · [版本记录与下载](https://github.com/a01284614505-web/xuyan-public/releases)

</div>

续演基于 [RikkaHub](https://github.com/rikkahub/rikkahub) 3.3.1 独立开发，感谢原项目及其贡献者提供优秀的多模型对话客户端基础。

## 下载与安装

| 发行渠道 | 版本 | 下载 |
| --- | --- | --- |
| 稳定版 | 3.3.1 (205) · 2026-12-26 | [下载安装](https://github.com/a01284614505-web/xuyan-public/releases/tag/rp-play-v3.3.1-205-stability) |
| 最新测试版 | 4.0 Beta 2 (208) · 世界书热修 · 2026-12-30 | [ARM64 下载](https://github.com/a01284614505-web/xuyan-public/releases/tag/rp-play-v4.0.0-208-beta.2-world-hotfix-test) |

- 支持 Android 8.0 及以上。大多数安卓手机请选择 ARM64；Universal 同时包含 ARM64 和 x86_64。
- 当前通过 GitHub Release 分发，请确保网络可以访问 GitHub 及其附件下载域名。
- 升级前先导出备份，再覆盖安装同包名、同签名的续演 RP Play（`app.xuyan.rpplay1`）。可使用发布页的 `SHA256SUMS.txt` 校验安装包。
- 应用更新入口：设置 → 关于 → 续演应用更新。205 默认使用公开更新源；204 或手动配置过更新源的用户可选择 `a01284614505-web/xuyan-public`。

## 功能介绍

以下功能以最新的 208 世界书热修测试版为准。

### 角色扮演与创作

- **独立故事。** 每个会话可单独设置角色、预设、世界书与 RP 开关；保留预设换角色，或使用相同配置开启新的故事存档。
- **角色卡库。** 支持 SillyTavern PNG/JSON 角色卡、批量导入、搜索、收藏、标签、预览与多开场；可配置角色专属立绘。
- **酒馆预设与世界书。** 支持 Chat Completion 预设、提示词顺序与深度设置、部分跨轮宏变量，以及世界书的触发词、常驻、递归、扫描深度和预算。可预览实际发送的提示词。
- **美化与互动剧情。** 支持导入及编辑正则、静态 HTML/CSS/SVG 排版、酒馆助手兼容脚本、部分 MVU/JSONPatch 与 Zod 接口，以及交互页面中的剧情选项、变量和状态。
- **长篇写作。** 支持场外讨论、选取讨论内容回到故事、拼稿阅读、重新生成、独立故事分支与状态恢复。

### 对话与陪伴

- 支持按助手控制连续多条回复、实时插话、引用回复、独立停止、草稿恢复及消息版本收藏。
- 新增长期记忆分类、来源追踪、记忆图谱、混合召回、锁定与遗忘、Dreaming 定期整理和助手级记忆导入导出。
- 新增专属陪伴助手，根据授权会话中的新消息、进展与待办等事件主动联系；可配置判断模型、表达模型、免打扰、频率和后台任务。
- 支持公开思考摘要的滚动显示、历史回读与仅携带压缩摘要创建分支。

### Agent 与工作区

- 支持多 Agent 协作：主助手可以分配独立任务、选择成员模型、并行处理、跟踪依赖及进度，并汇总结果。
- 新增长工具资料库、附件按需读取和搜索结果分页；支持上下文预算、可选严格审批及跨会话审批入口。
- 新增 Markdown 笔记本、本地草稿、离线缓存、工作区文件入口和创造模式。
- GitHub 插件支持只读仓库访问，通过设备码登录后选择获准仓库，也可使用手动 Token。
- 支持 Operit 聊天记录导入、PDF/DOCX/Markdown/TXT 文本提取与文档转换，以及可选视觉 OCR。

### 界面与阅读

- 提供原版、书页、玻璃三种界面布局，布局与配色独立设置，支持自定义壁纸及文字颜色。
- 优化悬浮工具栏、自动伸缩输入框、窄屏布局和 RP 设置界面。
- 扩展 Markdown 样式，支持 GitHub Alert、Obsidian Callout、VuePress 容器、折叠块及脚注；BetterText 更新至 v0.1.8。

## 最近更新

### 4.0 Beta 2 (208) · 2026-12-30

- 优化 RP 换卡、预设隔离、同配置独立存档和提示词组装。
- 完善酒馆助手桥接与交互页面的状态处理。
- 支持引用消息进行回复、仅携带摘要创建分支。
- 支持长附件按需读取、记忆导入导出及打开消息内的工作区文件。
- 更新 BetterText，改善 Markdown 和长内容阅读。
- 修复 207 在 Android 10 上初始化 RP 正则时的闪退，以及普通聊天切换模型时的保存问题。
- **世界书热修：** 修复打开世界书时的递归闪退，同时修复兼容报告与生成请求的相关计算。已通过专项回归和维护者实机复测。

[208 世界书热修测试版](https://github.com/a01284614505-web/xuyan-public/releases/tag/rp-play-v4.0.0-208-beta.2-world-hotfix-test)

### 3.3.1 (206) · RP 与界面开发预览

- 修复 Responses、Anthropic Messages 和 Gemini 请求中多段系统提示词丢失的问题，保留角色设定、文风约束与预设指令。
- 改善角色卡、预设自带美化规则的导入和显示。
- 将书页、玻璃布局与配色分离，分别保存外观设置。

[206 开发预览](https://github.com/a01284614505-web/xuyan-public/releases/tag/rp-play-v3.3.1-206-rp-preview)

### 3.3.1 (205) · 2026-12-26

- 新增长工具资料库与附件按需回读，支持分页、容量设置及本地清理。
- 优化上下文预算与审批方式，支持按轮授权、RP 独立设置及跨助手确认。
- 改善实时插话、公开思考摘要、RP 排版和玻璃布局。
- GitHub 支持设备码授权后选择仓库，应用更新接入独立公开源。

[完整更新说明](docs/release-notes/205.md) · [下载](https://github.com/a01284614505-web/xuyan-public/releases/tag/rp-play-v3.3.1-205-stability)

### 3.3.1 (204) · 2026-12-25

- 新增搜索结果本地摘录与分页读取、长上下文发送确认。
- 优化实时文字及思考摘要展示。
- 新增专属陪伴助手与事件触发机制。
- 加入实验性持续推理与 GPT-Live 前台语音模式（需兼容服务及可信中继）。

[完整更新说明](docs/release-notes/204.md) · [下载](https://github.com/a01284614505-web/xuyan-public/releases/tag/rp-play-v3.3.1-204-stability)

### 更早的版本

| 版本 | 更新 |
| --- | --- |
| [4.0 Beta 1 (207)](https://github.com/a01284614505-web/xuyan-public/releases/tag/rp-play-v4.0.0-207-beta.1-test) | 4.0 系列历史测试候选，建议试用 208 热修。 |
| [3.3.1 (203) · 2026-12-24](docs/release-notes/203.md) | 双向实时对话、助手级连续回复、笔记本缓存、酒馆助手与 MVU 兼容、RP 界面优化。 |
| [3.3.1 (202) · 2026-12-23](docs/release-notes/202.md) | Operit 聊天记录导入。 |
| [3.3.1 (201) · 2026-12-23](docs/release-notes/201.md) | 主动陪伴、草稿恢复、历史清理、GitHub 插件与创造模式。 |

[全部历史版本](https://github.com/a01284614505-web/xuyan-public/releases) · [208 原始测试版归档](https://github.com/a01284614505-web/xuyan-public/releases/tag/rp-play-v4.0.0-208-beta.2-test)

## 第一次使用

1. 安装 APK，在设置中添加模型供应商，填写 Base URL、API Key 和模型 ID。
2. 新建助手与聊天，选择模型并开始对话。
3. 想体验 RP？进入空白聊天 → 右上角「⋮」→「角色与 RP 设置」，导入角色卡或预设，选择开场、确认条目顺序，开启 RP 并保存。
4. 想尝试主动陪伴？前往「设置 → 主动陪伴」，选择陪伴助手、模型和联系偏好。
5. 想迁移 Operit 聊天？导出原生聊天 JSON（单文件不超过 16 MiB），进入「设置 → 导入与备份 → 本地 → 从其他应用导入」，选择 Operit 聊天记录。

## 开发资料

截至 2026-12-30，相较 RikkaHub 3.3.1，208 热修的生产 Kotlin/Java 代码净增加 **40,149 行**；ARM64 安装包为 **15.60 MiB**。具体源码位置、上游差异、逐文件统计、兼容范围及验收记录均整理在开发文档中。

| 内容 | 文档 |
| --- | --- |
| 功能与源码对照 | [4.0 Beta 开发对照明细](docs/development-comparison-4.0-beta.md) · [逐文件增删清单](docs/development-diff-4.0-beta.tsv) · [历史功能对照](docs/feature-comparison.md) |
| 预设与 RP 配置 | [会话轻量 RP](docs/rp-lite.md) |
| 主动陪伴 | [主动陪伴设计](docs/proactive-companion.md) |
| GitHub 授权 | [GitHub 插件指南](docs/proactive-companion-github.md) |
| 创造模式 | [创造模式](docs/creative-mode.md) |
| 酒馆扩展、MVU | [酒馆运行时](docs/rp-tavern-runtime.md) · [原生静态 MVU](docs/rp-mvu-native.md) |
| 界面设计 | [UI 同步记录](docs/ui-upstream-sync-20261224.md) |
| 更新与验收 | [更新分发接口](docs/update-distribution-interface.md) · [发布验收](docs/next-release-verification.md) |

测试版建议在备份后体验。208 的旧 WebView 互动页及复杂第三方酒馆扩展仍处于兼容验证阶段；完整支持范围及测试结果以开发文档和相应 Release 为准。

## 开发

主要技术栈：Kotlin、Jetpack Compose / Material 3 Expressive、Koin、Room、DataStore、OkHttp、kotlinx.serialization、QuickJS。模块包括 `app`、`ai`、`workspace`、`document`、`ui` 等。

使用 JDK 21、仓库 Gradle Wrapper 与 Android SDK（当前编译平台 Android 37.2；具体 build-tools / NDK / CMake 版本参照相应 GitHub Actions 工作流）。在仓库根目录：

```bash
./gradlew -PxuyanAppId=app.xuyan.rpplay1 :app:assembleGithubDebug
./gradlew -PxuyanAppId=app.xuyan.rpplay1 :app:testGithubDebugUnitTest
```

发布版本需完整 14 模块 JVM 回归、数据库迁移检查、Android 仪器测试编译及 APK 签名/兼容校验，见 [归档构建工作流](docs/ci-workflows/xuyan-205-stability-release.yml)。没有原签名私钥的自行构建不能覆盖已安装的正式签名包；推荐单独测试设备或独立包名构建。不要提交密钥、令牌、聊天数据和本地配置。设备及真实模型服务的验收记录见 [开发对照明细](docs/development-comparison-4.0-beta.md)。

## 与 RikkaHub 原版的功能对照

续演以 RikkaHub 3.3.1 为开发基础，并参考 3.5.0 的最新功能。下表展示截至 **4.0 Beta 2 (208 世界书热修)** 的主要扩展，以及上游已经提供的同类能力。

| 功能 | RikkaHub 原版（3.3.1 / 3.5.0） | 续演新增与改进 |
| --- | --- | --- |
| 角色扮演 | 助手人设、基础角色卡导入 | **会话独立 RP**：角色、预设与故事状态分别保存，普通对话与 RP 记忆隔离。 |
| 角色卡库 | 基础卡片导入 | **角色库管理**：批量导入、搜索、收藏、标签、多开场、保留预设换卡与独立开档。 |
| 酒馆预设 | 自定义提示词与助手设置 | **SillyTavern 预设兼容**：顺序、角色、深度、部分宏与跨轮变量、请求预览。 |
| 世界书 | 助手提示与角色资料 | **世界书引擎**：内嵌与独立世界书、触发词、常驻、递归、深度、优先级及预算设置。 |
| 酒馆助手 | 通用 Agent 与工具 | **酒馆脚本兼容层**：隔离运行、预设读写、部分 Slash 命令和互动按钮。 |
| 互动剧情与 MVU | 模型工具、回复版本 | **剧情状态管理**：部分 MVU、JSONPatch 与 Zod 接口，跨轮变量、HTML 交互及分支状态恢复。 |
| 长篇创作与美化 | Markdown、消息版本、媒体生成 | **创作工具**：场外讨论、选取内容回到故事、拼稿阅读、独立立绘、正则美化及静态 HTML/CSS/SVG。 |
| 对话体验 | 普通流式回复、中断及消息版本 | **实时交流**：助手级连续回复、双向插话、独立停止、草稿恢复和版本化收藏。 |
| 引用与分支 | 3.5.0 支持引用回复、摘要分支 | **引用与故事分支**：结构化引用、仅摘要开档、RP 独立变量检查点及选中版本保留。 |
| 上下文与工具资料 | 搜索、上下文压缩；3.5.0 支持长附件按需读取 | **资料库与预算管理**：持久化工具结果、按编号分页、附件按需回读、跨会话审批及 RP 独立预算。 |
| 长期记忆 | 文件式记忆；3.5.0 支持记忆导入导出 | **结构化记忆**：分类、证据来源、混合召回、图谱、锁定与遗忘、Dreaming、陪伴手记及助手级导入导出。 |
| 主动陪伴 | 普通助手、Agent 工具 | **专属陪伴助手**：事件触发主动联系、独立判断与表达模型、免打扰、限频、定时提醒与后台活动记录。 |
| 多 Agent 协作 | Agent、工作区、MCP 与 Skills | **子代理协作**：任务拆分、独立上下文、成员模型选择、并行与依赖管理、进度、授权和成果汇总。 |
| 工作区与创造模式 | 本地/SSH 工作区、proot、MCP 与 Skills；3.5.0 新增云沙箱 | **创造与笔记工作流**：Markdown 笔记本、离线缓存、授权创造模式、工作区文件入口与 GitHub 只读插件。 |
| 文件与聊天迁移 | 基础文档附件和聊天导入 | **文档与迁移工具**：PDF/DOCX/MD/TXT 提取、DOCX 转换、可选视觉 OCR 及 Operit 原生聊天导入。 |
| 主题与阅读 | Material 3、Markdown、公式；3.5.0 更新 BetterText | **可定制 UI**：原版、书页、玻璃独立布局和配色，壁纸文字对比、伸缩输入框，更多 Markdown 样式。 |
| 模型与更新 | 多供应商模型、自定义配置及上游更新 | **独立版本渠道**：官方直连供应商目录、自定义中转配置、GitHub 更新、稳定/测试分流及 APK 完整性校验。 |
| 可靠性 | 基础会话、数据库及模型接口 | **稳定性改进**：导入预检、会话生命周期、草稿持久化、模型切换、旧请求回调隔离、数据库迁移与窄屏回归。 |

[完整源码对照与数据统计](docs/development-comparison-4.0-beta.md) · [逐文件变更](docs/development-diff-4.0-beta.tsv)

## 致谢与许可

本项目基于 [RikkaHub（rikkahub/rikkahub）](https://github.com/rikkahub/rikkahub)，保留 [GNU Affero General Public License v3.0（AGPL-3.0）](LICENSE)。原始上游资源与贡献归其各自作者；具体组件来源、第三方许可及声明以仓库相关文件为准。角色卡、酒馆助手及 MVU 兼容接口参考见上方文档，不捆绑第三方公开插件样例代码。

本项目的修改、对应源码和第三方归属补充说明见 [NOTICE](NOTICE.md)。历史与 204 对应源码审核说明详见 [源码迁移说明](docs/public-source-provenance.md)。204 和 205 原样分发、对应源码与第三方许可证详见 [204 对应源码](third_party/CORRESPONDING-SOURCE-204.md) 和 [205 对应源码](third_party/CORRESPONDING-SOURCE-205.md)。软件按许可证中的无担保条款提供。

续演的问题请在本仓库提交，不要将本分支特有问题报告给上游 RikkaHub。反馈请注明版本号、设备和系统、复现步骤及已脱敏日志，**不要上传聊天记录、API Key、Token、完整备份或其他个人资料**。安全问题请先阅读 [SECURITY.md](SECURITY.md)，数据处理说明见 [PRIVACY.md](PRIVACY.md)。
