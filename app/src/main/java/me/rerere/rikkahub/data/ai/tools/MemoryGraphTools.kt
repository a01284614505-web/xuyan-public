package me.rerere.rikkahub.data.ai.tools

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import me.rerere.ai.core.InputSchema
import me.rerere.ai.core.Tool
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.repository.MemoryGraphRepository
import kotlin.uuid.Uuid

fun createMemoryGraphTool(repository: MemoryGraphRepository, memoryId: String, requester: Uuid) = Tool(
    name = "memory_relations",
    description = """
        Query the local provenance graph for a memory path from memory_list.
        supported_by links to a verified user message; shares_source links to another active memory
        with that exact source. Structural links are not inferred facts. semantic_relations contains only
        user-confirmed interpretations with currently valid entry-level evidence; it is not objective truth.
        Optional query filters related memories by text. At most 60 edges are returned.
        Archived, forgotten, inaccessible and missing sources are excluded. No result does not mean no knowledge.
    """.trimIndent(),
    parameters = {
        InputSchema.Obj(
            properties = buildJsonObject {
                put("path", buildJsonObject { put("type", "string") })
                put("query", buildJsonObject { put("type", "string") })
            },
            required = listOf("path"),
        )
    },
    execute = { args ->
        val path = args.jsonObject["path"]?.jsonPrimitive?.contentOrNull ?: error("path is required")
        val query = args.jsonObject["query"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val relations = repository.query(memoryId, path, query, requester)
        val entries = repository.entries(memoryId, requester).filter { it.path == path }
        val semantic = repository.semanticRelations(memoryId, path, requester).filter {
            query.isBlank() || listOf(it.relation.subject.name, it.relation.target.name, it.relation.predicate.name)
                .any { text -> text.contains(query, ignoreCase = true) }
        }
        val payload = buildJsonObject {
            put("entry_evidence", buildJsonArray {
                entries.take(60).forEach { add(Json.encodeToJsonElement(it.evidence)) }
            })
            put("semantic_status", "user_confirmed_interpretations")
            put("semantic_relations", buildJsonArray {
                semantic.take(60).forEach { add(Json.encodeToJsonElement(it.relation)) }
            })
            put("relations", buildJsonArray {
                relations.forEach { relation ->
                    add(buildJsonObject {
                        put("from_path", relation.fromPath)
                        put("type", relation.type.name.lowercase())
                        relation.toPath?.let { put("to_path", it) }
                        relation.toTitle?.let { put("to_title", it) }
                        relation.toTier?.let { put("to_tier", it.name.lowercase()) }
                        put("conversation_id", relation.source.conversationId)
                        put("message_id", relation.source.messageId)
                    })
                }
            })
            put("limit", 60)
        }
        if (repository.isAuthorized(memoryId, requester)) listOf(UIMessagePart.Text(payload.toString()))
        else memoryEvidenceOutput { put("error", "Memory access was revoked.") }
    },
)
