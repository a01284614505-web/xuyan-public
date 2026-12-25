package me.rerere.rikkahub.data.rp

import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart

/** Shared by request construction and preview. Never rewrites a history message or its tool/reasoning parts. */
object RpAssembler {
    private val macro = Regex("\\{\\{((?:[^{}]|\\{(?!\\{)|\\}(?!\\}))++)\\}\\}")
    private val markerFields = mapOf(
        "charDescription" to "description",
        "charPersonality" to "personality",
        "scenario" to "scenario",
        "personaDescription" to "persona",
        "dialogueExamples" to "examples",
    )

    data class Result(val messages: List<UIMessage>, val warnings: List<String>, val sources: List<String> = messages.map { "当前历史" })

    fun assemble(config: RpConfig, history: List<UIMessage>, mvuHistory: List<UIMessage> = history): Result {
        val warnings = linkedSetOf<String>()
        val preset = config.preset ?: basicRpPreset()
        if (!config.enabled) return Result(history, listOf("RP 未启用"))
        warnings.addAll(preset.importWarnings)
        warnings.addAll(config.card?.warnings.orEmpty())
        val order = preset.orders.find { it.id == preset.selectedOrder }
        require(order != null) { "请先选择 RP 顺序方案" }
        val profile = config.profile
        val values = mapOf(
            "user" to profile.user, "char" to profile.character,
            "description" to profile.description, "personality" to profile.personality,
            "scenario" to profile.scenario, "persona" to profile.persona,
            "examples" to config.card?.examples.orEmpty(),
        )
        val mvu = if (config.extensions.mvu.enabled) RpMvu.replay(config, mvuHistory) else null
        warnings.addAll(mvu?.warnings.orEmpty())
        val runtime = RpMacros(history, warnings, config.extensions.bindings, mvu?.currentData)
        fun expand(text: String, fromPreset: Boolean): String = macro.replace(text) { match ->
            values[match.groupValues[1].lowercase()]?.also {
                if (it.isBlank()) warnings += "宏 ${match.value} 对应资料为空"
            } ?: runtime.resolveMvu(match.groupValues[1]) ?: (if (fromPreset) runtime.resolve(match.groupValues[1]) else null) ?: match.value.also {
                warnings += "未支持的宏（保留原文，不执行）：$it"
            }
        }
        fun format(key: String): String? =
            (preset.source[key] as? kotlinx.serialization.json.JsonPrimitive)
                ?.takeIf { it.isString }?.content?.takeIf { it.isNotBlank() && it.length <= 4096 }
        fun start(key: String): UIMessage? = format(key)?.let {
            val value = expand(it, true)
            if (value.isBlank()) null else UIMessage(role = MessageRole.SYSTEM,
                parts = listOf(UIMessagePart.Text(value)), isSynthetic = true)
        }
        val entries = preset.entries.associateBy { it.identifier }
        val relative = mutableListOf<UIMessage>()
        val byDepth = sortedMapOf<Int, MutableList<Pair<Int, UIMessage>>>()
        val sources = mutableMapOf<String, String>()
        fun UIMessage.label(value: String) { sources[id.toString()] = value }
        fun sourceOf(message: UIMessage) = sources[message.id.toString()] ?: when {
            message.isRpOpening -> "角色卡 · 当前开场"
            message.isContextCheckpoint -> "当前历史 · 摘要"
            else -> "当前历史"
        }
        val outgoing = RpExtensionEngine.request(config, RpMvu.visibleHistory(config, history), warnings)
        val slots = mapOf(true to "worldInfoBefore", false to "worldInfoAfter")
        val world = config.world
        val hits = world?.resolve(history, profile, warnings, if (mvu != null) runtime::resolveMvu else null) { before ->
            val slot = slots.getValue(before)
            val marker = entries[slot]
            marker == null || (marker.marker && marker.position == 0 && !marker.hasTriggers &&
                marker.role == "system" && order.items.any { it.enabled && it.identifier == slot })
        }.orEmpty()
        val placed = mutableSetOf<Boolean>()
        fun place(before: Boolean) {
            if (!placed.add(before)) return
            hits.filter { it.first.before == before }.forEach { (row, text) ->
                val formatted = format("wi_format")?.takeIf { it.indexOf("{0}") >= 0 &&
                    it.indexOf("{0}") == it.lastIndexOf("{0}") }?.replace("{0}", text) ?: text
                val message = UIMessage(role = MessageRole.SYSTEM, parts = listOf(UIMessagePart.Text(formatted)), isSynthetic = true)
                message.label("世界书 · ${world?.source} · ${row.name} · " + if (row.constant) "常驻" else "关键词命中")
                relative += message
            }
        }
        fun fallback() {
            slots.forEach { (before, slot) -> if (slot !in entries) place(before) }
        }
        order.items.filterNot { it.enabled }.forEach { warnings += "预设 · ${it.identifier} 已关闭" }
        if (config.card?.source?.let { ((it["data"] as? kotlinx.serialization.json.JsonObject) ?: it).containsKey("creator_notes") } == true)
            warnings += "角色卡 creator_notes 属于场外作者笔记，不发送、不触发世界书"
        var historyEnd: Int? = null
        fun addMvuPrompt() {
            if (mvu == null) return
            val message = UIMessage.system(RpMvu.prompt(mvu.currentData)).copy(isSynthetic = true)
            message.label("MVU · 当前故事变量")
            relative += message
        }
        val maxDepth = outgoing.asReversed().takeWhile { message ->
            !message.isContextCheckpoint && message.role in listOf(MessageRole.USER, MessageRole.ASSISTANT) &&
                message.parts.none { it is UIMessagePart.Tool }
        }.size
        order.items.filter { it.enabled }.forEach { ref ->
            val entry = entries[ref.identifier]
            if (entry == null) {
                warnings += "不存在的条目：${ref.identifier}（跳过）"
                return@forEach
            }
            if ((entry.marker && entry.position != 0) || entry.hasTriggers || entry.position !in 0..1 || (entry.position == 1 && entry.depth !in 0..maxDepth)) {
                warnings += "${entry.name}：不支持此触发器/注入位置或 depth=${entry.depth}，已跳过；可用连续历史深度 0..$maxDepth"
                return@forEach
            }
            if (entry.marker && entry.identifier in slots.values && world != null) {
                place(entry.identifier == "worldInfoBefore")
                return@forEach
            }
            if (entry.marker && entry.identifier == "charDescription" && "worldInfoBefore" !in entries) place(true)
            if (entry.marker && entry.identifier == "chatHistory") {
                fallback()
                // A marker denotes a slot, not an empty prompt. Preserve the complete effective history once.
                if (historyEnd == null) {
                    addMvuPrompt()
                    start("new_chat_prompt")?.let { it.label("预设 · 对话起始"); relative += it }
                    relative.addAll(outgoing)
                    historyEnd = relative.size
                }
                return@forEach
            }
            val content = if (entry.marker) {
                val field = markerFields[entry.identifier]
                if (field == null) {
                    warnings += "${entry.name}：marker ${entry.identifier} 无数据源，已跳过"
                    return@forEach
                }
                values.getValue(field).also {
                    if (it.isBlank()) warnings += "${entry.name}：对应角色/用户资料为空"
                }
            } else entry.content
            val role = when (entry.role) {
                "system" -> MessageRole.SYSTEM
                "user" -> MessageRole.USER
                "assistant" -> MessageRole.ASSISTANT
                else -> {
                    warnings += "${entry.name}：不支持角色 ${entry.role}，已跳过"
                    return@forEach
                }
            }
            val template = if (entry.marker && content.isNotBlank()) when (entry.identifier) {
                "charPersonality" -> format("personality_format")?.takeIf { it.contains("{{personality}}", true) }
                "scenario" -> format("scenario_format")?.takeIf { it.contains("{{scenario}}", true) }
                else -> null
            } else null
            if (entry.marker && entry.identifier == "dialogueExamples" && content.isNotBlank()) {
                start("new_example_chat_prompt")?.let { it.label("预设 · 示例起始"); relative += it }
            }
            val expanded = expand(template ?: content, !entry.marker).let {
                if (entry.marker && entry.identifier == "dialogueExamples" && it.isNotBlank()) "对话示例（仅作风格参考，不是当前对话历史）：\n$it" else it
            }
            if (expanded.isBlank()) return@forEach
            // With no explicit world slot, the description may be a normal relative prompt.
            if (!entry.marker && entry.position == 0 && "worldInfoBefore" !in entries &&
                macro.findAll(content).any { it.groupValues[1].equals("description", ignoreCase = true) }
            ) place(true)
            val message = UIMessage(role = role, parts = listOf(UIMessagePart.Text(expanded)), isSynthetic = true)
            message.label(when {
                !entry.marker -> {
                    val fields = macro.findAll(content).map { it.groupValues[1].lowercase() }.toSet()
                    "预设 · ${entry.name}" +
                        (if (fields.any { it in setOf("user", "persona") }) " · 用户身份" else "") +
                        (if (fields.any { it in setOf("char", "description", "personality", "scenario", "examples") }) " · 角色卡" else "")
                }
                entry.identifier == "personaDescription" -> "用户身份"
                else -> "角色卡 · ${entry.name}"
            })
            if (entry.position == 1) byDepth.getOrPut(entry.depth) { mutableListOf() }.add(entry.injectionOrder to message) else relative += message
        }
        if (historyEnd == null) {
            fallback()
            warnings += "未启用 chatHistory 插槽，已在相对条目之后保留有效历史一次"
            addMvuPrompt()
            relative.addAll(outgoing)
            historyEnd = relative.size
        }
        if (config.card?.examples?.isNotBlank() == true && order.items.none { ref ->
                ref.enabled && entries[ref.identifier]?.let { it.identifier == "dialogueExamples" && it.marker && it.position == 0 } == true
            }) warnings += "依赖缺失：卡片示例已保存，但未启用 dialogueExamples 插槽，示例未进入请求"
        // ST constructs injections in reverse history then reverses the message list. At depth=0,
        // final order is ascending priority and assistant/user/system; same-role content stays joined.
        // Insert from the right so earlier boundaries keep their original offsets.
        for ((depth, tail) in byDepth) {
            val injected = tail.groupBy { it.first }.toSortedMap().flatMap { (_, group) ->
                listOf(MessageRole.ASSISTANT, MessageRole.USER, MessageRole.SYSTEM).mapNotNull { role ->
                    val sameRole = group.map { it.second }.filter { it.role == role }
                    sameRole.firstOrNull()?.copy(parts = listOf(UIMessagePart.Text(sameRole.joinToString("\n") { it.toText() })))
                        ?.also { it.label(sameRole.joinToString(" + ") { m -> sourceOf(m) }) }
                }
            }
            relative.addAll(checkNotNull(historyEnd) - depth, injected)
        }
        return Result(relative, warnings.toList(), relative.map(::sourceOf))
    }

    fun diagnostics(preset: RpPreset): List<String> {
        val known = setOf("user", "char", "description", "personality", "scenario", "persona", "examples",
            "lastmessage", "lastusermessage", "lastcharmessage", "setvar", "getvar", "get_message_variable", "addvar", "roll", "random")
        return preset.entries.flatMap { entry ->
            macro.findAll(entry.content).map { it.value to it.groupValues[1].lowercase() }
                .mapNotNull { (token, key) ->
                    when {
                        key in setOf("lastmessage", "lastusermessage", "lastcharmessage") ->
                            "$token：使用本分支最近正文，可能与历史插槽重复"
                        key.startsWith("xbgetvar::") -> entry.name + "：需在扩展页绑定 " + token.take(100)
                        key.substringBefore(':') !in known -> entry.name + "：未支持宏 " + token.take(100)
                        else -> null
                    }
                }.toList()
        }.distinct()
    }
}
