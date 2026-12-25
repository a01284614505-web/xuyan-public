# 204: GPT-6.3 Astra 持续推理（测试版）

在设置 → 提供商 → 配置 OpenAI 兼容提供商（启用 Responses API，HTTPS 地址）→ GPT-6.3 Astra 模型 → 高级设置，显式开启“持续推理”。模型 ID 必须为 `gpt-6.3-astra`。

- 默认关闭。允许模型配置独立启用；该配置每次处理普通新用户消息都会使用持续推理，因此建议仅在长任务需要时打开，用完就关闭。
- 只支持单次前台流式请求；无本地/MCP/搜索/图片工具，不支持 RP、连续回复、实时交流、续写、重新生成或自动后台陪伴。设置工具时需关闭助手工具和模型内置工具。
- 按 [OpenAI 官方 beta 协议](https://developers.openai.com/api/docs/guides/persistent-reasoning) 发送 `reasoning.experimental.persistent.deadline: "24h"` 与 hosted `clock`，不传固定 effort。保留已有系统指令、新用户消息和普通历史；使用 `store: false`。兼容网关需自行支持该协议，客户端不会猜测、重试或自动降级。
- 最长 API 时限 24 小时不等于手机可持续运行 24 小时。输出上限为助手原有设置，未设置时采用 32768；网关、网络及 Android 系统可能更早终止。Token 用量可能显著增加。点击聊天停止按钮取消 SSE 连接（网关是否同步停止计费尚未验证）；不创建服务端 background job，也不做断线/重启续跑。
- 这不是 Responses WebSocket 的实时 steering，更不是 GPT-Live。完整持续任务跨请求延续需要将每个原始 output item（含 deadline、clock、encrypted reasoning、phase、工具调用/结果）作为耐久可重放任务状态存储，并管理服务端状态及显式取消。204 未声称支持这些能力。已结束或停止的持续推理消息保留本地摘要和时钟显示，新的请求仅从这些消息复制可见正文，不重放无法完整恢复的 opaque/timing 历史。
- 网关兼容性、24 小时耐久运行、真机交互和实际 Token 用量尚未在线验证。单元测试使用构造请求，不发送真实 API 请求。
