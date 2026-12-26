package me.rerere.ai.provider

import java.io.BufferedWriter
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.FilterOutputStream
import java.io.IOException
import java.io.OutputStream
import java.io.OutputStreamWriter
import java.io.PushbackReader
import java.io.InputStreamReader
import java.security.DigestOutputStream
import java.security.MessageDigest
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.uuid.Uuid

/**
 * App-private, process-restart-safe tool text. References are content-addressed inside the
 * conversation + assistant directory. No network, database changes, model calls, or shell.
 * Original history retains the bounded preview and the immutable reference after eviction.
 */
class ToolResultArchive(
    private val root: File,
    conversationId: Uuid,
    assistantId: Uuid,
    private val limitBytes: () -> Long = { DEFAULT_LIMIT_BYTES },
    private val legacySearchRoot: File? = null,
) {
    private val directory = File(root, "${conversationId}_${assistantId}")

    data class Reference(val id: String, val source: String, val characters: Int)
    data class Page(val reference: Reference, val offset: Int, val text: String)

    /** Store all supplied text, or report failure. Never issue a reference to a partial source. */
    fun store(source: String, text: String): Reference? = synchronized(lock) {
        if (text.length > MAX_SOURCE_CODE_UNITS || source.length > MAX_SOURCE_LABEL) return@synchronized null
        val capacity = capacity()
        var temp: File? = null
        try {
            evict(capacity)
            if (!directory.isDirectory && !directory.mkdirs()) return@synchronized null
            temp = File.createTempFile("entry-", ".part", directory)
            val digest = MessageDigest.getInstance("SHA-256")
            val characters = text.codePointCount(0, text.length)
            DataOutputStream(DigestOutputStream(GZIPOutputStream(
                LimitedOutput(FileOutputStream(temp), capacity)), digest)).use { output ->
                output.writeInt(FORMAT)
                output.writeUTF(source)
                output.writeInt(characters)
                // Buffered encoding avoids one enormous extra UTF-8 byte-array allocation.
                BufferedWriter(OutputStreamWriter(output, Charsets.UTF_8)).use { it.write(text) }
            }
            FileOutputStream(temp, true).use { it.fd.sync() }
            val id = "arc_" + digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
            val destination = File(directory, "$id.gz")
            if (destination.isFile) {
                temp.delete()
            } else {
                // A rename within the same directory makes publication atomic.
                if (!temp.renameTo(destination)) return@synchronized null
            }
            destination.setLastModified(System.currentTimeMillis())
            evict(capacity, keep = destination)
            if (!destination.isFile || bytesUsedLocked(root, legacySearchRoot) > capacity) {
                destination.delete()
                return@synchronized null
            }
            Reference(id, source, characters)
        } catch (_: IOException) {
            null
        } catch (_: SecurityException) {
            null
        } finally {
            temp?.delete()
        }
    }

    /** Reads at most 3000 code points; skips the prefix in a stream, not in one giant String. */
    fun read(id: String, offset: Int, requested: Int): Page? = synchronized(lock) {
        if (!isReference(id) || offset < 0) return@synchronized null
        val file = File(directory, "$id.gz")
        if (!file.isFile) return@synchronized null
        try {
            DataInputStream(GZIPInputStream(file.inputStream().buffered())).use { input ->
                if (input.readInt() != FORMAT) return@synchronized null
                val source = input.readUTF()
                // Older development builds may have archived a revision-bound memory
                // result. Never expose it through this unversioned generic reader.
                if (source.startsWith("memory_")) return@synchronized null
                val total = input.readInt()
                if (total !in 0..MAX_SOURCE_CODE_UNITS || source.length > MAX_SOURCE_LABEL || offset > total)
                    return@synchronized null
                val reader = PushbackReader(InputStreamReader(input, Charsets.UTF_8).buffered(), 1)
                repeat(offset) { if (reader.nextPoint() == null) return@synchronized null }
                val text = buildString {
                    repeat(minOf(requested.coerceIn(1, MAX_PAGE_CHARACTERS), total - offset)) {
                        appendCodePoint(reader.nextPoint() ?: return@synchronized null)
                    }
                }
                file.setLastModified(System.currentTimeMillis())
                Page(Reference(id, source, total), offset, text)
            }
        } catch (_: IOException) {
            null
        } catch (_: SecurityException) {
            null
        }
    }

    fun trim() = synchronized(lock) { evict(capacity()) }
    fun bytesUsed(): Long = synchronized(lock) { bytesUsedLocked(root, legacySearchRoot) }
    fun hasSources(): Boolean = synchronized(lock) { directory.listFiles().orEmpty().any { it.isFile && isReference(it.name.removeSuffix(".gz")) && it.name.endsWith(".gz") } }

    private fun capacity(): Long = limitBytes().coerceIn(MIN_LIMIT_BYTES, MAX_LIMIT_BYTES)

    private fun evict(capacity: Long, keep: File? = null) {
        // Crash remnants are not valid references and may be deleted. The common lock
        // prevents another instance from removing an active write in this process.
        val files = entries(root, legacySearchRoot, removeTemporary = true)
            .sortedWith(compareBy<File> { it.lastModified() }.thenBy { it.path })
        var total = files.sumOf { it.length() }
        var count = files.size
        for (file in files) {
            if (total <= capacity && count <= MAX_FILES) break
            if (file == keep) continue
            val length = file.length()
            if (file.delete()) { total -= length; count-- }
        }
        pruneDirectories(root, legacySearchRoot)
    }

    companion object {
        const val MIB = 1024L * 1024L
        const val DEFAULT_LIMIT_BYTES = 64L * MIB
        const val MIN_LIMIT_BYTES = 8L * MIB
        const val MAX_LIMIT_BYTES = 512L * MIB
        const val MAX_SOURCE_CODE_UNITS = 32 * 1024 * 1024
        const val MAX_PAGE_CHARACTERS = 3000
        const val INLINE_LIMIT_CHARACTERS = 32 * 1024
        private const val MAX_SOURCE_LABEL = 2048
        private const val FORMAT = 1
        private const val MAX_FILES = 4096
        private val lock = Any()
        private val scopePattern = Regex("[a-f0-9-]{36}_[a-f0-9-]{36}")
        private val referencePattern = Regex("arc_[a-f0-9]{64}")
        private val legacyPattern = Regex("[a-f0-9-]{36}\\.json")

        fun isReference(id: String): Boolean = referencePattern.matches(id)

        private fun entries(root: File, legacy: File?, removeTemporary: Boolean = false): List<File> {
            fun scan(directory: File, isLegacy: Boolean): List<File> =
                directory.listFiles().orEmpty().filter { it.isDirectory && scopePattern.matches(it.name) }
                    .flatMap { scope ->
                        val children = scope.listFiles().orEmpty().filter(File::isFile)
                        if (removeTemporary && !isLegacy) children.filter {
                            it.name.startsWith("entry-") && it.name.endsWith(".part")
                        }.forEach { it.delete() }
                        children.filter { file ->
                            if (isLegacy) legacyPattern.matches(file.name)
                            else isReference(file.name.removeSuffix(".gz")) && file.name.endsWith(".gz")
                        }
                    }
            return scan(root, false) + (legacy?.let { scan(it, true) } ?: emptyList())
        }

        private fun bytesUsedLocked(root: File, legacy: File?) = entries(root, legacy).sumOf { it.length() }

        private fun pruneDirectories(root: File, legacy: File?) {
            (root.listFiles().orEmpty().toList() + legacy?.listFiles().orEmpty().toList()).filter {
                it.isDirectory && scopePattern.matches(it.name) && it.listFiles()?.isEmpty() == true
            }.forEach { it.delete() }
        }

        fun diskUsage(root: File, legacy: File? = null): Long = synchronized(lock) {
            entries(root, legacy, removeTemporary = true).sumOf { it.length() }
        }

        /** Only archive/legacy source files; never message history, attachments, or DB files. */
        fun clear(root: File, legacy: File? = null): Long = synchronized(lock) {
            entries(root, legacy, removeTemporary = true).forEach { it.delete() }
            pruneDirectories(root, legacy)
            bytesUsedLocked(root, legacy)
        }

        /** Response to a local lookup. Next offset is adjusted to the actual escaped JSON size. */
        fun pageJson(id: String, page: Page?): JsonObject {
            if (page == null) return JsonObject(mapOf(
                "id" to JsonPrimitive(id.take(128)),
                "hasMore" to JsonPrimitive(false),
                "error" to JsonPrimitive("Stored source is unavailable, expired, or was cleared; the conversation preview remains. Do not invent missing content or fetch it automatically."),
            ))
            fun build(text: String): JsonObject {
                val next = page.offset + text.codePointCount(0, text.length)
                return JsonObject(linkedMapOf(
                    "id" to JsonPrimitive(page.reference.id),
                    "source" to JsonPrimitive(page.reference.source),
                    "url" to JsonPrimitive(page.reference.source.takeIf { it.startsWith("https://") || it.startsWith("http://") }.orEmpty()),
                    "text" to JsonPrimitive(text),
                    "offset" to JsonPrimitive(page.offset),
                    "nextOffset" to JsonPrimitive(next),
                    "availableCharacters" to JsonPrimitive(page.reference.characters),
                    "hasMore" to JsonPrimitive(next < page.reference.characters),
                    "note" to JsonPrimitive("Local original tool text; no new network call."),
                ))
            }
            var text = page.text
            var json = build(text)
            while (json.toString().toByteArray(Charsets.UTF_8).size > 8192 && text.isNotEmpty()) {
                val count = text.codePointCount(0, text.length)
                text = text.substring(0, text.offsetByCodePoints(0, count * 3 / 4))
                json = build(text)
            }
            // Pathological labels cannot consume the whole protocol response.
            if (json.toString().toByteArray(Charsets.UTF_8).size > 8192 || (text.isEmpty() && page.text.isNotEmpty())) {
                return JsonObject(mapOf(
                    "id" to JsonPrimitive(id),
                    "hasMore" to JsonPrimitive(false),
                    "error" to JsonPrimitive("The stored source label exceeds the safe page size."),
                ))
            }
            return json
        }
    }

    private class LimitedOutput(output: OutputStream, private val limit: Long) : FilterOutputStream(output) {
        private var written = 0L
        override fun write(b: Int) {
            if (written >= limit) throw IOException("Archive capacity exceeded")
            out.write(b); written++
        }
        override fun write(bytes: ByteArray, offset: Int, length: Int) {
            if (length > limit - written) throw IOException("Archive capacity exceeded")
            out.write(bytes, offset, length); written += length
        }
    }
}

private fun PushbackReader.nextPoint(): Int? {
    val first = read()
    if (first < 0) return null
    val ch = first.toChar()
    if (!ch.isHighSurrogate()) return first
    val next = read()
    if (next >= 0 && next.toChar().isLowSurrogate()) return Character.toCodePoint(ch, next.toChar())
    if (next >= 0) unread(next)
    return first
}
