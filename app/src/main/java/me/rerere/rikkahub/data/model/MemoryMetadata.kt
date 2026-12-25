package me.rerere.rikkahub.data.model

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import me.rerere.rikkahub.data.skills.SkillFrontmatterParser
import java.security.MessageDigest

internal const val MEMORY_METADATA_KEY = "xuyan_memory_v1"
private val metadataJson = Json { ignoreUnknownKeys = true }

/** Stored in existing Markdown frontmatter, never in a parallel database or a model-generated field. */
@Serializable
data class MemoryMetadata(
    val format: Int = 1,
    val locked: Boolean = false,
    val entries: List<MemoryEntryEvidence> = emptyList(),
    val relations: List<SemanticMemoryRelation> = emptyList(),
    val exclusion: MemoryExclusion? = null,
)

@Serializable
data class MemoryExclusion(
    val at: Long,
    val forgottenSources: List<MemorySource> = emptyList(),
    val unknownBefore: Long = 0,
    val archivedSources: List<MemorySource> = emptyList(),
    val archiveUnknown: Boolean = false,
)

@Serializable
data class MemoryEntryEvidence(
    val id: String,
    val text: String,
    val source: MemorySource,
    val quote: String,
    val sourceHash: String,
    val revoked: Boolean = false,
    val styleContext: String? = null,
    val textHash: String? = null,
)

enum class MemoryStyleContext(val label: String) {
    GENERAL("通用文风"), CODE("代码讨论"), WRITING("写作"), PLANNING("计划安排");
}

@Serializable
enum class MemoryEntityType { PERSON, ORGANIZATION, PROJECT, PLACE, TOPIC, WORK }

@Serializable
data class MemoryEntity(val name: String, val type: MemoryEntityType)

@Serializable
enum class SemanticRelationType { WORKS_ON, MEMBER_OF, LOCATED_IN, PREFERS, CREATED, KNOWS, RELATED_TO }

/** Only a user-confirmed interpretation of the linked quotation, never an automatically asserted fact. */
@Serializable
data class SemanticMemoryRelation(
    val id: String,
    val subject: MemoryEntity,
    val predicate: SemanticRelationType,
    val target: MemoryEntity,
    val entryId: String,
    val revoked: Boolean = false,
    val revocationHash: String? = null,
)

val MemoryFile.metadataOrNull: MemoryMetadata?
    get() {
        val values = SkillFrontmatterParser.parse(content).toMap()
        if (MEMORY_METADATA_KEY !in values) {
            return if (values.isEmpty() && content.contains(MEMORY_METADATA_KEY)) null else MemoryMetadata()
        }
        val raw = values[MEMORY_METADATA_KEY] as? String ?: return null
        return runCatching { metadataJson.decodeFromString<MemoryMetadata>(raw) }
            .getOrNull()?.takeIf { it.format == 1 }
    }

// Unknown/corrupt metadata fails closed for automatic writes; its original bytes are preserved on ordinary edits.
val MemoryFile.locked: Boolean get() = metadataOrNull?.locked ?: true

fun MemoryFile.withMetadata(metadata: MemoryMetadata): String {
    val values = SkillFrontmatterParser.parse(content).toMap().toMutableMap()
    values[MEMORY_METADATA_KEY] = metadataJson.encodeToString(metadata)
    return SkillFrontmatterParser.compose(values, editableBody)
}

/** Raw memory tools cannot create, erase or forge managed evidence, locks or confirmed relations. */
internal fun MemoryFile.preservingMetadataOf(previous: MemoryFile?): String {
    val values = SkillFrontmatterParser.parse(content).toMap().toMutableMap()
    val raw = previous?.let { SkillFrontmatterParser.parse(it.content).toMap()[MEMORY_METADATA_KEY] }
    if (raw == null) values.remove(MEMORY_METADATA_KEY) else values[MEMORY_METADATA_KEY] = raw
    if (MEMORY_METADATA_KEY !in SkillFrontmatterParser.parse(content).toMap() && raw == null) return content
    return SkillFrontmatterParser.compose(values, editableBody)
}

/** Full digest binds a citation to an exact message version, not just an ID or a matching short substring. */
fun memoryEvidenceHash(text: String): String = MessageDigest.getInstance("SHA-256")
    .digest(text.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

fun SemanticMemoryRelation.evidenceKey(): String = memoryEvidenceHash(
    listOf(subject.name, subject.type.name, predicate.name, target.name, target.type.name, entryId).joinToString("\u0000")
)

fun SemanticMemoryRelation.redactedRevocation() = copy(
    subject = subject.copy(name = ""), target = target.copy(name = ""), revoked = true,
    revocationHash = revocationHash ?: evidenceKey(),
)

fun MemoryEntryEvidence.revokedEvidence(removeText: Boolean = false) = copy(
    text = if (removeText) "" else text,
    textHash = textHash ?: memoryEvidenceHash(text),
    quote = "", sourceHash = "", revoked = true, styleContext = null,
)

/** Forgetting a body line must not retain a hidden copy of its fact or quotation in metadata. */
internal fun MemoryFile.purgeRemovedEvidence(): String {
    val metadata = metadataOrNull ?: return content
    val lines = body.lineSequence().map(String::trim).toSet()
    val removed = metadata.entries.filter { it.text.isNotEmpty() && it.text !in lines }.map { it.id }.toSet()
    if (removed.isEmpty()) return content
    return withMetadata(metadata.copy(
        entries = metadata.entries.map { if (it.id in removed) it.revokedEvidence(removeText = true) else it },
        relations = metadata.relations.map { if (it.entryId in removed) it.redactedRevocation() else it },
    ))
}
