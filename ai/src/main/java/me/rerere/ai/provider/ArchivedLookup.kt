package me.rerere.ai.provider

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * Preserve citations/URL and JSON structure, while replacing a random citation id with a
 * scoped result reference. Full source text is written before projection; the provider
 * only receives the existing bounded indexed excerpt.
 */
fun prepareArchivedLookup(
    raw: JsonObject,
    archive: ToolResultArchive,
    toolName: String,
    count: Int,
    initialChars: Int,
    query: String? = null,
): String {
    val scrape = toolName == "scrape_web"
    val key = if (scrape) "urls" else "items"
    val field = if (scrape) "content" else "text"
    val items = raw[key] as? JsonArray ?: return projectLookup(raw.toString(), toolName, count, 12 * 1024, initialChars, query)
    val result = raw.toMutableMap()
    result[key] = JsonArray(items.take(count.coerceIn(1, 10)).map { value ->
        val item = value as? JsonObject ?: return@map value
        val text = (item[field] as? JsonPrimitive)?.contentOrNull ?: return@map item
        val url = (item["url"] as? JsonPrimitive)?.contentOrNull.orEmpty()
        val reference = archive.store(url.ifBlank { toolName }, text)
        JsonObject(item.toMutableMap().apply {
            if (reference != null) {
                put("id", JsonPrimitive(reference.id))
            } else {
                put("sourceTruncated", JsonPrimitive(true))
            }
        })
    })
    result["contextNotice"] = JsonPrimitive("Indexed extracts. Use read_tool_result or read_search_result with the exact arc_ id and offset for local original text; a missing/evicted id never triggers network.")
    return projectLookup(JsonObject(result).toString(), toolName, count, 12 * 1024, initialChars, query)
}


/** 203 used short IDs, 204 used UUIDs, and 205 uses scoped archive IDs. */
fun isSupportedSearchCitationId(id: String): Boolean =
    ToolResultArchive.isReference(id) ||
        Regex("[a-fA-F0-9]{8}-[a-fA-F0-9]{4}-[a-fA-F0-9]{4}-[a-fA-F0-9]{4}-[a-fA-F0-9]{12}").matches(id) ||
        Regex("[A-Za-z0-9_-]{6}").matches(id)
