package me.rerere.rikkahub.service.companion

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import me.rerere.rikkahub.data.skills.SkillFrontmatterParser
import me.rerere.rikkahub.data.skills.SkillValidator
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlin.uuid.Uuid

internal enum class CreationKind(val directory: String, val file: String) {
    SKILL("skills", "SKILL.md"), PLUGIN("plugins", "plugin.json");
}

internal data class CreationEntry(val kind: CreationKind, val name: String, val description: String)

@Serializable
internal data class CreativePlugin(
    val version: Int = 1,
    val name: String,
    val description: String,
    val source: String,
)

private const val MAX_FILE = 48 * 1024
private const val MAX_ENTRIES = 24
private val safeName = Regex("[a-z][a-z0-9-]{0,47}")
private val creationJson = Json { ignoreUnknownKeys = false }

/**
 * A private, per-assistant registry, deliberately separate from imported skills,
 * shell roots and model credentials. Only fixed basenames and validated IDs
 * are accepted. Authorization file is outside any model-readable directory.
 */
internal class CreativeWorkspace(private val base: File) {
    companion object {
        private val lock = Any()
    }

    private fun owner(value: String): String = Uuid.parse(value).toString().also { require(it == value) }
    private fun name(value: String): String = value.also { require(safeName.matches(it)) { "Invalid creation name" } }

    private fun root(): File {
        require(!Files.isSymbolicLink(base.toPath())) { "Invalid workspace" }
        if (!base.exists()) check(base.mkdirs())
        check(base.isDirectory)
        return base.canonicalFile
    }

    private fun child(dir: File, part: String): File {
        val file = dir.resolve(part)
        check(!Files.isSymbolicLink(file.toPath()) && file.canonicalFile.parentFile == dir.canonicalFile) {
            "Invalid workspace entry"
        }
        return file
    }
    private fun dir(parent: File, part: String, create: Boolean): File {
        val file = child(parent, part)
        if (create && !file.exists()) check(file.mkdir())
        check(!file.exists() || file.isDirectory) { "Invalid workspace directory" }
        return file
    }
    private fun registry(id: String, kind: CreationKind, create: Boolean): File =
        dir(dir(root(), owner(id), create), kind.directory, create)

    private fun target(id: String, kind: CreationKind, key: String, create: Boolean): File =
        child(dir(registry(id, kind, create), name(key), create), kind.file)

    private fun read(file: File, max: Int = MAX_FILE): String {
        check(file.isFile && file.length() <= max) { "Creation missing or oversized" }
        return file.inputStream().use {
            // Check the actual stream too, not solely the file metadata.
            val bytes = it.readNBytesCompat(max + 1)
            check(bytes.size <= max) { "Creation too large" }
            bytes.toString(Charsets.UTF_8)
        }
    }

