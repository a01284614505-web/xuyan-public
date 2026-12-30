package me.rerere.rikkahub.data.rp

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.util.Base64
import java.util.concurrent.CancellationException
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Synthetic resource sizes and shape only, never private role text, graphics, rules or scripts. */
class RpLargeCardStreamingTest {
    @get:Rule val folder = TemporaryFolder()

    private fun largeJson(): ByteArray {
        val body = buildJsonObject {
            put("name", "Synthetic academy")
            put("description", "fictional description")
            put("first_mes", "opening")
            putJsonArray("alternate_greetings") { repeat(4) { add(JsonPrimitive("greeting-$it")) } }
            putJsonObject("character_book") {
                putJsonArray("entries") {
                    repeat(142) { i -> addJsonObject {
                        put("id", i)
                        put("name", "entry-$i")
                        putJsonArray("keys") { add(JsonPrimitive("word-$i")) }
                        put("content", "synthetic knowledge $i")
                        put("enabled", i < 90 || i in 125..132)
                        put("constant", i in 90..127)
                        put("position", if (i < 114) "before_char" else if (i < 125) "after_char" else "at_depth")
                        put("depth", 3)
                        put("role", i % 3)
                    } }
                }
            }
            putJsonObject("extensions") {
                putJsonArray("regex_scripts") {
                    repeat(9) { i -> addJsonObject {
                        put("scriptName", "synthetic display rule-$i")
                        put("findRegex", "^([a-z]+)$")
                        put("replaceString", "X".repeat(when (i) { 0 -> 124665; 1 -> 18858; 2 -> 37288; else -> 5 }))
                        put("markdownOnly", true)
                        put("promptOnly", false)
                    } }
                }
                putJsonObject("tavern_helper") {
                    putJsonArray("scripts") {
                        addJsonObject { put("type", "script"); put("name", "inert sample"); put("content", "/* synthetic data only */") }
                    }
                }
            }
            put("creator_notes", "")
        }
        fun envelope(value: JsonObject) = buildJsonObject {
            put("spec", "chara_card_v3")
            put("spec_version", "3.0")
            put("data", value)
        }
        val empty = envelope(body).toString().encodeToByteArray()
        return envelope(JsonObject(body + ("creator_notes" to JsonPrimitive("A".repeat(2_235_939 - empty.size)))))
            .toString().encodeToByteArray()
    }

    private fun png(metadata: List<Pair<String, ByteArray>>, large: Boolean = false): ByteArray {
        val bytes = ByteArrayOutputStream()
        val output = DataOutputStream(bytes)
        output.write(byteArrayOf(137.toByte(), 80, 78, 71, 13, 10, 26, 10))
        fun chunk(type: String, data: ByteArray) {
            val name = type.encodeToByteArray()
            output.writeInt(data.size)
            output.write(name)
            output.write(data)
            output.writeInt(CRC32().apply { update(name); update(data) }.value.toInt())
        }
        val width = if (large) 1024 else 1
        val height = if (large) 1608 else 1
        val header = ByteArrayOutputStream().also { buf ->
            DataOutputStream(buf).apply { writeInt(width); writeInt(height); write(byteArrayOf(8, 6, 0, 0, 0)) }
        }.toByteArray()
        chunk("IHDR", header)
        // Produce a valid uncompressed zlib stream of transparent RGBA scanlines.
        val raw = ByteArrayOutputStream()
        val deflater = Deflater(Deflater.NO_COMPRESSION)
        try {
            DeflaterOutputStream(raw, deflater).use { zlib ->
                val row = ByteArray(width * 4 + 1)
                repeat(height) { zlib.write(row) }
            }
        } finally { deflater.end() }
        val compressed = raw.toByteArray()
        val parts = if (large) 101 else 1
        repeat(parts) { i ->
            chunk("IDAT", compressed.copyOfRange(i * compressed.size / parts, (i + 1) * compressed.size / parts))
        }
        metadata.forEach { (key, encoded) -> chunk("tEXt", (key + "\u0000").encodeToByteArray() + encoded) }
        chunk("IEND", byteArrayOf())
        return bytes.toByteArray()
    }

