# Phase 2 · background 分工交付

基线：`20ee7c0`。范围以本轮 background 分工及用户最新“只做最小静态核验”指令为准。此交付是受限后台功能增量，不代表 140 项全量验收。

## 已实现（源代码调用链已静态核对，未运行）

| 矩阵项 | 实际实现与证据 | 完成边界 |
| --- | --- | --- |
| E01 主动消息 | `SettingPage` → `Screen.SettingBackground` → `SettingBackgroundPage` 用户逐项批准 → `BackgroundTasks.approve/enqueue` → `LocalBackgroundWorker` → 现有 `ProviderManager.generateText` → `BackgroundTasks.finish` 本地消息及系统通知。只用用户批准的话题生成简体中文陪伴文本。 | 受限的一次性陪伴消息；不是开放式自主决策。消息在本页读取，不写聊天数据库。尚未接入 ChatService 对话线程、聊天回复入口或完整核心人格上下文，不能算 E01 全量完成。 |
| E04 定时任务 | 独立 `LocalBackgroundWorker`，复用已有 WorkManager 初始化与持久化；只支持 `REMINDER`、`COMPANION` 两种枚举。逐项确认内容、类型、模型和 1–720 分钟延迟，用户点击“我批准”才入队。提醒直接使用本地文本，不发网络请求。 | 用户手工创建并批准已接通；AI 提出任务草案及批准入口未接通，不声称已完成“AI 自建”。无 cron、周期心跳或 DAG。 |
| E08 活动时间线 | `BackgroundState/BackgroundActivity` 持久化批准、等待、开始、失败、撤权、失效和本地消息；`SettingBackgroundPage` 展示最近 200 条活动，支持撤销与清除已结束任务及历史。 | 只覆盖本分工任务，尚非全应用统一时间线；仅固定错误原因，不存异常正文。 |
| E09 免打扰与频率 | `BackgroundPolicy`：默认 22–08 点安静，支持跨午夜、相同小时关闭；采用设备当前时区；每次执行至少间隔 1 小时，滑动 24 小时最多 1–4 次（默认 1），失败也占频率。派发及发布前重验。超出授权期限则停止。 | 规则已接入 worker；WorkManager 为尽力调度，不能作为准点闹钟。时间、时区、夏令时、系统调度均未运行验证。 |
| H09 断点续做 | `BackgroundTasks.claim` 在副作用前持久化 RUNNING 与频率占用；重复执行遇 RUNNING 转 INTERRUPTED，已结束项不再执行。先落盘再 enqueue，`RikkaHubApp` 启动时 `reconcile` 补入队缺口。 | QUEUED 交由 WorkManager 跨进程恢复；RUNNING 不自动重放模型调用，须重新创建并批准任务。不是任意工作流的断点续做。通知前保存 DONE 和消息；进程可能在两者间退出，导致有本地消息但没有通知，以此避免重复提醒。 |

主要新增文件：

- `app/src/main/java/me/rerere/rikkahub/service/background/BackgroundModel.kt`
- `app/src/main/java/me/rerere/rikkahub/service/background/BackgroundPolicy.java`
- `app/src/main/java/me/rerere/rikkahub/service/background/BackgroundTasks.kt`
- `app/src/main/java/me/rerere/rikkahub/service/background/LocalBackgroundWorker.kt`
- `app/src/main/java/me/rerere/rikkahub/ui/pages/setting/SettingBackgroundPage.kt`

## 已静态确认的继承项

| 矩阵项 | 继承证据与核对结论 |
| --- | --- |
| F01 时间与时区 KEEP | `data/ai/tools/local/TimeInfoTool.kt` 使用 `ZonedDateTime.now()`，返回时区、偏移及 epoch 毫秒；`TimeReminderTransformer.kt` 使用设备当前时区。保持原实现，新策略也使用当前设备时区。仅源码确认，没有运行时验证。 |
| F06 日历 KEEP | `CalendarTool.kt` 查询入口先检查 READ_CALENDAR；创建入口 `needsApproval = { true }`，检查 READ/WRITE_CALENDAR，缺权返回错误。未修改，后台 worker 不调用它。权限拒绝及恢复待后续设备验证。 |
| H09 原聊天检查点 | `ChatService.kt` 现有 `TurnCheckpointInterval = 30.seconds`、`saveTurnCheckpoint(session)` → `session.flush()` 保留。未修改 ChatService、ConversationSession 或聊天数据库。 |

