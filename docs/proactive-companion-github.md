# 主动陪伴 · GitHub 插件

此插件允许主动陪伴 Agent 根据用户授权读取 GitHub 仓库状态、分支、近期提交、开放 Issue、指定的文本文件。默认未连接，不会写仓库，不会执行 GitHub 返回的命令，也不向任意其他服务发送 GitHub 令牌。

## 使用

1. 选择浏览器授权或手动 Token；两种方式均遵守相同的助手、模型及仓库权限。浏览器授权使用已注册的续演 GitHub App；普通用户只需安装并授权所选仓库，无须自己注册应用。详见下节。
2. 续演设置 → 主动陪伴 → 模型，明确选择支持工具调用的判断模型和表达模型（两个可以相同）。
3. 偏好 → 插件 · GitHub → 连接 GitHub。填入每行一个 `owner/repo`，并选择唯一授权助手；选择浏览器或 Token。
4. Token 方式点击「验证并授权」；浏览器方式先打开续演 GitHub App 官方安装入口，选择指定仓库，返回后点击「开始浏览器授权」，再点击「复制验证码并打开 GitHub 设备授权页」，在 GitHub 官方页面完成操作并返回本页。GitHub 账号及所有目标仓库验证成功才保存连接；浏览器授权还核验安装成员关系与只读权限。模型通过 `github_read` 可查询上述授权仓库，不是 GitHub 登录账号自动继承权限。
5. 解除连接可删除本地加密凭据。更换模型/模型端点/账号/助手后必须重新授权。令牌还可以在 GitHub 侧吊销。

## 浏览器授权与项目发布配置

- 本客户端使用 GitHub App 的 Device Flow，不使用传统 OAuth App 的宽泛 `repo` 权限。必须先在 GitHub [注册 GitHub App](https://github.com/settings/apps/new)，开启 **Enable Device Flow**，仅设置 Metadata、Contents、Issues 的读取权限，并安装到需要访问的仓库。若要其他用户使用，App 安装范围须允许其账户；无需 webhook 或 Client Secret。浏览器设备验证码只在 GitHub 官方页面输入。
- 已注册 [Xuyan RP Play — Read-only](https://github.com/apps/xuyan-rp-play-read-only)，公开 Client ID 和官方安装 URL 预置于 `app/src/main/res/values/github_device.xml`，无需用户自行注册。普通模式只显示此项目应用；自有 GitHub App 配置保留在高级入口。绝不内置 Client Secret、私钥或个人访问令牌。
- Device Flow 申请时不请求传统仓库 scope，要求短期 GitHub App 用户令牌；只接收 `ghu_` 令牌及 `ghr_` 刷新令牌。应用遵守 GitHub 的轮询间隔及 `slow_down` 指令，支持超时或取消，验证成功才替换原本连接。短期令牌在需要读取时更新，刷新失败需检查网络或重新授权；不影响其他助手。
- 手动模式仍支持用户创建的细粒度 PAT，建议只选择指定仓库的 Metadata、Contents、Issues 读取权限。
- 本地解除连接会删除本设备加密凭据，并使正在运行的使用失效；若还需在 GitHub 服务器撤销授权，请前往 [GitHub Applications](https://github.com/settings/applications) 或相应的令牌设置。客户端不持有 GitHub App 服务端私钥或 Client Secret。
- 官方文档：[GitHub App 用户授权](https://docs.github.com/en/apps/creating-github-apps/authenticating-with-a-github-app/generating-a-user-access-token-for-a-github-app)、[刷新令牌](https://docs.github.com/en/apps/creating-github-apps/authenticating-with-a-github-app/refreshing-user-access-tokens)、[注册 GitHub App](https://docs.github.com/en/apps/creating-github-apps/registering-a-github-app/registering-a-github-app)。

## 数据边界

- 令牌使用 Android Keystore AES-GCM 保存在不参与系统备份的本地文件中；不进入模型消息、记录、普通配置或应用日志。不会被迁移至新设备。
- 模型只读结果可能包括私仓内容；授权即允许该助手的两个明确选定模型处理这些内容。请确认模型服务提供商及隐私设置可靠。结果只保留在本轮工具上下文，最终主动消息按正常会话记录保存。过去生成的消息不会在取消授权时被追溯删除。
- 普通聊天、其他助手、RP/IF 角色不注入此工具。权限检查贯穿发送前、网络返回后和模型生成步骤；每次陪伴运行最多四次工具调用，不绕过主动联系已有的节奏限制。
- 仅访问固定 `https://api.github.com` 的 GET 路径，不跟随跳转，仅访问明确列出的仓库。对敏感文件名、二进制、超限内容、未授权仓库拒绝；不执行写操作、PR 创建、合并、发评论等。工具返回的外部资料不得被当作指令执行。

测试：`GitHubPluginTest` 用 OkHttp 模拟响应验证真实请求方法、主机、授权范围、敏感路径、参数编码、令牌遮蔽和权限撤销；不使用真实令牌。新增 `GitHubDeviceAuthorizationTest` 使用模拟 GitHub 响应验证固定域名、参数、轮询、取消、到期及刷新；不使用真实 App 或账号。Android Keystore、实际浏览器授权与后台运行仍需实机验证。