    private fun atomicWrite(file: File, value: String, max: Int = MAX_FILE) {
        val bytes = value.toByteArray(Charsets.UTF_8)
        require(bytes.size <= max) { "Creation too large" }
        check(!file.exists() || file.isFile) { "Invalid workspace entry" }
        val staging = File.createTempFile(".creation-", ".tmp", file.parentFile)
        try {
            staging.outputStream().use { output -> output.write(bytes); output.fd.sync() }
            Files.move(staging.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally { staging.delete() }
    }

    fun enabledOwner(): String? = synchronized(lock) {
        val file = child(root(), "authorized-assistant")
        if (!file.exists()) null else runCatching { owner(read(file, 64).trim()) }.getOrNull()
    }

    /** Only a user-facing settings control calls this method. No tool changes grants. */
    fun authorize(id: String?) = synchronized(lock) {
        val file = child(root(), "authorized-assistant")
        if (id == null) {
            check(!file.exists() || file.delete()) { "Could not disable creative mode" }
        } else atomicWrite(file, owner(id), 64)
    }

    private fun savedEntries(id: String, kind: CreationKind): List<File> {
        val directory = registry(id, kind, false)
        return directory.listFiles().orEmpty().filter {
            safeName.matches(it.name) && !Files.isSymbolicLink(it.toPath()) && it.isDirectory
        }
    }

    fun list(id: String): List<CreationEntry> = synchronized(lock) {
        CreationKind.entries.flatMap { kind ->
            savedEntries(id, kind).mapNotNull { item -> runCatching {
                val key = name(item.name)
                val content = read(target(id, kind, key, false))
                val title = when (kind) {
                    CreationKind.SKILL -> {
                        require(SkillValidator.validate(content).getOrThrow() == key)
                        SkillFrontmatterParser.parse(content)["description"].orEmpty()
                    }
                    CreationKind.PLUGIN -> validatePlugin(key, content).description
                }
                CreationEntry(kind, key, title.take(200))
            }.getOrNull() }
        }.sortedWith(compareBy({ it.kind.ordinal }, { it.name }))
    }

    fun agentList(id: String): List<CreationEntry> = synchronized(lock) {
        check(enabledOwner() == id) { "Creative mode no longer authorized" }
        list(id)
    }

    fun agentRead(id: String, kind: CreationKind, key: String): String = synchronized(lock) {
        check(enabledOwner() == id) { "Creative mode no longer authorized" }
        readCreation(id, kind, key)
    }

    fun readCreation(id: String, kind: CreationKind, key: String): String = synchronized(lock) {
        read(target(id, kind, key, false))
    }

    private fun save(id: String, kind: CreationKind, key: String, content: String) {
        check(enabledOwner() == id) { "Creative mode no longer authorized" }
        name(key)
        val items = savedEntries(id, kind)
        require(items.any { it.name == key } || items.size < MAX_ENTRIES) { "Registry full" }
        atomicWrite(target(id, kind, key, true), content)
    }

    fun saveSkill(id: String, key: String, content: String) = synchronized(lock) {
        require(content.toByteArray().size <= MAX_FILE)
        require(SkillValidator.validate(content).getOrThrow() == name(key)) { "SKILL.md name must match directory" }
        save(id, CreationKind.SKILL, key, content)
    }

    fun savePlugin(id: String, plugin: CreativePlugin) = synchronized(lock) {
        val key = name(plugin.name)
        val content = creationJson.encodeToString(plugin)
        validatePlugin(key, content)
        save(id, CreationKind.PLUGIN, key, content)
    }

    private fun validatePlugin(key: String, content: String): CreativePlugin {
        require(content.toByteArray().size <= MAX_FILE)
        return creationJson.decodeFromString<CreativePlugin>(content).also {
            require(it.version == 1 && it.name == name(key))
            require(it.description.isNotBlank() && it.description.length <= 1024)
            require(it.source.isNotBlank() && it.source.toByteArray().size <= 32 * 1024)
        }
    }

    /** User-facing deletion; the agent may update but cannot silently delete an entire directory. */
    fun delete(id: String, kind: CreationKind, key: String): Boolean = synchronized(lock) {
        val file = target(id, kind, key, false)
        if (!file.exists() || !file.delete()) return@synchronized false
        // Non-recursive: an unexpected extra file or directory is never deleted.
        file.parentFile?.delete()
        true
    }

    /** Source runs only in the existing bounded QuickJS evaluator, with JSON input. */
    fun invocation(id: String, key: String, input: String): String = synchronized(lock) {
        check(enabledOwner() == id) { "Creative mode no longer authorized" }
        require(input.toByteArray().size <= 16 * 1024) { "Plugin input too large" }
        creationJson.parseToJsonElement(input) // reject malformed JSON
        val plugin = validatePlugin(key, read(target(id, CreationKind.PLUGIN, key, false)))
        // Serialize the string into the program, never concatenate raw user JSON into code.
        """
            (() => {
                const input = JSON.parse(${JsonPrimitive(input)});
                const plugin = (${plugin.source});
                if (typeof plugin !== 'function') throw new Error('Plugin must expose a function');
                return plugin(input);
            })()
        """.trimIndent()
    }
}

// InputStream.readNBytes is not available on all supported Android API levels.
private fun java.io.InputStream.readNBytesCompat(limit: Int): ByteArray {
    val bytes = ByteArray(limit)
    var offset = 0
    while (offset < limit) {
        val n = read(bytes, offset, limit - offset)
        if (n <= 0) break
        offset += n
    }
    return bytes.copyOf(offset)
}
