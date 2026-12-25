# Corresponding Source / 204 对应源码及重建

## 原样分发的 204

204 私有开发版的实际构建基线为 `e4bc337301485d38b4d4b43d9746bc7b39a335f6`，构建日期 2026-12-25。公开源码快照保留该版本的运行源、构建输入、字体、音效、原生库及原始版本配置。仅公开文档、许可、隐私审核及非运行测试 fixture 有区别：原真实 SSE 录制资料已由合成事件与预期值替换；构建缓存与私有开发历史不属于运行源码，不应公开。构建基线标识用于精确说明来历，不提供私人仓库访问地址。请以公开发布标签对应的源码快照及 `SHA256SUMS.txt` 为准。

| 已签名安装包 | SHA-256 |
|---|---|
| Xuyan-RP-Play-3.3.1-204-arm64.apk | `d9e22df3c0f4f1924bacff7cc8f663c78f83fdf4f2a7535281b053484810c0c7` |
| Xuyan-RP-Play-3.3.1-204-universal.apk | `3c334bbef39f27ba1dff63c0ac3975083eeba46183a055a11abffb97c7d4ccc8` |

Package: `app.xuyan.rpplay1`; versionName 3.3.1; versionCode 204; minSdk 26; original release signing certificate SHA-256 `a600e3079d136b494f3a15c247c4ae390956563c867487355fa9e3c77ff1a805`. Public signing keys are not required for study or modifying source; local builds use your own signing key and can use a different package identifier, and do not claim to reproduce the publisher's signature. See root Gradle files for build and configuration options.

## Source retrieval for bundled native code

The following are the upstream distribution locations for the source and the build scripts of the prebuilt native programs in this release. They are not binary-only download locations. Preserve the pinned versions, the complete sources, Make/CMake/patch/build instructions, and included license texts when redistributing those programs. If a source link becomes unavailable, please notify the release maintainer so equivalent source access can be restored.

### 1. PRoot + static libraries

