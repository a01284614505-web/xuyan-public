# Third-party notices / 第三方许可说明 — RP Play 3.3.1（204）

续演独立衍生自 [RikkaHub](https://github.com/rikkahub/rikkahub)，不是上游官方应用、服务、下载渠道、商业合作或背书。保留原作者、贡献者、版权及 [GNU AGPL v3.0](../LICENSE)。本目录中的第三方完整许可原文保留各自的版权和条款，不因续演自身采用 AGPL 而改变；请勿删除。上游原始标识在 204 历史安装包中仍存在，仅为保留历史代码/资产；不表示上游许可之外的商标授权或项目合作。RikkaHub 原有捐赠入口仍指向上游，不是续演捐赠。

## 捆绑组件 / Bundled components

| Google Sans Flex | [许可证原文](licenses/Google-Sans-Flex-OFL-1.1.txt) | [上游原文件](https://github.com/googlefonts/googlesans-flex/blob/v4.005/OFL.txt) |
| JetBrains Mono | [许可证原文](licenses/JetBrains-Mono-OFL-1.1.txt) | [上游原文件](https://github.com/JetBrains/JetBrainsMono/blob/v2.304/OFL.txt) |
| simple | [许可证原文](licenses/simple-LICENSE.txt) | [上游原文件](https://github.com/wangfenjin/simple/blob/v0.6.1/LICENSE) |
| pinyin-data | [许可证原文](licenses/pinyin-data-MIT.txt) | [上游原文件](https://github.com/mozillazg/pinyin-data/blob/v0.15.0/LICENSE) |
| SQLite wrapper | [许可证原文](licenses/sqlite-build-wrapper-BSD-3-Clause.txt) | [上游原文件](https://github.com/wangfenjin/simple/blob/v0.6.1/contrib/sqlite3/LICENSE) |
| PRoot | [许可证原文](licenses/PRoot-COPYING.txt) | [上游原文件](https://github.com/termux/proot/blob/v5.1.107.96/COPYING) |
| android-shmem | [许可证原文](licenses/libandroid-shmem-BSD-3-Clause.txt) | [上游原文件](https://github.com/termux/libandroid-shmem/blob/v0.7/LICENSE) |
| Vineflower | [许可证原文](licenses/Vineflower-LICENSE.txt) | [上游原文件](https://github.com/Vineflower/vineflower/blob/1.12.0/LICENSE.md) |
| Gradle Wrapper | [许可证原文](licenses/Gradle-LICENSE.txt) | [上游原文件](https://github.com/gradle/gradle/blob/v6.9.4/LICENSE) |
| talloc | [许可证原文](licenses/talloc-LGPL-3.0.txt) | [上游原文件](https://github.com/samba-team/samba/blob/talloc-2.5.0/lib/talloc/LICENSE) |
| Samba GPL | [许可证原文](licenses/Samba-GPL-3.0.txt) | [上游原文件](https://github.com/samba-team/samba/blob/talloc-2.5.0/COPYING) |
| CMakeRC | [许可证原文](licenses/CMakeRC-MIT.txt) | [上游原文件](https://github.com/vector-of-bool/cmrc/blob/2.0.0/LICENSE.txt) |
| Termux packages | [许可证原文](licenses/Termux-packages-LICENSE.md) | [上游原文件](https://github.com/rikkahub/termux-packages/blob/655ffad0415e365bdcc510611ba4403dfe386542/LICENSE.md) |
| LLVM libc++ 21 | [许可证原文](licenses/LLVM-libcxx-LICENSE.txt) | [上游原文件](https://github.com/llvm/llvm-project/blob/llvmorg-21.1.0/libcxx/LICENSE.TXT) |
| LLVM libc++abi 21 | [许可证原文](licenses/LLVM-libcxxabi-LICENSE.txt) | [上游原文件](https://github.com/llvm/llvm-project/blob/llvmorg-21.1.0/libcxxabi/LICENSE.TXT) |
| LLVM libunwind 21 | [许可证原文](licenses/LLVM-libunwind-LICENSE.txt) | [上游原文件](https://github.com/llvm/llvm-project/blob/llvmorg-21.1.0/libunwind/LICENSE.TXT) |
| LLVM compiler-rt 21 | [许可证原文](licenses/LLVM-compiler-rt-LICENSE.txt) | [上游原文件](https://github.com/llvm/llvm-project/blob/llvmorg-21.1.0/compiler-rt/LICENSE.TXT) |

LLVM 文件保留官方 LLVM v21.1.0 的对应组件许可原文；libsimple 历史构建所用 NDK r29 是 Android clang-r563880c 工具链，Android 的准确源修订以该 NDK 分发的 `clang_source_info.md` 为准，不将上表的 LLVM 参考版本声称为字节级匹配的 Android 工具链。见 [Android NDK r29 changelog](https://github.com/android/ndk/wiki/Changelog-r29)。libreplace 的版权说明见 [talloc-2.5.0 源文件](https://github.com/samba-team/samba/blob/talloc-2.5.0/lib/replace/replace.c)，其中明确 LGPL-3.0-or-later；对应完整 GPL/LGPL 文本在上表。

SQLite amalgamation 的 [上游版权说明](https://sqlite.org/copyright.html) 为 public domain；其 CMake 构建包装器则另有 BSD-3-Clause 许可。CMakeRC 内嵌副本标记 2.0.0，与上游脚本有差异，保留上游原始 MIT。simple 双许可中选用 MIT 条款；PRoot 使用 GPL-2.0-or-later，并保留与静态 LGPL-3.0-or-later 组件相容的 GPLv3/LGPLv3 条款。详细源码、版本、构建配方和受验证哈希见 [对应源码与重建说明](CORRESPONDING-SOURCE-204.md)。

已纳入源码的其他组件保留自身许可证，例如 [Termux terminal](../terminal/LICENSE)、[Material Color Utilities](../material3/material-color-utilities/kotlin/LICENSE)。所有 Gradle 依赖的明确标识和版本见 [版本目录](../gradle/libs.versions.toml) 及模块 Gradle 文件；各独立组件发布物内的 META-INF 版权、许可和 NOTICE 仍适用。本表针对本仓库直接保留的字体、原生可执行文件及构建 JAR，不是对所有 Maven/npm 传递依赖进行再授权或声称完成全量法律审计。

## 204 原有界面资产

204 的四个原始应用音效保留原样；续演维护者报告它们是 AI 合成音效。尚未取得上游独立的制作/授权声明，本项目不把维护者的说明表述成独立核实过的权属证明，不保证音效及其他独立资产具有 AGPL 以外的额外授权。任何权利主张可通过项目公开 Issue 或保密渠道反馈（不要提交聊天记录或密钥）。未来更换标识或资源时应重新构建并使用不同版本，而不是以新源码冒充原始 204 二进制。

All upstream and third-party rights, copyright notices and licenses remain in force. Build 204 retains its original app assets: the maintainer reports that the four existing short application effects are AI-synthesized; their independent provenance has not been verified. This is not a certification of independent rights. Upstream logos and product names are used only to identify the historical derivative; they do not imply endorsement. If an asset is subsequently replaced, release the changed runtime separately, never misrepresent the original binary as built from modified runtime inputs.


## 4.0 Beta 新增 Tavern 库

| 组件 | 许可证文本 | 固定发行源 |
|---|---|---|
| jQuery 3.7.1 | [MIT](../app/src/main/assets/tavern-browser/jquery-3.7.1.LICENSE.txt) | [npm](https://registry.npmjs.org/jquery/-/jquery-3.7.1.tgz) |
| Vue 3.5.13 | [MIT](../app/src/main/assets/tavern-browser/vue-3.5.13.LICENSE.txt) | [npm](https://registry.npmjs.org/vue/-/vue-3.5.13.tgz) |
| Lodash 4.17.21 | [MIT](../app/src/main/resources/tavern/lodash-4.17.21.LICENSE.txt) | [npm](https://registry.npmjs.org/lodash/-/lodash-4.17.21.tgz) |
| Zod 4.1.11 | [MIT](../app/src/main/resources/tavern/zod-4.1.11-LICENSE.txt) | [npm](https://registry.npmjs.org/zod/-/zod-4.1.11.tgz) |

BetterText 等 Maven 依赖准确版本及库源码见 [对应源码](CORRESPONDING-SOURCE-207.md)。
