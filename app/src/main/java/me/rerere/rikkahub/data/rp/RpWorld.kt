package me.rerere.rikkahub.data.rp

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*

@Serializable
data class RpWorld(
    val source: String,
    val rows: List<WorldRow>,
    val enabled: Boolean = true,
    val scanDepth: Int = 6,
    val characterBudget: Int = 4000,
    val maxSteps: Int = 1,
    val tokenBudget: Int? = null,
    val entryBudget: Int = 500,
    val diagnostics: List<String> = emptyList(),
    val original: JsonObject? = null,
    // Persisted 205/206 books retain the earlier character/entry budget until explicitly changed.
    val budgetMode: WorldBudgetMode = WorldBudgetMode.LEGACY,
    val contextPercent: Int = 25,
    val maxActiveEntries: Int? = null,
    val overflowAlert: Boolean = false,
    // Previous snapshots were confirmed under system-only ordinary chat placement.
    val chatRolePlacement: Boolean = false,
    val stOrdering: Boolean = false,
    val minActivations: Int = 0,
    val minActivationsDepthMax: Int = 0,
    // Legacy snapshots have no trustworthy provenance. Never infer it from the display label.
    val cardBound: Boolean? = null,
)

@Serializable
enum class WorldBudgetMode { LEGACY, FIXED_TOKENS, CONTEXT_PERCENT }

/** Storage/host resource ceilings, not a cap on ordinary activation or a vendor token limit. */
object WorldResources {
    const val MAX_FILE_BYTES = 8 * 1024 * 1024
    const val MAX_SNAPSHOT_BYTES = 20 * 1024 * 1024
    const val MAX_STORED_ENTRIES = 20_000
    const val MAX_KEYS_PER_ROW = 4096
    const val MAX_KEY_CHARS = 4096
    const val MAX_STORED_TEXT_CHARS = MAX_FILE_BYTES
    const val MAX_ACTIVE_CHARS = 4 * 1024 * 1024
    const val MAX_TIMED_EXPANSION_CHARS = 16 * 1024 * 1024
    const val SCAN_WORK = 150_000_000L
    const val MAX_PREVIEW_DIAGNOSTICS = 512
}

data class WorldActivationBudget(
    val characters: Int,
    val tokens: Int?,
    val entries: Int,
    val modelInputWindow: Int?,
)

data class WorldBudgetUsage(
    val mode: WorldBudgetMode,
    val budget: WorldActivationBudget,
    val activeEntries: Int,
    val charactersUsed: Int,
    val estimatedTokensUsed: Int,
    val overflow: Boolean,
)

/** Same output reserve as the request budget guard; based on the configured model, not a paid call. */
internal fun worldInputWindow(contextLength: Int?, maxOutputTokens: Int?): Int? {
    val window = contextLength?.takeIf { it > 1 } ?: return null
    val output = (maxOutputTokens?.takeIf { it > 0 } ?: minOf(8192, window / 10)).coerceIn(1, window - 1)
    return window - output
}

internal fun RpConfig.worldInputWindow(contextLength: Int?, assistantMaxTokens: Int?): Int? {
    val chosen = if (enabled && extensions.presetSampling) preset?.sampling()?.maxTokens else null
    val output = chosen?.let { minOf(it, assistantMaxTokens ?: it) } ?: assistantMaxTokens
    // Qualify the non-extension function: an unqualified call resolves to this implicit receiver.
    return me.rerere.rikkahub.data.rp.worldInputWindow(contextLength, maxOutputTokens = output)
}

