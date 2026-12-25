# Phase 2 chat 交付记录

本地分支 phase2/chat，接手基线 20ee7c0 的未提交改动后继续完成。原会话记录保留在会话上下文中，当前 checkout 的 docs / .handoff 中未发现独立 phase2 chat 日志。启动时已经执行 git status、checkout 内临时文件写入及删除，并输出 PHASE2_WORKSPACE_OK。

用户最后指令将本轮验收收敛为最小静态核验。以下“继承”和“实现”均为源码层面的结论，运行效果待后续构建与真机验收。

## 已实现

| 编号 | 本轮交付 | 关键证据 |
|---|---|---|
| B02 / 结构化 AI 配置 | 默认关闭的模型辅助配置开关。启用后只读发现当前默认聊天模型及最多 50 个已配置候选，返回限时草案 ID。模型只提交草案 ID。审批卡片展示当前模型、目标模型、提供商与连接主机。 | SettingModelPage.kt、ModelConfigurationTools.kt、ChatToolFactory.kt |
| B02 / 结构化 AI 配置 | 本机点击批准生成一次性票据，经原 ChatService 审批入口核对会话、工具调用和草案。审批成功后执行固定连接探测，收到非空正文且设置仍匹配时才更新默认聊天模型。 | ModelConfigurationToolStep.kt → ChatService.handleToolApproval → ModelConfigurationTools.acceptApproval / apply |
| B02 / 结构化 AI 配置 | 设置页可撤权及撤销上一次切换。草案十分钟过期，重启失效，重复票据拒绝。切换及撤销轮换授权代次，使其他旧草案失效。测试期间修改目标配置、撤权或修改默认模型会阻止应用结果。 | ModelConfigurationTools.kt、SettingsNormalization.kt、SettingModelPage.kt |
| B07 / 结构化 AI 配置 | 复用 OpenAIProvider 的真实请求构造与响应解析。固定探测消息，不发送聊天历史。探测关闭请求/响应载荷日志、HTTP 日志、重定向及连接自动重试，并设请求超时。异常向工具返回固定文案。 | ModelConnectionProbe.kt、OpenAIProvider.kt、ChatCompletionsAPI.kt、ResponseAPI.kt |
| A09 | 配置草案沿用原工具消息与审批状态回传，补充可读审批卡片。悬浮窗口进入完整对话审核，普通审批回调无法绕过票据核验。 | ChatMessageTools.kt、ModelConfigurationToolStep.kt、ChatFloatingContent.kt |

本轮自主选择的最小实现范围为已由用户手动配置的 HTTPS OpenAI 兼容文本模型，支持其 Chat Completions / Responses 设置。带模型自定义请求体的候选暂不纳入，模型级提供商覆盖配置沿用已有解析语义。发现结果只输出模型/提供商显示信息、草案 ID 和配置声明的能力，不序列化凭证、请求头、请求体或完整 ProviderSetting。草案参数不接受 URL、密钥或附加字段。连接请求使用本机保存的配置，终点需为 HTTPS、同源、无用户信息及查询参数，禁用跳转。

切换作用于全局默认聊天路由。已有会话快照及显式指定模型的助手继续按其自身路由工作。仅验证文本连接可用，流式、工具、图像和推理能力仍需分别验证。撤销记录只保存切换前后模型 ID，前模型被删除后清理该记录。设置写盘失败时尝试恢复本次变更，持续存储故障仍需后续验收。

## 已核对继承

| 编号 | 源码证据及结论 |
|---|---|
| A01、A02 | ChatRequestFactory → AgentLoop，ChatService / ConversationSession 管理每会话状态，原流式生成、审批恢复与取消机制沿用。 |
| A03 | ChatMessageBranchSelector 和 MessageNode 的 selectIndex 保留分支入口及状态。 |
| A05 | 既有 MarkdownParagraphs / 聊天正文排版沿用，本轮未开展视觉工作。 |
| A08 | ConversationTools.conversation_search 调用 ConversationRepository 的全文检索。中文搜索与定位交互待验收。 |
| A09 | AskUserTool 声明文本、单选、多选问题，经 HITL 回传答案，ChartDisplayTool / ToolUIRegistry 已有声明式图表。 |
| B01 | ProviderManager 保留现有多协议适配。此次仅为 OpenAIProvider 增加默认开启的载荷日志参数，探测实例显式关闭。 |
| B02 | Settings 中已有聊天、快速、翻译、OCR 等路由。ConversationMetaGenerator、TranslationHandler、OcrTransformer 分别读取对应 ID。 |
| B03 | ChatVM.selectModel 经 ChatService 更新会话配置，ConversationConfig / getChatModelOf 保留会话快照语义。 |
| B04 | 原思考消息展示及 DeepSeek 请求/工具回传逻辑继承。AgentLoop 的思考空回复首次结果保留逻辑未改动。 |
| B07 | ModelRegistry / models.dev 提供能力元数据。ProviderConnectionTestDialog 实际发送非流式、流式和工具调用探测。 |

## 未完成及限制

| 编号 | 状态 |
|---|---|
| A04 | 即时通讯模式未补充核验。 |
| A06 | 读取 ChatMessageActions、UIMessage / UIMessagePart 与输入状态，未找到按消息 ID 引用的完整入口。本轮未补该功能。 |
| A09 | 现有问答、图表及本轮配置审批已定位。通用声明式表单扩展未实施。 |
| B02 | 任务专用路由、模型辅助配置其他领域未实施。子 Agent 相关能力按用户边界排除。 |
| B07 | 自动配置闭环仅验证非空文本连接，能力实测持久化未实施。现有手动测试中未调用指定工具仍显示成功的问题仍待修复。 |
| B08 | 核对到现有网络重试及失效 ID 的读取回退，未找到请求失败时的备用模型切换。本轮未增加自动 fallback。 |
| B09 | 未实施并行模型讨论。 |

## 实际核验与待验收

- 只读审查改动文件及设置持久化、工具注册、UI 审批、ChatService 恢复和 Provider 请求关键调用链，核对显见类型及可见性问题。
- 新设置字段缺省为 null，旧数据读取保持辅助配置关闭。现有 key、包名、签名及 DeepSeek 回传语义保留。
- git diff --check 已执行，通过。
- 根据用户最新指令，本轮未新增或修改测试文件、fixture、脚手架，未运行编译、Gradle、单元/集成/E2E/覆盖率、模拟器、真机或真实 API。运行结果及构建可用性均未验证。
- 协调者后续需同步现有 SettingsFieldsTest 的全字段样本与 STORED_KEYS 两个新增设置字段。这是静态发现的测试预期差异，尚未执行测试。
- 后续 CI 待编译检查 Koin 注册、Compose 审批页及可空 SettingsField 编解码，验证旧设置读入、撤权、失败保持原路由、并发修改、重复审批、持久化失败、重启与过期草案、重定向阻断、单次撤销和 DeepSeek 回归。
- 真机待验收 320dp 压力宽度下的模型设置、长模型名称审批卡片、字号放大、悬浮入口和取消生成流程。

## 集成冲突

Settings / SettingsFields / PreferencesStore / SettingsNormalization 新增两个字段及其读取规整。AppModule 增加 ModelConfigurationTools 单例并注入 ChatToolFactory、ChatService。ChatService 仅在现有审批入口核对配置草案票据，原 session 更新和 flush 顺序沿用。ChatMessageTools、ChatFloatingContent、SettingModelPage 增加必要入口，可能与其他 UI 分支触及同一文件。OpenAIProvider 及两种 API 实现新增带缺省值的日志开关，其他调用方保持默认参数行为。
