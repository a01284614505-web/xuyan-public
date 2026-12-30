package me.rerere.rikkahub.data.rp

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

@Serializable
internal data class CardSummary(
    val id: String,
    val name: String,
    val description: String,
    val tags: List<String>,
    val favorite: Boolean = false,
    val labels: List<String> = emptyList(),
) {
    fun matches(query: String, favoritesOnly: Boolean): Boolean {
        if (favoritesOnly && !favorite) return false
        val term = query.trim()
        return (listOf(name, description) + tags + labels).any { it.contains(term, ignoreCase = true) }
    }
}

internal fun cardLabels(input: String) = input.split(',', '，', '\n').map { it.trim() }
    .filter { it.isNotEmpty() }.distinctBy { it.lowercase() }
    .also { require(it.size <= 16 && it.all { tag -> tag.length <= 40 }) }

internal enum class CardStatus { ADDED, DUPLICATE, INVALID, REVIEW, STORAGE, FULL }
internal data class CardReport(val status: CardStatus, val entry: CardSummary? = null)

private fun canonical(value: JsonElement): JsonElement = when (value) {
    is JsonObject -> JsonObject(value.toSortedMap().mapValues { canonical(it.value) })
    is JsonArray -> JsonArray(value.map(::canonical))
    is JsonPrimitive -> value
}

private fun identity(card: RpCharacterCard): String {
    val bytes = canonical(card.source).toString().toByteArray()
    return MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") {
        (it.toInt() and 255).toString(16).padStart(2, '0')
    }
}

// One atomic file per card. Only the small summary is read while browsing.
// The body is always the importer's redacted source, never the original file or URI.
internal class RpCardLibrary(private val directory: File) {
    companion object {
        const val BATCH_LIMIT = 32
        private const val HEADER_LIMIT = 32 * 1024
        private const val VERSION = 1
        private const val MAX_CARDS = 128
        private const val MAX_BYTES = 64L * 1024 * 1024
        private val lock = Any()
        private val validId = Regex("[a-f0-9]{64}")
    }

    private fun file(id: String): File {
        require(validId.matches(id))
        return File(directory, "$id.card")
    }

    private fun files(): List<File> {
        check(directory.isDirectory || directory.mkdirs())
        return checkNotNull(directory.listFiles()).filter { it.extension == "card" }
    }

    private fun DataInputStream.summary(id: String): CardSummary {
        check(readInt() == VERSION)
        val size = readInt()
        require(size in 1..HEADER_LIMIT)
        val data = ByteArray(size)
        readFully(data)
        return Json.decodeFromString<CardSummary>(data.decodeToString()).also { check(it.id == id) }
    }

    fun list(): Pair<List<CardSummary>, Int> = synchronized(lock) {
        val all = files()
        val readable = all.mapNotNull {
            try {
                DataInputStream(it.inputStream()).use { input -> input.summary(it.nameWithoutExtension) }
            } catch (_: Exception) {
                null // Keep damaged and newer files intact.
            }
        }
        readable.sortedBy { it.name.lowercase() } to (all.size - readable.size)
    }

    private fun read(id: String): Pair<CardSummary, RpCharacterCard> =
        DataInputStream(file(id).inputStream()).use { input ->
            val entry = input.summary(id)
            val card = RpCardImporter.importCard(input)
            check(identity(card) == id)
            entry to card
        }

    fun preview(id: String) = synchronized(lock) { read(id).second }

    internal fun containsReviewed(card: RpCharacterCard): Boolean = synchronized(lock) {
        val id = identity(card)
        file(id).exists() && read(id).second.let { it.copy(warnings = card.warnings) == card }
    }

    private fun write(entry: CardSummary, source: ByteArray) {
        val header = Json.encodeToString(entry).toByteArray()
        require(header.size <= HEADER_LIMIT && source.size <= RpCardImporter.MAX_JSON_BYTES)
        val temp = File(directory, "pending.tmp")
        try {
            DataOutputStream(temp.outputStream().buffered()).use {
                it.writeInt(VERSION)
                it.writeInt(header.size)
                it.write(header)
                it.write(source)
            }
            Files.move(temp.toPath(), file(entry.id).toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            temp.delete()
        }
    }

    fun edit(original: CardSummary, favorite: Boolean, labels: String) = synchronized(lock) {
        val (entry, card) = read(original.id)
        check(entry == original)
        write(entry.copy(favorite = favorite, labels = cardLabels(labels)), card.source.toString().toByteArray())
    }

    fun delete(original: CardSummary) = synchronized(lock) {
        check(read(original.id).first == original)
        check(file(original.id).delete())
    }

    internal fun insert(card: RpCharacterCard): CardReport = synchronized(lock) {
        val id = identity(card)
        val existing = files()
        if (file(id).exists()) return CardReport(CardStatus.DUPLICATE, read(id).first)
        val source = card.source.toString().toByteArray()
        if (source.size > RpCardImporter.MAX_JSON_BYTES) return CardReport(CardStatus.INVALID)
        // Reserve room for later favorite and label edits even when the library fills up.
        val reserved = (existing.size + 1L) * (HEADER_LIMIT + 8)
        if (existing.size >= MAX_CARDS || existing.sumOf { it.length() } + source.size + reserved > MAX_BYTES) {
            return CardReport(CardStatus.FULL)
        }
        val data = card.source["data"] as? JsonObject
        val tags = (data?.get("tags") ?: card.source["tags"]) as? JsonArray
        val entry = CardSummary(
            id, card.profile.character.take(128), card.profile.description.take(512),
            tags.orEmpty().asSequence().filterIsInstance<JsonPrimitive>().filter { it.isString }
                .map { it.content.trim().take(40) }.filter { it.isNotBlank() }.take(32).toList(),
        )
        write(entry, source)
        CardReport(CardStatus.ADDED, entry)
    }

    suspend fun importBatch(
        count: Int,
        open: (Int) -> InputStream,
        report: suspend (CardReport) -> Unit,
    ) {
        require(count in 1..BATCH_LIMIT)
        val context = currentCoroutineContext()
        repeat(count) { index ->
            context.ensureActive()
            val card = try {
                open(index).use { RpImportPreflight.card(it, batch = true, checkCancelled = { context.ensureActive() }).first }
            } catch (e: java.util.concurrent.CancellationException) {
                throw e
            } catch (_: RpImportPreflight.ReviewRequired) {
                context.ensureActive()
                report(CardReport(CardStatus.REVIEW))
                return@repeat
            } catch (_: Exception) {
                null
            } catch (_: StackOverflowError) {
                null // A deeply nested document can fail before redact checks depth.
            }
            context.ensureActive()
            report(if (card == null) CardReport(CardStatus.INVALID) else try {
                insert(card)
            } catch (_: Exception) {
                CardReport(CardStatus.STORAGE)
            })
        }
    }
}
