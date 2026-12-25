# 续演原生 MVU 兼容层（静态子集）

适配依据：MagicalAstrogy/MagVarUpdate 官方 [初始变量/旧式更新教程](https://github.com/MagicalAstrogy/MagVarUpdate/blob/master/doc/tutorial.md)、[分层数据说明](https://github.com/MagicalAstrogy/MagVarUpdate/blob/master/doc/stat_var.md)、[当前更新命令实现](https://github.com/MagicalAstrogy/MagVarUpdate/blob/master/src/function/update_variables.ts)；不是下载或运行原插件 bundle。

- 在 RP 扩展中显式启用 MVU；默认关闭。支持手动初始 JSON/有限 JSON5（单引号、普通未引号键、注释和尾逗号；无表达式）。若未提供手工初始值，则读本故事已开启世界书中静态的 [InitVar] 条目，包括其关闭/无关键词条目；合并对象。当前选中开场白可含 <initvar> JSON </initvar> 覆盖自动初始数据，并执行其尾部静态更新。手工初值覆盖自动 initvar，选中开场的更新仍生效。
- 只在成功完成的助手正文尾部消费 <UpdateVariable> 或独立 <JSONPatch>。现代 JSONPatch 使用严格 JSON，支持 replace、delta、add/insert、remove、move，JSON Pointer ~0/~1 与数组索引/追加；旧式支持 _.set(path,value) / _.set(path,old,value)（old 兼容上游仅描述）、_.add(path,delta)（无 delta 时布尔切换）、_.insert(path,value)（数组追加）或 _.insert(path,key,indexValue)、_.delete(path) 或 _.delete(path,key/index)、_.move(from,to)。所有路径和值必须是静态字面量。旧式 [value,description] 保留说明字段，替换/增量作用于 value。没有通用 JavaScript eval、网络、文件、工具调用、模板执行。无 Zod 校验器、事件回调/复杂 JS 更新器、日期增量、赋值别名、数组值搜索删除、自动创建父路径、完整 JSON Patch RFC6902 的 copy/test、任意 EJS 条件或循环；无自动越界数值修正，只做有界、安全数据操作。
- 每个已完成回复的更新块和所选版本关联持久化；按分支完整有效楼层确定性重放。取消、未完成回复、普通用户输入、摘要、未选再生成版本不会更新。失败整楼回滚，保留原值及诊断。仅去除成功解析的末尾运输包裹，用户正文与原始更新元数据保留。每块及每条消息上限 64 Ki 字符、每楼 64 操作、深度 24、节点 8192、状态编码 128 Ki 字符、每次回放 16384 块；超过限额不应用后续块并提示。
- 当前模型请求中加入实际 stat_data 快照和静态更新协议；支持 {{get_message_variable::stat_data.路径}} 及 {{getvar::stat_data.路径}}（也可读 display_data / initialized_lorebooks），返回值不再递归执行。状态栏脚本可通过只读 Mvu 数据快照读取已选楼层。没有浏览器脚本时的 Zod schema、自定义生命周期事件和 Mvu.replaceMvuData 不应被宣称完整兼容。
- 初始条目与当前回复的更新是故事资料，不跨助手、普通聊天或另一个 IF 分支共享。脚本权限、插件网络、真实酒馆卡片与 Android 界面需要独立验证。
