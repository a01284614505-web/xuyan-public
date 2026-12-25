package me.rerere.ai.provider

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** Only data already returned by a client search; no new network requests. */
object SearchResultPaging {
    private fun JsonObject.field(name: String) = (get(name) as? JsonPrimitive)?.contentOrNull.orEmpty()
    const val MAX_PAGE_CHARACTERS = 3000
    private const val MAX_PAGE_BYTES = 8192

    fun find(payload: String, id: String): JsonObject? {
        if (id.isBlank() || id.length > 128 || payload.length > 2 * 1024 * 1024) return null
        val root = runCatching { Json.parseToJsonElement(payload) as? JsonObject }.getOrNull() ?: return null
        return ((root["items"] as? JsonArray) ?: return null).filterIsInstance<JsonObject>()
            .firstOrNull { it.field("id") == id }
    }

    /** Unicode code-point offsets let the model continue without skipping CJK/emoji. */
    fun page(item: JsonObject, offset: Int, requested: Int): JsonObject {
        val text = item.field("text")
        val total = text.codePointCount(0, text.length)
        val start = offset.coerceIn(0, total)
        val from = text.offsetByCodePoints(0, start)
        var count = minOf(requested.coerceIn(1, MAX_PAGE_CHARACTERS), total - start)
        fun build(): JsonObject {
            val end = text.offsetByCodePoints(from, count)
            return JsonObject(linkedMapOf(
                "id" to JsonPrimitive(item.field("id")),
                "url" to JsonPrimitive(item.field("url").takeIf { it.length <= 2048 }.orEmpty()),
                "text" to JsonPrimitive(text.substring(from, end)),
                "offset" to JsonPrimitive(start),
                "nextOffset" to JsonPrimitive(start + count),
                "availableCharacters" to JsonPrimitive(total),
                "hasMore" to JsonPrimitive(start + count < total),
                "sourceTruncated" to (item["sourceTruncated"] ?: JsonPrimitive(false)),
                "note" to JsonPrimitive("Page of the original retrieved result, not an additional web fetch. The source itself may have returned an excerpt; use scrape_web with its URL for other available page text."),
            ))
        }
        var page = build()
        // Escape-aware cap preserves pagination metadata and avoids chopping JSON.
        while (page.toString().toByteArray(Charsets.UTF_8).size > MAX_PAGE_BYTES && count > 0) {
            count = (count * 3 / 4).coerceAtMost(count - 1)
            page = build()
        }
        return page
    }
}
