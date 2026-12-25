package me.rerere.rikkahub.data.ai.tools

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import me.rerere.ai.core.InputSchema
import me.rerere.ai.core.Tool
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.model.MemoryFile
import me.rerere.rikkahub.data.model.MemorySource
import me.rerere.rikkahub.data.model.MemoryTier
import me.rerere.rikkahub.data.model.preservingMetadataOf
import me.rerere.rikkahub.data.model.locked
import me.rerere.rikkahub.data.repository.MemoryGraphRepository
import me.rerere.rikkahub.data.repository.MemoryRepository
import kotlin.uuid.Uuid
import me.rerere.rikkahub.data.repository.MemoryWriteResult
import java.time.Instant

object MemoryToolNames {
    const val READ = "memory_read"
    const val WRITE = "memory_write"
    const val STR_REPLACE = "memory_str_replace"
    const val APPEND = "memory_append"
    const val DELETE = "memory_delete"
    const val LIST = "memory_list"
    const val CITE = "memory_entry_cite"
    const val RELATION_SUGGEST = "memory_relation_suggest"

    /** 会改动记忆库的工具 */
    val WRITES = setOf(WRITE, STR_REPLACE, APPEND, DELETE, CITE, RELATION_SUGGEST)
}

private const val MAX_READ_PATHS = 20

private const val IF_VERSION_DESCRIPTION =
    "The version returned by the most recent read or write of this file"

/**
 * 记忆库的读写工具，[assistantId] 决定操作哪个记忆库（助手自己的或全局的）。
 *
 * 何时读、何时写由 system prompt 里的记忆片段约束，这里只描述每个工具本身。
 */
