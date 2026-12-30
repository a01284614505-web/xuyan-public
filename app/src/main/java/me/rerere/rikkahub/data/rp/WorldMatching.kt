package me.rerere.rikkahub.data.rp

import com.google.re2j.Pattern
import kotlinx.serialization.json.*

internal fun JsonObject.stringList(field: String): List<String> {
    val value = this[field] ?: return emptyList()
    require(value is JsonArray && value.size <= 512) { "$field 列表无效或过长" }
    return value.map {
        require(it is JsonPrimitive && it.isString && it.content.length in 1..512) { "$field 字段格式错误" }
        it.content
    }
}

internal fun worldFilters(raw: JsonElement?): List<WorldFilter> {
    if (raw == null) return emptyList()
    if (raw is JsonObject) {
        require(raw.keys.all { it in setOf("names", "tags", "isExclude") }) { "characterFilter 未知条件" }
        val excluded = when (raw["isExclude"]) {
            null, JsonPrimitive(false) -> false
            JsonPrimitive(true) -> true
            else -> error("characterFilter.isExclude 格式错误")
        }
        // 1.19 requires a match in each populated category.
        val state = if (excluded) "excluded" else "legacy"
        return raw.stringList("names").map { WorldFilter("character", it, state) } +
            raw.stringList("tags").map { WorldFilter("tag", it, state) }
    }
    require(raw is JsonArray && raw.size <= 512) { "characterFilter 格式错误或过长" }
    return raw.map { item ->
        require(item is JsonObject && item.keys.all { it in setOf("type", "name", "state") }) { "characterFilter 未知条件" }
        fun field(key: String) = (item[key] as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty()
        val filter = WorldFilter(field("type"), field("name"), field("state"))
        require(filter.type in setOf("character", "tag", "persona") && filter.name.length in 1..512 &&
            filter.state in setOf("required", "excluded", "oneOf")) { "characterFilter 条件无效" }
        filter
    }
}

internal class WorldScanContext(profile: RpProfile, card: RpCharacterCard? = null, val trigger: String = "normal") {
    private val data = (card?.source?.get("data") as? JsonObject) ?: card?.source
    private fun JsonObject?.field(key: String) = (this?.get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty()
    private val tags = (data?.get("tags") as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.content }?.toSet().orEmpty()
    private val character = profile.character
    private val persona = profile.user
    private val sources = mapOf(
        "matchPersonaDescription" to profile.persona,
        "matchCharacterDescription" to profile.description,
        "matchCharacterPersonality" to profile.personality,
        "matchScenario" to profile.scenario,
        "matchCharacterDepthPrompt" to ((data?.get("extensions") as? JsonObject)?.get("depth_prompt") as? JsonObject).field("prompt"),
        "matchCreatorNotes" to data.field("creator_notes"),
    )

    fun extra(row: WorldRow) = row.scanSources.mapNotNull { sources[it]?.takeIf(String::isNotBlank) }

    fun accepts(row: WorldRow): Boolean {
        fun match(f: WorldFilter) = when (f.type) {
            "character" -> f.name == character
            "persona" -> f.name == persona
            "tag" -> f.name in tags
            else -> false
        }
        if (row.filters.isEmpty()) return true
        return row.filters.groupBy { if (it.state == "legacy") it.type else it.state }.all { (state, items) ->
            when (state) {
                "required" -> items.all(::match)
                "excluded" -> items.none(::match)
                else -> items.any(::match)
            }
        }
    }
}

private val countedRepeat = Regex("""\{(\d+)(?:,(\d*))?\}""")

// Independent, stateless tests. Never send imported expressions to a backtracking engine.
internal fun worldPattern(key: String): Pattern? {
    val end = key.lastIndexOf('/')
    if (!key.startsWith('/') || end <= 0) return null
    val flags = key.substring(end + 1)
    val body = key.substring(1, end)
    require(body.length in 1..512 && flags.all { it in "gimsu" } && flags.toSet().size == flags.length &&
        body.count { it == '(' } <= 32 && body.count { it == '{' } <= 8) { "正则格式、标志或大小不支持" }
    // Bound RE2 program growth from counted repetition even for nested groups.
    var expansion = body.length
    for (repeat in countedRepeat.findAll(body)) {
        val count = repeat.groupValues[2].ifEmpty { repeat.groupValues[1] }.toIntOrNull() ?: Int.MAX_VALUE
        require(count in 0..256 && expansion * count <= 4096) { "正则重复展开超过本地上限" }
        expansion *= count.coerceAtLeast(1)
    }
    val options = flags.filter { it in "ims" }
    return try {
        Pattern.compile(if (options.isEmpty()) body else "(?$options)$body")
    } catch (_: RuntimeException) {
        error("正则不兼容安全匹配引擎 RE2")
    }
}

internal fun WorldRow.literalHit(text: String, word: String): Boolean {
    if (!wholeWords || word.any(Char::isWhitespace)) return text.contains(word, ignoreCase = !caseSensitive)
    fun boundary(index: Int): Boolean {
        val c = text.getOrNull(index) ?: return true
        return c !in 'a'..'z' && c !in 'A'..'Z' && c !in '0'..'9' && c != '_'
    }
    var at = text.indexOf(word, ignoreCase = !caseSensitive)
    while (at >= 0) {
        if (boundary(at - 1) && boundary(at + word.length)) return true
        at = text.indexOf(word, at + 1, ignoreCase = !caseSensitive)
    }
    return false
}

internal fun List<Pair<WorldRow, String>>.noteText(): String =
    listOf(WorldAnchor.NOTE_TOP, WorldAnchor.NOTE_BOTTOM).flatMap { anchor ->
        filter { it.first.anchor == anchor }.map { it.second }
    }.joinToString("\n")