internal fun RpWorld.activationBudget(modelInputWindow: Int?): WorldActivationBudget? {
    if (budgetMode == WorldBudgetMode.LEGACY) return WorldActivationBudget(
        characterBudget.coerceIn(0, 32000), tokenBudget?.coerceAtLeast(0), entryBudget.coerceAtLeast(0), modelInputWindow,
    )
    val window = modelInputWindow?.takeIf { it >= 0 } ?: return null
    if (tokenBudget != null && tokenBudget < 0 || maxActiveEntries != null && maxActiveEntries < 0) return null
    val requested = when (budgetMode) {
        WorldBudgetMode.FIXED_TOKENS -> tokenBudget ?: return null
        WorldBudgetMode.CONTEXT_PERCENT -> {
            if (contextPercent !in 0..100) return null
            val proportional = ((window.toLong() * contextPercent + 50L) / 100L).toInt()
            minOf(proportional, tokenBudget ?: Int.MAX_VALUE)
        }
        WorldBudgetMode.LEGACY -> error("handled")
    }
    return WorldActivationBudget(
        WorldResources.MAX_ACTIVE_CHARS, minOf(requested, window), maxActiveEntries ?: rows.size, window,
    )
}

/** Entire serialized world snapshot is checked before a new binding/large edit replaces saved data. */
internal fun RpWorld.validateStorage() {
    require(rows.size <= WorldResources.MAX_STORED_ENTRIES) { "世界书保存条目超过 ${WorldResources.MAX_STORED_ENTRIES}，请拆分文件" }
    // Include preserved source and normalized rows in the existing per-resource ceiling.
    // This alone does not establish that a combined conversation row fits the actual device;
    // ConversationRepository verifies changed metadata through a transactional readback.
    require(Json { encodeDefaults = true }.encodeToString(this).encodeToByteArray().size <= WorldResources.MAX_SNAPSHOT_BYTES) {
        "世界书保存快照超过 20 MiB（含原始数据和编辑条目）；原绑定不变，请拆分文件"
    }
}

@Serializable
data class WorldRow(
    val name: String,
    val text: String,
    val keys: List<String>,
    val constant: Boolean,
    val enabled: Boolean,
    val before: Boolean,
    val secondaryKeys: List<String> = emptyList(),
    val caseSensitive: Boolean = false,
    val priority: Int = 0,
    val insertionOrder: Int = 100,
    val selectiveLogic: Int = 0,
    val probability: Int = 100,
    val sticky: Int = 0,
    val cooldown: Int = 0,
    val delay: Int = 0,
    val role: Int = 0,
    val groupWeight: Int = 100,
    val groupOverride: Boolean = false,
    val excludeRecursion: Boolean = false,
    val preventRecursion: Boolean = false,
    val delayUntilRecursion: Boolean = false,
    val depth: Int? = null,
    val scanDepth: Int? = null,
    val group: String = "",
    val wholeWords: Boolean = false,
    val groupScoring: Boolean = false,
    val ignoreBudget: Boolean = false,
    val recursionLevel: Int = 1,
    val scanSources: Set<String> = emptySet(),
    val filters: List<WorldFilter> = emptyList(),
    val triggers: List<String> = emptyList(),
    val anchor: WorldAnchor = WorldAnchor.CHARACTER,
    val outlet: String = "",
    val decorator: String = "",
)

@Serializable
enum class WorldAnchor { CHARACTER, NOTE_TOP, NOTE_BOTTOM, EXAMPLE_TOP, EXAMPLE_BOTTOM, OUTLET }

@Serializable
data class WorldFilter(val type: String, val name: String, val state: String)

data class WorldDraft(val book: RpWorld, val skipped: List<String>, val ignored: Boolean)

val RpCharacterCard.embeddedBook: JsonObject?
    get() = ((source["data"] as? JsonObject ?: source)["character_book"] as? JsonObject)

object WorldImporter {
    private val sources = setOf("matchPersonaDescription", "matchCharacterDescription",
        "matchCharacterPersonality", "matchCharacterDepthPrompt", "matchScenario", "matchCreatorNotes")
    private val fields = sources + setOf("ignoreBudget", "useGroupScoring", "matchWholeWords",
        "characterFilter", "triggers", "outletName", "id", "name", "comment", "content", "keys", "constant", "enabled",
        "priority", "insertion_order", "position", "selective", "secondary_keys", "case_sensitive", "use_regex",
        "selectiveLogic", "probability", "sticky", "cooldown", "delay", "role", "groupWeight", "groupOverride",
        "excludeRecursion", "preventRecursion", "delayUntilRecursion", "scanDepth", "depth", "group", "useProbability")

