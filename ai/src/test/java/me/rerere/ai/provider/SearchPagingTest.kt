package me.rerere.ai.provider

import java.io.File
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.int
import org.junit.Assert.*
import org.junit.Test
import kotlin.uuid.Uuid

class SearchPagingTest {
    private fun result(id: String, text: String) = JsonObject(mapOf(
        "id" to JsonPrimitive(id), "index" to JsonPrimitive(1), "title" to JsonPrimitive("title"),
        "url" to JsonPrimitive("https://example.com"), "text" to JsonPrimitive(text),
    ))

    @Test
    fun `late Chinese and English keywords beat introductory filler`() {
        val zh = "无关介绍。".repeat(70) + "关键结论：珍珠港特定事实。"
        assertTrue(ExtractiveSearchPreview.extract(zh, "珍珠港关键结论", "", 35).contains("珍珠港"))
        val en = "Generic introductory filler. ".repeat(70) + "The important evidence is the tungsten alloy finding."
        assertTrue(ExtractiveSearchPreview.extract(en, "tungsten alloy evidence", "", 60).contains("tungsten"))
    }

    @Test
    fun `Unicode pages are contiguous and bounded`() {
        val text = "中😀文".repeat(5000)
        val item = result("a", text)
        val first = SearchResultPaging.page(item, 0, 3000)
        val next = first.getValue("nextOffset").jsonPrimitive.int
        val second = SearchResultPaging.page(item, next, 3000)
        assertTrue(next > 0)
        assertEquals(text.substring(0, text.offsetByCodePoints(0, next)), first.getValue("text").jsonPrimitive.content)
        assertEquals(text.substring(text.offsetByCodePoints(0, next),
            text.offsetByCodePoints(0, second.getValue("nextOffset").jsonPrimitive.int)), second.getValue("text").jsonPrimitive.content)
        assertTrue(first.toString().toByteArray().size <= 8192)
    }

    @Test
    fun `cache scope and source limit before model output`() {
        val root = kotlin.io.path.createTempDirectory().toFile()
        try {
            val conversationId = Uuid.random()
            val assistantId = Uuid.random()
            val cache = SearchResultCache(root, conversationId, assistantId)
            val huge = "中文😀".repeat(100_000)
            val data = JsonObject(mapOf("items" to JsonArray((1..10).map { result("id$it", huge + it) })))
            val bounded = cache.store(data)
            assertTrue(bounded.toString().toByteArray().size <= 256 * 1024)
            val preview = prepareSearchToolOutput(data, cache, 10, 1000, "中文")
            val old = projectLookup(data.toString(), "search_web", 10, 12 * 1024, 1000)
            assertTrue(old.toByteArray().size <= 12 * 1024)
            assertTrue(preview.toByteArray().size <= 12 * 1024)
            val found = SearchResultCache(root, conversationId, assistantId).get("id1")
            assertNotNull(found)
            assertTrue(found!!.getValue("sourceTruncated").jsonPrimitive.content == "true")
            assertNull(SearchResultCache(root, Uuid.random(), assistantId).get("id1"))
            assertNull(SearchResultCache(root, conversationId, Uuid.random()).get("id1"))
        } finally { root.deleteRecursively() }
    }
}