fun buildMemoryTools(
    repository: MemoryRepository,
    assistantId: String,
    chatSource: MemorySource? = null,
    dreamingSources: Map<String, MemorySource>? = null,
    fullReview: Boolean = false,
    graph: MemoryGraphRepository? = null,
    requester: Uuid? = null,
): List<Tool> = listOf(
    Tool(
        name = MemoryToolNames.READ,
        description = "Read one or more memory files. Returns each file's content and version.",
        parameters = {
            InputSchema.Obj(
                properties = buildJsonObject {
                    put("path", buildJsonObject {
                        put("type", "array")
                        put("items", buildJsonObject { put("type", "string") })
                        put("maxItems", MAX_READ_PATHS)
                        put("description", "Paths of the files to read, e.g. [\"/topics/food.md\"]")
                    })
                },
                required = listOf("path")
            )
        },
        execute = { args ->
            // 有些模型只读一个文件时会直接传字符串
            val paths = when (val path = args.jsonObject["path"]) {
                is JsonArray -> path.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                is JsonPrimitive -> listOfNotNull(path.contentOrNull)
                else -> emptyList()
            }.take(MAX_READ_PATHS)
            if (paths.isEmpty()) error("path is required")

            val files = paths.associateWith { repository.getFile(assistantId, it)?.takeIf { file -> file.isVisibleToModel() && (graph?.isRecallable(file, assistantId, requester) != false) } }
            toolOutput {
                put("files", buildJsonArray {
                    files.values.filterNotNull().forEach { file ->
                        add(buildJsonObject {
                            put("path", file.path)
                            put("version", file.version)
                            put("content", file.preservingMetadataOf(null))
                            put("locked", file.locked)
                            put("tier", file.tier.name.lowercase())
                            put("sources", buildJsonArray {
                                file.sources.forEach { source ->
                                    add(buildJsonObject {
                                        put("conversation_id", source.conversationId)
                                        put("message_id", source.messageId)
                                    })
                                }
                            })
                        })
                    }
                })
                val notFound = files.filterValues { it == null }.keys
                if (notFound.isNotEmpty()) {
                    put("not_found", buildJsonArray { notFound.forEach { add(it) } })
                }
            }
        }
    ),
    Tool(
        name = MemoryToolNames.WRITE,
        description = """
            Create a memory file or overwrite it entirely. content is the complete file; lines not included are removed.
            if_version: pass "new" for a new file, or the version returned by the most recent read or write of an existing file.
        """.trimIndent(),
        parameters = {
            InputSchema.Obj(
                properties = buildJsonObject {
                    put("path", stringSchema("Path of the file, e.g. /topics/food.md"))
                    put("content", stringSchema("The complete file content"))
                    put("if_version", stringSchema("\"new\" for a new file, otherwise the file's current version"))
                    addSourceSchema(dreamingSources)
                },
                required = listOf("path", "content", "if_version")
            )
        },
        needsApproval = { args ->
            dreamingSources == null &&
                ((args as? JsonObject)?.get("if_version") as? JsonPrimitive)?.contentOrNull != "new"
        },
        execute = writeFile@{ args ->
            val path = args.string("path")
            val content = args.string("content")
            val version = args.string("if_version")
            if (dreamingSources != null && version != MemoryRepository.NEW_FILE_VERSION && isDreamJournalPath(path)) {
                return@writeFile toolOutput { put("error", "Use memory_append for an existing journal or observation.") }
            }
            sourcedWrite(path, content, args, chatSource, dreamingSources, fullReview && version != "new") { sources ->
                if (graph != null && sources.any { !graph.isSourceAvailable(assistantId, it, requester) }) {
                    MemoryWriteResult.Rejected("来源已失效或在遗忘边界之前。")
                } else repository.writeFile(assistantId, path, content, version, sources,
                    forgetPrevious = dreamingSources == null, modelWrite = true,
                    transaction = { action -> if (graph == null) action() else graph.writeTransaction(action) },
                    sourceValidation = { graph == null || (graph.isAuthorized(assistantId, requester) && sources.all { graph.isSourceAvailable(assistantId, it, requester) }) },
                )
            }
        }
    ),
    Tool(
        name = MemoryToolNames.STR_REPLACE,
        description = """
            Replace the single occurrence of old_str in a memory file with new_str. An empty new_str deletes it.
            Rejected when old_str matches zero or several places.
        """.trimIndent(),
        parameters = {
            InputSchema.Obj(
                properties = buildJsonObject {
                    put("path", stringSchema("Path of the file"))
                    put("old_str", stringSchema("Text to replace; must match exactly one place"))
                    put("new_str", stringSchema("Replacement text; empty to delete"))
                    put("if_version", stringSchema(IF_VERSION_DESCRIPTION))
                    addSourceSchema(dreamingSources)
                },
                required = listOf("path", "old_str", "new_str", "if_version")
            )
        },
        needsApproval = { args ->
            dreamingSources == null &&
                ((args as? JsonObject)?.get("new_str") as? JsonPrimitive)?.contentOrNull == ""
        },
        execute = replaceInFile@{ args ->
            val path = args.string("path")
            val newStr = args.string("new_str")
            if (dreamingSources != null && isDreamJournalPath(path)) {
                return@replaceInFile toolOutput { put("error", "Use memory_append for an existing journal or observation.") }
            }
            sourcedWrite(path, newStr, args, chatSource, dreamingSources, fullReview) { sources ->
                if (graph != null && sources.any { !graph.isSourceAvailable(assistantId, it, requester) }) {
                    MemoryWriteResult.Rejected("来源已失效或在遗忘边界之前。")
                } else repository.replaceInFile(
                    assistantId, path, args.string("old_str"), newStr, args.string("if_version"),
                    sources, forgetRemoved = dreamingSources == null, modelWrite = true,
                    transaction = { action -> if (graph == null) action() else graph.writeTransaction(action) },
                    sourceValidation = { graph == null || (graph.isAuthorized(assistantId, requester) && sources.all { graph.isSourceAvailable(assistantId, it, requester) }) },
                )
            }
        }
    ),
    Tool(
        name = MemoryToolNames.APPEND,
        description = "Append one line to the end of a memory file.",
        parameters = {
            InputSchema.Obj(
                properties = buildJsonObject {
                    put("path", stringSchema("Path of the file"))
                    put("content", stringSchema("The line to append"))
                    put("if_version", stringSchema(IF_VERSION_DESCRIPTION))
                    addSourceSchema(dreamingSources)
                },
                required = listOf("path", "content", "if_version")
            )
        },
        execute = { args ->
            val path = args.string("path")
            val content = args.string("content")
            if (content.isBlank()) error("content must not be blank")
            sourcedWrite(path, content, args, chatSource, dreamingSources, allowUnsourcedReview = false) { sources ->
                if (graph != null && sources.any { !graph.isSourceAvailable(assistantId, it, requester) }) {
                    MemoryWriteResult.Rejected("来源已失效或在遗忘边界之前。")
                } else repository.appendToFile(assistantId, path, content, args.string("if_version"), sources, modelWrite = true,
                    transaction = { action -> if (graph == null) action() else graph.writeTransaction(action) },
                    sourceValidation = { graph == null || (graph.isAuthorized(assistantId, requester) && sources.all { graph.isSourceAvailable(assistantId, it, requester) }) },
                )
            }
        }
    ),
    Tool(
        name = MemoryToolNames.DELETE,
        description = "Delete an entire memory file. Only use when the user explicitly asks to forget a whole topic.",
        parameters = {
            InputSchema.Obj(
                properties = buildJsonObject {
                    put("path", stringSchema("Path of the file"))
                    put("if_version", stringSchema(IF_VERSION_DESCRIPTION))
                },
                required = listOf("path", "if_version")
            )
        },
        needsApproval = { dreamingSources == null },
        execute = { args ->
            val path = args.string("path")
            repository.deleteFile(assistantId, path, args.string("if_version"), modelWrite = true).toToolOutput(path)
        }
    ),
    Tool(
        name = MemoryToolNames.LIST,
        description = "List memory files (path, size, update time), optionally filtered by path prefix.",
        parameters = {
            InputSchema.Obj(
                properties = buildJsonObject {
                    put("path_prefix", stringSchema("Only list files whose path starts with this, e.g. /people/"))
                    put("tier", stringSchema("fact, preference, experience, creation, journal, observation, or other"))
                }
            )
        },
        execute = { args ->
            val prefix = (args.jsonObject["path_prefix"] as? JsonPrimitive)?.contentOrNull.orEmpty()
            val tier = (args.jsonObject["tier"] as? JsonPrimitive)?.contentOrNull?.lowercase()
            val files = repository.getFiles(assistantId).filter {
                it.isVisibleToModel() && (graph?.isRecallable(it, assistantId, requester) != false) && it.path.startsWith(prefix) && (tier == null || it.tier.name.lowercase() == tier)
            }
            toolOutput {
                put("files", buildJsonArray {
                    files.forEach { file ->
                        add(buildJsonObject {
                            put("path", file.path)
                            put("tier", file.tier.name.lowercase())
                            put("size", file.content.toByteArray().size)
                            put("updated_at", Instant.ofEpochMilli(file.updatedAt).toString())
                        })
                    }
                })
            }
        }
    ),
).let { tools ->
    val all = tools + if (graph == null) emptyList() else listOf(
        createMemoryEntryCitationTool(graph, repository, assistantId, chatSource, dreamingSources, requester)
    )
    if (graph == null) all else all.map { tool ->
        tool.copy(execute = { args ->
            if (graph.isAuthorized(assistantId, requester) &&
                (tool.name !in MemoryToolNames.WRITES || tool.name == MemoryToolNames.CITE || chatSource == null || graph.isSourceAvailable(assistantId, chatSource, requester))
            ) tool.execute(args)
            else memoryEvidenceOutput { put("error", "Memory access was revoked.") }
        })
    }
}

