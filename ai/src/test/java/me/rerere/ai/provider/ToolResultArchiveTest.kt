package me.rerere.ai.provider

import java.io.File
import kotlin.random.Random
import kotlin.uuid.Uuid
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.int
import me.rerere.ai.ui.UIMessagePart
import org.junit.Assert.*
import org.junit.Test

class ToolResultArchiveTest {
    @Test fun `deduplicated original survives a new instance and is scoped`() {
        val root = kotlin.io.path.createTempDirectory().toFile()
        val chat = Uuid.random()
        val assistant = Uuid.random()
        try {
            val source = "中😀文".repeat(10_000)
            val first = ToolResultArchive(root, chat, assistant)
            val ref = requireNotNull(first.store("mcp__example__read", source))
            val initialSize = first.bytesUsed()
            assertTrue(initialSize < source.toByteArray().size)
            assertEquals(ref, first.store("mcp__example__read", source))
            assertEquals(initialSize, first.bytesUsed())
            val restarted = ToolResultArchive(root, chat, assistant)
            val page = requireNotNull(restarted.read(ref.id, 19999, 2999))
            assertEquals(source.substring(source.offsetByCodePoints(0, 19999), source.offsetByCodePoints(0, 22998)), page.text)
            assertNull(ToolResultArchive(root, Uuid.random(), assistant).read(ref.id, 0, 10))
            assertNull(ToolResultArchive(root, chat, Uuid.random()).read(ref.id, 0, 10))
            assertNull(restarted.read("../../secret", 0, 10))
            val json = ToolResultArchive.pageJson(ref.id, page)
            assertTrue(json.toString().toByteArray().size <= 8192)
            val next = json.getValue("nextOffset").jsonPrimitive.int
            assertEquals(source.substring(source.offsetByCodePoints(0, 19999), source.offsetByCodePoints(0, next)),
                json.getValue("text").jsonPrimitive.content)
        } finally { root.deleteRecursively() }
    }

    @Test fun `clear retains the caller preview but expired id returns a bounded error`() {
        val root = kotlin.io.path.createTempDirectory().toFile()
        val legacy = kotlin.io.path.createTempDirectory().toFile()
        val chat = Uuid.random()
        val assistant = Uuid.random()
        try {
            val archive = ToolResultArchive(root, chat, assistant, legacySearchRoot = legacy)
            val unrelated = File(root, "dont-delete").apply { writeText("untouched") }
            val old = File(legacy, "${chat}_${assistant}").apply { mkdirs() }
            File(old, "${Uuid.random()}.json").writeText("{}")
            val full = "mcp original text ".repeat(4000)
            val raw = listOf(UIMessagePart.Text(full), UIMessagePart.Image("file:///photo"))
            val projected = archiveToolOutput(raw, "mcp__test__read", archive)
            assertEquals(2, projected.size)
            val preview = (projected[0] as UIMessagePart.Text).text
            val id = requireNotNull(Regex("arc_[a-f0-9]{64}").find(preview)).value
            assertEquals(full.take(100), archive.read(id, 0, 100)?.text)
            assertEquals(raw[1], projected[1])
            assertTrue(archive.bytesUsed() > 2)
            assertEquals(0L, ToolResultArchive.clear(root, legacy))
            assertNull(archive.read(id, 0, 10))
            assertNotNull(ToolResultArchive.pageJson(id, null)["error"])
            assertTrue(preview.contains("Stored result ID"))
            assertTrue(unrelated.exists())
        } finally { root.deleteRecursively(); legacy.deleteRecursively() }
    }

    @Test fun `storage cap evicts the least recently accessed originals`() {
        val root = kotlin.io.path.createTempDirectory().toFile()
        try {
            val chat = Uuid.random()
            val assistant = Uuid.random()
            val archive = ToolResultArchive(root, chat, assistant, limitBytes = { 8L * ToolResultArchive.MIB })
            fun randomText(seed: Int): String {
                val rng = Random(seed)
                return CharArray(5_500_000) { (33 + rng.nextInt(90)).toChar() }.concatToString()
            }
            val older = requireNotNull(archive.store("tool-a", randomText(1)))
            val oldFile = File(File(root, "${chat}_${assistant}"), "${older.id}.gz")
            oldFile.setLastModified(1L)
            val newer = requireNotNull(archive.store("tool-b", randomText(2)))
            assertTrue(archive.bytesUsed() <= 8L * ToolResultArchive.MIB)
            assertNull(archive.read(older.id, 0, 1))
            assertNotNull(archive.read(newer.id, 0, 1))
        } finally { root.deleteRecursively() }
    }

