package me.rerere.rikkahub.data.rp

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*
import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart

@Serializable
data class RpWorld(
    val source: String,
    val rows: List<WorldRow>,
    val enabled: Boolean = true,
    val scanDepth: Int = 6,
    val characterBudget: Int = 4000,
)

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
)

data class WorldDraft(val book: RpWorld, val skipped: List<String>, val ignored: Boolean)

val RpCharacterCard.embeddedBook: JsonObject?
    get() = ((source["data"] as? JsonObject ?: source)["character_book"] as? JsonObject)

object WorldImporter {
    private val fields = setOf("id", "name", "comment", "content", "keys", "constant", "enabled",
        "priority", "insertion_order", "position", "extensions", "selective", "secondary_keys", "case_sensitive", "use_regex")

    fun parse(json: JsonObject, origin: String): WorldDraft {
        val rawEntries = json["entries"]
        require(((rawEntries as? JsonObject)?.size ?: 0) <= 500) { "最多 500 条" }
        val entries = when (val raw = json["entries"]) {
            is JsonArray -> raw
            is JsonObject -> JsonArray(raw.values.map { element ->
                val value = element as? JsonObject ?: return@map element
                val fields = value.toMutableMap()
                // Only translate fields with unambiguous equivalents. Unknown strategies are rejected below.
                for ((key, target) in mapOf("uid" to "id", "key" to "keys", "keysecondary" to "secondary_keys",
                    "order" to "insertion_order", "caseSensitive" to "case_sensitive")) {
                    if (target !in fields) fields.remove(key)?.let { fields[target] = it }
                }
                if ("enabled" !in fields) {
                    (fields["disable"] as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull?.let {
                        fields.remove("disable")
                        fields["enabled"] = JsonPrimitive(!it)
                    }
                }
                when (fields["position"]) {
                    JsonPrimitive(0) -> fields["position"] = JsonPrimitive("before_char")
                    JsonPrimitive(1) -> fields["position"] = JsonPrimitive("after_char")
                    else -> Unit
                }
                // Accept neutral ST defaults only. Never treat a random, delayed or grouped rule as unconditional.
                for (key in listOf("displayIndex", "addMemo", "groupWeight")) fields.remove(key)
                if (fields["position"] in listOf(JsonPrimitive("before_char"), JsonPrimitive("after_char")))
                    fields.remove("depth")
                for (key in listOf("role", "scanDepth", "case_sensitive", "matchWholeWords", "useGroupScoring"))
                    if (fields[key] == JsonNull) fields.remove(key)
                for (key in listOf("vectorized", "groupOverride", "excludeRecursion", "preventRecursion",
                    "delayUntilRecursion", "matchWholeWords", "useGroupScoring", "matchPersonaDescription",
                    "matchCharacterDescription", "matchCharacterPersonality", "matchCharacterDepthPrompt",
                    "matchScenario", "matchCreatorNotes"))
                    if (fields[key] == JsonPrimitive(false)) fields.remove(key)
                for (key in listOf("group", "automationId"))
                    if (fields[key] == JsonPrimitive("")) fields.remove(key)
                for (key in listOf("sticky", "cooldown", "delay", "selectiveLogic"))
                    if (fields[key] == JsonPrimitive(0) || fields[key] == JsonNull) fields.remove(key)
                if (fields["probability"] == JsonPrimitive(100) || fields["useProbability"] == JsonPrimitive(false)) {
                    fields.remove("probability")
                    fields.remove("useProbability")
                }
                if (fields["secondary_keys"] == JsonArray(emptyList()) && fields["selective"] == JsonPrimitive(true))
                    fields["selective"] = JsonPrimitive(false)
                JsonObject(fields)
            })
            else -> error("世界书缺少 entries 数组或对象")
        }
        require(entries.size <= 500) { "最多 500 条" }
        val skipped = mutableListOf<String>()
        val rows = entries.mapIndexedNotNull { index, raw ->
            try {
                val item = raw as? JsonObject ?: error("非对象")
                // MVU InitVar is static initialization data, not an activated lore trigger.
                // Disabled/no-key entries and unsupported activation strategies cannot execute anything.
                val titles = listOfNotNull((item["name"] as? JsonPrimitive)?.takeIf { it.isString }?.content,
                    (item["comment"] as? JsonPrimitive)?.takeIf { it.isString }?.content)
                val dataName = titles.firstOrNull(RpMvu::isInitRow) ?: titles.firstOrNull().orEmpty()
                if (RpMvu.isInitRow(dataName)) {
                    val body = (item["content"] as? JsonPrimitive)?.takeIf { it.isString }
                        ?.content?.takeIf { it.isNotBlank() && it.length <= 128 * 1024 } ?: error("初始变量正文缺失或过大")
                    RpMvu.initialValues(RpMvu.initEntryBody(body))
                    return@mapIndexedNotNull 100 to WorldRow("#" + (index + 1) + " " + dataName.take(60),
                        body, emptyList(), false, false, true)
                }
                require(fields.containsAll(item.keys)) { "有未支持字段或策略" }
                require(item["extensions"] == null || item["extensions"] == JsonObject(emptyMap())) { "扩展策略" }
                fun flag(key: String, fallback: Boolean = false): Boolean = when (item[key]) {
                    null -> fallback
                    JsonPrimitive(true) -> true
                    JsonPrimitive(false) -> false
                    else -> error("开关格式错误")
                }
                require(!flag("use_regex")) { "世界书正则匹配未支持" }
                val selective = flag("selective")
                val secondary = (item["secondary_keys"] ?: JsonArray(emptyList())) as? JsonArray ?: error("次关键词格式")
                require(secondary.size <= 16) { "次关键词超过 16 个" }
                val extra = secondary.map {
                    require(it is JsonPrimitive && it.isString && it.content.trim().length in 1..80) { "无效次关键词" }
                    it.content.trim()
                }
                require(!selective || extra.isNotEmpty()) { "组合触发缺少次关键词" }
                val priority = item["priority"]?.let {
                    (it as? JsonPrimitive)?.takeUnless { p -> p.isString }?.intOrNull ?: error("优先级格式")
                } ?: 0
                fun string(key: String) = (item[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
                val text = string("content")?.takeIf { it.isNotBlank() } ?: error("缺少正文")
                require(text.length <= 8192) { "正文过长" }
                val constant = flag("constant")
                val keys = (item["keys"] ?: JsonArray(emptyList())) as? JsonArray ?: error("关键词格式")
                require(keys.size <= 16) { "关键词超过 16 个" }
                val words = keys.map {
                    require(it is JsonPrimitive && it.isString && it.content.trim().length in 1..80) { "无效关键词" }
                    it.content.trim()
                }
                require(constant || words.isNotEmpty()) { "没有关键词" }
                val before = when (item["position"]) {
                    JsonPrimitive("before_char") -> true
                    null, JsonPrimitive("after_char") -> false
                    else -> error("不支持该位置")
                }
                val order = item["insertion_order"]?.let {
                    (it as? JsonPrimitive)?.takeUnless { p -> p.isString }?.intOrNull ?: error("顺序格式")
                } ?: 100
                val title = (string("name") ?: string("comment")).orEmpty().take(60)
                order to WorldRow("#${index + 1} $title", text, words, constant, flag("enabled", true), before,
                    if (selective) extra else emptyList(), flag("case_sensitive"), priority, order)
            } catch (e: IllegalArgumentException) {
                skipped += "#${index + 1} ${e.message}"
                null
            } catch (e: IllegalStateException) {
                skipped += "#${index + 1} ${e.message}"
                null
            }
        }.sortedBy { it.first }.map { it.second }
        val name = (json["name"] as? JsonPrimitive)?.content.orEmpty().take(60)
        fun depth(): Int {
            val depth = json["scan_depth"] ?: return 6
            return (depth as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull?.takeIf { it in 1..64 }
                ?: error("扫描深度应为 1–64 条")
        }
        // A token budget is not interchangeable with our character limit.
        return WorldDraft(RpWorld("$origin $name", rows, scanDepth = depth()), skipped,
            (json.keys - setOf("entries", "name", "description", "scan_depth")).isNotEmpty())
    }
}

internal fun RpWorld.resolve(
    history: List<UIMessage>,
    profile: RpProfile,
    warnings: MutableSet<String>,
    mvuVariable: ((String) -> String?)? = null,
    available: (Boolean) -> Boolean,
): List<Pair<WorldRow, String>> {
    if (!enabled) {
        warnings += "世界书 $source 已关闭"
        return emptyList()
    }
    val depth = scanDepth.coerceIn(1, 64)
    val budget = characterBudget.coerceIn(0, 32000)
    val window = history.asReversed().asSequence().filter {
        !it.isContextCheckpoint && (it.role == MessageRole.USER || it.role == MessageRole.ASSISTANT)
    }.take(depth).flatMap { it.parts.asReversed().asSequence().filterIsInstance<UIMessagePart.Text>() }
        .take(128).map { it.text.takeLast(4096) }.toList()
    var remaining = budget
    val macro = Regex("\\{\\{([^{}]+)\\}\\}")
    return rows.sortedByDescending { it.priority }.mapNotNull { row ->
        fun skip(reason: String): Nothing? {
            warnings += "世界书 ${row.name} · $reason"
            return null
        }
        if (RpMvu.isInitRow(row.name)) return@mapNotNull skip("静态初始化变量条目，不注入正文")
        if (!row.enabled) return@mapNotNull skip("已关闭")
        if (!available(row.before)) return@mapNotNull skip("对应插槽未启用或不兼容")
        fun hit(words: List<String>) = words.any { key ->
            key.isNotBlank() && window.any { it.contains(key.trim(), ignoreCase = !row.caseSensitive) }
        }
        if (!row.constant && !hit(row.keys)) return@mapNotNull skip("本分支最近 $depth 条对白未命中")
        if (!row.constant && row.secondaryKeys.isNotEmpty() && !hit(row.secondaryKeys))
            return@mapNotNull skip("未命中次关键词")
        val text = buildString {
            var start = 0
            for (match in macro.findAll(row.text)) {
                val value = when (match.groupValues[1].lowercase()) {
                    "char" -> profile.character
                    "user" -> profile.user
                    else -> mvuVariable?.invoke(match.groupValues[1]) ?: return@mapNotNull skip("不支持的宏")
                }
                if (length + value.length > remaining) return@mapNotNull skip("超过 $budget 字符总预算")
                append(row.text, start, match.range.first)
                append(value)
                start = match.range.last + 1
            }
            append(row.text, start, row.text.length)
        }
        if (text.isBlank()) return@mapNotNull skip("正文为空")
        if (text.length > remaining) return@mapNotNull skip("超过 $budget 字符总预算")
        remaining -= text.length
        row to text
    }.sortedBy { it.first.insertionOrder }
}
