# 续演 GitHub 用户设备授权

项目授权应用已于 2026-12-24 注册：[Xuyan RP Play — Read-only](https://github.com/apps/xuyan-rp-play-read-only)，公开安装入口见 [GitHub 官方安装页](https://github.com/apps/xuyan-rp-play-read-only/installations/new)。已开启 Device Flow，权限为 Metadata、Contents、Issues 只读，不启用 webhook，不内置密钥。普通用户无须注册自己的 App。已核验官方仓库选择页面，真实设备登录及令牌交换尚待端到端验证。

项目维护者在 GitHub 注册项目 GitHub App 后，将公开 Client ID 和官方安装 URL 填到 
`app/src/main/res/values/github_device.xml` 的 `xuyan_github_app_client_id`、`xuyan_github_app_installation_url`。安装 URL 格式是 `https://github.com/apps/<app-slug>/installations/new`。启用 Device Flow 和 expiring user access tokens，App 仓库权限只需 Metadata、Contents、Issues 读取；让目标用户能安装。不要添加 Client Secret、私钥、个人令牌或刷新令牌到资源、仓库或 APK。

两个公开配置均有效时，普通用户默认浏览器授权：在续演填写目标仓库，打开官方安装入口，在 GitHub 选择 Only select repositories，仅添加目标仓库。安装后回续演开始设备授权，复制一次性验证码，打开 https://github.com/login/device 输入，GitHub 授权后自动验证账号、目标仓库安装成员关系、只读权限和各仓库读取。如果未配置项目 App，默认手动 Token，不要求用户注册 App；已有自有 App 的开发者可在高级设置输入公开 ID/可选安装 URL。

客户端仍是 GitHub App Device Flow：无嵌入 Client Secret，原始设备码不展示；仅在官方固定端点交换和刷新用户访问令牌。所有目标仓库均通过验证才能保存新授权。已有凭据验证失败时保留原授权；继续可在本地按需重新验证使用权限。

GitHub 官方参考：[安装第三方 GitHub App](https://docs.github.com/en/apps/using-github-apps/installing-a-github-app-from-a-third-party)、[生成用户访问令牌](https://docs.github.com/en/apps/creating-github-apps/authenticating-with-a-github-app/generating-a-user-access-token-for-a-github-app)、[刷新用户访问令牌](https://docs.github.com/en/apps/creating-github-apps/authenticating-with-a-github-app/refreshing-user-access-tokens)。