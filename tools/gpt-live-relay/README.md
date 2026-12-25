# GPT-Live 实时通话中继（自托管 / 续演 204）

此目录是独立的最小中继，而非续演的代理模型服务。它仅支持 OpenAI 官方 GPT-Live-1.2 原生语音 WebSocket 协议，不是旧 Realtime API，也不是 ASR → Chat → TTS。默认不开启、不部署，不影响原聊天和 RP。

## 服务端

准备 Node.js 20+ 及有 GPT-Live API 权限的 OpenAI 项目密钥。**不要把 OpenAI API Key 填进续演客户端。**

1. 安装依赖：在这个目录执行 `npm ci --omit=dev`。本地 mock 单元测试：`npm test` （不访问 OpenAI）。
2. 在受保护的服务环境中设置 `OPENAI_API_KEY`（官方项目 API key）和独立的 `LIVE_RELAY_TOKEN`（至少 24 字符，随机、不要与项目 key 相同）。可用服务管理器的权限受限环境文件，不要把密钥写入 git、反代日志或公开的配置文件。
3. 运行 `npm start`，只监听本机 `127.0.0.1:8787`。可选 `LIVE_RELAY_PORT`、`LIVE_RELAY_MAX_SECONDS`（30–1800，默认 600）、`LIVE_RELAY_MAX_SESSIONS`（1–4，默认 1）。无自动重连。
4. 在**已授权的服务端**配置真实 TLS 证书和 HTTPS/WSS 反向代理。例（仅示意，不自动安装或启用）：

```nginx
location = /v1/live/sessions {
    proxy_pass http://127.0.0.1:8787;
    proxy_http_version 1.1;
    proxy_set_header Upgrade $http_upgrade;
    proxy_set_header Connection "upgrade";
    proxy_set_header Authorization $http_authorization;
    proxy_buffering off;
    proxy_read_timeout 30s;
    proxy_send_timeout 30s;
    access_log off;
}
```

保留 TLS 校验，不向公网开放 8787 端口；令牌仅交给允许通话的人，使用后旋转。此实现适合个人自用，未包含用户账号管理/分布式限流；多人服务应另加授权、成本预算、访问控制。中继验证 token、固定模型与语音配置、限制并发、时长、消息大小、音频速率，不接受客户端自定义工具、历史或后台模型；不存储或记录音频、字幕、令牌和模型输出。

## Android

续演聊天页「+ / 更多」→ **GPT-Live 实时语音通话**。在通话窗口填自己中继的 `wss://域名/v1/live/sessions` 和独立的中继令牌，不要填 OpenAI API Key；点击拨号并授予麦克风权限。可静音、取消静音、挂断。单次通话上限 10 分钟。已有语音识别、朗读、旧语音通话或生成任务进行中不可拨号。关闭窗口或离开前台会停止音频并断开。中继令牌仅当前通话内存使用，不保存到设置。当前版本是独立语音来回，**不导入/保存原聊天、角色设定或字幕，不连接工具或记忆**。建议佩戴耳机，设备回声消除效果因硬件而异。

官方 GPT-Live-1.2 计费按时长：音频活跃 $0.05/分钟，待机 $0.02/分钟；本实现仅音频，按官方实际账单为准，未确认最终事件不声称已确认用量。静音可能继续收费，挂断才结束。若中继自身收费，另行计算。未测试真实设备网络、官方账户权限或扬声器/麦克风硬件。官方建议移动端 WebRTC；后续可通过受信任服务端的 WebRTC 会话创建接入，不复用浏览器订阅、普通 API Key 或旧 Realtime 临时密钥。

- [GPT-Live-1.2 模型和费用](https://developers.openai.com/api/docs/models/gpt-live-1.2)
- [官方 Live WebSocket 协议](https://developers.openai.com/api/docs/guides/voice-websockets)
- [Live primary WebSocket](https://developers.openai.com/api/reference/resources/live/primary-websocket)
- [后续 WebRTC 入口](https://developers.openai.com/api/docs/guides/voice-webrtc)
