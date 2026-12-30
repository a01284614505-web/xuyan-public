package me.rerere.rikkahub.data.repository

import java.io.ByteArrayOutputStream
import java.io.InputStream
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import me.rerere.rikkahub.data.model.MEMORY_METADATA_KEY
import me.rerere.rikkahub.data.model.MemoryFile
import me.rerere.rikkahub.data.model.MemoryMetadata
import me.rerere.rikkahub.data.model.metadataOrNull
import me.rerere.rikkahub.data.model.withMetadata

internal class MemoryImport(val id: String, val files: List<MemoryFile>, occupied: Set<String>) {
    val additions = files.filterNot { it.path in occupied }
}

internal object MemoryArchive {
    const val LIMIT = 8 * 1024 * 1024
    private val json = Json { encodeDefaults = true }

    @Serializable
    private data class Entry(val path: String, val content: String, val updatedAt: Long = 0)

    @Serializable
    private data class Library(val files: List<Entry>)

    @Serializable
    private data class Archive(val data: Library, val type: String, val version: Int = 1)

    fun read(input: InputStream): ByteArray {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val n = input.read(buffer)
            if (n < 0) return output.toByteArray()
            require(n > 0 && output.size() + n <= LIMIT)
            output.write(buffer, 0, n)
        }
    }

    // Source quotes, exclusions and graph edges only have meaning inside their original library.
    private fun portable(file: MemoryFile): MemoryFile {
        require(MemoryFile.normalizePath(file.path) == file.path && !file.archived)
        require(file.content.toByteArray().size <= MemoryFile.MAX_BYTES)
        val content = if (MEMORY_METADATA_KEY in file.content) {
            val metadata = requireNotNull(file.metadataOrNull)
            file.withMetadata(MemoryMetadata(locked = metadata.locked))
        } else file.content
        require(content.toByteArray().size <= MemoryFile.MAX_BYTES)
        return MemoryFile(file.path, content, file.updatedAt)
    }

    fun encode(files: List<MemoryFile>): ByteArray {
        require(files.size in 1..1024 && files.sumOf { it.content.length.toLong() } <= LIMIT)
        val entries = files.map { portable(it).run { Entry(path, content, updatedAt) } }
        return json.encodeToString(Archive(Library(entries), type = "memory")).encodeToByteArray().also { require(it.size <= LIMIT) }
    }

    fun decode(bytes: ByteArray): List<MemoryFile> {
        require(bytes.size <= LIMIT)
        val archive = json.decodeFromString<Archive>(bytes.decodeToString(throwOnInvalidSequence = true))
        require(archive.type == "memory" && archive.version == 1)
        val files = archive.data.files
        require(files.size in 1..1024 && files.distinctBy { it.path }.size == files.size)
        return files.map { portable(MemoryFile(it.path, it.content, it.updatedAt)) }
    }
}