The four shipped PRoot files match the upstream RikkaHub Android build [run 39001421077](https://github.com/rikkahub/termux-packages/actions/runs/39001421077) ([contents and SHA logs arm64](https://github.com/rikkahub/termux-packages/actions/runs/39001421077/job/117304968572), [x86_64](https://github.com/rikkahub/termux-packages/actions/runs/39001421077/job/117304968720)); upstream integration commit `bf8ff5a27482c7e87cebdc0b0a71cac0dbed7c69`. The recorded binary SHA-256 values:

| ABI | executable | loader |
|---|---|---|
| arm64-v8a | `3c5b3e4cd1da43b0ecada2fd3f7b1e276385abc13a6546ebde2c77664b1dc65d` | `cbdef0e652c2b78af25d867e1719fdebbb0915e25aae2dd35b3b5c1835f6b551` |
| x86_64 | `2ad8fccdaa0fa5057fc6d5e32f2b90bd8e7fdcd6f7ba85d60a5f440d5b62c068` | `a836b0569c84b1661333d16bacf6b396ff08fea816a5c936a82e08ddeeca8341` |

Exact build repository: [rikkahub/termux-packages@655ffad0415e365bdcc510611ba4403dfe386542](https://github.com/rikkahub/termux-packages/tree/655ffad0415e365bdcc510611ba4403dfe386542) — [complete source archive](https://github.com/rikkahub/termux-packages/archive/655ffad0415e365bdcc510611ba4403dfe386542.tar.gz). It contains the relevant build infrastructure and package recipes. Exact recipe copies are available here as non-executable text: [PRoot](recipes/proot-build.sh.txt), [libtalloc](recipes/libtalloc-build.sh.txt), [libandroid-shmem](recipes/libandroid-shmem-build.sh.txt), [Android CI/extraction and ELF checks](recipes/build_proot_android.yml.txt). The package recipes declare the following source archive digests:

| Source | Download and browse | SHA-256 in recipe |
|---|---|---|
| PRoot 5.1.107.96 | [source ZIP](https://github.com/termux/proot/archive/v5.1.107.96.zip), [source tree](https://github.com/termux/proot/tree/a179d3e8a4e045aaa1fb8cc3284f23509d96d353) | `75f654fe60dea92dabff2bf083ae8bfe4f91baa6a1a374786a6bf391015eebaa` |
| talloc 2.5.0-1 (including libreplace) | [source archive](https://www.samba.org/ftp/talloc/talloc-2.5.0.tar.gz), [upstream tag](https://github.com/samba-team/samba/tree/talloc-2.5.0) | `912afa237510ae542a7733998eb18a12bcda35ab6729c8e2ddb43e8d0ebab007` |
| libandroid-shmem 0.7 | [source archive](https://github.com/termux/libandroid-shmem/archive/refs/tags/v0.7.tar.gz), [source tree](https://github.com/termux/libandroid-shmem/tree/7f0bd7e25dbdd146265aff7c6a890029e374622d) | `1e5ff8459bc0a8c229dd8a94b27d119987e09ef3414331c2b5ebfff20b98e867` |

Build from the exact Termux package repository with its prescribed Docker infrastructure and toolchain configuration:

```sh
git clone https://github.com/rikkahub/termux-packages.git
cd termux-packages
git checkout 655ffad0415e365bdcc510611ba4403dfe386542
./scripts/run-docker.sh ./build-package.sh -I -f -a aarch64 proot
./scripts/run-docker.sh ./build-package.sh -I -f -a x86_64 proot
```

The workflow extracts `bin/proot` and `libexec/proot/loader` from each architecture's package into `libproot_exec.so` and `libproot_loader.so`. It validates the correct ELF architecture and static non-system dependencies, as shown in the included CI recipe. PRoot is GPL-2.0-or-later; talloc and libreplace are LGPL-3.0-or-later, with their associated Samba GPLv3 distribution license retained. libandroid-shmem is BSD-3-Clause. Complete licenses are provided in [the notices](README.md). These pointers are intended to supply corresponding source; they are not a new guarantee of byte-for-byte reproducibility on a current runner, and no rebuild was performed for this document.

### 2. SQLite simple tokenizer

`app/src/main/jniLibs/{arm64-v8a,x86_64}/libsimple.so` corresponds to [wangfenjin/simple v0.6.1](https://github.com/wangfenjin/simple/tree/ea854b0a727e9f15f4878ad0ae9f1b738a92afe4) — [complete source archive](https://github.com/wangfenjin/simple/archive/ea854b0a727e9f15f4878ad0ae9f1b738a92afe4.tar.gz). RikkaHub's [rebuild commit 2b522f99090755f8d8ffd9a776e91157f7470867](https://github.com/rikkahub/rikkahub/commit/2b522f99090755f8d8ffd9a776e91157f7470867) states the concrete change: recompile with the upstream Android workflow's settings `NDK 29.0.14206865`, `android-21`, Release, static libc++, and `-DSIMPLE_WITH_JIEBA=OFF`; normalize debug path strings through `-ffile-prefix-map`. The included [upstream CI](recipes/simple-v0.6.1-ci.yml.txt) gives build options, including the original Android ABI settings. To reproduce the source build, use that pinned tag and Android toolchain and mirror the Android job, add the indicated `SIMPLE_WITH_JIEBA=OFF` flag, and make the file-prefix map refer to a neutral checkout path. The exact original prefix-map value was not recovered.

Simple incorporates `contrib/pinyin.txt` from [pinyin-data v0.15.0 source](https://github.com/mozillazg/pinyin-data/tree/fa9761fff402f8560196b1ba085c437c52b56d7c), plus its vendored SQLite amalgamation and build wrapper and CMakeRC. The source archive contains these files. CMakeRC reference: [2.0.0](https://github.com/vector-of-bool/cmrc/tree/2.0.0); bundled CMakeRC declares 2.0.0 but is modified. cppjieba is disabled in the shipped libsimple binary. See [licenses](README.md): simple dual MIT/GPL3+ (MIT selected), pinyin-data MIT, CMakeRC MIT, SQLite public-domain and wrapper BSD-3-Clause.

The NDK r29 runtime C++ licenses are provided with the NDK and the LLVM license family above; exact Android revision is available in the NDK's `clang_source_info.md` ([NDK r29](https://github.com/android/ndk/wiki/Changelog-r29)); the upstream libc++/libc++abi/libunwind/compiler-rt reference source and license texts are under [LLVM 21.1.0](https://github.com/llvm/llvm-project/tree/llvmorg-21.1.0). Retain the Android NDK's matching source/license notices for any redistributed static runtime.

## Other bundled assets and tools

- Google Sans Flex 4.005: [source and release](https://github.com/googlefonts/googlesans-flex/tree/v4.005), [OFL](licenses/Google-Sans-Flex-OFL-1.1.txt). Existing font bytes unchanged.
- JetBrains Mono 2.304: [source and release](https://github.com/JetBrains/JetBrainsMono/tree/v2.304), [OFL](licenses/JetBrains-Mono-OFL-1.1.txt). Existing font bytes match that project's tag.
- Vineflower 1.12.0: [source](https://github.com/Vineflower/vineflower/tree/1.12.0) / [verified version's release](https://github.com/Vineflower/vineflower/releases/tag/1.12.0); preserve Apache-2.0 notices.
- Gradle Wrapper: wrapper JAR matches older official [Gradle wrapper checksums](https://gradle.org/release-checksums/) in the 6.6–7.0.2/6.9.x series; exact version not uniquely identifiable because official versions share this JAR; distribution configuration currently downloads Gradle 9.6.0. [Gradle 6.9.4 source](https://github.com/gradle/gradle/tree/v6.9.4) and [license](licenses/Gradle-LICENSE.txt); no claim the bundled wrapper JAR is 9.6.0.

All dependent build instructions and package identifiers remain in the actual corresponding source. Neither these notices nor the original release include private signing materials, account data or credentials. Release artifacts may be installed manually; a modified local build signed with a different key cannot overlay the publisher's original installed application.

The distinct runtime features added by 204 are documented in [release notes](../docs/release-notes/204.md), with test and actual runtime verification boundaries. Nothing in this source notice represents a rebuilt APK or model usage.