## 未做、排除及未验证

- E03/E06：没有新增环境事件监听或自主续接工作；仅恢复本分工已经由用户批准的 QUEUED 任务。E07 DAG 不在本次受限后台实现内。
- F02 天气、F03 电量/充电/网络状态没有新增采集或后台触发，未完成这些行的全量核验。
- F05 通知内容采集按本轮明确约束不做。新代码仅向系统发送自己的通知并检查发送权限，不读取其他应用通知。
- F08 屏幕感知未改、未调用；F04/F07/F09/F10 没有新增位置、步数、剪贴板或环境规则能力。
- Dreaming/记忆调度留给 memory 分工，未改动。
- 没有新增模型审批工具、远程执行、任意命令、浏览器/设备操控或自动工具循环。

## 权限与数据兼容

- 默认总开关关闭；每个任务都要用户批准，最长 24 小时有效。重新开启总开关不会恢复已经撤销的授权。休眠/重启唤醒后读取当前持久化授权、当前时间及系统通知可用性；过期、时钟回拨到批准之前、撤权或通知被禁用时停止，不自动续权。
- 撤销与最终发布共用进程内 Mutex；总开关关闭会撤销待执行/运行项并取消对应 WorkManager 作业。已经在途的模型请求无法保证服务端取消或退款；返回结果仍需复验，已撤销则不发布。
- 数据独立存放 `noBackupFilesDir/background-tasks.json`，不修改现有 Settings/Room schema、会话、包名、签名或原有数据。授权不随系统备份迁移。读取损坏状态时不重建默认授权，界面显示读取失败。
- Worker 的 WorkData 只有任务 ID，无话题、消息或凭证；话题和本地结果仅存应用私有文件。新路径不把 Settings、凭证、聊天、记忆或通知内容拼入模型提示词，也不记录 provider 异常正文。
- 陪伴请求复用现有 ProviderManager 与模型配置；清空模型内置工具和函数工具；自定义请求体只允许列出的推理/采样字段，避免经请求体重新注入工具。保留 AUTO 推理设置与 DeepSeek 可用的 thinking 配置；不改原聊天生成或 DeepSeek 回传逻辑。
- 陪伴任务绑定批准时的模型 ID，模型删除后失败，不回退其他模型。用户若修改该模型 ID 对应的 provider 配置，执行时使用修改后的配置；尚未实现配置版本绑定。
- 页面采用现有 CardGroup，纵向滚动与逐项表单；批准弹窗正文可滚动，未进行设置页视觉重做。窄屏实际可用性未验证。

## 实际核验和待协调者执行

- 启动时 `git status --short` 干净；在当前 checkout 内完成临时文件写入、读取、删除，打印 `PHASE2_WORKSPACE_OK`。
- 按用户最新指令，仅阅读本轮改动及关键调用链，检查显见编译问题、minSdk 26 API 可用性、独立存储与权限边界。
- 未新增测试文件、fixture 或测试脚手架；未修改或删除仓库原有测试。
- 未跑 Gradle、编译、单元/集成/E2E/覆盖率、设备、模拟器或真实 API；不能声称构建或测试通过。后续构建打包由协调者执行；CI 编译、原有 JVM 测试、lint/格式检查及设备验收均待跑。
- `git diff --check` 结果见本次提交前执行记录；无输出、退出码 0 才算通过。
- 后续重点验收：默认关闭及逐项批准；通知拒权/撤权；跨午夜、滑动频率、降低上限；休眠后授权过期；进程在占用/请求/保存消息/通知各阶段中断；取消与完成并发；模型失效；小屏长文本及弹窗滚动。

## 集成冲突与限制

交叉改动只有 `RikkaHubApp.kt`（启动补入队 hook）、`RouteActivity.kt`（路由与 Screen）、`SettingPage.kt`（一个控制入口）。没有改 Settings、ChatService、DI、Manifest、CI、Gradle 或原测试。上述三个入口可能与其他分工冲突，应保留双方入口及启动逻辑；独立后台文件由 background 分工拥有。

任务执行与消息通知尚未在 Android 上运行，不能替代协调者集成验收；尚未完成的 E01/E04 全链路扩展已在上表明确列出。
