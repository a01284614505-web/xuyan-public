package me.rerere.rikkahub.data.rp

import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart

/** Shared by request construction and preview. Never rewrites a history message or its tool/reasoning parts. */
object RpAssembler {
    private val macro = Regex("\\{\\{((?:[^{}]|\\{(?!\\{)|\\}(?!\\}))++)\\}\\}")
    // ST inline comment macros are data-only. Remove before any other macro is
    // evaluated; a nested variable/dice expression inside the comment is inert.
    private data class PresetText(val pieces: List<String>, val incompleteComment: String = "")
    private fun PresetText.matches() = pieces.asSequence().flatMap { macro.findAll(it) }
    private fun presetText(text: String): PresetText {
        if ("{{//" !in text) return PresetText(listOf(text))
        val output = mutableListOf<String>()
        // New ST versions also support paired {{//}} ... {{///}} comments.
        // Pair once in linear time; an unmatched empty opener retains legacy empty-comment semantics.
        val openScopes = ArrayDeque<Int>()
        val scopedEnds = mutableMapOf<Int, Int>()
        if ("{{///}}" in text) for (marker in scopedCommentMarker.findAll(text)) {
            if (marker.value == "{{//}}") openScopes.addLast(marker.range.first)
            else if (openScopes.isNotEmpty()) scopedEnds[openScopes.removeLast()] = marker.range.last + 1
        }
        var cursor = 0
        while (cursor < text.length) {
            var start = text.indexOf("{{//", cursor)
            // Enhanced scoped closing markers are not inline comments. Preserve them.
            while (start >= 0 && text.startsWith("{{///", start)) start = text.indexOf("{{//", start + 5)
            if (start < 0) {
                output += text.substring(cursor)
                break
            }
            output += text.substring(cursor, start)
            val scopedEnd = scopedEnds[start]
            if (scopedEnd != null) {
                cursor = scopedEnd
                continue
            }
            var depth = 1
            var end = start + 4
            while (end < text.length && depth > 0) when {
                text.startsWith("{{", end) -> { depth++; end += 2 }
                text.startsWith("}}", end) -> { depth--; end += 2 }
                else -> end++
            }
            // Keep malformed tail visible and inert instead of losing arbitrary text
            // or evaluating variable expressions inside an unfinished comment.
            if (depth > 0) return PresetText(output, text.substring(start))
            cursor = end
        }
        return PresetText(output)
    }

    private val scopedCommentMarker = Regex("""\{\{/{2,3}\}\}""")
    private val commandName = Regex("""^[A-Za-z_][A-Za-z0-9_]*(?:[:\s]|$)""")
    private val markerFields = mapOf(
        "charDescription" to "description",
        "charPersonality" to "personality",
        "scenario" to "scenario",
        "personaDescription" to "persona",
        "dialogueExamples" to "examples",
    )

    data class Result(val messages: List<UIMessage>, val warnings: List<String>, val sources: List<String> = messages.map { "当前历史" }, val projection: String? = null, val worldBudget: WorldBudgetUsage? = null, val presetMacroValues: Map<String, String>? = null)

    /** The RP editor displays a local diagnostic before saving. Invalid restored
     * request rules must be reported without throwing from the Compose tree.
     * This is not a fallback for a real request: actual generation still fails closed. */
    internal fun compatibilityReportWarnings(config: RpConfig, worldContextTokens: Int? = null): List<String> =
        try {
            assemble(config, emptyList(), worldContextTokens = worldContextTokens).warnings
        } catch (error: kotlinx.coroutines.CancellationException) {
            throw error
        } catch (error: Exception) {
            listOf("请求组装检查未完成：${error.message.orEmpty().take(300)}；请检查 RP 设置后重试")
        }

