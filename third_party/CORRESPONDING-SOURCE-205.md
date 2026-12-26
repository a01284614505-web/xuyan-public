# Corresponding Source / 205 对应源码及重建

## 205 发行与校验

实际构建源码 SHA：`751bc3fe153a032e79b0c98e1adb710b8208ddd4`，构建日期 2026-12-26。实际公开标签 [rp-play-v3.3.1-205-stability](https://github.com/a01284614505-web/xuyan-public/releases/tag/rp-play-v3.3.1-205-stability)。公开仓库在干净 204 基线上按最终运行源码与构建输入逐路径同步，不复制私人 Git 历史；仅公开文档、许可、合成测试夹具与 CI 归档方式不同。构建基线 SHA 用于精确追溯，不提供私人仓库访问地址。

| 安装包 / Signed APK | SHA-256 |
|---|---|
| Xuyan-RP-Play-3.3.1-205-arm64.apk | `f133116bbe7f27e38bd125feb7325134b29fd57901a2f4487285dbb2fade0b2e` |
| Xuyan-RP-Play-3.3.1-205-universal.apk | `593aef66fc696e4b64a48f9bad5e1240d93ec18cf8deb2eef6a25db528e2a17a` |

Package `app.xuyan.rpplay1`; versionName 3.3.1; versionCode 205; Android minSdk 26; ARM64 and Universal (ARM64 plus x86_64). Original certificate SHA-256 `a600e3079d136b494f3a15c247c4ae390956563c867487355fa9e3c77ff1a805`. APKs are distributed unchanged from the original signed build. Download and compare the accompanying SHA256SUMS.txt before installing. User-produced builds must use their own signing material; modified versions signed by a different key cannot overlay the original installation.

## Verification / 验证

- Actual GitHub CI run 51964938073: 14 JVM modules, 1546 tests total, 1544 passed, 0 failures/errors, 2 original missing-corpus skips (DeepSeek archive and PDF corpus). SQLite/schema validation, Android instrumentation source compilation, release build and APK verification completed. Instrumentation source compilation is not physical-device execution.
- The public synthetic streaming protocol fixture replay passed 12/12 against the final OpenAI decoders without regenerating any snapshots.
- No public release contained real provider traces, credentials, personal presets, private signing materials or private repository history. The public CI file is an inert [build reference](../docs/ci-workflows/xuyan-205-stability-release.yml), not an automatic signing/release workflow.
- Actual provider/gateway behavior, physical device experience, GitHub device authorization, and experimental Live behavior still require independent real-world validation.

## Rebuilding and bundled dependencies / 重建与第三方源码

See the existing root Gradle configuration and archived CI. The 205 RP Play variant is built using `-PxuyanAppId=app.xuyan.rpplay1`, JDK 21, Android SDK platform 37.2, and the exact build tools/Gradle versions recorded in the source. The added direct Jsoup dependency uses the existing project-pinned library that was already present transitively in 204. No previously bundled native program, font, sound effect, or other prebuilt binary changed between these two build baselines. The previous pinned source archives, recipes, and third-party licenses therefore remain applicable; see [204 corresponding-source instructions](CORRESPONDING-SOURCE-204.md), [third-party notices](README.md), and [root NOTICE](../NOTICE.md).

The new source includes bounded local archives and deferred attachment handling, opt-in strict context approval with measured advisory reminders, live text and reasoning summary changes, static RP rendering, revised UI, GitHub authorization and public update UX. See [205 release notes](../docs/release-notes/205.md) and [source provenance](../docs/public-source-provenance.md). No claim of byte-for-byte reproducibility with a different signing key is made.