    private fun JsonObject.number(key: String, default: Int, range: IntRange): Int {
        val value = this[key] ?: return default
        return (value as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull?.takeIf { it in range }
            ?: error("$key 数值无效")
    }

    /** Select the same resource as the editor before retaining a redacted snapshot. */
    fun parseFile(bytes: ByteArray, origin: String): WorldDraft {
        require(bytes.size <= WorldResources.MAX_FILE_BYTES) { "世界书文件超过 8 MiB；原绑定不变，请拆分文件" }
        val text = bytes.decodeToString(throwOnInvalidSequence = true).removePrefix("\uFEFF")
        val root = RpImportPreflight.parse(text, limit = WorldResources.MAX_FILE_BYTES)
        val (selected, _) = RpImportPreflight.world(root)
        return parseForBinding(selected, origin)
    }

    /** New confirmed imports opt into ST-style token budgeting; old persisted configurations stay legacy. */
    fun parseForBinding(json: JsonObject, origin: String): WorldDraft {
        require(json.toString().encodeToByteArray().size <= WorldResources.MAX_FILE_BYTES) { "世界书源数据超过 8 MiB，请拆分文件" }
        // Credential-filter after recognizing literal world-row keyword aliases, not
        // before parsing them with the generic opaque-key sanitizer.
        val parsed = parse(redactedSource(json), origin)
        val book = parsed.book.copy(
            chatRolePlacement = true,
            stOrdering = true,
            scanDepth = if ("scan_depth" in json) parsed.book.scanDepth else 2,
            budgetMode = if (parsed.book.tokenBudget == null) WorldBudgetMode.CONTEXT_PERCENT else WorldBudgetMode.FIXED_TOKENS,
            maxActiveEntries = json["entry_budget"]?.let { json.number("entry_budget", 0, 0..WorldResources.MAX_STORED_ENTRIES) },
        )
        book.validateStorage()
        return parsed.copy(book = book)
    }

    /** Restore only typed keyword lists in known world rows after recursively removing credentials.
     *  A scalar key, nested key, API key, or malformed keyword array is never restored. */
    internal fun redactedSource(json: JsonObject): JsonObject {
        val clean = RpImporter.redact(json).jsonObject
        fun row(raw: JsonElement?, sanitized: JsonElement): JsonElement {
            val source = raw as? JsonObject ?: return sanitized
            val target = sanitized as? JsonObject ?: return sanitized
            val keys = source["key"] as? JsonArray ?: return sanitized
            if (source["content"] !is JsonPrimitive || !source["content"]!!.jsonPrimitive.isString ||
                keys.any { it !is JsonPrimitive || !it.isString }
            ) return sanitized
            // Even a typed list beyond an activation/import safety ceiling stays in the
            // inert snapshot (the whole source has its own bounded storage limit). Parser
            // diagnostics decide whether the row can be used, not the credential filter.
            // The generic redactor may have normalized a small standalone dictionary alias.
            // Preserve the original key field instead, not a rewritten source.
            val originalFields = if ("keys" !in source) target - "keys" else target
            return JsonObject(originalFields + ("key" to keys))
        }
        val raw = json["entries"]
        val retained = clean["entries"]
        val entries = when {
            raw is JsonArray && retained is JsonArray -> JsonArray(retained.mapIndexed { i, child -> row(raw.getOrNull(i), child) })
            raw is JsonObject && retained is JsonObject -> JsonObject(retained.mapValues { (id, child) -> row(raw[id], child) })
            else -> return clean
        }
        return JsonObject(clean + ("entries" to entries))
    }

    // SillyTavern world-info.js (blob 3496172f), convertCharacterBook and newWorldInfoEntryDefinition.
    private fun normalize(raw: JsonObject): JsonObject {
        val values = raw.toMutableMap()
        values.remove("extensions")?.let { extensions ->
            require(extensions is JsonObject) { "extensions 格式错误" }
            for ((key, value) in extensions) {
                require(key !in setOf("content", "constant", "enabled", "disable", "key", "keys", "selective",
                    "secondary_keys", "keysecondary", "priority", "order", "insertion_order", "name", "comment")) {
                    "不支持 extensions.$key"
                }
                require(key in setOf("position", "case_sensitive") || key !in values || values[key] == value) { "$key 冲突" }
                if (value != JsonNull || key !in values) values[key] = value
            }
        }
        for ((alias, key) in mapOf(
            "use_probability" to "useProbability", "selective_logic" to "selectiveLogic",
            "match_whole_words" to "matchWholeWords", "use_group_scoring" to "useGroupScoring",
            "ignore_budget" to "ignoreBudget", "outlet_name" to "outletName",
            "match_persona_description" to "matchPersonaDescription", "match_scenario" to "matchScenario",
            "match_character_description" to "matchCharacterDescription", "match_creator_notes" to "matchCreatorNotes",
            "match_character_personality" to "matchCharacterPersonality",
            "match_character_depth_prompt" to "matchCharacterDepthPrompt",
            "uid" to "id", "key" to "keys", "keysecondary" to "secondary_keys", "order" to "insertion_order",
            "caseSensitive" to "case_sensitive", "scan_depth" to "scanDepth", "group_override" to "groupOverride",
            "group_weight" to "groupWeight", "exclude_recursion" to "excludeRecursion",
            "prevent_recursion" to "preventRecursion", "delay_until_recursion" to "delayUntilRecursion",
        )) values.remove(alias)?.let {
            require(key !in values || values[key] == it) { "$key 冲突" }
            values[key] = it
        }
        values.remove("disable")?.let {
            require(it == JsonPrimitive(false) || it == JsonPrimitive(true)) { "disable 格式错误" }
            if (it == JsonPrimitive(true)) values["enabled"] = JsonPrimitive(false)
        }
        for (key in listOf("displayIndex", "display_index", "addMemo")) values.remove(key)
        for (key in listOf("role", "scanDepth", "case_sensitive", "matchWholeWords", "useGroupScoring",
            "match_whole_words", "use_group_scoring", "sticky", "cooldown", "delay", "selectiveLogic", "depth", "probability"))
            if (values[key] == JsonNull) values.remove(key)
        for (key in listOf("vectorized", "characterFilterExclude"))
            if (values[key] == JsonPrimitive(false)) values.remove(key)
        for (key in listOf("automationId", "outletName", "automation_id", "outlet_name"))
            if (values[key] == JsonPrimitive("")) values.remove(key)
        for (key in listOf("triggers", "characterFilter", "characterFilterNames", "characterFilterTags"))
            if (values[key] == JsonArray(emptyList())) values.remove(key)
        return JsonObject(values)
    }

    fun parse(json: JsonObject, origin: String): WorldDraft {
        val entries = when (val raw = json["entries"]) {
            is JsonArray -> raw
            is JsonObject -> raw.values
            else -> error("世界书缺少 entries 数组或对象")
        }
        require(entries.size <= WorldResources.MAX_STORED_ENTRIES) { "世界书存储超过 ${WorldResources.MAX_STORED_ENTRIES} 条，请拆分文件" }
        val skipped = mutableListOf<String>()
        val rows = entries.mapIndexedNotNull { index, raw ->
            try {
                val original = raw as? JsonObject ?: error("非对象")
                // MVU InitVar is static initialization data, not an activated lore trigger.
                val titles = listOfNotNull((original["name"] as? JsonPrimitive)?.takeIf { it.isString }?.content,
                    (original["comment"] as? JsonPrimitive)?.takeIf { it.isString }?.content)
                val dataName = titles.firstOrNull(RpMvu::isInitRow) ?: titles.firstOrNull().orEmpty()
                if (RpMvu.isInitRow(dataName)) {
                    val body = (original["content"] as? JsonPrimitive)?.takeIf { it.isString }
                        ?.content?.takeIf { it.isNotBlank() && it.length <= 128 * 1024 } ?: error("初始变量正文缺失或过大")
                    RpMvu.initialValues(RpMvu.initEntryBody(body))
                    return@mapIndexedNotNull 100 to WorldRow("#" + (index + 1) + " " + dataName.take(60),
                        body, emptyList(), false, false, true)
                }
                val item = normalize(original)
                require(fields.containsAll(item.keys)) { "不支持 ${(item.keys - fields).joinToString().take(120)}" }
                fun flag(key: String, fallback: Boolean = false): Boolean = when (item[key]) {
                    null -> fallback
                    JsonPrimitive(true) -> true
                    JsonPrimitive(false) -> false
                    else -> error("$key 开关格式错误")
                }
                flag("use_regex") // ST recognizes slash literals per key, including mixed lists.
                val selective = flag("selective")
                val secondary = (item["secondary_keys"] ?: JsonArray(emptyList())) as? JsonArray ?: error("次关键词格式")
                require(secondary.size <= WorldResources.MAX_KEYS_PER_ROW) { "次关键词超过存储安全上限 ${WorldResources.MAX_KEYS_PER_ROW} 个" }
                val extra = secondary.map {
                    require(it is JsonPrimitive && it.isString && it.content.trim().length in 1..WorldResources.MAX_KEY_CHARS) { "次关键词为空或超过存储安全长度 ${WorldResources.MAX_KEY_CHARS}" }
                    it.content.trim()
                }
                val priority = item["priority"]?.let {
                    (it as? JsonPrimitive)?.takeUnless { p -> p.isString }?.intOrNull ?: error("优先级格式")
                } ?: 0
                fun string(key: String) = (item[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
                val rawText = string("content")?.takeIf { it.isNotBlank() } ?: error("缺少正文")
                val decorator = if (rawText.startsWith("@@")) rawText.substringBefore('\n').trimEnd() else ""
                require(decorator in setOf("", "@@activate", "@@dont_activate")) { "未知世界书装饰器" }
                val text = if (decorator.isEmpty()) rawText else rawText.substringAfter('\n', "")
                require(text.isNotBlank() && !text.startsWith("@@")) { "装饰器正文为空或多重装饰器" }
                require(text.length <= WorldResources.MAX_STORED_TEXT_CHARS) { "单条正文超过存储安全上限" }
                val constant = flag("constant")
                val keys = (item["keys"] ?: JsonArray(emptyList())) as? JsonArray ?: error("关键词格式")
                require(keys.size <= WorldResources.MAX_KEYS_PER_ROW) { "关键词超过存储安全上限 ${WorldResources.MAX_KEYS_PER_ROW} 个" }
                val words = keys.map {
                    require(it is JsonPrimitive && it.isString && it.content.trim().length in 1..WorldResources.MAX_KEY_CHARS) { "关键词为空或超过存储安全长度 ${WorldResources.MAX_KEY_CHARS}" }
                    it.content.trim()
                }
                (words + extra).forEach { if ("{{" !in it) worldPattern(it) }
                require(!flag("enabled", true) || constant || decorator.isNotEmpty() || words.isNotEmpty()) { "没有关键词" }
                val position = when (item["position"]) {
                    JsonPrimitive("before_char") -> 0
                    JsonPrimitive("after_char") -> 1
                    JsonPrimitive("at_depth") -> 4
                    else -> item.number("position", 1, 0..7)
                }
                val anchor = when (position) {
                    2 -> WorldAnchor.NOTE_TOP
                    3 -> WorldAnchor.NOTE_BOTTOM
                    5 -> WorldAnchor.EXAMPLE_TOP
                    6 -> WorldAnchor.EXAMPLE_BOTTOM
                    7 -> WorldAnchor.OUTLET
                    else -> WorldAnchor.CHARACTER
                }
                val outlet = string("outletName").orEmpty().trim()
                require(position != 7 || outlet.length in 1..128) { "outletName 缺失或过长" }
                val order = item["insertion_order"]?.let {
                    (it as? JsonPrimitive)?.takeUnless { p -> p.isString }?.intOrNull ?: error("顺序格式")
                } ?: 100
                val title = (string("name") ?: string("comment")).orEmpty().take(60)
                val group = if ("group" in item) string("group")?.trim() ?: error("group 格式错误") else ""
                require(group.length <= 512 && group.count { it == ',' } < 32) { "分组超过本地上限" }
                val level = when (item["delayUntilRecursion"]) {
                    null, JsonPrimitive(false) -> 0
                    JsonPrimitive(true) -> 1
                    else -> item.number("delayUntilRecursion", 0, 0..Int.MAX_VALUE)
                }
                val probability = item.number("probability", 100, 0..100)
                order to WorldRow("#${index + 1} $title", text, words, constant, flag("enabled", true), position == 0,
                    if (selective) extra else emptyList(), flag("case_sensitive"), priority, order,
                    selectiveLogic = item.number("selectiveLogic", 0, 0..3),
                    probability = if (flag("useProbability", true)) probability else 100,
                    sticky = item.number("sticky", 0, 0..256), cooldown = item.number("cooldown", 0, 0..256),
                    delay = item.number("delay", 0, 0..Int.MAX_VALUE), role = item.number("role", 0, 0..2),
                    group = group, groupWeight = item.number("groupWeight", 100, 1..10000),
                    groupOverride = flag("groupOverride"), excludeRecursion = flag("excludeRecursion"),
                    preventRecursion = flag("preventRecursion"), delayUntilRecursion = level > 0,
                    recursionLevel = level.coerceAtLeast(1), wholeWords = flag("matchWholeWords"),
                    groupScoring = flag("useGroupScoring"), ignoreBudget = flag("ignoreBudget"),
                    decorator = decorator, anchor = anchor, outlet = outlet, filters = worldFilters(item["characterFilter"]),
                    triggers = item.stringList("triggers"), scanSources = sources.filter { flag(it) }.toSet(),
                    depth = item.number("depth", 4, 0..10000).takeIf { position == 4 },
                    scanDepth = item["scanDepth"]?.let { item.number("scanDepth", 6, 0..64) },
                )
            } catch (e: IllegalArgumentException) {
                skipped += "#${index + 1} ${e.message}"
                null
            } catch (e: IllegalStateException) {
                skipped += "#${index + 1} ${e.message}"
                null
            }
        }.sortedBy { it.first }.map { it.second }
        val name = (json["name"] as? JsonPrimitive)?.content.orEmpty().take(60)
        val ignored = (json.keys - setOf("entries", "name", "description", "scan_depth", "recursive_scanning",
            "max_recursion_steps", "token_budget", "entry_budget", "min_activations", "min_activations_depth_max")).filterNot {
            it == "extensions" && json[it] == JsonObject(emptyMap())
        }
        val recursive = when (json["recursive_scanning"]) {
            null, JsonPrimitive(false) -> false
            JsonPrimitive(true) -> true
            else -> error("recursive_scanning 格式错误")
        }
        val steps = json.number("max_recursion_steps", 4, 0..Int.MAX_VALUE)
        val notes = skipped.toMutableList()
        if (ignored.isNotEmpty()) notes += "未应用书级字段 ${ignored.joinToString().take(160)}"
        if (recursive && steps !in 1..8) notes += "递归最多扫描 8 次"
        return WorldDraft(RpWorld(
            "$origin $name", rows, scanDepth = json.number("scan_depth", 6, 1..64),
            minActivations = json.number("min_activations", 0, 0..WorldResources.MAX_STORED_ENTRIES),
            minActivationsDepthMax = json.number("min_activations_depth_max", 0, 0..64),
            maxSteps = if (!recursive) 1 else if (steps == 0) 8 else steps.coerceAtMost(8),
            tokenBudget = json["token_budget"]?.takeUnless { it == JsonNull }?.let {
                json.number("token_budget", 0, 0..Int.MAX_VALUE)
            },
            entryBudget = json.number("entry_budget", 500, 0..WorldResources.MAX_STORED_ENTRIES),
            diagnostics = notes, original = redactedSource(json),
        ), skipped, ignored.isNotEmpty())
    }
}
