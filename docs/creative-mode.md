# Agent 创造模式

在 **设置 → 主动陪伴 → 创造模式** 中选择一位助手并确认本地专项授权。默认关闭，授权只对这位助手的普通对话及使用工具的主动表达有效，独立 RP 和其他助手不获得权限。需配置支持 Tool Calling 的模型。关闭立即拒绝后续创造工具调用，已有文件仍可查看和删除。

每个助手有独立的设备内私有目录（不进入系统备份）：

- skills/<name>/SKILL.md — 使用已有 Skill frontmatter 解析器；同样的 name/description 规范，写入后可按需加载。
- plugins/<name>/plugin.json — 包含 version、name、description、source 的可调用插件。source 是一个接收 JSON 输入并返回结果的 JavaScript 函数表达式。例如 input => input.values.reduce((a,b)=>a+b,0)。

Agent 可调用 creative_list、creative_read_skill、creative_save_skill、creative_read_plugin、creative_save_plugin、creative_run_plugin。不要手工搬运目录；写入后立刻可以从 registry 列举和调用，无需重启。用户可在设置中查看、删除所有所选助手的条目。插件使用已有受限 QuickJS（最长 3 秒、既有内存/堆栈限制），没有 shell、网络、文件、设备或密钥接口；没有任意原生代码加载。

每类最多 24 项，单文件 48 KiB，插件源码 32 KiB，调用输入 16 KiB。拒绝越界名字和链接，写入原子替换。创造授权不扩大 GitHub、MCP 或已有工作区权限，也不能通过模型工具自行授予。
