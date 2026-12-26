# 205 UI 边界复盘

审查基线 `53818061ddd571ef442c4679933911faa77828a3`，如实区分源码核对、纯 Kotlin/JVM 测试和 Android 实机验证。

## 本次修复
- 玻璃输入栏：紧凑模式此前只依宽度 300dp 判定，未预扣输入框内的快捷消息按钮，也未预留大系统字体空间。长草稿打开全屏按钮后会进一步挤占可输入区域。现按快捷入口、系统字体倍率增加宽度门槛且预留最宽控件组合，在窄屏改稳定的双行布局，不消失原操作。
- 推理预览：原渐变比值直接除以绘制高度，短于两倍渐变区的卡片会出现倒序/超界色标，零高度更会出非有限值。现保证渐变比例有限且不超过四分之一，短卡仍保留可读中心。实际摘要滚动/计时及展开策略不变。
- 静态 RP 卡：旧 WebView renderer 终止回调仅改变 Compose 状态，等待重组销毁且仍调用 stopLoading。依 Android API 规范改独立容器立即移除/销毁已失效 WebView，正常释放不重复销毁，明确禁用老版 file-origin 访问选项。系统 WebView 缺失或初始化失败时降级现有提示，原始对话不变。JavaScript、网络、内容/文件访问、DOM、交互桥接禁用及 CSS/SVG 白名单不改变，不开放新权限。

## 核对及来源
- RikkaHub 官方上游 [ChatInput.kt](https://github.com/rikkahub/rikkahub/blob/master/app/src/main/java/me/rerere/rikkahub/ui/components/ai/ChatInput.kt) 与 Android [Compose accessibility defaults](https://developer.android.com/develop/ui/compose/accessibility/api-defaults)：保留原输入入口并保证 48dp 可交互区域。玻璃主题运行低于 API 31 时不启 blur，API 31–32 仅 blur，API 33 起才折射；保留减少效果选项。
- [Apple accessibility guidelines](https://developer.apple.com/design/human-interface-guidelines/accessibility) 建议保留字体缩放、足够前景背景对比；壁纸对比计算及独立黑白模式本轮未重写。
- [SillyTavern Regex](https://docs.sillytavern.app/extensions/regex/) 将显示与出站 prompt 正则作用域分开；续演仅静态 HTML/SVG 安全呈现，不执行网页脚本。
- Android [WebViewClient renderer lifecycle](https://developer.android.com/reference/android/webkit/WebViewClient#onRenderProcessGone(android.webkit.WebView,android.webkit.RenderProcessGoneDetail)) 与 [WebView file inclusion](https://developer.android.com/privacy-and-security/risks/webview-unsafe-file-inclusion)：renderer 失效必须清理具体实例，关闭本地文件能力。
- 已核对首次介绍仅在适当根聊天页出现、可立即关闭、设置关于重开；不依赖模型或账号，对升级/首次启动均适用。

## 验收状态
实际 Kotlin/JVM 共 14/14（玻璃 6、推理状态/公开摘要 7、短渐变 1）通过，7 Kotlin 文件 PSI 0 语法错误。未执行 Android 完整构建/真机。仍需在 Android 8/10/11/12 实测各尺寸、最大字体和横屏、系统键盘显示/隐藏、图片和渐变背景、WebView 缺失或 renderer 被系统回收、卡片 native details 展开及嵌套滚动，首次介绍与并行审批的前台焦点。后续建议按可用高度给超短屏全量弹窗复盘、TalkBack 检查和滚动可达性截图测试，不因尚未验证而扩大本次改动。