    fun assemble(config: RpConfig, history: List<UIMessage>, mvuHistory: List<UIMessage> = history, worldContextTokens: Int? = null, worldTrigger: String = "normal"): Result {
        val warnings = linkedSetOf<String>()
        val preset = config.preset ?: basicRpPreset()
        if (!config.enabled) return Result(history, listOf("RP 未启用"))
        warnings.addAll(preset.currentImportWarnings())
        // Older card snapshots may carry the obsolete diagnostic from 205/206 preview.
        warnings.addAll(config.card?.warnings.orEmpty().filterNot {
            it.startsWith("依赖缺失：角色 system_prompt / post_history_instructions 覆盖语义尚未实现")
        })
        val order = preset.orders.find { it.id == preset.selectedOrder }
        require(order != null) { "请先选择 RP 顺序方案" }
        val profile = config.profile
        val cardData = (config.card?.source?.get("data") as? kotlinx.serialization.json.JsonObject) ?: config.card?.source
        fun cardText(key: String): String =
            (cardData?.get(key) as? kotlinx.serialization.json.JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty()
        val depthNote = (((cardData?.get("extensions") as? kotlinx.serialization.json.JsonObject)
            ?.get("depth_prompt") as? kotlinx.serialization.json.JsonObject)?.get("prompt") as? kotlinx.serialization.json.JsonPrimitive)
            ?.takeIf { it.isString }?.content.orEmpty()
        val values = mapOf(
            "user" to profile.user, "char" to profile.character,
            "description" to profile.description, "chardescription" to profile.description,
            "personality" to profile.personality, "charpersonality" to profile.personality,
            "scenario" to profile.scenario, "charscenario" to profile.scenario,
            "persona" to profile.persona, "examples" to config.card?.examples.orEmpty(),
            "mesexamples" to config.card?.examples.orEmpty(), "mesexamplesraw" to config.card?.examples.orEmpty(),
            "group" to profile.character, "groupnotmuted" to profile.character, "charifnotgroup" to profile.character,
            "notchar" to profile.user,
            "charversion" to cardText("character_version"), "version" to cardText("character_version"),
            "char_version" to cardText("character_version"),
            "charcreatornotes" to cardText("creator_notes"), "creatornotes" to cardText("creator_notes"),
            "chardepthprompt" to depthNote,
            // Explicit card prompt opt-in still governs these two sources.
            "charprompt" to if (config.useCardSystemPrompt) config.card?.systemPrompt.orEmpty() else "",
            "charinstruction" to if (config.useCardPostHistoryInstructions) config.card?.postHistoryInstructions.orEmpty() else "",
            "model" to config.macroModelName.orEmpty(), "ismobile" to "true",
            "lastswipeid" to config.macroSwipeCount?.toString().orEmpty(),
            "currentswipeid" to config.macroSwipeIndex?.toString().orEmpty(),
        )
        val mvu = if (config.extensions.mvu.enabled) RpMvu.replay(config, mvuHistory) else null
        warnings.addAll(mvu?.warnings.orEmpty())
        val runtime = RpMacros(history, warnings, config.extensions.bindings, mvu?.currentData, config.macroSeed,
            config.macroBaseline ?: config.presetMacroState(mvuHistory, warnings), config.macroPickSeed,
            mvuHistory, config.macroClockMillis ?: System.currentTimeMillis())
        var outlets = emptyMap<String, String>()
        var outletRoom = WorldResources.MAX_ACTIVE_CHARS
        val usedOutlets = mutableSetOf<String>()
        fun outletValue(key: String): String {
            val name = key.trim()
            val content = outlets[name].orEmpty()
            if (content.length > outletRoom) {
                warnings += "世界书出口重复展开超过本地上限，跳过本次引用"
                return ""
            }
            usedOutlets += name
            outletRoom -= content.length
            return content
        }
        fun dialect(fromPreset: Boolean, original: Lazy<String>? = null, limit: Int = 2 * 1024 * 1024): RpMacroDialect =
            RpMacroDialect(resolve = { name, args, raw ->
                when {
                    name == "outlet" && fromPreset && args.size == 1 -> outletValue(args.single())
                    name == "__localget" && args.size == 1 -> runtime.localValue(args.single())
                    name == "original" && args.isEmpty() && original != null -> original.value.also {
                        if (it.isBlank()) warnings += "角色卡 {{original}} 没有可继承的正文，按空值处理"
                    }
                    name in values && args.isEmpty() -> values.getValue(name).also {
                        if (it.isBlank()) warnings += "宏 {{$name}} 对应资料为空"
                    }
                    name in setOf("charfirstmessage", "greeting") && args.size <= 1 ->
                        (if (args.isEmpty()) 0 else args.single().trim().toIntOrNull())?.takeIf { it >= 0 }?.let {
                            config.card?.openings?.getOrNull(it).orEmpty()
                        }
                    else -> runtime.resolveMvuCall(name, args.singleOrNull().orEmpty(), preferPresetLocal = true)
                        ?: runtime.resolveCall(name, args, raw)
                }
            }, allowMutation = fromPreset, warnings = warnings, outputLimit = limit)
        // Separate from the configurable model/world budgets: bound expansion amplification
        // across all entries, including repeated references to a very large card.
        var remainingMacroOutput = 8 * 1024 * 1024
        fun expand(text: String, fromPreset: Boolean): String {
            val value = requireNotNull(dialect(fromPreset).expand(text)) { "宏解析或输出超出安全边界，未发送请求" }
            require(value.length <= remainingMacroOutput) { "整轮宏展开超过 8 Mi 字符安全边界，未发送请求" }
            remainingMacroOutput -= value.length
            return value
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
        // ST standard identifiers: main (system prompt), jailbreak (post-history instructions).
        // This is explicit opt-in to the card's text, not permission to execute a card/script.
        // A matching enabled SYSTEM relative slot is replaced once, otherwise a missing slot
        // can be added at the history boundary. A present-but-disabled/incompatible slot is
        // never bypassed or silently promoted to system.
        data class CardPrompt(val title: String, val text: String)
        // A new card may repeat a very long description macro. Bound the expanded
        // text before allocating additional content; never send a partial replacement.
        fun expandCardPrompt(prompt: CardPrompt, original: Lazy<String>? = null): String? {
            val output = dialect(false, original ?: lazy { "" }, 32000).expand(prompt.text)
            if (output == null) {
                warnings += "角色卡 ${prompt.title} 展开超过 32000 UTF-16 字符，未发送"
                return null
            }
            if (output.isBlank()) {
                warnings += "角色卡 ${prompt.title} 展开为空，未发送卡片提示"
                return null
            }
            return output
        }
        val cardPrompts = linkedMapOf<String, CardPrompt>()
        fun addCardPrompt(slot: String, field: String, title: String, text: String, enabled: Boolean) {
            if (text.isBlank()) {
                if (enabled) warnings += "角色卡 $field 为空，不发送"
                return
            }
            if (!enabled) {
                warnings += "角色卡 $field 未授权，不发送"
                return
            }
            if (text.length > 8192) {
                warnings += "角色卡 $field 超过 8192 UTF-16 字符，不发送"
                return
            }
            val entry = entries[slot]
            if (entry == null && order.items.any { it.identifier == slot }) {
                warnings += "角色卡 $field 对应预设插槽 $slot 缺少定义，不额外发送"
                return
            }
            // Old conversation snapshots did not deserialize forbid_overrides, but retained source.
            val sourceOverridesBlocked = (preset.source["prompts"] as? kotlinx.serialization.json.JsonArray)
                ?.any { raw ->
                    val prompt = raw as? kotlinx.serialization.json.JsonObject
                    prompt?.get("identifier") == kotlinx.serialization.json.JsonPrimitive(slot) &&
                        prompt?.get("forbid_overrides") == kotlinx.serialization.json.JsonPrimitive(true)
                } == true
            if (entry?.forbidOverrides == true || sourceOverridesBlocked) {
                warnings += "角色卡 $field：预设 $slot 禁止覆盖 (forbid_overrides)，保留预设原文"
                return
            }
            if (entry != null && (entry.marker || entry.role != "system" || entry.position != 0 ||
                    entry.hasTriggers || order.items.none { it.enabled && it.identifier == slot })) {
                warnings += "角色卡 $field 对应预设插槽 $slot 已关闭或非兼容 system 相对条目，不覆盖、不额外发送"
                return
            }
            cardPrompts[slot] = CardPrompt(title, text)
        }
        addCardPrompt("main", "system_prompt", "系统提示", config.card?.systemPrompt.orEmpty(), config.useCardSystemPrompt)
        addCardPrompt("jailbreak", "post_history_instructions", "后置指令",
            config.card?.postHistoryInstructions.orEmpty(), config.useCardPostHistoryInstructions)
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
        fun roleOf(value: String): MessageRole? = when (value) {
            "system" -> MessageRole.SYSTEM
            "user" -> MessageRole.USER
            "assistant" -> MessageRole.ASSISTANT
            else -> null
        }
        fun slotRole(before: Boolean): MessageRole? {
            val slot = slots.getValue(before)
            val marker = entries[slot] ?: return MessageRole.SYSTEM
            if (!marker.marker || marker.position != 0 || marker.hasTriggers ||
                order.items.none { it.enabled && it.identifier == slot }
            ) return null
            return roleOf(marker.role)
        }
        if (world?.enabled == true) for ((before, slot) in slots) {
            val marker = entries[slot] ?: continue
            if (slotRole(before) == null && world.rows.any { it.enabled && it.anchor == WorldAnchor.CHARACTER && it.depth == null && it.before == before }) {
                warnings += "世界书插槽 $slot（角色 ${marker.role}）未启用或配置不兼容；对应条目未发送，不会自动提升角色身份"
            }
        }
        val maxDepth = outgoing.asReversed().takeWhile { message ->
            !message.isContextCheckpoint && message.role in listOf(MessageRole.USER, MessageRole.ASSISTANT) &&
                message.parts.none { it is UIMessagePart.Tool }
        }.size
        val worldFormat = format("wi_format")?.takeIf { it.indexOf("{0}") >= 0 && it.indexOf("{0}") == it.lastIndexOf("{0}") }
        var worldUsage: WorldBudgetUsage? = null
        val exampleRole = entries["dialogueExamples"]?.takeIf { marker ->
            marker.marker && marker.position == 0 && !marker.hasTriggers &&
                order.items.any { it.enabled && it.identifier == marker.identifier }
        }?.let { roleOf(it.role) }
        val hits = world?.resolve(
            history, profile, warnings, if (mvu != null) ({ key: String -> runtime.resolveMvu(key) }) else null, mvuHistory, maxDepth,
            worldContextTokens = worldContextTokens, relativeFormat = worldFormat, onBudget = { worldUsage = it },
            context = WorldScanContext(profile, config.card, worldTrigger),
            anchorAvailable = { row ->
                when (row.anchor) {
                    WorldAnchor.EXAMPLE_TOP, WorldAnchor.EXAMPLE_BOTTOM -> exampleRole != null
                    WorldAnchor.NOTE_TOP, WorldAnchor.NOTE_BOTTOM -> maxDepth >= 4 || maxDepth == outgoing.size
                    WorldAnchor.OUTLET -> true
                    else -> false
                }
            },
        ) { before ->
            slotRole(before) != null
        }.orEmpty()
        outlets = hits.filter { it.first.anchor == WorldAnchor.OUTLET }.groupBy { it.first.outlet }
            .mapValues { (_, values) -> values.joinToString("\n") { it.second } }
        val notes = hits.noteText()
        if (notes.isNotEmpty()) {
            val note = UIMessage.system(notes).copy(isSynthetic = true)
            note.label("世界书 · 作者注 @4 SYSTEM")
            byDepth.getOrPut(4) { mutableListOf() }.add(100 to note)
        }
        fun examples(anchor: WorldAnchor) {
            val role = exampleRole ?: return
            for ((row, text) in hits) if (row.anchor == anchor) {
                val message = UIMessage(role = role, parts = listOf(UIMessagePart.Text(text)), isSynthetic = true)
                message.label("世界书 · 示例 · ${row.name}")
                relative += message
            }
        }
        for ((row, text) in hits) {
            val depth = row.depth ?: continue
            val role = when (row.role) {
                1 -> MessageRole.USER
                2 -> MessageRole.ASSISTANT
                else -> MessageRole.SYSTEM
            }
            val message = UIMessage(role = role, parts = listOf(UIMessagePart.Text(text)), isSynthetic = true)
            message.label("世界书 · ${world?.source} · ${row.name} · @$depth $role")
            byDepth.getOrPut(depth) { mutableListOf() }.add(row.insertionOrder to message)
        }
        val placed = mutableSetOf<Boolean>()
        fun place(before: Boolean) {
            val role = slotRole(before) ?: return
            if (!placed.add(before)) return
            hits.filter { it.first.anchor == WorldAnchor.CHARACTER && it.first.depth == null && it.first.before == before }.forEach { (row, text) ->
                val formatted = worldFormat?.replace("{0}", text) ?: text
                val message = UIMessage(role = role, parts = listOf(UIMessagePart.Text(formatted)), isSynthetic = true)
                message.label("世界书 · ${world?.source} · ${row.name} · " + if (row.constant) "常驻" else "规则命中")
                relative += message
            }
        }
        fun fallback() {
            slots.forEach { (before, slot) -> if (slot !in entries) place(before) }
        }
        order.items.filterNot { it.enabled }.forEach { warnings += "预设 · ${it.identifier} 已关闭" }
        if (config.card?.source?.let { ((it["data"] as? kotlinx.serialization.json.JsonObject) ?: it).containsKey("creator_notes") } == true)
            warnings += "角色卡 creator_notes 不自动发送；仅在显式宏引用或启用对应世界书扫描源时使用"
        var historyEnd: Int? = null
        var pendingPostHistory: UIMessage? = null
        val sentCardPrompts = mutableSetOf<String>()
        fun appendMissingCardPrompt(slot: String) {
            if (slot in entries) return
            val prompt = cardPrompts[slot] ?: return
            if (!sentCardPrompts.add(slot)) return
            val content = expandCardPrompt(prompt) ?: return
            val message = UIMessage.system(content).copy(isSynthetic = true)
            message.label("角色卡 · ${prompt.title} · 追加")
            relative += message
        }
        fun addStoryPrompts() {
            if (config.extensions.choicesEnabled && config.extensions.rules.none { it.enabled && it.choiceTemplate }) {
                val guide = UIMessage.system(
                    """在剧情分岔时，在正文和可选的 <status> 后、变量更新前给出 2–8 个不同的纯文本行动，例如 <choices>["推开门","原地等待"]</choices>。等待用户选择或自由输入，不替用户行动。"""
                ).copy(isSynthetic = true)
                guide.label("RP · 剧情选项")
                relative += guide
            }
            if (mvu == null) return
            val message = UIMessage.system(RpMvu.prompt(mvu.currentData)).copy(isSynthetic = true)
            message.label("MVU · 当前故事变量")
            relative += message
        }
        order.items.filter { it.enabled }.forEach { ref ->
            val entry = entries[ref.identifier]
            if (entry == null) {
                warnings += "不存在的条目：${ref.identifier}（跳过）"
                return@forEach
            }
            // SillyTavern clamps a deep preset injection to the beginning of a short chat.
            // A checkpoint/tool/non-dialogue boundary is not a short-chat boundary: do not
            // cross it or change the relative ordering of assistant tool-call messages.
            val clampShortHistory = entry.position == 1 && entry.depth in (maxDepth + 1)..1000 &&
                maxDepth == outgoing.size
            if ((entry.marker && entry.position != 0) || entry.hasTriggers || entry.position !in 0..1 ||
                (entry.position == 1 && entry.depth !in 0..maxDepth && !clampShortHistory)) {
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
                    appendMissingCardPrompt("main")
                    addStoryPrompts()
                    start("new_chat_prompt")?.let { it.label("预设 · 对话起始"); relative += it }
                    relative.addAll(outgoing)
                    historyEnd = relative.size
                    pendingPostHistory?.let { relative += it }
                    appendMissingCardPrompt("jailbreak")
                }
                return@forEach
            }
            // Only evaluate inherited preset macros if requested, once even on overflow fallback.
            val original = lazy(LazyThreadSafetyMode.NONE) { expand(entry.content, true) }
            cardPrompts[entry.identifier]?.let { prompt ->
                if (!sentCardPrompts.add(entry.identifier)) return@forEach
                val content = expandCardPrompt(prompt, original)
                if (content != null) {
                    val message = UIMessage.system(content).copy(isSynthetic = true)
                    message.label("角色卡 · ${prompt.title} · 覆盖 ${entry.name}")
                    if (entry.identifier == "jailbreak" && historyEnd == null) {
                        warnings += "角色卡后置插槽位于历史之前或缺少历史插槽，已移至历史及深度注入之后"
                        pendingPostHistory = message
                    } else relative += message
                    return@forEach
                }
                // A rejected/empty expansion must not remove an existing preset entry.
                warnings += "角色卡 ${prompt.title} 未应用，保留预设 ${entry.name}"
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
            val isExamples = entry.marker && entry.identifier == "dialogueExamples"
            if (isExamples) examples(WorldAnchor.EXAMPLE_TOP)
            if (isExamples && content.isNotBlank()) {
                start("new_example_chat_prompt")?.let { it.label("预设 · 示例起始"); relative += it }
            }
            // An enabled, directly selected role/card marker is original authored macro source.
            // Substituted values remain data; this never recursively parses returned strings.
            val expanded = (if (entry.marker) expand(template ?: content, true) else original.value).let {
                if (entry.marker && entry.identifier == "dialogueExamples" && it.isNotBlank()) "对话示例（仅作风格参考，不是当前对话历史）：\n$it" else it
            }
            if (expanded.isBlank()) {
                if (isExamples) examples(WorldAnchor.EXAMPLE_BOTTOM)
                if (!entry.marker) warnings += "预设 · ${entry.identifier} 启用但展开为空，未生成消息"
                return@forEach
            }
            // With no explicit world slot, the description may be a normal relative prompt.
            if (!entry.marker && entry.position == 0 && "worldInfoBefore" !in entries &&
                presetText(content).matches().any { it.groupValues[1].equals("description", ignoreCase = true) }
            ) place(true)
            val message = UIMessage(role = role, parts = listOf(UIMessagePart.Text(expanded)), isSynthetic = true)
            message.label(when {
                !entry.marker -> {
                    val fields = presetText(content).matches().map { it.groupValues[1].lowercase() }.toSet()
                    "预设 · ${entry.name}" +
                        (if (fields.any { it in setOf("user", "persona") }) " · 用户身份" else "") +
                        (if (fields.any { it in setOf("char", "description", "personality", "scenario", "examples") }) " · 角色卡" else "")
                }
                entry.identifier == "personaDescription" -> "用户身份"
                else -> "角色卡 · ${entry.name}"
            })
            if (entry.position == 1) {
                if (clampShortHistory) warnings += "${entry.name}：depth=${entry.depth} 超过当前短对话长度，已放在最早的对话边界"
                byDepth.getOrPut(entry.depth) { mutableListOf() }.add(entry.injectionOrder to message)
            } else relative += message
            if (isExamples) examples(WorldAnchor.EXAMPLE_BOTTOM)
        }
        if (historyEnd == null) {
            fallback()
            warnings += "未启用 chatHistory 插槽，已在相对条目之后保留有效历史一次"
            appendMissingCardPrompt("main")
            addStoryPrompts()
            relative.addAll(outgoing)
            historyEnd = relative.size
            pendingPostHistory?.let { relative += it }
            appendMissingCardPrompt("jailbreak")
        }
        if (config.card?.examples?.isNotBlank() == true && order.items.none { ref ->
                ref.enabled && entries[ref.identifier]?.let { it.identifier == "dialogueExamples" && it.marker && it.position == 0 } == true
            }) warnings += "依赖缺失：卡片示例已保存，但未启用 dialogueExamples 插槽，示例未进入请求"
        // ST constructs injections in reverse history then reverses the message list. At depth=0,
        // final order is ascending priority and assistant/user/system; same-role content stays joined.
        // Insert from the right so earlier boundaries keep their original offsets.
        for ((depth, tail) in byDepth) {
            val injected = tail.groupBy { it.first }.toSortedMap().flatMap { (_, group) ->
                listOf(MessageRole.ASSISTANT, MessageRole.USER, MessageRole.SYSTEM).flatMap { role ->
                    val sameRole = group.map { it.second }.filter { it.role == role }
                    // Keep world messages separate so request regex never rewrites a preset prompt.
                    val (lore, prompts) = sameRole.partition { sourceOf(it).startsWith("世界书 · ") }
                    val combined = prompts.firstOrNull()?.copy(
                        parts = listOf(UIMessagePart.Text(prompts.joinToString("\n") { it.toText() })),
                    )?.also { it.label(prompts.joinToString(" + ") { m -> sourceOf(m) }) }
                    lore + listOfNotNull(combined)
                }
            }
            relative.addAll(checkNotNull(historyEnd) - depth.coerceAtMost(maxDepth), injected)
        }
        for (name in (outlets.keys - usedOutlets).take(WorldResources.MAX_PREVIEW_DIAGNOSTICS)) {
            warnings += "世界书出口 $name 已激活，预设未引用，未发送"
        }
        return Result(relative, warnings.toList(), relative.map(::sourceOf), worldBudget = worldUsage, presetMacroValues = runtime.snapshot())
    }

    fun diagnostics(preset: RpPreset): List<String> {
        val known = setOf("outlet", "user", "char", "description", "personality", "scenario", "persona", "examples",
            "lastmessage", "lastusermessage", "lastcharmessage", "setvar", "getvar", "get_message_variable", "addvar", "incvar", "decvar", "hasvar", "varexists", "deletevar", "flushvar", "roll", "random", "pick",
            "if", "else", "trim", "reverse", "space", "newline", "noop", "setvarkey", "getvarkey", "setvarindex", "getvarindex",
            "chardescription", "charpersonality", "charscenario", "charprompt", "charinstruction", "mesexamples", "mesexamplesraw",
            "charfirstmessage", "greeting", "charversion", "version", "char_version", "charcreatornotes", "creatornotes",
            "chardepthprompt", "group", "groupnotmuted", "charifnotgroup", "notchar", "model", "ismobile", "original",
            "lastmessageid", "firstincludedmessageid", "lastswipeid", "currentswipeid", "allchatrange",
            "time", "date", "weekday", "isotime", "isodate", "idleduration", "idle_duration", "datetimeformat", "timediff")
        return preset.entries.flatMap { entry ->
            val source = presetText(entry.content)
            val messages = source.matches().map { it.value to it.groupValues[1].lowercase() }
                .mapNotNull { (token, key) ->
                    when {
                        key in setOf("lastmessage", "lastusermessage", "lastcharmessage") ->
                            "$token：使用本分支最近正文，可能与历史插槽重复"
                        key.startsWith(".") -> null // Native parser validates shorthand grammar at actual expansion.
                        key.startsWith("$") || key.substringBefore(':').contains("globalvar") ->
                            entry.name + "：全局宏未获独立作用域授权，保留原文"
                        key in setOf("/if", "/trim", "/reverse", "/setvar", "/addvar") -> null
                        key.startsWith("xbgetvar::") -> entry.name + "：需在扩展页绑定 " + token.take(100)
                        !commandName.containsMatchIn(key.removePrefix("#")) -> entry.name + "：未识别模板标记（原样保留） " + token.take(100)
                        key.removePrefix("#").substringBefore(':').substringBefore(' ') !in known -> entry.name + "：未支持宏 " + token.take(100)
                        else -> null
                    }
                }.toList()
            messages + if (source.incompleteComment.isNotEmpty()) listOf(entry.name + "：预设注释未闭合，原样保留") else emptyList()
        }.distinct()
    }
}