/** 这次工具调用成功改动的记忆文件路径；不是写工具、还没执行或写入被拒绝时返回 null */
fun UIMessagePart.Tool.memoryWritePath(): String? {
    if (toolName !in MemoryToolNames.WRITES || !isExecuted) return null
    val result = runCatching {
        Json.parseToJsonElement(output.filterIsInstance<UIMessagePart.Text>().joinToString("") { it.text })
    }.getOrNull() as? JsonObject ?: return null
    if ("error" in result) return null
    return (result["path"] as? JsonPrimitive)?.contentOrNull
}

private fun stringSchema(description: String) = buildJsonObject {
    put("type", "string")
    put("description", description)
}

private fun JsonElement.string(key: String): String =
    (jsonObject[key] as? JsonPrimitive)?.contentOrNull ?: error("$key is required")

private fun toolOutput(builder: JsonObjectBuilder.() -> Unit): List<UIMessagePart> =
    listOf(UIMessagePart.Text(buildJsonObject(builder).toString()))

private fun JsonObjectBuilder.addSourceSchema(dreamingSources: Map<String, MemorySource>?) {
    if (dreamingSources == null) return
    put("source_refs", buildJsonObject {
        put("type", "array")
        put("items", buildJsonObject { put("type", "string") })
        put("maxItems", 12)
        put("description", "References from the source= fields of the new USER messages that support this change")
    })
}

