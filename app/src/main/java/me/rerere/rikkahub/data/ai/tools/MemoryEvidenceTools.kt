package me.rerere.rikkahub.data.ai.tools

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import me.rerere.ai.core.InputSchema
import me.rerere.ai.core.Tool
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.model.MemoryEntity
import me.rerere.rikkahub.data.model.MemoryEntityType
import me.rerere.rikkahub.data.model.MemorySource
import me.rerere.rikkahub.data.model.SemanticMemoryRelation
import me.rerere.rikkahub.data.model.SemanticRelationType
import me.rerere.rikkahub.data.model.metadataOrNull
import me.rerere.rikkahub.data.repository.MemoryGraphRepository
import me.rerere.rikkahub.data.repository.MemoryRepository
import me.rerere.rikkahub.data.repository.MemoryWriteResult
import kotlin.uuid.Uuid

fun createMemoryEntryCitationTool(
    graph: MemoryGraphRepository,
    repository: MemoryRepository,
    memoryId: String,
    chatSource: MemorySource?,
    dreamingSources: Map<String, MemorySource>?,
    requester: Uuid?,
) = Tool(
    name = MemoryToolNames.CITE,
    description = """
        Attach entry-level evidence after writing memory. text is one exact body line including its bullet/marker.
        quote must be verbatim from the supporting USER message. For the current chat omit source_ref;
        in Dreaming use a source= reference from this batch. Does not certify the truth of a paraphrase.
        Returns entry_id for a separately user-approved semantic relationship suggestion.
    """.trimIndent(),
    parameters = { memoryEvidenceSchema("path", "if_version", "text", "quote", "source_ref", required = listOf("path", "if_version", "text", "quote")) },
    execute = { args ->
        val source = if (dreamingSources == null) chatSource else dreamingSources[args.optionalText("source_ref")]
        if (source == null) memoryEvidenceOutput { put("error", "No eligible source in this chat/batch.") } else {
            val result = graph.cite(repository, memoryId, args.requiredText("path"), args.requiredText("if_version"),
                args.requiredText("text"), source, args.requiredText("quote"), requester)
            memoryEvidenceResult(result) {
                (result as? MemoryWriteResult.Success)?.file?.metadataOrNull?.entries
                    ?.find { it.text == args.requiredText("text") && it.source == source }
                    ?.let { put("entry_id", it.id) }
            }
        }
    },
)

fun createSemanticMemorySuggestionTool(graph: MemoryGraphRepository, memoryId: String, requester: Uuid) = Tool(
    name = MemoryToolNames.RELATION_SUGGEST,
    description = """
        Suggest a typed semantic relation for USER APPROVAL. This is an interpretation, never an automatic fact.
        First cite a memory entry, then use its entry_id from memory_entry_cite or memory_relations.
        Include the exact evidence_quote so the user can review it. Both entity names must appear verbatim in it.
        subject_type/target_type: PERSON, ORGANIZATION, PROJECT, PLACE, TOPIC, WORK.
        predicate: WORKS_ON, MEMBER_OF, LOCATED_IN, PREFERS, CREATED, KNOWS, RELATED_TO.
        Do not suggest uncertain inferences or resubmit revoked relations. Approval is mandatory.
    """.trimIndent(),
    parameters = { memoryEvidenceSchema("path", "if_version", "entry_id", "evidence_quote", "subject", "subject_type", "predicate", "target", "target_type") },
    needsApproval = { true },
    execute = { args ->
        val path = args.requiredText("path")
        val entryId = args.requiredText("entry_id")
        val entry = graph.entries(memoryId, requester).find { it.path == path && it.evidence.id == entryId }
        if (entry?.evidence?.quote != args.requiredText("evidence_quote")) {
            memoryEvidenceOutput { put("error", "Evidence changed or is inaccessible; read it again.") }
        } else {
            val relation = SemanticMemoryRelation(
                id = Uuid.random().toString(),
                subject = MemoryEntity(args.requiredText("subject"), MemoryEntityType.valueOf(args.requiredText("subject_type"))),
                predicate = SemanticRelationType.valueOf(args.requiredText("predicate")),
                target = MemoryEntity(args.requiredText("target"), MemoryEntityType.valueOf(args.requiredText("target_type"))),
                entryId = entryId,
            )
            memoryEvidenceResult(graph.saveRelation(memoryId, path, args.requiredText("if_version"), relation, requester, fromModel = true))
        }
    },
)

internal fun memoryEvidenceSchema(vararg keys: String, required: List<String> = keys.toList()) = InputSchema.Obj(
    properties = buildJsonObject { keys.forEach { key -> put(key, buildJsonObject { put("type", "string") }) } },
    required = required,
)

internal fun JsonElement.optionalText(key: String): String? = jsonObject[key]?.jsonPrimitive?.contentOrNull
internal fun JsonElement.requiredText(key: String): String = optionalText(key) ?: error("$key is required")
internal fun memoryEvidenceOutput(body: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit): List<UIMessagePart> =
    listOf(UIMessagePart.Text(buildJsonObject(body).toString()))

internal fun memoryEvidenceResult(
    result: MemoryWriteResult,
    extra: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit = {},
): List<UIMessagePart> = memoryEvidenceOutput {
    when (result) {
        is MemoryWriteResult.Success -> {
            put("path", result.file?.path)
            put("version", result.file?.version)
            extra()
        }
        is MemoryWriteResult.Conflict -> put("error", "Version conflict; read the current file before retrying.")
        is MemoryWriteResult.Rejected -> put("error", result.reason)
    }
}
