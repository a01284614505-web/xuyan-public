# 主动陪伴

## 使用

在「设置 → 主动陪伴」开启主动联系。默认关闭，每次至少空闲 45 分钟才有资格判断，判断间隔 180 分钟，22 时至翌日 8 时免打扰。默认滚动 24 小时最多联系两次，两次联系相隔至少一小时。免打扰起止相同时全天允许。后台检查由 Android 安排，Doze 和省电策略可能延迟唤醒。页面的预计时间是允许判断的最早时间，实际执行看「历史」。

「允许连续回复」独立于主动联系开关。开启后普通聊天和 RP 可以一次回复 1 至 5 条，默认间隔 600 至 1800 毫秒。用户发送消息后不再投递剩余气泡。停止生成或进程终止会保留已落库的消息，放弃尚未发送的部分。用户切换聊天后，普通回复仍写入原会话。旧节点重新生成保留原分支，不在历史中插入一串新节点。

「暂停」保留设置并取消本次判断。「立即停止」关闭主动联系。系统拒绝通知不会阻止会话内写入。主动消息通知隐藏正文。原有「本地提醒与陪伴」仍受各自的审批和授权期限约束。

## 数据和权限

- 会话保存后 3 秒合并更新，生成结束空闲 2 分钟、生成或重做上下文检查点、打开或离开会话、结束并新建会话也会检查。每日任务补查近两天更新的会话。整理任务和联系任务有独立的 WorkManager 名称，整理本身没有发言入口。
- Digest 在应用私有 noBackupFilesDir/digests 目录按会话原子保存。Evidence 记录消息 ID、时间、角色、原文节选、种类和原文版本。当前分支签名未变时跳过摘要更新，追加消息只提取增量，编辑、删除和切换分支会重建受影响会话。摘要使用本地中英文规则提取，可能漏掉隐含事实，也可能把已解决的旧问题列为候选。Planner 按最新对话判断是否仍需跟进。
- companion-index 保存打开和更新时间，按本地日期计算今日活跃列表。「今日」仅供设备用户查看本机摘要。摘要和消息来源可展开查看。用户原话和助手推断分开，冲突原话按来源和时间并存，每类按角色保留最近四条，完整原文仍在会话。
- 助手记忆、用户级全局库仍由既有 MemoryConsolidationScheduler 和 MemoryConsolidator 管理。共享摘要默认关闭。开启后要求来源与目标都启用记忆和近期聊天引用、同库，跨助手还要求双方 useGlobalMemory。isolatedStory 包含关闭后的故事草稿和故事分支，禁止跨会话读取。每次发送到模型或写入气泡前复核来源、分支和 MemoryGraph 的撤销记录。
- 主动联系会把选中的历史、人格和授权资料交给所选模型服务。判断模型默认使用快速模型，表达模型默认跟随会话。规划与表达不装载工具、MCP 或工作区。运行时上下文只在本次请求组装，跨会话只引用用户证据，不把其他助手的回复当作用户事实。

## 开发入口

- 普通回复经过 ChatService.runTurn、ChatRequestFactory.createAgent 和 runAgent。模型通过成对的 bubble 标签决定边界，兼容消息数组和残缺输出。首条流式预览，余下条目经 deliverSequence 逐条写入 MessageNode。UIMessage.sequenceId 关联同一批消息，proactive 标记主动来源。重新生成使用 AgentRequest.continueLast 显式控制续写。
- RikkaHubApp 注册前台生命周期和 15 分钟周期的 CompanionWorker。ProactiveScheduler 用互斥锁协调两个入口，先检查聊天队列、空闲时间、已有后台任务、免打扰和频率，再选择最近十个会话中的一个。一次最多两次模型调用，共用 180 秒预算。沉默会推进判断时间。生成失败不自动重放。
- ProactivePlanner.decide 调用 DigestIndex.retrieve，使用 LocalMemoryRecall 排序候选，最多拼入三个其他会话，每个最多四条用户证据。MemoryGraphRepository.recall 补充长期记忆。ChatRequestFactory.companionContext 复用人格、手记、风格、提示词注入和 RP 组装。Decision 限定目标和话题方向，也可直接给出正文，避免额外生成。
- Ledger 在判断前写入判断时间，在首条发送前持久化联系占位。为避免进程重启后重复发送，写入失败或中途取消也可能消耗一次额度。没有新用户消息时同一会话不会继续自我对话。ConversationSession.appendCompanion 持写锁检查原会话快照和授权，任何并发修改都会撤销投递。
- DigestWorker 按会话合并任务，异常最多重试三次。主动任务不接收整理任务的完成事件。原有 LocalBackgroundWorker 保持独立，主动判断避开即将到期、正在执行或刚执行的原有任务。

## 独立验证入口

GitHub Actions 的 Xuyan RP Play Release APK 工作流可手动选择功能分支。仓库工作流默认包含原有回归任务，新测试类为 me.rerere.rikkahub.service.CompanionTest。独立执行者应另外覆盖真实 Provider 流式输出和工具审批、RP 导入和分支、权限撤销、后台恢复、无通知权限、Doze、免打扰跨午夜、用户插话及重复任务。界面重点检查 320dp 窄屏、宽屏与 Web、浅色和深色、三点菜单、手势及三键导航和 RP 编辑器软键盘。

界面参考 [Claude 安卓版官方截图](https://play.google.com/store/apps/details?id=com.anthropic.claude)。调度参考 [SnowLuma 的批次分发](https://github.com/Pheobe-Southwood/SnowLuma-agent/blob/main/src/speech_dispatcher.ts) 和 [MaiBot 的私聊场景](https://github.com/Mai-with-u/MaiBot/blob/main/src/maisaka/scenes/private_scene.py)，没有引入协议依赖。
