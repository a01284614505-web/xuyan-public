# 会话轻量 RP

聊天列表底部的“轻量 RP · 导入与设置”打开管理窗口。导入 SillyTavern Chat Completion JSON 后，先查看兼容报告，选择顺序方案、填写角色/用户资料，再启用并保存。导入本身不自动开启 RP。保存为当前会话独立快照；不会修改共享助手、当前 API、模型或别的会话。已有会话和升级后的旧数据默认关闭 RP。

条目可逐项开关、编辑名称/角色/正文、上移和下移。marker 插槽的正文来自资料配置，不能通过编辑普通正文伪造。顺序方案的排序和开关分别保存，正文在当前会话的各方案间共用；修改不会影响其他会话。未列入所选方案的条目显示在列表末尾，默认关闭。只有点击“保存”才应用；取消放弃窗口中的改动。保存导入预设后，即使还没有消息，当前会话也会持久化。

“预览模型请求消息”使用同一个 `ChatRequestFactory.buildStep` 请求组装入口，不调用模型。它预览窗口内的配置草稿和当前已保存的消息分支，不包含输入框内尚未发送的文字。当前预览显示角色、文本及内容部件/工具数量，不是 Provider 序列化后的完整 HTTP 请求；图片、工具和 reasoning 等部件在请求列表内保留，预览正文不展开所有部件。无需先保存即可预览，但需启用 RP、选择方案并配置可用聊天模型。

## 兼容规则

- 以 identifier 匹配，允许同名条目。以所选 `prompt_order[].order[].enabled` 为准，覆盖 `prompts[].enabled`。100001 存在时按 Chat Completion 语义默认选它；只有一个方案时自动选择；多个其他方案要求手动选择，不合并。无方案时才回退到 prompts 顺序及 enabled 标记（缺失按关闭处理）。重复 identifier、重复引用/方案 ID、错误结构拒绝导入；缺失引用显示警告并跳过。
- `injection_position=0` 保持相对顺序和 system/user/assistant 角色；depth/order 不参与相对位置计算。
- `injection_position=1` 仅支持 `injection_depth=0`：放在有效历史末尾、历史插槽后续相对提示之前。按 injection_order 升序、同序按 assistant/user/system 分组，同角色文本按方案顺序以换行连接。这是酒馆反转内部历史列表后的最终顺序。更深注入、绝对位置 marker、非空 injection_trigger 和其他位置保留字段并报告跳过，不猜测替代位置。
- `charDescription`、`charPersonality`、`scenario`、`personaDescription` marker 对应会话资料；`chatHistory` 插槽保留有效历史一次。未启用该插槽时仍在相对条目后保留历史一次，避免丢失本轮输入。世界书、示例及其他 marker 无数据源，保留并明确警告，不当作普通空条目。
- 一次性、不递归地替换 `{{user}}`、`{{char}}`、`{{description}}`、`{{personality}}`、`{{scenario}}`、`{{persona}}`（宏名不区分大小写）。用户名称/角色名称首次默认取显示昵称/助手名称，其余资料独立填写，不把普通陪伴系统提示当作角色描述。未知宏原样保留并在报告中扫描，包括禁用条目。历史宏（例如 lastMessage、chatHistory 文本宏）不展开，不定义插件变量；唯一历史来源是有效消息列表，而不是宏的字符串展开。
- 导入源配置作为惰性数据留在会话快照；按字段名递归过滤常见 key/token/secret/password/authorization 等凭据字段，不将其写入 API 配置。这不是自由文本的秘密识别器，正文/脚本字符串仍作为用户数据保留。导入文件不超过 2 MiB、prompts 不超过 2000 条、元数据递归不超过 64 层。
- 所有采样参数（包括 temperature/top_p/top_k/max_tokens/context）、URL 和模型名均不应用，继续使用原有助手/Provider 参数；未实现的字段列入兼容报告。
- xiaobai_ext、scheduledTasks、JS、STscript、Slash Commands、正则及互动 HTML 不执行。预设文字只进入临时请求消息，不进入聊天记录。没有新增自动模型调用。

## 隔离与恢复

RP 请求不加入普通助手系统提示、会话自定义普通系统提示、个人记忆、模式/Lorebook 注入、时间/工作区提醒、模板、OCR 和助手正则。文档仍走本地文档转换。RP 回合不创建本地/MCP/搜索/技能工具，模型内置工具也在本回合关闭。隔离值只用于请求上下文，不写回共享助手，关闭 RP 后恢复普通请求路径。

有效分支仍沿用上下文条数限制和压缩检查点；压缩请求继续共用同一组装入口。已有工具消息及 reasoning 部件不被 RP 编排器改写，Provider 实现未修改。已启用 RP 的会话从个人记忆整理、记忆读取/搜索及普通助手的回忆工具结果中排除；用户自身的聊天搜索不受影响。关闭 RP 后会话恢复普通记忆资格；以前已写入个人记忆的内容不会自动删除，切换前已经开始的后台任务也不能撤回。希望长期隔离的 RP 会话应保持启用。

## 验证状态

只运行 `python3 tools/rp-lite/check_static.py`（自编 fixture 结构和源码接线断言）与 `git diff --check`；这些检查不能证明 Kotlin 可编译或 Android 运行正确。新增 `RpPresetTest` 和会话快照/空白会话持久化回归用例留待后续获准构建时执行。本轮没有运行 Gradle、Kotlin 编译、Provider 请求、模拟器或真机；原始上传文件未挂载，也没有对其做过导入验证。

后续获准构建后，需要执行这些 JVM 回归用例及普通聊天/DeepSeek 工具推理回传/压缩回归，并在约 4 英寸真机核验入口可达、键盘遮挡、长中文标签、滚动和大预设导入/保存恢复。320dp 仅做静态布局压力参考，不是本轮设备实测宽度。上限附近的预设会因保留源数据和快照增加数据库体积，需补测大配置持久化及备份恢复；当前不宣称大文件实机可用。

## 语义参考

- [SillyTavern openai.js](https://github.com/SillyTavern/SillyTavern/blob/release/public/scripts/openai.js)：setupChatCompletionPromptManager 的 100001；populationInjectionPrompts 的排序、分组与反转。
- [SillyTavern PromptManager.js](https://github.com/SillyTavern/SillyTavern/blob/release/public/scripts/PromptManager.js)：getPromptsForCharacter、getPromptOrderForCharacter、getPromptCollection 的 identifier 与 enabled 语义。

参考的是开发时读取的 release 分支源码，不声称兼容所有酒馆版本或扩展。