    @Test fun largePngAndJsonMatchThroughSingleAndBatchLibraryRoutes() = runBlocking {
        val json = largeJson()
        assertEquals(2_235_939, json.size)
        val encoded = Base64.getEncoder().encode(json)
        val image = png(listOf("chara" to encoded, "ccv3" to encoded), large = true)
        assertTrue(image.size in 12_400_000..12_700_000)
        val guarded = object : ByteArrayInputStream(image) {
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                assertTrue("stream read must remain chunked", len <= 32 * 1024)
                return super.read(b, off, len)
            }
        }
        val (card, report) = guarded.use { RpImportPreflight.card(it) }
        assertEquals(RpImportPreflight.card(json).first, card)
        assertEquals("3.0", card.version)
        assertEquals(5, card.openings.size)
        val world = card.embeddedBook!!
        val entries = world["entries"]!!.jsonArray
        assertEquals(142, entries.size)
        assertEquals(98, entries.count { it.jsonObject["enabled"] == JsonPrimitive(true) })
        assertEquals(38, entries.count { it.jsonObject["constant"] == JsonPrimitive(true) })
        assertEquals(114, entries.count { it.jsonObject["position"] == JsonPrimitive("before_char") })
        assertEquals(11, entries.count { it.jsonObject["position"] == JsonPrimitive("after_char") })
        assertEquals(17, entries.count { it.jsonObject["position"] == JsonPrimitive("at_depth") })
        val bound = WorldImporter.parseForBinding(world, "synthetic")
        assertTrue(bound.skipped.isEmpty())
        assertEquals(142, bound.book.rows.size)
        assertEquals(98, bound.book.rows.count { it.enabled })
        assertEquals(38, bound.book.rows.count { it.constant })
        assertEquals(114, bound.book.rows.count { it.before && it.depth == null })
        assertEquals(11, bound.book.rows.count { !it.before && it.depth == null })
        assertEquals(17, bound.book.rows.count { it.depth == 3 })
        assertEquals(8, bound.book.rows.count { it.depth == 3 && it.enabled })
        assertEquals((125..141).map { it % 3 }, bound.book.rows.filter { it.depth == 3 }.map { it.role })
        val ext = card.source["data"]!!.jsonObject["extensions"]!!.jsonObject
        val regex = ext["regex_scripts"]!!.jsonArray
        assertEquals(9, regex.size)
        assertEquals(124665, regex.first().jsonObject["replaceString"]!!.jsonPrimitive.content.length)
        assertEquals(1, ext["tavern_helper"]!!.jsonObject["scripts"]!!.jsonArray.size)
        assertEquals(setOf(RpImportPreflight.Kind.WORLD, RpImportPreflight.Kind.REGEX, RpImportPreflight.Kind.SCRIPT),
            report.attachments.map { it.kind }.toSet())
        val library = RpCardLibrary(folder.root)
        val results = mutableListOf<CardReport>()
        library.importBatch(2, { i -> if (i == 0) image.inputStream() else json.inputStream() }) { results += it }
        assertEquals(listOf(CardStatus.ADDED, CardStatus.DUPLICATE), results.map { it.status })
        assertEquals(card.copy(warnings = library.preview(results[0].entry!!.id).warnings),
            library.preview(results[0].entry!!.id))
    }

    @Test fun optionalAvatarCopyIsExactAndNeverOpenedForJson() {
        val json = """{"name":"Synthetic","description":"safe"}""".encodeToByteArray()
        val bytes = png(listOf("chara" to Base64.getEncoder().encode(json)))
        val copy = ByteArrayOutputStream()
        val document = RpCardImporter.parseDocument(bytes.inputStream(), pngCopy = { copy })
        assertTrue(document.isPng)
        assertArrayEquals(bytes, copy.toByteArray())
        assertFalse(RpCardImporter.parseDocument(json.inputStream(), pngCopy = { error("JSON must not spool") }).isPng)
    }

    @Test fun malformedChunkMixedResourcesAndCancellationCannotBecomeAStoredCard(): Unit = runBlocking {
        val json = """{"name":"Synthetic","description":"safe"}""".encodeToByteArray()
        val encoded = Base64.getEncoder().encode(json)
        val valid = png(listOf("chara" to encoded))
        val duplicate = png(listOf("chara" to encoded, "chara" to encoded))
        val badCrc = valid.copyOf().also { it[it.lastIndex] = (it.last().toInt() xor 1).toByte() }
        val hugeChunk = valid.copyOf().also { it[8] = 0x7f.toByte(); it[9] = 0xff.toByte() }
        val mixed = """{"name":"Synthetic","description":"safe","prompts":[{"identifier":"x"}]}""".encodeToByteArray()
        val invalid = listOf(duplicate, badCrc, hugeChunk, valid.copyOf(valid.size - 1), valid + byteArrayOf(0),
            png(listOf("chara" to "invalid base64!!!".encodeToByteArray())),
            png(listOf("chara" to Base64.getEncoder().encode(byteArrayOf(0xc3.toByte(), 0x28)))))
        val library = RpCardLibrary(folder.root)
        val statuses = mutableListOf<CardStatus>()
        library.importBatch(invalid.size + 1, { i ->
            if (i == invalid.size) png(listOf("chara" to Base64.getEncoder().encode(mixed))).inputStream()
            else invalid[i].inputStream()
        }) { statuses += it.status }
        assertEquals(List(invalid.size) { CardStatus.INVALID } + CardStatus.REVIEW, statuses)
        assertTrue(library.list().first.isEmpty())
        var checks = 0
        assertThrows(CancellationException::class.java) {
            RpImportPreflight.card(valid.inputStream(), checkCancelled = {
                if (++checks > 2) throw CancellationException("fixture cancellation")
            })
        }
    }
}
