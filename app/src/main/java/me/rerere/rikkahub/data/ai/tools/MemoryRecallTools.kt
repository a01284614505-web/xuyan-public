package me.rerere.rikkahub.data.ai.tools

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.put
import me.rerere.ai.core.Tool
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.repository.MemoryGraphRepository
import kotlin.uuid.Uuid

fun createMemoryRecallTool(graph: MemoryGraphRepository, memoryId: String, requester: Uuid) = Tool(
    name = "memory_recall",
    description = """
        Recall local memory entries using full-text BM25 and corpus-trained LSA semantic vectors, fused by rank.
        LSA captures local cooccurrence, not general pretrained knowledge. Small/unsupported corpora explicitly
        report the semantic channel unavailable; never describe lexical-only hits as semantic results.
        No memory is sent to an embedding service. Archived, revoked and invalid evidence are excluded.
        Results are bounded, deduplicated by normalized entry text, and include provenance when available.
    """.trimIndent(),
    parameters = { memoryEvidenceSchema("query") },
    execute = { args ->
        val result = graph.recall(memoryId, args.requiredText("query"), requester)
        memoryEvidenceOutput {
            put("semantic_status", result.semanticStatus)
            put("semantic_documents", result.semanticDocuments)
            put("dimensions", result.dimensions)
            put("total_documents", result.totalDocuments)
            put("hits", buildJsonArray {
                result.hits.forEach { hit ->
                    add(buildJsonObject {
                        put("path", hit.document.path)
                        put("text", hit.document.text)
                        put("entry_id", hit.document.entryId)
                        put("provenance", if (hit.document.entryId != null) "entry" else if (hit.document.sources.isEmpty()) "legacy_unsourced" else "file_only")
                        put("sources", Json.encodeToJsonElement(hit.document.sources))
                        put("rank_score", hit.score)
                        put("lexical_score", hit.lexical)
                        put("semantic_cosine", hit.semantic)
                    })
                }
            })
        }
    },
)

fun createMemoryReviewTool(graph: MemoryGraphRepository, memoryId: String, requester: Uuid) = Tool(
    name = "memory_review",
    description = """
        Get actual, currently source-verified journal/experience entries from the last days (default 30, max 365).
        Use these records to write a requested phase review in the current conversation, citing source references.
        recorded_at is the source-message date, not necessarily the event date. Separate quotations from your
        synthesis, state missing evidence, and never invent activities, causal relationships or relationship scores.
        This only reads existing memory; it does not call another model/service or schedule future work.
    """.trimIndent(),
    parameters = { memoryEvidenceSchema("days", required = emptyList()) },
    execute = { args ->
        val days = (args.optionalText("days")?.toIntOrNull() ?: 30).coerceIn(1, 365)
        val records = graph.review(memoryId, days, requester)
        memoryEvidenceOutput {
            put("days", days)
            put("records", buildJsonArray {
                records.forEach { record ->
                    add(buildJsonObject {
                        put("path", record.entry.path)
                        put("recorded_at", record.recordedAt)
                        put("evidence", Json.encodeToJsonElement(record.entry.evidence))
                    })
                }
            })
        }
    },
)

/** Recheck both sides of a read so results cannot be stamped with a newer scope than the one used to read them. */
internal fun Tool.withMemoryReceipt(graph: MemoryGraphRepository, memoryId: String, requester: Uuid): Tool {
    val original = this
    return copy(execute = { args ->
        val before = graph.revision(memoryId, requester)
        if (before == "denied") memoryEvidenceOutput { put("error", "Memory access was revoked.") } else {
            val output = original.execute(args)
            val after = graph.revision(memoryId, requester)
            if (after == "denied" || (name !in MemoryToolNames.WRITES && before != after)) {
                memoryEvidenceOutput { put("error", "Memory or source changed while reading; retry.") }
            } else {
                val raw = output.filterIsInstance<UIMessagePart.Text>().joinToString("") { it.text }
                val payload = runCatching { Json.parseToJsonElement(raw) as? JsonObject }.getOrNull()
                if (payload == null) memoryEvidenceOutput { put("error", "Memory result could not be validated.") }
                else listOf(UIMessagePart.Text(JsonObject(payload + ("memory_revision" to JsonPrimitive(after))).toString()))
            }
        }
    })
}

/** Prompt projection only: persisted conversation/history remains untouched. Unstamped legacy results expire too. */
internal fun List<UIMessage>.withoutExpiredMemorySnapshots(revision: String): List<UIMessage> = map { message ->
    message.copy(parts = message.parts.map { part ->
        if (part is UIMessagePart.Tool && part.isExecuted && part.toolName.startsWith("memory_")) {
            val raw = part.output.filterIsInstance<UIMessagePart.Text>().joinToString("") { it.text }
            val stamp = runCatching { (Json.parseToJsonElement(raw) as? JsonObject)?.get("memory_revision") as? JsonPrimitive }.getOrNull()
            if (revision == "denied" || stamp?.content != revision) {
                part.copy(input = "{}", output = listOf(UIMessagePart.Text("Memory result expired after a memory, source or permission change. Query again if permitted.")))
            } else part
        } else part
    })
}
