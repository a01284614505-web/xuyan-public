# 数据处理与隐私说明 / Data handling and privacy

适用范围：续演 RP Play 3.3.1 (204) 候选源码，更新日期 2026-12-25；本说明不替代用户所选模型、工具、网络及存储服务的独立隐私政策，也不等同于完整的第三方依赖及真实网络流量审计。续演不是 RikkaHub 官方客户端。

- 对话、未发送草稿、角色卡、预设、笔记缓存、会话摘要及配置会在设备上保存。导入、备份或分享文件可能含私密内容，请自行妥善保管；不应上传到公开 Issue。
- 当使用模型时，完成请求所需的对话上下文、指令、附件及相关工具结果可能发送至你选择的模型服务。使用搜索、语音识别/合成、MCP、SSH、GitHub、网络工具及远程备份等功能时，必要的数据会被发送至对应配置的服务。主动陪伴在启用和授权范围内可能发起后台模型请求；可在设置关闭或暂停。未发送的草稿不会作为本轮模型请求发送。
- GitHub 插件的访问受授权范围限制；更新检查采用独立凭据或匿名公开 GitHub 源。开启更新检查后会查询所选 Release 元数据，安装包不静默安装。应用还会请求 models.dev 的模型目录；203 的上游捐赠/赞助页在打开时会联系 RikkaHub 的赞助接口。网络请求会向对应服务暴露通常的网络连接信息。
- 使用本地或远程备份前请核对保存的数据和目的地，勿共享密钥、Token、未脱敏日志或完整备份。第三方服务按自身条款处理数据；禁用功能、撤销授权和移除配置可限制后续访问。不保证第三方服务对其已接收数据的删除。
- Android 的麦克风、相机、通知、日历等权限只应在实际需要时授权；可通过系统设置撤销。崩溃处理存有本地诊断信息；公开反馈前应脱敏。

如发现疑似未经授权的数据传输，请依 [SECURITY.md](SECURITY.md) 报告。上游 [RikkaHub 隐私政策](https://rikka-ai.com/privacy-policy) 适用于其自身服务，并不自动覆盖续演。

- 204 搜索保护：初始搜索摘录在本机计算，不额外调用模型；已检索源数据可进入按会话和助手隔离的有界本机缓存。详情通过 ID 分页；超量确认清理仅更改本次出站请求，不删除本机聊天。源原文、缓存与搜索网关不保证永久可用。
- 独立陪伴仅对明确绑定和授权的普通聊天事件工作；无事件不发起模型请求。实验持续推理需显式启用兼容服务。GPT-Live 需用户手动前台接通可信自托管中继，语音传给所选模型服务，独立中继令牌仅当次内存使用；不复用普通模型密钥，不自动重拨，不导入聊天历史或记忆。真实服务及计费尚需验证。

## English summary

Xuyan stores conversation data and configuration on the device. When requested features are used, relevant content may be transmitted to the model provider, search/voice/tool services, configured workspaces, GitHub or backup destinations chosen by the user. Optional authorized proactive companionship may generate background model requests. The 204 candidate still queries the configured update source and models.dev; the inherited sponsor page contacts upstream's sponsor endpoint if opened. Search excerpts are computed locally; bounded result-page caches are scoped to the conversation and assistant. Request-only removals leave local history untouched. Optional event-driven companionship is explicitly bound; experimental GPT-Live sends foreground microphone data through a user-configured trusted relay with separate session credentials, not ordinary chat history or model keys. External providers receive normal connection metadata and apply their own policies. Do not post private chats, credentials, logs or backups in public issues. Control permissions and connections in app and Android settings. These are source-based data-handling notes, not a full runtime traffic or dependency audit. See [SECURITY.md](SECURITY.md) for privacy concerns.

公开源码准备说明：此仓库尚未发布 APK；204 候选运行代码仍需审核默认更新地址与上游赞助入口，后续公开构建需单独审查并更新。详见 [源码迁移记录](docs/public-source-provenance.md)。
