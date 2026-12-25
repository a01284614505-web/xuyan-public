# 2026-12-24 界面同步核对 / UI sync review

- 比较基线：续演 [27ac3556](https://github.com/a01284614505-web/xuyan/commit/27ac35568e735d13f0011b59f8b2cd91590df886)（203 完整功能），上游 [RikkaHub 920ad00c](https://github.com/rikkahub/rikkahub/commit/920ad00cbb027a7281da6341f6d776ff9b19d3b4)（master，2026-12-24）。
- 外观参考： [Claude 2026-11 Material 3 Android 更新实录](https://9to5google.com/2026/11/23/claude-android-material-3-update/)；[真实安卓采集截图](https://techdevnotes.com/apps/android/claude/com.anthropic.claude/screenshots)（2026-10），不是 Google Play 宣传素材。尺寸为续演设计值，不宣称是 Claude 的精确实现。未复制 Claude 图像或品牌素材。

## 已有上游能力，不必覆盖

| UI / 能力 | 核对 |
|---|---|
| 输入框毛玻璃 / 模糊 | `ChatInputHaze.kt` 与上游文件逐字节一致，Haze blur/glass、主题响应、透明容器均已接入。新版保留原 Haze 2.1.0 渲染器并增加统一设备策略：Android 8–11 不创建捕获层、不进行模糊/玻璃渲染；Android 12/12L 支持普通模糊；Android 13+ 允许普通模糊与折射玻璃。用户的背景设置及既有玻璃自动模式保留，开关显示真实有效状态，不把设备降级回写为永久偏好。参考 [Haze 2.1.0](https://chrisbanes.github.io/haze/2.1.0/blur/platforms/) 和 [Android RenderEffect](https://developer.android.com/reference/android/graphics/RenderEffect)。 |
| 主题选择、自定义预设 | `SettingThemePage.kt`、`PresetThemeButton.kt`、`CustomThemeButton.kt` 和多个主题预设已与上游一致。续演的书页、玻璃、消息正文/气泡与阅读风格设置是额外实现，应保留。 |
| 聊天三点菜单 | 已是按主题不透明的 `surfaceContainerHigh` 和 22dp 圆角，不能再改为固定深色。 |
| 上下文压缩界面 | 已有步进编辑、滚动适配和续演独有的上下文使用量提示，不能直接替换成不含使用量的上游版本。 |
| 窄屏模型列表 | 续演有键盘和小屏高度适配；保留可滚动筛选、关闭入口与全屏紧凑布局，而不退回固定 80% 高度。 |

## 此轮用户界面变动

- 聊天模型选择器移除重复“连接模型”入口，首次配置与设置连接仍可用。
- 发送/停止圆底由 48dp 改为 36dp，保留 48dp 交互区域、现有箭头、停止、长按/队列和无障碍语义。
- RP 预设页面使用上游相同的 Material 3 CardGroup / FilterChip / 主题色分组，保留完整提示词顺序、条目启停、拖动、编辑、世界书、酒馆脚本、存盘及分支逻辑。
- RP 导入菜单使用与聊天菜单一致的不透明动态主题、22dp 圆角和阴影；选中项、未选中项与提示文字采用各自主题对比色；全屏 RP 页复用现有阅读背景和玻璃主题容器，避免固定色或额外昂贵背景模糊。

## 后续可移植但需独立验收

- 上游可见思考摘要 CARD/TEXT 两种布局涉及 `DisplaySetting`、`ChainOfThought`、推理与工具消息展示和字符串；应单独合并并验证流式摘要、工具消息及暗色/阅读主题，不能覆盖续演已修复的 GPT 可见摘要功能。
- 上游新的 Home tab / Profile 页面与导航、助手和历史列表存在多文件耦合；先保持续演现有导航与聊天输入，不直接移植完整上游架构。
- 本轮直接同步上游 `ChatMessageNerdLine.kt` 的用量详情底部抽屉/分组数值展示；Token 用量计算、数据来源及格式保持原逻辑，复用现有字符串与 CardGroup。
- 此轮不切换模型、记忆、Agent 工作模式、数据库、签名或更新源。真实设备视觉、键盘遮挡及 Android 12/13+ GPU 效果仍需设备确认；用户另明确允许临时 Android 10 软件模拟器以实拍 UI（不作现代玻璃 GPU 效果证明），正式 APK 构建仍暂停。

## 当前源码验收

203 初始 CI 在用户要求暂停正式打包前完成 1381 项（1379 通过，0 失败，2 跳过）及 Android instrumentation 编译。UI 调整本地 14 模块全量回归成功，新增用量抽屉和模糊 SDK 策略后重跑应用模块，14 模块报告合计 1385 项、1383 通过、0 失败、2 原有样本缺失跳过（含 4 项 SDK 门控测试）。正式签名 Release 尚未生成。


## 203 玻璃配色修订
采用月白（#F7F8FA）、雾蓝（#DCE9F4）和淡灰紫（#E8E2F1）的低饱和光晕；深色使用墨蓝灰（#191F29）与蓝紫边缘光晕。保留原生主题 ID、书页模式、背景效果开关和旧版 SDK 降级策略。Material 3 的强调色、容器、文字、描边和反转颜色同步冷灰蓝化，错误状态仍使用现有语义红色。聊天正文优先保持清晰，颜色预览图为依据源代码配色绘制的设计示意，而非模拟器截图。
