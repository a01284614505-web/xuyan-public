# 续演 4.0 Beta 2（208 世界书热修）开发对照明细

核对日期：2026-12-30。依据实际 Git 树、GitHub Release 附件和测试日志，不以对话记忆替代源码。续演基于 RikkaHub 3.3.1 独立开发；并非 3.5.0 全量合并，也不将上游已有功能包装为自有首创。主 README 以当前测试候选的功能差异总表为入口。

## 1. 精确版本与复核方式

| 对照对象 | Git 树 / 提交 | 版本用途 |
| --- | --- | --- |
| RikkaHub 3.3.1 | [2435dbdf4690fe26d424b8d1ab778bcde9c6cd75](https://github.com/rikkahub/rikkahub/tree/2435dbdf4690fe26d424b8d1ab778bcde9c6cd75) | 开发基线 |
| RikkaHub 3.5.0 | [94a1c7f2e6b99ed03b3127b3f95956f9409e10ba](https://github.com/rikkahub/rikkahub/tree/94a1c7f2e6b99ed03b3127b3f95956f9409e10ba) | 最新上游参照 |
| 续演 4.0 Beta 1 (207) | `06d43e52177096d7a51cd9accf7d1270eeb38dfc` | 已签名历史测试候选 |
| 续演 4.0 Beta 2 (208) | `4bf1d8b2bb5b9cbbcbf578637bc2763597a99833` | 已签名测试候选 |
| 续演 208 世界书热修 | `aa68ee0ed84b1651e0ed340ed00e8672ebb9f158` | 比修复提交 `da0c14053a249aa067a7572e2071307d8c1b0bde` 只多构建工作流；产品源一致 |

复核命令（两个树已在同一个 Git 对象库中时）：

```sh
git diff --shortstat -M 2435dbd aa68ee0 -- . ':(exclude,glob)**/build/**'
git diff --numstat -M 2435dbd aa68ee0 -- . ':(exclude,glob)**/build/**'
git diff --shortstat -M 94a1c7f aa68ee0 -- . ':(exclude,glob)**/build/**'
```

物理行数口径：Git 追踪的 `*/src/<sourceSet>/{java,kotlin}/**/*.kt` 与 `*.java`，排除 test/androidTest 等测试源集和构建逻辑；以文件实际行数（含空行和注释）统计，不是语句数。Git 加删量包含测试、资源、构建、文档及源码，不是全部业务代码。改名按 Git `-M` 识别；每个变更路径仅统计一次。历史树中的 144 项 `s3/build/` 编译产物（其中 135 项二进制）不计入有效源变更，不应随公开源码分发。

公开对应源码： [207](https://github.com/a01284614505-web/xuyan-public/tree/rp-play-v4.0.0-207-beta.1-test)、[208](https://github.com/a01284614505-web/xuyan-public/tree/rp-play-v4.0.0-208-beta.2-test)、[208 热修](https://github.com/a01284614505-web/xuyan-public/tree/rp-play-v4.0.0-208-beta.2-world-hotfix-test)。公开快照有独立提交号，保留对应源码文件；不会公开私有提交历史。

## 2. 代码数量与分模块变化

| 类别（3.3.1 → 208 热修） | 变更文件数 | 新增行 | 删除行 |
| --- | ---: | ---: | ---: |
| 生产 Kotlin/Java | 386 | 44,784 | 4,635 |
| 测试与测试资源 | 179 | 18,513 | 75 |
| 构建、Gradle、CI | 26 | 2,645 | 106 |
| Android resources | 58 | 985 | 29 |
| App assets | 8 | 650 | 0 |
| 文档 | 83 | 3,150 | 288 |
| 其他（脚本、配置等） | 23 | 2,066 | 16 |
| **不含生成缓存** | **763** | **72,793** | **5,149** |

完整原始树差异（含误纳入构建文件）为 907 文件、+72,803 / −5,149；仅为审计记录。与 RikkaHub 3.5.0 的非生成树差异是 1,075 文件、+100,381 / −26,444；包含上游版本漂移、文档和资源变化，不代表续演在 3.5.0 上又开发了十万行。

| 模块/目录（变化路径） | 文件数 | 新增行 | 删除行 |
| --- | ---: | ---: | ---: |
| app | 555 | 60,202 | 4,331 |
| ai | 61 | 5,051 | 377 |
| docs | 74 | 2,778 | 0 |
| .github | 19 | 2,580 | 48 |
| mediagen | 10 | 654 | 26 |
| document | 9 | 428 | 43 |
| s3（不含 build） | 5 | 11 | 0 |
| tools | 9 | 553 | 0 |
| 根目录 | 8 | 211 | 267 |
| scripts | 4 | 253 | 0 |
| search | 3 | 11 | 9 |
| web-ui | 3 | 18 | 4 |
| gradle | 1 | 1 | 9 |
| qa | 1 | 42 | 0 |
| web | 1 | 0 | 35 |

模块统计按修改后的路径归类；移动的源文件归目标目录，不重计。[公开源码快照逐文件对照 TSV](development-diff-4.0-beta.tsv)提供状态、路径、原路径（改名时）、增删行和模块。公开树包含许可、归属与重建材料，并过滤私库开发记录和缓存；公开快照对上游 3.3.1 实际差异为 799 文件、+78,347 / −7,296，生产 Kotlin/Java 差异与上述内部审计完全相同。

绝对生产 Kotlin/Java 行数：3.3.1 = 150,966；3.5.0 = 162,522；208 热修 = 191,115。续演在 3.3.1 基础上的净增为 40,149 行（+26.59%），与 3.5.0 参照相比多 28,593 行（+17.59%），并不能作为功能质量或性能的独立证明。

## 3. 已核查的功能实现位置与边界

以下路径相对于 208 热修源码树；括号内列出关键文件或测试组，不是只列开发愿望。主 README 总表兼顾用户体验，这里以原码线索补足可复核性。

| 工作项 | 关键源文件或目录 | 已实现的范围/小改动 |
| --- | --- | --- |
| RP 配置隔离与导入 | `app/.../data/rp/RpConfig.kt`、`RpImportPreflight.kt`、`RpCardImporter.kt`、`RpCardLibrary.kt`、`data/model/RpOpening.kt` | 会话快照，错类型/混根/重复 JSON 键预检、卡与预设独立、大卡 PNG 流式导入、开场序号稳定、收藏标签、批量导入、预览和换卡。 |
| 预设请求与宏 | `RpAssembler.kt`、`RpMacroDialect.kt`、`RpPresetMacroState.kt`、`data/ai/ChatRequestFactory.kt` | 角色后置指令和独立开关，真实请求预览，多段宏、局部跨轮变量、重新生成与自动重试区分；未知语义保留诊断。 |
| 世界书 | `RpWorld.kt`、`WorldMatching.kt`、`RpWorldResolver.kt`、`RpWorldEditor.kt` | 命中/深度/递归等兼容子集，导入存储和运行预算分离，常驻/启停、世界书来源归属、百分比/固定预算。热修 `da0c140` 修正同名扩展自递归。 |
| 运行时与酒馆助手 | `data/plugin/TavernHelperPlugin.kt`、`data/rp/RpTavernScripts.kt`、`TavernRuntime.kt`、`TavernPresetBridge.kt`、`TavernPages.kt`、`TavernPageMutation.kt`、`assets/tavern-browser/bootstrap.js` | 内置兼容插件，脚本默认关闭并隔离，局部 Zod/宿主接口、事务与迟到回调拒绝、历史页面只读、页面手势确认、预设变更及选中状态保持。 |
| RP 状态与剧情 | `RpMvu.kt`、`CompactStoryFork.kt`、`RpDiscussion.kt`、`RpDiscussionMessages.kt`、`RpInteractive.kt`、`RpStaticBeauty.kt`、`RpVisualRegex.kt`、`StoryPortrait.kt` | 独立存档变量、压缩前状态、场外讨论、选择发送、候选重生成、局部静态/动态美化和立绘。交互页仍有旧 WebView 就绪超时。 |
| 输入、聊天状态与可靠性 | `ChatInput.kt`、`ChatVM.kt`、`ChatPage.kt`、`ChatList.kt`、`ConversationSession.kt`、`ChatService.kt`、`ConversationRepository.kt`、`ReplyQuote.kt`、`ComposerDraftStore.kt` | 空草稿首次持久化、模型切换读取、保存冲突/旧会话拒绝、取消传播、引用草稿、队列/实时偏好与界面、长回复定位、窄屏长文操作。 |
| Agent 终态与预算 | `ai/.../agent/AgentLoop.kt`、`GenerationTerminal.java`、`DeferredAttachmentContext.kt`、`JsonRequestBody.kt`、`data/ai/tools/DeferredAttachmentTools.kt` | 请求预算与真实回包终态，长附件按需、去重、失败关闭；避免未结束流冒充完整回复。 |
| 子代理 | `data/ai/subagents/SubagentBatch.kt`、`SubagentMembers.kt`、`SubagentTool.kt`、`SubagentSettingsCard.kt` | 独立工作目标和成员模型路由、依赖、并行/取消进度、每批授权；文本为主，成员可显式开启时钟，未实现通用设备/文件工具继承。 |
| 记忆与陪伴 | `MemoryArchive.kt`、`MemoryTransfer.kt`、`MemoryRepository.kt`、`CompanionEvents.kt`、`service/companion/` | 助手级独立记忆备份/恢复、来源和分类、事件驱动陪伴，与已有记忆召回/图谱/整理配合。 |
| 工作区 | `WorkspaceSnapshot.kt`、`WorkspaceLink.java`、`WorkspaceUriHandler.kt`、`WorkspaceViewer.kt`、`ForkCopies.kt` | 文件路径及工作区标识校验、读取快照及限时、远程工作区入口、分支失败清理；不等同于上游云沙箱。 |
| 文档转换和 OCR | `data/plugin/DocumentPlugin.kt`、`DocumentOcr.kt`、`ui/pages/extensions/DocumentPluginUi.kt` | 本地文档提取和预览输出；OCR 需逐文档许可，当前 1–5 页、最多 2 MiB，并检查模型配置未被切换。 |
| Markdown 和显示 | `MarkdownExtensions.kt`、`MarkdownExtensionContent.kt`、`RpReadableContent.kt`、`GlassComposerLayout.kt`、`ReadingTheme.kt`、`gradle/libs.versions.toml` | GitHub/Obsidian/VuePress 样式、折叠块、脚注、长内容与消息渲染、主题/配色与更紧凑布局；BetterText v0.1.8。 |
| 容错配置与更新 | `RetiredProviderCatalog.kt`、`OfficialProviderCatalogTest.kt`、`XuyanUpdateTest.kt`、`XuyanUpdateMirrorTest.kt`、发布工作流 | 去除默认不可删除的第三方推荐服务、保留已配置服务、更新源候选/失败说明与 APK 校验。 |
| 历史能力（205 及以前） | `docs/release-notes/201.md`、`202.md`、`203.md`、`204.md`、`205.md` | 助手人格、记忆证据/图谱、Dreaming、专属陪伴、定时任务、连续回复、实时聊天、Operit 导入、GitHub 及创造模式；可另见[历史对照](https://github.com/a01284614505-web/xuyan-public/blob/main/docs/feature-comparison.md)。 |

## 4. 3.5.0 上游未全部同步的实证

| 能力 | 3.5.0 代码 | 208 检查结果 |
| --- | --- | --- |
| 云沙箱 | `workspace/.../sandbox/SandboxWorkspaceBackend.kt`、E2B API/会话适配 | 上游新增文件在 208 树中不存在。 |
| 多工作区绑定 | `AssistantWorkspaces.kt`、`BoundWorkspaces.kt` | 上游新增文件在 208 树中不存在。现存 WorkspaceRepository 不等同于多工作区。 |
| 自动审批 | `ToolApprovalReviewer.kt` | 上游新增文件在 208 树中不存在。 |
| MCP 服务器 Skills | `McpSkill.kt`、`SkillsTools.kt` | 新的 MCP Skills 类型未同步；基础本地 Skills 保留。 |
| ChatGPT 登录 | `ChatGPTAuth.kt`、`OAuthHttpClient.kt`、`OAuthLoopbackCallbackServer.kt` | 208 对三文件相对 3.3.1 无变更。ChatGPTAuth blob 在基线与 208 同为 `49daa830...`，3.5.0 已变为 `6cec786e...`。 |
| 3.5.0 的其他修复 | `ChatScrollAnchor.kt`、上游 WebView、压缩、OAuth 及长会话新测试等 | 尚未全量同步上游变更；续演有自己的实现和回归，不能声称上游各修复均已移植。 |
| 3.5.0 同类成果 | 引用、长附件懒加载、摘要分支、记忆导入导出、工作区文件入口、BetterText | 208 对应续演实现分别位于第三节源码路径，不宣称数据协议/云端功能完全相同。 |

上游发布记录：[3.3.1](https://github.com/rikkahub/rikkahub/releases/tag/3.3.1)、[3.4.1](https://github.com/rikkahub/rikkahub/releases/tag/3.4.1)、[3.5.0](https://github.com/rikkahub/rikkahub/releases/tag/3.5.0)。

## 5. 安装包精确字节数

| 版本 | ARM64 字节 | Universal 字节 |
| --- | ---: | ---: |
| RikkaHub 3.3.1 | 16,451,069 | — |
| RikkaHub 3.5.0 | 17,614,310 | — |
| 续演 205（稳定） | 15,506,425 | 18,337,533 |
| 续演 206（预览） | 15,662,012 | 18,493,120 |
| 续演 4.0 Beta 1 (207) | 16,198,771 | 19,029,879 |
| 续演 4.0 Beta 2 (208) | 16,354,031 | 19,184,683 |
| 续演 208 世界书热修 | 16,354,599 | — |

同架构 APK 比较，来源为 GitHub Release API 各资产的 `size`，并非本地编译缓存或源码 ZIP。208 热修 SHA256：`0af440b508d4e0896aabb24aa95099fbe42093af51d9e3ac939cf1a6eb046848`。包名 `app.xuyan.rpplay1`、minSdk 26。原签名一致。207–208均属测试候选，205稳定发布不被替换。

## 6. 验收依据

- 208 原候选：构建 run `52692847215`，14 模块 2,029 项 JVM：2,027通过/0失败/2旧跳过；Android 实际回归 run `52687886657` 37/38。WebView83 失败发生在点击前等就绪，非已证实的点击失败根因。热修仅改世界书输入窗口及两个回归用例，不能据此宣称全面解决旧设备问题。
- 208 热修：PR #16；专项 run `52713392123`：RpWorldTest 22、RpPresetTest 8，均通过；签名 run `52718911281` 成功，未重复全量设备测试。保护旧版本，测试机先备份。 维护者复测的旧栈属于原始 208（map ID `8d472f02…`）；热修 DEX 标识为 `49b545f5…`，实际字节码已修正自递归。19:34 确认热修成功，其余真机场景仍需继续验收。
- 209 额外回归 run `52738230302`（同 208 热修产品代码，仅版本、测试、工作流变化）：14 模块 2,031 项 JVM（2,029 通过、0 失败、2 旧跳过），两个新增世界书入口用例通过；同提交 Node 16/16、Chrome 320/341/411/600 与只读场景通过。取消重复构建，Android 仪器测试未完成且签名步骤跳过，没有 209 APK。
- 未实现/计划：完整原生酒馆助手生态、复杂第三方 JS/宏/世界书、扩大子代理工具权限/Termux 兼容、上游沙箱与登录新功能、全面移动端和旧版 Android 体验验证。对照并不是发布完成证明。
