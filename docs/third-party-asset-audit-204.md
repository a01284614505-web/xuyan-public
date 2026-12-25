# 204 资产出处与再分发记录（2026-12-25）

本记录对应2026-12-25构建204；不等同于正式法律意见。保持原版运行资源，补充上游及第三方出处与归属。

## 已确认的主要二进制出处

| 组件 | 核实结果与公开发行要求 |
|---|---|
| Google Sans Flex | 实际字体名称表显示 4.005、SIL OFL 1.1；SHA-256 `c6d53424121196b81de816b8daccf200e285dd506df43766db3d7e8cdf06ee30`，与 RikkaHub 添加变更字节一致。官方 [v4.005](https://github.com/googlefonts/googlesans-flex/releases/tag/v4.005) / [OFL](https://github.com/googlefonts/googlesans-flex/blob/v4.005/OFL.txt)；尚未将官方发布 ZIP 中该字体逐字节比对。保留版权、OFL 与来源。 |
| JetBrains Mono | 实际 2.304，SHA-256 `662a196d58f1183bf2d77428b6d5283fe3f45161ab021bea4036bc98e5cac016`，与官方该 tag 的 variable font 字节一致。[OFL](https://github.com/JetBrains/JetBrainsMono/blob/v2.304/OFL.txt)。 |
| Simple / libsimple | 精确匹配 RikkaHub commit `2b522f99090755f8d8ffd9a776e91157f7470867`：上游 [simple v0.6.1](https://github.com/wangfenjin/simple/tree/v0.6.1)，Android NDK29 / android-21 / Release 静态 libc++ / SIMPLE_WITH_JIEBA=OFF。可选 MIT（[许可证](https://github.com/wangfenjin/simple/blob/v0.6.1/LICENSE)）；[pinyin-data v0.15.0](https://github.com/mozillazg/pinyin-data/blob/v0.15.0/LICENSE) MIT，SQLite amalgamation public domain、[构建 wrapper BSD-3-Clause](https://github.com/wangfenjin/simple/blob/v0.6.1/contrib/sqlite3/LICENSE)；补齐 CMakeRC、LLVM libc++ 等实际依赖 notices 与构建方法。 |
| PRoot | 四个候选二进制通过[上游成功 CI](https://github.com/rikkahub/termux-packages/actions/runs/39001421077)逐个 SHA-256 对应，构建源码 [rikkahub/termux-packages@655ffad](https://github.com/rikkahub/termux-packages/tree/655ffad0415e365bdcc510611ba4403dfe386542) 的[配方](https://github.com/rikkahub/termux-packages/blob/655ffad0415e365bdcc510611ba4403dfe386542/packages/proot/build.sh)，[termux/proot v5.1.107.96](https://github.com/termux/proot/tree/v5.1.107.96)，GPL-2.0-or-later。静态依赖 talloc 2.5.0-1（[source](https://www.samba.org/ftp/talloc/talloc-2.5.0.tar.gz)、[配方及补丁](https://github.com/rikkahub/termux-packages/tree/655ffad0415e365bdcc510611ba4403dfe386542/packages/libtalloc)、核心 LGPL-3.0-or-later/配方标GPL3，需保留 libreplace 的相应许可），[libandroid-shmem v0.7 BSD-3](https://github.com/termux/libandroid-shmem/blob/v0.7/LICENSE)。公开发行前提供完整对应源码、配方、工具链、补丁与各完整许可证。 |
| Vineflower | 1.12.0，SHA-256 `1dfcfe974395734fa467ce620661c7623d05ba83670de0529b1fbd63ff548b9d`，字节匹配[官方发布](https://github.com/Vineflower/vineflower/releases/tag/1.12.0)，[Apache-2.0](https://github.com/Vineflower/vineflower/blob/1.12.0/LICENSE.md)。 |
| Gradle Wrapper | 现有 wrapper JAR hash 对应[官方发布校验值](https://gradle.org/release-checksums/)中的较早 6.6–7.0.2/6.9.x JAR，并非配置里的9.6.0本身；[Apache-2.0](https://github.com/gradle/gradle/blob/v6.9.4/LICENSE)。保留版权及许可，后续可更新到对应当前官方 Gradle 的 wrapper。 |

## 上游运行资产说明

- 原有四个短提示音：`asr_start.mp3`、`asr_stop.mp3`（录音提示）；`bingbingbing.mp3`、`gangguan.mp3`（关于页彩蛋）。维护者表示其为 AI 合成效果音；204 沿用上游原文件，本次未核实合成记录或播放、替换音效。
- launcher / monochrome icon 与上游 RikkaHub 的原有图标一致。续演为独立第三方衍生版本，不代表 RikkaHub 官方、不暗示授权背书；保留原作者及许可证归属。
- 已补充的完整许可证、固定对应源码、构建配方及依赖说明位于 [third_party](../third_party/README.md)。未对现有 204 安装包重新构建或改变运行资源。
