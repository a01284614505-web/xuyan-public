# 205 上下文预算与审批
- 偏好设置 → 通用 → 上下文预算；已有全局设置值不迁移。0 关闭请求预算检查，客户端搜索输出独立限长；服务端上下文限制仍适用。
- RP 设置 → 角色 → RP 上下文预算调试：继承、关闭、自定义，仅启用 RP 后生效。
- 与聊天页的 UIMessage.contextTokens() 使用同一已记录服务端实际用量（最后一次输入 + 输出），从请求组装前的原历史读取，支持同模型连续回复的 sequenceId 回退与工具续轮。压缩检查点之前、不同模型、无有效记录、仅有累计多步 usage 均不使用；未知则不触发 Token 预算提示。不再使用字节/字符估算，也不会把历史实测当作未发送请求的精确值。服务器仍可能拒绝过长请求；原有搜索结果入模限长独立执行。
- 本轮继续发送绑定 Agent 运行、会话、真实用户消息、模型及阈值。后续实测增加超过批准量 + max(4096, 25%) 或开始新轮时重新确认。
- 清理仅改变发送副本，原记录保留；选择后直接发送批准的清理副本，不反复弹同一个旧实测值，下一次模型响应更新实测用量。本轮保持清理策略；无可移除项时按钮禁用并说明。实际模型用量不可在请求前重新计算。
- 审批时间可选，默认关闭；打开后默认120秒，可调整1–3600秒，逾期不发送；切换会话不取消，停止生成或删除会话取消。真正工具权限不受影响。
- 全局审批宿主位于主 Activity 导航之外；多个并行正常聊天按先后队列逐项显示，来源会话、助手和模型名称置于标题上方，显示其他等待数量。离开应用时不弹出、不自动发送，返回前台继续等；等待仅驻留当前进程，不持久化、无锁屏通知。按宿主、源会话及请求 UUID 匹配，旧按钮不能同意其他请求；非交互后台请求仍没有审批入口。弹窗本轮免重复选项下显示实际再次提示阈值（当前实测 + max(4096, 25%)，超过才重新提示）。


## 205 ordinary reminder and opt-in strict mode
- Default ordinary mode does not stop requests. A shared per-conversation tracker notifies at the first measured crossing, on >max(4096, 25%) increase, and when approaching the configured model capacity. It does not rearm on a new turn alone, and resets on a measured drop below the boundaries, model/checkpoint/policy change. Unknown usage is never converted to a guessed value. The warning tracker is process-local and bounded; after app restart, an over-budget conversation may warn again.
- Non-focusable global banner shows origin conversation, assistant, model and advisory counts; generation continues. Foreground strict approval dialogs take priority over pending banners; a warning is not an authorization. Noninteractive ordinary calls are not interrupted.
- Strict approval is explicitly enabled in general preferences. RP can separately inherit/choose ordinary/strict and inherit/disable/choose threshold. The original FIFO strict approval, current-turn permission, historical cleanup and timeout remain. True tool permissions are not changed. If an old usage is over threshold, strict mode may pause even after the outbound copy shrank; usage only refreshes after provider response.
- The model context window is the configured model metadata, not the personal threshold. An advisory input capacity subtracts explicit maxTokens (or up to 8192 tokens, capped at 10% of configured window if unspecified); the near-window notice starts at 90% of that capacity. This is a safety margin, not a new estimator or a hard provider limit. The last provider input+output measurement is not the next request input. Model-native search and provider routing remain outside the client's byte budget. If measurement is unknown, no fabricated count or guarantee is given. No count endpoint is automatically called; a future optional preflight must verify endpoint compatibility, exact serialized request support and explicit user consent.
