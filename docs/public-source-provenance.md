# 204 公开源码与安装包的对应关系 / Source provenance

本仓库为续演 RP Play 的独立公开发行仓，与 RikkaHub 上游及历史私人开发仓分别维护。

- 204 原版安装包构建基线：`e4bc337301485d38b4d4b43d9746bc7b39a335f6`（2026-12-25）；本仓以经过审查的全新 Git 根提交发行，不复制私人历史。
- 原版运行源码、运行资源、构建输入、版本配置及签名 APK 原样保留；不因公开发布而换图标、音效或重构建。公共文档、许可证声明、测试合成夹具与历史缓存排除属于公开快照的非运行差异。已跟踪的生成缓存不纳入源码；私人开发交接文档、旧赞助图及历史未分发安装包不迁移。
- 24 个协议测试文件由完全合成的事件/预期快照替代实际服务记录。当前四个 decoder 离线生成与严格回放各 12/12 通过；真实记录不进入公开仓。
- 原 CI YAML 保存于 [docs/ci-workflows](ci-workflows/) 供复现参考，不自动执行私有签名或发行 workflow。
- [NOTICE](../NOTICE.md)、[完整许可证与对应源码](../third_party/README.md)、[重建来源及 APK 校验值](../third_party/CORRESPONDING-SOURCE-204.md)、[资产出处](third-party-asset-audit-204.md)。本项目不冒称上游官方或背书。
- 204 公开安装包保持同签名、同 SHA-256。独立更新源需在应用设置中手动选择 `a01284614505-web/xuyan-public`，不需要 Token。实际文件以 [204 Release](https://github.com/a01284614505-web/xuyan-public/releases/tag/rp-play-v3.3.1-204-stability) 为准。
- 14 模块 JVM 共 1444 项（1442 通过、0 失败、2 既有跳过）、SQLite/schema 检查及 Android instrumentation 源码编译完成。未进行真机、真实 Live 或持续推理服务测试；公开合成夹具本身另经 12/12 回放核验。

## English

This repository is an independent public distribution of Xuyan RP Play 204, derived from RikkaHub, and does not contain private development history. The unchanged APKs were built from the exact original runtime source at the build baseline above. Runtime source, assets, version and build inputs are unchanged; the public snapshot adds documentation and third-party notices, excludes generated caches and unrelated internal documents, and replaces recorded protocol test data with synthetic fixtures. Signing workflows are archived as build references and not enabled automatically. APK identities, signing certificate, hashes, component licenses and corresponding-source locations are recorded in the linked files. Use the public Release and explicitly choose the public update source in app settings. No real-device or paid-provider validation is claimed.

## 205 公开发行追加 / 205 public distribution

205 对应的实际构建基线为 `751bc3fe153a032e79b0c98e1adb710b8208ddd4`（2026-12-26），发行标签为 `rp-play-v3.3.1-205-stability`。在已有的干净 204 公开快照上逐路径同步对应源码，不合并、不复制私人开发历史。所有 69 个变更的非 README 文件的 204 公开基线与原构建基线具有相同 Git blob SHA；48 个新增文件的公开目标此前均不存在。运行源码、资源和版本配置按最终构建内容原样同步，新增发行 CI YAML 仅归档于 [docs/ci-workflows](ci-workflows/xuyan-205-stability-release.yml)，不触发私有签名与发布任务。原 204 的许可证、第三方源码来源和合成测试记录继续保留。

最终 OpenAI 解码器与离线重放测试一致；公开合成协议夹具 12/12 回放通过，无需替换。未将实际服务记录及个人预设、账户资料、签名私钥、私库访问凭据纳入公开仓库。14 模块 JVM 共 1546 项（1544 通过、0 失败及错误、2 既有缺样本跳过），SQLite/schema 检查、Android instrumentation 源码编译与 APK 验签均通过。完整 JVM 及构建校验结果见 [205 对应源码](../third_party/CORRESPONDING-SOURCE-205.md)。205 私库与公开发行使用相同原签名 APK；校验值以 [205 Release](https://github.com/a01284614505-web/xuyan-public/releases/tag/rp-play-v3.3.1-205-stability) 为准。旧版使用者可在设置中手动选择公开源，205 的新安装采用更新源默认设置；已明确选择的来源及开关保留。

205 extends the clean public 204 snapshot without importing private history. Its exact build baseline is given above; corresponding runtime inputs match the build source, while public-specific README, notices, synthetic fixtures and the archived CI remain separate. The existing 12 synthetic replay cases pass the final decoder version without changes. See the 205 corresponding-source notice and public Release for exact hashes and validation boundaries. No real-device or paid-provider validation is claimed.


## 续演 4.0 Beta 1 (207) · 历史测试版 公开发行

公开标签 `rp-play-v4.0.0-207-beta.1-test` 对应原构建 SHA `06d43e52177096d7a51cd9accf7d1270eeb38dfc`。本条为历史预发行，不改变 205 稳定版本；精确运行/构建路径按原 blob 同步（不移植私有 Git 历史），保留既有公开合成测试夹具并排除生成缓存/私人记录。APK SHA-256、验收边界与许可证见 [对应源码](../third_party/CORRESPONDING-SOURCE-207.md)。


## 续演 4.0 Beta 2 (208) · 原始测试版（历史保留） 公开发行

公开标签 `rp-play-v4.0.0-208-beta.2-test` 对应原构建 SHA `4bf1d8b2bb5b9cbbcbf578637bc2763597a99833`。本条为历史预发行，不改变 205 稳定版本；精确运行/构建路径按原 blob 同步（不移植私有 Git 历史），保留既有公开合成测试夹具并排除生成缓存/私人记录。APK SHA-256、验收边界与许可证见 [对应源码](../third_party/CORRESPONDING-SOURCE-208.md)。


## 续演 4.0 Beta 2 (208) · 世界书热修测试版（ARM64） 公开发行

公开标签 `rp-play-v4.0.0-208-beta.2-world-hotfix-test` 对应原构建 SHA `aa68ee0ed84b1651e0ed340ed00e8672ebb9f158`。本条为历史预发行，不改变 205 稳定版本；精确运行/构建路径按原 blob 同步（不移植私有 Git 历史），保留既有公开合成测试夹具并排除生成缓存/私人记录。APK SHA-256、验收边界与许可证见 [对应源码](../third_party/CORRESPONDING-SOURCE-208-WORLD-HOTFIX.md)。