    @Test fun `search results archive original before projection and preserve citation ids`() {
        val root = kotlin.io.path.createTempDirectory().toFile()
        val chat = Uuid.random()
        val assistant = Uuid.random()
        try {
            val archive = ToolResultArchive(root, chat, assistant)
            val text = "无关介绍。".repeat(100_000) + "最后一段真正的来源内容。"
            val results = JsonObject(mapOf("items" to JsonArray((1..10).map { index ->
                JsonObject(mapOf("id" to JsonPrimitive("old${index}"), "index" to JsonPrimitive(index),
                    "title" to JsonPrimitive("sample"), "url" to JsonPrimitive("https://example.com/$index"),
                    "text" to JsonPrimitive(text + index)))
            })))
            val preview = prepareArchivedLookup(results, archive, "search_web", 10, 1000, "真正的来源")
            assertTrue(preview.toByteArray().size <= 12 * 1024)
            val item = Json.parseToJsonElement(preview).jsonObject.getValue("items").jsonArray.first().jsonObject
            val id = item.getValue("id").jsonPrimitive.content
            assertTrue(ToolResultArchive.isReference(id))
            val restarted = ToolResultArchive(root, chat, assistant)
            val page = requireNotNull(restarted.read(id, text.codePointCount(0, text.length) - 16, 32))
            assertTrue(page.text.contains("最后一段真正的来源内容"))
            assertEquals("https://example.com/1", page.reference.source)
        } finally { root.deleteRecursively() }
    }

    @Test fun `concurrent instances publish one gzip without leaving partial files`() {
        val root = kotlin.io.path.createTempDirectory().toFile()
        val executor = java.util.concurrent.Executors.newFixedThreadPool(4)
        val chat = Uuid.random()
        val assistant = Uuid.random()
        try {
            val text = "same original 😀".repeat(10_000)
            val tasks = (1..8).map {
                executor.submit<ToolResultArchive.Reference?> {
                    ToolResultArchive(root, chat, assistant).store("tool", text)
                }
            }
            val ids = tasks.map { requireNotNull(it.get()).id }.toSet()
            assertEquals(1, ids.size)
            val files = root.walkTopDown().filter(File::isFile).toList()
            assertEquals(1, files.size)
            assertTrue(files.single().name.endsWith(".gz"))
        } finally { executor.shutdownNow(); root.deleteRecursively() }
    }

    @Test fun `storage failure keeps a preview without inventing an archive id`() {
        val root = kotlin.io.path.createTempFile().toFile()
        try {
            val archive = ToolResultArchive(root, Uuid.random(), Uuid.random())
            val result = archiveToolOutput(listOf(UIMessagePart.Text("output".repeat(10_000))), "mcp", archive)
            val preview = (result.single() as UIMessagePart.Text).text
            assertTrue(preview.contains("could not be retained"))
            assertFalse(preview.contains("Stored result ID"))
        } finally { root.delete() }
    }

    @Test fun `short results remain identical and long Unicode output stays bounded`() {
        val root = kotlin.io.path.createTempDirectory().toFile()
        try {
            val archive = ToolResultArchive(root, Uuid.random(), Uuid.random())
            val small = listOf(UIMessagePart.Text("ok"))
            assertSame(small, archiveToolOutput(small, "tool", archive))
            val large = listOf(UIMessagePart.Text("汉".repeat(20_000)))
            val bounded = archiveToolOutput(large, "tool", archive)
            assertTrue((bounded[0] as UIMessagePart.Text).text.length < 5000)
        } finally { root.deleteRecursively() }
    }

    @Test fun `revision-bound memory receipts never enter generic archive and legacy entries cannot be read`() {
        val root = kotlin.io.path.createTempDirectory().toFile()
        val chat = Uuid.random()
        val assistant = Uuid.random()
        try {
            val archive = ToolResultArchive(root, chat, assistant)
            val raw = JsonObject(mapOf("memory_revision" to JsonPrimitive("revision-one"),
                "content" to JsonPrimitive("sensitive".repeat(5000)))).toString()
            val receipt = listOf(UIMessagePart.Text(raw))
            assertSame(receipt, archiveToolOutput(receipt, "memory_read", archive))
            assertEquals(0L, archive.bytesUsed())
            // Simulate an entry left by a pre-release build which did not exclude memory tools.
            val legacy = requireNotNull(archive.store("memory_read", raw))
            assertNull(archive.read(legacy.id, 0, 100))
            assertNotNull(ToolResultArchive.pageJson(legacy.id, null)["error"])
        } finally { root.deleteRecursively() }
    }

    @Test fun `citation accepts short legacy UUID and scoped IDs but rejects invalid links`() {
        assertTrue(isSupportedSearchCitationId("abc123"))
        assertTrue(isSupportedSearchCitationId("aa4a680f-43a4-4a9e-9a0d-62fa2f42bc4b"))
        assertTrue(isSupportedSearchCitationId("arc_" + "a".repeat(64)))
        assertFalse(isSupportedSearchCitationId("arc_" + "a".repeat(63)))
        assertFalse(isSupportedSearchCitationId("https://example.com"))
        assertFalse(isSupportedSearchCitationId("../foo"))
    }
}
