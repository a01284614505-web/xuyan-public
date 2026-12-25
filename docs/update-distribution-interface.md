# 续演公开 Release 更新分发接口 / Public release distribution interface

此版本预留公开更新源和后续推送入口，不改变任何 GitHub 仓库可见性，不自动启用源或创建仓库，不接入第三方推送、镜像或真实后台服务。

## 配置方式

1. 项目维护者确认要公开的 GitHub 仓库及发行文件后，再由维护者变更可见性。
2. 用户打开续演「设置 → 关于 → 续演应用更新 → 公开更新源」，填入受信任的 `owner/repo`、`https://github.com/owner/repo` 或 `https://github.com/owner/repo/releases`。默认填写当前续演仓库，但必须显式启用；支持日后独立的公开发布仓库。
3. 点击启用并检查。开启自动检查时，存活的应用进程每六小时重新查询；出现符合渠道和设备架构的更高 Android versionCode 时，在应用内推荐。也支持手动检查。未启用或断开后不自动联网检查。
4. 若仍使用私有仓库，可在同页面明确选择独立更新 Token 授权。该 Token 仅用于固定的原续演仓库，绝不发送到用户另填的公开仓库或签名下载跳转地址；切换为公开源清除原更新 Token，与 Agent GitHub 插件授权无关。

## 发布约定 / Release contract

- Release tag: `rp-play-v<versionName>-<versionCode>[-suffix]`
- Assets: `Xuyan-RP-Play-<versionName>-<versionCode>-arm64.apk`、`-x86_64.apk` 或 `-universal.apk`
- GitHub API 资产需包含上传完成状态、实际字节数及 `sha256:<64 hex>` digest；附双语 Release body；提供真实已上传 APK 链接及 SHA256SUMS。
- 公开源仅匿名访问 GitHub Releases API；APK 地址从经过验证的仓库、标签和资产名生成，而非信任任意外部链接。仅接受 HTTPS GitHub 官方签名资产跳转，下载校验实际字节数、SHA-256、包名、Android versionCode 和当前安装签名，再由用户打开系统安装器。不预下载、静默安装或降级。
- 公开仓库切换、实际匿名 API 下载及真实设备覆盖安装应在用户选定发布源后验收。此接口不表示已完成实时推送、系统通知或 Android 后台保活。

## 预留推送入口 / Reserved push signal

`UpdateChecker.onReleaseSignal()` is an internal entry point for a future trusted push adapter. A release signal only invalidates the current result and schedules a fresh source check when automatic checking is explicitly enabled. It accepts no APK URL, credentials, version metadata or payload; the selected GitHub source and existing verification rules remain the authority. No signal registration, FCM credentials, process wakeup, remote receivers, or third-party service are added by this change. When the app process is running, the existing periodic checker and update card cover ordinary launch and in-app discovery; actual server-side push and background notification policy are deferred.

请在仓库可见性与发布地址确定后另行接入可信推送服务；不要公开私有凭据、聊天资料或签名密钥。
