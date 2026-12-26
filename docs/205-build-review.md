# 205 构建前功能复盘 / Review checklist

日期：2026-12-26。基于私库 204 主分支和 205 已整合源代码逐项检查；只使用合成测试数据，不请求付费模型或真实账户 API。

| 范围 | 源码及改进核对 |
| --- | --- |
| 实时对话 | 已在完整工具批次后接续真实 USER 输入，保持工具调用/result 配对；保留审批、取消及恢复旧语义。 |
| 公开摘要 | 按公开 summary 事件识别；乱序、身份缺失、终态校正/去重；未绑定真实身份的公开文字仅本地显示。默认不记录原始模型响应。滚动摘要，点开见完整内容与本机计时。 |
| 预算 | 原服务端实际 usage、正常非阻塞提醒、严格审批可选、RP 独立、跨助手来源队列与用户轮次授权、历史副本清理。无自制 Token 估算，不承诺未知待发送数据的准确预检。 |
| 持久资料库 | 稳定作用域本地 ID、压缩去重、容量管理、跨重启回读；记忆版本/撤回隔离；搜索及本地分页限量、原始引用和工具配对。清理只删缓存，不删聊天，过期有明确提示。 |
| 附件 | 默认文档引用，历史图片及文档按需读取。原文件保留、会话/助手/选支检查、分页/解压防护；当前视觉输入和无工具模式按能力有限降级；已读历史页保持有界。 |
| UI | 玻璃悬浮栏、黑灰深色、自动/手动字体对比度、输入框随可用屏幕高度扩大；窄屏、大字体、短摘要和 WebView renderer 退出的防护。 |
| RP | 独立美化、正则与静态 HTML/CSS/SVG，禁止任意脚本、远程资源及桥接；第五页滚动状态修复。 |
| GitHub | 设备码先授权后选仓、保留 PAT；取消/刷新凭据轮换，读前检查实际安装授权与只读范围。 |
| 分发 | 保留原侧栏 UpdateCard；默认未设置时指向公开仓。版本码205、官方 GitHub Release 资产、同包名原签名验证，打开安装器前再次检查哈希和实际 ABI。仅 GitHub 直链，无镜像。 |

## 参考设计

- [OpenAI Codex app-server: Approvals and steering](https://learn.chatgpt.com/docs/app-server#approvals)：对话、轮次、请求 ID 绑定和合法的消息调整边界。
- [OpenCode compaction](https://opencode.ai/docs/compaction/)、[Cline auto compact](https://github.com/cline/cline/blob/main/docs/features/auto-compact.mdx)、[Open WebUI source](https://github.com/open-webui/open-webui/blob/main/backend/open_webui/utils/context_compaction.py)：实际用量、上下文窗口和压缩是不同问题，不让每次普通工具调用都成为权限审批。
- [OpenAI File search](https://developers.openai.com/api/docs/guides/tools-file-search)、[SillyTavern Data Bank](https://docs.sillytavern.app/usage/core-concepts/data-bank/)：文件引用及按需检索；续演采用本机按需分页，不新增云向量库或付费模型调用。
- [SillyTavern Regex engine](https://github.com/SillyTavern/SillyTavern/blob/release/public/scripts/extensions/regex/engine.js)：兼容有限规则，不引入任意浏览器脚本权限。
- [GitHub App user tokens](https://docs.github.com/en/apps/creating-github-apps/authenticating-with-a-github-app/refreshing-user-access-tokens)、[Release assets](https://docs.github.com/en/rest/releases/assets)：轮换凭据、只读范围、正式下载资产及校验。

## 尚未验证或本轮不承诺

- 完整 Android 构建、数据库 schema、全模块 JVM 测试与签名核验以 CI 真实结果为准；物理手机/MP3 的触控、覆盖安装和首次安装分别待实测。Android 8–11 降级及 12+ 模糊效果不声称真机验证。
- 实际 GPT 兼容网关是否返回公开摘要、持续推理实验与 Live、第三方 OAuth 真机刷新和远端网络仍需验证；不使用真实付费 API。
- RP 不是完整浏览器酒馆；任意 JavaScript/DOM/外部字体及网络渲染不支持。附件按模型/文件类型/大小支持有限，原文过期直接反馈，不自动重查或假造内容。
- 通用小型工具输出在长会话中仍可逐步累积；没有可用精确预检接口时不承诺硬性 Token 上限。服务端自带工具返回不受客户端入口统一限长。历史压缩由已有策略控制。
- 公开更新为应用运行时检查，不是真正 FCM/系统远程推送；旧204须已配置公开源。网络不通请检查 GitHub 与官方下载域名，205 不提供第三方镜像。
