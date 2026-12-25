package me.rerere.ai.provider

import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlin.uuid.Uuid

/**
 * Bounded on-device source pages, separated by conversation AND assistant. Only result text
 * already obtained by a user-initiated lookup is saved; no network or credentials.
 */
class SearchResultCache(private val root: File, conversationId: Uuid, assistantId: Uuid) {
    private val directory = File(root, "${conversationId}_${assistantId}")
    private val memory = linkedMapOf<String, JsonObject>()

    fun store(raw: JsonObject): JsonObject = synchronized(lock) {
        val items = (raw["items"] as? JsonArray).orEmpty().take(10).filterIsInstance<JsonObject>().mapNotNull(::boundItem)
        val result = linkedMapOf<String, kotlinx.serialization.json.JsonElement>(
            "items" to JsonArray(items),
            "contextNotice" to JsonPrimitive("Original retrieved text is available by result ID in the bounded local cache; some long results may require a URL lookup."),
        )
        (raw["retrievedAt"] as? JsonPrimitive)?.let { result["retrievedAt"] = JsonPrimitive(it.content.take(128)) }
        (raw["answer"] as? JsonPrimitive)?.let { result["answer"] = JsonPrimitive(it.content.utf8Prefix(2048)) }
        (raw["images"] as? JsonArray)?.let {
            result["images"] = JsonArray(it.take(4).filterIsInstance<JsonPrimitive>().filter { p -> p.content.length <= 512 })
        }
        val bounded = JsonObject(result)
        items.forEach { item ->
            val id = (item["id"] as? JsonPrimitive)?.contentOrNull ?: return@forEach
            memory[id] = item
        }
        while (memory.size > 30) memory.remove(memory.keys.first())
        runCatching {
            directory.mkdirs()
            val file = File(directory, "${Uuid.random()}.json")
            file.writeText(bounded.toString())
            trim(root)
        }
        bounded
    }

    fun get(id: String): JsonObject? = synchronized(lock) {
        if (id.isBlank() || id.length > 128) return@synchronized null
        memory[id]?.let { return@synchronized it }
        directory.listFiles().orEmpty().filter { it.isFile && it.extension == "json" && it.length() <= MAX_QUERY_BYTES }
            .sortedByDescending { it.lastModified() }.take(MAX_QUERIES).firstNotNullOfOrNull {
                runCatching { SearchResultPaging.find(it.readText(), id) }.getOrNull()
            }
    }

    private fun boundItem(item: JsonObject): JsonObject? {
        fun text(key: String) = (item[key] as? JsonPrimitive)?.contentOrNull.orEmpty()
        val id = text("id")
        val url = text("url")
        if (id.isBlank() || id.length > 128 || url.length > 2048) return null
        val full = text("text")
        var body = full.utf8Prefix(12_000)
        fun create(): JsonObject = JsonObject(linkedMapOf(
            "id" to JsonPrimitive(id),
            "index" to (item["index"] as? JsonPrimitive ?: JsonPrimitive(0)),
            "url" to JsonPrimitive(url),
            "title" to JsonPrimitive(text("title").utf8Prefix(512)),
            "publishedDate" to JsonPrimitive(text("publishedDate").utf8Prefix(128)),
            "highlights" to JsonArray((item["highlights"] as? JsonArray).orEmpty().take(2)
                .filterIsInstance<JsonPrimitive>().map { JsonPrimitive(it.content.utf8Prefix(256)) }),
            "text" to JsonPrimitive(body),
            "sourceTruncated" to JsonPrimitive(body != full),
        ))
        var result = create()
        while (result.toString().toByteArray(Charsets.UTF_8).size > MAX_ITEM_BYTES && body.isNotEmpty()) {
            body = body.utf8Prefix(body.toByteArray(Charsets.UTF_8).size * 3 / 4)
            result = create()
        }
        return result.takeIf { it.toString().toByteArray(Charsets.UTF_8).size <= MAX_ITEM_BYTES }
    }

    companion object {
        private val lock = Any()
        private const val MAX_ITEM_BYTES = 16 * 1024
        private const val MAX_QUERY_BYTES = 256 * 1024L
        private const val MAX_QUERIES = 64
        private const val MAX_TOTAL_BYTES = 16 * 1024 * 1024L
        private fun trim(root: File) {
            val files = root.walkTopDown().maxDepth(2).filter { it.isFile && it.extension == "json" }
                .sortedByDescending { it.lastModified() }.toList()
            var total = 0L
            files.forEachIndexed { i, file ->
                total += file.length()
                if (i >= MAX_QUERIES || total > MAX_TOTAL_BYTES || file.length() > MAX_QUERY_BYTES) file.delete()
            }
        }
    }
}

/** The exact tool-return boundary, before AgentLoop or any model provider. */
fun prepareSearchToolOutput(raw: JsonObject, cache: SearchResultCache?, count: Int, initialChars: Int, query: String): String =
    projectLookup((cache?.store(raw) ?: raw).toString(), "search_web", count.coerceIn(1, 10), 12 * 1024, initialChars.coerceIn(100, 10_000), query)