private fun isDreamJournalPath(path: String): Boolean {
    val tier = MemoryTier.of(MemoryFile.normalizePath(path) ?: path)
    return tier == MemoryTier.JOURNAL || tier == MemoryTier.OBSERVATION
}

private suspend fun sourcedWrite(
    path: String,
    content: String,
    args: JsonElement,
    chatSource: MemorySource?,
    dreamingSources: Map<String, MemorySource>?,
    allowUnsourcedReview: Boolean,
    write: suspend (List<MemorySource>) -> MemoryWriteResult,
): List<UIMessagePart> {
    val forbidden = findForbiddenMemoryContent(path) ?: findForbiddenMemoryContent(content)
    if (forbidden != null) {
        return toolOutput { put("error", "Refused: the memory contains $forbidden.") }
    }
    val journal = isDreamJournalPath(path)
    if (dreamingSources == null && journal) {
        return toolOutput { put("error", "This folder is written by Dreaming.") }
    }
    val sources = if (dreamingSources == null) listOfNotNull(chatSource) else {
        val rawIds = args.jsonObject["source_refs"]
        val ids = (rawIds as? JsonArray).orEmpty()
        val resolved = ids.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.let(dreamingSources::get) }
        if ((rawIds != null && rawIds !is JsonArray) || ids.size > 12 || resolved.size != ids.size ||
            (resolved.isEmpty() && (!allowUnsourcedReview || journal))
        ) {
            return toolOutput { put("error", "Supply 1–12 valid source_refs from the new USER messages.") }
        }
        resolved.distinct()
    }
    return write(sources).toToolOutput(path)
}

// 冲突时带上最新内容和版本，模型可以在同一轮里合并后重试
private fun MemoryWriteResult.toToolOutput(path: String): List<UIMessagePart> = toolOutput {
    when (val result = this@toToolOutput) {
        is MemoryWriteResult.Success -> {
            val file = result.file
            put("path", file?.path ?: path)
            if (file != null) put("version", file.version) else put("deleted", true)
        }

        is MemoryWriteResult.Conflict -> putConflict(path, result.current)
        is MemoryWriteResult.Rejected -> put("error", result.reason)
    }
}

private fun JsonObjectBuilder.putConflict(path: String, current: MemoryFile?) {
    if (current == null) {
        put(
            "error",
            "$path does not exist. Create it with ${MemoryToolNames.WRITE} and " +
                "if_version=\"${MemoryRepository.NEW_FILE_VERSION}\"."
        )
        return
    }
    put(
        "error",
        "Version conflict: $path already exists or has changed since you read it. " +
            "Use memory_read to check the current content and permissions before retrying with current_version."
    )
    put("current_version", current.version)
    // Re-read via memory_read so source/branch permissions are checked before any content is returned.
}
