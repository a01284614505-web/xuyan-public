<div align="center">

# 续演 · Xuyan RP Play

基于 [RikkaHub](https://github.com/rikkahub/rikkahub) 3.3.1 独立开发的安卓原生 AI 客户端，融合日常对话、酒馆角色扮演、长期记忆、主动陪伴与多 Agent 协作，可自选模型服务。

[快速上手](docs/quick-start.md) · [English](README_EN.md) · [繁體中文](README_ZH_TW.md) · [版本下载](https://github.com/a01284614505-web/xuyan-public/releases)

</div>

## 功能介绍

以下以最新公开测试版 **4.0 Beta 2（208，世界书热修）** 为参考。

### 日常多模型聊天

- **自选模型**：支持 OpenAI 兼容、Anthropic 和 Gemini 等模型服务，助手可独立配置模型与参数。
- **实时交流**：支持连续回复、实时插话、引用回复、独立停止及草稿恢复。
- **对话管理**：支持消息版本收藏、历史回顾、上下文预算及携带摘要的新分支。

### RP 角色扮演与创作

- **独立故事**：每个会话独立管理角色、预设、世界书及 RP 状态，支持保留预设换角色与独立开档。
- **角色卡库**：支持 SillyTavern PNG/JSON 角色卡批量导入、预览、搜索、收藏、标签、备选开场与角色立绘。
- **酒馆预设与世界书**：支持 Chat Completion 预设、提示词角色与深度顺序、部分宏和变量、世界书常驻/关键词/递归触发与请求预览。
- **美化与互动**：支持正则美化、静态 HTML/CSS/SVG、部分酒馆助手脚本、MVU/JSONPatch 及交互剧情状态栏。
- **长篇创作**：支持场外讨论、内容回填、手稿阅读、故事分支与状态恢复。

### 陪伴与记忆

- **长期记忆**：分类保存、原文溯源、关系图谱、关键词与本地语义混合检索，以及记忆锁定、遗忘和导入导出。
- **Dreaming**：支持记忆整理草稿、来源校验与独立的陪伴手记。
- **主动陪伴**：专属助手可根据授权会话主动联系，支持独立判断/表达模型、勿扰时段、频率与后台任务记录。

### 开发 Agent 与工作区

- **多 Agent 协作**：任务可分配给不同成员，支持独立上下文、模型路由、并行、依赖与结果汇总。
- **工具与工作区**：支持 MCP、Skills、工作区文件访问、Markdown 笔记本、本地草稿及创作模式。
- **工具资料库**：支持工具结果持久保存、分页读取、按需展开附件及请求预算管理。
- **GitHub 助手**：支持设备授权、选定仓库与只读访问，也可使用自有 Token。

### 移动阅读与媒体

- **界面个性化**：原版、书页和玻璃三种布局独立搭配配色与壁纸，优化窄屏布局及输入栏。
- **阅读排版**：BetterText v0.1.8 扩展 Markdown 折叠、脚注、GitHub Alert、Obsidian Callout 与 VuePress 容器。
- **媒体创作**：支持接入兼容服务生成图片和视频，并提供语音服务与文档提取、转换及可选视觉 OCR。
- **历史迁移**：支持 Operit 原生聊天记录导入、备份与恢复。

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
