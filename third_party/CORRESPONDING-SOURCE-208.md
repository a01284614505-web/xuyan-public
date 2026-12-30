# Corresponding Source / 续演 4.0 Beta 2 (208) · 原始测试版（历史保留）

- 原始 APK 构建日期：2026-12-30；精确构建源码提交标识：`4bf1d8b2bb5b9cbbcbf578637bc2763597a99833`；原签名自动构建编号 52692847215。该标识仅用于追溯；公开仓库不复制私有 Git 历史。
- 公开源码为本仓库独立标签 [`rp-play-v4.0.0-208-beta.2-test`](https://github.com/a01284614505-web/xuyan-public/tree/rp-play-v4.0.0-208-beta.2-test) 的对应工作快照，运行及构建源采用原源码 Git blob 完整同步（下表 APK 字节级不变）。原有公开许可、NOTICE、合成测试夹具与文档继续保留；排除用户数据、实际服务记录、生成缓存和私有开发记录，不公开原签名密钥。有些原测试数据为已发布的等价合成夹具；不声称此公开快照重新经过原构建测试或同签名重建。

| APK | 字节数 | SHA-256 |
|---|---:|---|
| Xuyan-RP-Play-4.0.0-208-arm64.apk | 16,354,031 | `9e1dce00fa68f188547a612c7b934d4f1efc8795104ce3b5934b3d3084f80c63` |
| Xuyan-RP-Play-4.0.0-208-universal.apk | 19,184,683 | `1be9fc03f4ebab85db446737944b7f2d267a9ac42c7e3e8658cc6b1fb99092e4` |

包名 `app.xuyan.rpplay1`；版本 `4.0.0-beta.2` / 208；minSdk 26；原 v2 signer 证书 SHA-256 `a600e3079d136b494f3a15c247c4ae390956563c867487355fa9e3c77ff1a805`。完整签名验证来自原始构建；归档 APK 已再次核对文件校验与 ZIP CRC，提取签名区证书指纹相同。不同签名的自行构建不能覆盖原安装。

## 重建 / Build

JDK 21、仓库 Gradle Wrapper、Android SDK 平台 37.2、Build Tools 37.0.0、NDK 28.2.13676358、CMake 3.22.1。版本目录及项目 Gradle 脚本保留原样，使用自己的签名材料：

```bash
./gradlew --no-daemon --no-configuration-cache -PxuyanAppId=app.xuyan.rpplay1 :app:assembleGithubRelease
./gradlew --no-daemon --no-configuration-cache -PxuyanAppId=app.xuyan.rpplay1 :app:testGithubDebugUnitTest
```

原构建/test/验签流程见 [归档 CI 参考](../docs/ci-workflows/xuyan-208-test-candidate.yml)，仅参考，不在公开仓库自动运行，仓库及历史验证入口已替换为通用占位符。重建可使用自己的签名；不保证不同签名和环境产生字节相同 APK。原始运行文件和所有可重建 Gradle 输入保留，生成缓存不构成源文件。

## 验收与已知问题
完整 14 模块 JVM 2029 项，2027 通过、0 失败/错误、2 项原有跳过；Android instrumentation 编译、APK 签名与身份验证通过。配套 Android 11/API 30、WebView 83 设备回归 37/38；互动页首次点击之前等待准备就绪超时，根因未确定，不是全真机通过。此 APK 后续另发现世界书入口无限递归闪退。

## 第三方组件

保留 [AGPL v3.0](../LICENSE)、[NOTICE](../NOTICE.md)、[第三方声明](README.md) 与 204/205 已发布的第三方原始许可证和对应源信息。与 205 相比较，未发现原生 .so、字体、JAR（生成构建缓存除外）、已有音效的源 blob 变化。新增 Tavern 组件如下，各自 MIT 许可，原始资产及许可原文位于运行源码内：

- jQuery 3.7.1：[npm 固定发行](https://registry.npmjs.org/jquery/-/jquery-3.7.1.tgz) · [源代码标签](https://github.com/jquery/jquery/tree/3.7.1)。
- Vue 3.5.13：[npm 固定发行](https://registry.npmjs.org/vue/-/vue-3.5.13.tgz) · [源代码标签](https://github.com/vuejs/core/tree/v3.5.13)。
- lodash 4.17.21：[npm 固定发行](https://registry.npmjs.org/lodash/-/lodash-4.17.21.tgz) · [源代码标签](https://github.com/lodash/lodash/tree/4.17.21)。
- Zod 4.1.11：[npm 固定发行](https://registry.npmjs.org/zod/-/zod-4.1.11.tgz) · [源代码标签](https://github.com/colinhacks/zod/tree/v4.1.11)。运行时只包含实际需要的固定 CJS 模块及许可证，不运行远程插件。
- BetterText 等 Gradle 依赖的准确版本见 [版本目录](../gradle/libs.versions.toml)，BetterText 对应源：[上游](https://github.com/re-ovo/bettertext)。

原生打包的字体、工具与现有资源原样保留，详见 [204 对应源码](CORRESPONDING-SOURCE-204.md) 与 [205 对应源码](CORRESPONDING-SOURCE-205.md)。不将候选测试结果表述为全部兼容或独立原始商标授权。
