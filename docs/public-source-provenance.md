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
