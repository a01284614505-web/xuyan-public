# 续演 · 酒馆助手兼容运行时（受限 JS）

本实现仅在当前 RP 对话显式启用的脚本运行。导入脚本不会自动运行。每次事件用全新 QuickJS 沙箱，事件总预算 3 秒，沿用 64 MiB 内存 / 256 KiB 栈和输出限制；只提供当前选中消息的可见正文及明确作用域的 JSON，不提供 Android、网络、文件、Shell、DOM、WebView、模型凭据、隐私记忆或工具数据。每个脚本以事务方式提交验证过的 JSON（失败保留先前变量）；会话变量总量上限 256 KiB，消息历史只传最近最多 128 条及 128 KiB。超出范围的读取明确报错。变量不跨会话共享，即使名称为 global/character/preset。

实现的接口子集：

- getVariables / getAllVariables / replaceVariables / updateVariablesWith / insertOrAssignVariables / insertVariables / deleteVariable：chat、character、global、preset、script、当前选定消息的 message scope；extension 只映射同一脚本私有 scope，不允许读取其他脚本。
- getChatMessages（数字、负数和数值范围、角色过滤）、getLastMessageId、getCurrentMessageId；只读、不会改写原始消息或暴露未选版本。
- eventOn / eventOnce / eventMakeFirst / eventMakeLast、stop；事件类型仅 app_ready、message_sent、message_received、message_edited、message_updated、message_deleted、message_swiped、chat_id_changed（宿主仅在实际对接事件完成时触发）。每次重新注册、按脚本版本只初始化一次；状态通过变量保存，不保留 JS 闭包。事件回调必须同步。
- getButtonEvent、getScriptButtons、replaceScriptButtons、updateScriptButtonsWith、appendInexistentScriptButtons；显示原生按钮，点击时只执行所属脚本。
- 基本 Lodash 风格 JSON 路径与合并方法、简单 char/user/message ID 宏；SillyTavern.getContext 的有限只读快照和 eventSource 注册。
- Mvu.getMvuData / getCurrentMvuData：宿主原生 MVU 当前选中楼层的只读快照，不持久化重复数据；Mvu.replaceMvuData 和 parseMessage 明确不支持。

不支持传统 SillyTavern 浏览器插件依赖（DOM/jQuery DOM、ESM/远程导入、异步回调、网络、模型生成、Slash 命令、文件和设备接口），这些调用应展示可诊断错误，而非假装运行成功。脚本可使用同步 DOM-ready 风格的 $(() => {...}) 注册回调，不提供 DOM 操作。

原始接口定义参照 JS-Slash-Runner 的 @types/function/variables.d.ts、chat_message.d.ts、@types/iframe/event.d.ts、script.d.ts；本实现为独立兼容子集，不捆绑上游扩展源码或运行时。

测试：TavernRuntimeTest 包含无授权不运行、伪造结果越权/原型污染拒绝、变量/事件/按钮持久化、失败回滚、MVU 只读及作用域隔离；实际 QuickJS/Android UI 与真实用户脚本仍需验证。
## 导入与兼容性

在指定 RP 对话的「角色与 RP 设置 → 扩展 → 酒馆插件」中导入酒馆助手脚本 JSON（单一脚本、脚本树、文件夹）；也可从当前角色卡或预设的明确扩展字段提取，或检查第三方 SillyTavern 的本地 ZIP、独立 JS 和 manifest.json。单独的 manifest 只能检查，不能定位 Android 文件选择器之外的同级 JS。所有导入项默认关闭；先查看源码和兼容报告，再明确启用并保存当前 RP 配置。

酒馆助手导入支持源 ID、新本地 ID、名称、按钮、文件夹和数据，最多 32 个脚本，单个 JS 64 KiB，单个脚本数据 32 KiB，注册表源代码和数据合计 512 KiB。ZIP 解析不解包到文件系统、拒绝路径遍历和重复文件，限制压缩尺寸 2 MiB、展开 4 MiB、最多 64 项。只支持本地单入口独立 JS；依赖 DOM、ESM、多模块、Node 服务端或远程脚本的扩展不等同于兼容。导入、显示源码或检查 manifest **均不执行脚本**。

公开接口依据：[酒馆助手类型定义](https://github.com/N0VI028/JS-Slash-Runner/tree/main/%40types)；[脚本导出结构](https://github.com/N0VI028/JS-Slash-Runner/blob/main/src/type/scripts.ts)；[SillyTavern UI 扩展说明](https://docs.sillytavern.app/for-contributors/writing-extensions/)。

## 公开真实插件临时兼容测试（2026-12-23）

- StageDog/tavern_resource 的[消息接收完成时滚至消息开头](https://github.com/StageDog/tavern_resource/blob/main/dist/%E9%85%92%E9%A6%86%E5%8A%A9%E6%89%8B/%E6%B6%88%E6%81%AF%E6%8E%A5%E6%94%B6%E5%AE%8C%E6%88%90%E6%97%B6%E6%BB%9A%E8%87%B3%E6%B6%88%E6%81%AF%E5%BC%80%E5%A4%B4/index.js)（blob 72cffb914027fd7dad538e0909563ccb61f7d3fd）：检查源码后，仅在隔离 Node VM 用虚构聊天测试 JS shim。因 CHARACTER_MESSAGE_RENDERED 事件及浏览器 DOM 依赖明确拒绝；并非 Android 兼容成功。
- 官方酒馆助手变量与按钮 API 示例：在隔离 Node VM 运行，按钮使虚构好感度从 5 更新为 10，断言通过。示例为官方接口演示，不是整个真实角色卡。
- [SillyTavernExtension-JsRunner v1.0.0](https://github.com/bincooo/SillyTavernExtension-JsRunner/tree/119a164bb4dc9c4213fc579c727cf39247956fea)：对真实上游 manifest、index.js、style.css 的 Git blob 校验后，用独立 Kotlin 解析器分别检查 manifest、JS 和含这三项的临时 ZIP。3/3 如期拒绝，未保留可执行源码；依赖 ESM、CSS、DOM、异步与宿主脚本接口。未运行插件，也未声称整个上游 ZIP 通过。
- 以上均未访问真实账号、真实聊天记录、API 凭据或调用付费模型，未把任何第三方插件代码加入仓库；临时测试输入已清理。后续实机需验证 RP 管理页面、按钮、消息事件及真实用户目标脚本。
