package me.rerere.rikkahub.data.rp

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.util.Base64
import java.util.zip.CRC32
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RpCardLibraryTest {
    @get:Rule val folder = TemporaryFolder()
    private val library get() = RpCardLibrary(folder.root)
    private val fixture = """{"name":"Iris","tags":["SciFi"],"description":"Pilot","extensions":{"js":"alert(1)","api_key":"REMOVE"}}"""

    private suspend fun add(vararg bytes: ByteArray): List<CardReport> {
        val reports = mutableListOf<CardReport>()
        library.importBatch(bytes.size, { bytes[it].inputStream() }) { reports.add(it) }
        return reports
    }

    @Test
    fun jsonPngDedupAndDistinctRevisions() = runBlocking {
        val reordered = fixture.replace("\"name\":\"Iris\",\"tags\":[\"SciFi\"]", "\"tags\":[\"SciFi\"], \"name\":\"Iris\"")
        val results = add(fixture.toByteArray(), png(reordered), fixture.replace("Pilot", "Medic").toByteArray())
        assertEquals(listOf(CardStatus.ADDED, CardStatus.DUPLICATE, CardStatus.ADDED), results.map { it.status })
        assertEquals(2, library.list().first.size)
        val entry = results.first().entry!!
        assertEquals(entry, results[1].entry)
        val card = library.preview(entry.id)
        assertTrue("alert(1)" in card.source.toString())
        assertFalse("REMOVE" in folder.root.listFiles()!!.single { it.nameWithoutExtension == entry.id }.readBytes().decodeToString())
        val draft = RpConfig(preset = basicRpPreset(), requestBudgetOverride = 900)
        assertEquals(draft.copy(card = card, profile = card.profile), draft.withCard(card))
    }

    @Test
    fun favoriteLabelsSearchAndDeleteAcrossReopens() = runBlocking {
        val original = add(fixture.toByteArray()).single().entry!!
        assertFalse(original.matches("", true))
        library.edit(original, true, " Space，space, 夜晚 ")
        val entry = library.list().first.single()
        assertEquals(listOf("Space", "夜晚"), entry.labels)
        for (term in listOf("IRIS", "pilot", "sciFI", "space", "夜")) assertTrue(entry.matches(term, true))
        assertFalse(entry.matches("missing", false))
        assertEquals(entry, add(fixture.toByteArray()).single().entry)
        assertThrows(IllegalStateException::class.java) { library.delete(original) }
        assertThrows(IllegalArgumentException::class.java) { library.edit(entry, false, "a".repeat(41)) }
        library.delete(entry)
        assertTrue(library.list().first.isEmpty())
    }

    @Test
    fun badItemsDoNotAbortOrOverwrite() = runBlocking {
        val results = mutableListOf<CardStatus>()
        library.importBatch(5, {
            when (it) {
                0 -> error("unreadable")
                1 -> "{}".byteInputStream()
                2 -> ByteArray(RpCardImporter.MAX_JSON_BYTES + 1).inputStream()
                3 -> png(fixture).copyOf(20).inputStream()
                else -> fixture.byteInputStream()
            }
        }) { results.add(it.status) }
        assertEquals(List(4) { CardStatus.INVALID } + CardStatus.ADDED, results)
        val entry = library.list().first.single()
        val damaged = File(folder.root, entry.id + ".card")
        damaged.writeText("bad")
        assertEquals(1, library.list().second)
        assertEquals(CardStatus.STORAGE, add(fixture.toByteArray()).single().status)
        assertEquals("bad", damaged.readText())
    }

    @Test
    fun capacityAndBatchBoundsKeepExistingCards() = runBlocking {
        var opened = false
        val oversized = runCatching {
            library.importBatch(33, { opened = true; fixture.byteInputStream() }) {}
        }
        assertTrue(oversized.exceptionOrNull() is IllegalArgumentException)
        assertFalse(opened)
        repeat(4) { batch ->
            library.importBatch(32, { """{"name":"card-$batch-$it","description":"fixture"}""".byteInputStream() }) {
                assertEquals(CardStatus.ADDED, it.status)
            }
        }
        assertEquals(CardStatus.FULL, add(fixture.toByteArray()).single().status)
        assertEquals(CardStatus.DUPLICATE, add("""{"name":"card-0-0","description":"fixture"}""".toByteArray()).single().status)
        assertEquals(128, library.list().first.size)
    }

    @Test
    fun cancelRetainsCompletedItems() = runBlocking {
        var opened = 0
        launch {
            library.importBatch(3, { opened++; fixture.byteInputStream() }) { cancel() }
        }.join()
        assertEquals(1, opened)
        assertEquals(1, library.list().first.size)
    }

    @Test
    fun mixedAndWeakItemsRequireSingleReviewWithoutMutatingLibrary() = runBlocking {
        val original = add(fixture.toByteArray()).single().entry!!
        val before = folder.root.listFiles()!!.associate { it.name to it.readBytes().toList() }
        val mixed = """{"name":"Iris","description":"Different","prompts":[{"identifier":"P"}]}"""
        val wrong = """{"name":"Iris","qrList":[{"message":"Q"}]}"""
        val weak = """{"name":"Iris"}"""
        assertEquals(listOf(CardStatus.REVIEW, CardStatus.REVIEW, CardStatus.REVIEW),
            add(mixed.toByteArray(), wrong.toByteArray(), weak.toByteArray()).map { it.status })
        assertEquals(before, folder.root.listFiles()!!.associate { it.name to it.readBytes().toList() })
        assertEquals(original, library.list().first.single())
        val nested = """{"name":"Iris","description":"New role","character_book":{"entries":[]},"extensions":{"tavern_helper":{"scripts":[]}}}"""
        assertEquals(CardStatus.ADDED, add(nested.toByteArray()).single().status)
        assertEquals(2, library.list().first.size)
    }

    private fun png(json: String): ByteArray {
        val bytes = ByteArrayOutputStream()
        val out = DataOutputStream(bytes)
        out.write(byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10))
        fun chunk(type: String, data: ByteArray) {
            val payload = type.toByteArray() + data
            out.writeInt(data.size)
            out.write(payload)
            out.writeInt(CRC32().apply { update(payload) }.value.toInt())
        }
        chunk("IHDR", byteArrayOf(0, 0, 0, 1, 0, 0, 0, 1, 8, 6, 0, 0, 0))
        chunk("tEXt", "chara\u0000".toByteArray() + Base64.getEncoder().encode(json.toByteArray()))
        chunk("IEND", byteArrayOf())
        return bytes.toByteArray()
    }
}
