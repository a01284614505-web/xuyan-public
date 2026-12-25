package me.rerere.rikkahub.data.ai.tools

import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import me.rerere.ai.core.InputSchema
import me.rerere.ai.core.MessageRole
import me.rerere.ai.core.Tool
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.db.fts.MessageSearchResult
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.MemorySource
import me.rerere.rikkahub.data.repository.ConversationRepository
import me.rerere.rikkahub.utils.JsonInstantPretty
import me.rerere.rikkahub.utils.toLocalDate
import kotlin.uuid.Uuid

/**
 * Tools that let the assistant query the user's past conversations on demand, instead of
 * statically injecting recent chats into the system prompt (which would break prompt caching).
 */
fun createConversationTools(
    conversationRepo: ConversationRepository,
    assistantId: Uuid,
): List<Tool> = listOf(
    Tool(
        name = "recent_chats",
        description = """
            List the user's recent conversations with you to understand their preferences and ongoing topics.
            Returns conversation titles and the date of last activity, ordered by pinned first then most recently updated.
            Use this when you need quick context about what the user has been discussing lately.
            Only titles and dates are returned; use `conversation_search` to look up the actual content.
        """.trimIndent(),
        parameters = {
            InputSchema.Obj(
                properties = buildJsonObject {
                    put("limit", buildJsonObject {
                        put("type", "integer")
                        put(
                            "description",
                            "Maximum number of recent conversations to return (default: 10, max: 30)"
                        )
                    })
                }
            )
        },
        execute = {
            val limit = (it.jsonObject["limit"]?.jsonPrimitive?.intOrNull ?: 10).coerceIn(1, 30)
            val recent = conversationRepo.getRecentConversations(
                assistantId = assistantId,
                limit = limit,
            )
            val payload = buildJsonArray {
                recent.filter { it.isolatedStory == false }.forEach { conversation ->
                    add(buildJsonObject {
                        put("id", conversation.id.toString())
                        put("title", conversation.title.ifBlank { "Untitled" })
                        put("last_chat", conversation.updateAt.toLocalDate())
                    })
                }
            }
            listOf(UIMessagePart.Text(JsonInstantPretty.encodeToString(payload)))
        }
    ),
) + historyTools(setOf(assistantId), conversationRepo::getConversationById, conversationRepo::searchMessagesOfAssistants)

private fun conversationSearchTool(search: suspend (query: String) -> List<MessageSearchResult>) = Tool(
    name = "conversation_search",
    description = """
        Full-text search across the user's past conversations to recall specific information they mentioned before.
        Treat examples and fiction as such. Check nearby corrections and distinguish speakers.
        Use focused keywords. Run multiple searches with different keywords if needed.
        Each result includes the conversation title, source IDs, a snippet and the date.
        Use conversation_read with the returned IDs for the complete original and nearby messages.
    """.trimIndent(),
    parameters = {
        InputSchema.Obj(
            properties = buildJsonObject {
                put("query", buildJsonObject {
                    put("type", "string")
                    put("description", "Keywords to search for in past conversation messages")
                })
                put("limit", buildJsonObject {
                    put("type", "integer")
                    put(
                        "description",
                        "Maximum number of results to return (default: 15, max: 50)"
                    )
                })
            },
            required = listOf("query")
        )
    },
    execute = {
        val query = it.jsonObject["query"]?.jsonPrimitive?.contentOrNull
            ?: error("query is required")
        val limit = (it.jsonObject["limit"]?.jsonPrimitive?.intOrNull ?: 15).coerceIn(1, 50)
        val results = search(query).take(limit)
        val payload = buildJsonArray {
            results.forEach { result ->
                add(buildJsonObject {
                    put("conversation_id", result.conversationId)
                    put("message_id", result.messageId)
                    put("node_id", result.nodeId)
                    put("title", result.title.ifBlank { "Untitled" })
                    put("snippet", result.snippet)
                    put("date", result.updateAt.toLocalDate())
                })
            }
        }
        listOf(UIMessagePart.Text(JsonInstantPretty.encodeToString(payload)))
    }
)

private const val READ_DEFAULT_LIMIT = 20
private const val READ_MAX_LIMIT = 40
private const val READ_MESSAGE_LENGTH = 3_000

/**
 * 给后台记忆整理用的对话查询工具，只能看到 [assistantIds] 这些助手的对话：
 * 独立记忆库的助手不该读到别的助手的对话内容。
 */
fun createMemoryConversationTools(
    conversationRepo: ConversationRepository,
    assistantIds: Set<Uuid>,
    allowedMessages: Map<Uuid, Set<Uuid>>? = null,
): List<Tool> = historyTools(
    assistantIds, conversationRepo::getConversationById, conversationRepo::searchMessagesOfAssistants, allowedMessages,
)

internal fun historyTools(
    assistantIds: Set<Uuid>,
    load: suspend (Uuid) -> Conversation?,
    search: suspend (String, Set<Uuid>) -> List<MessageSearchResult>,
    allowedMessages: Map<Uuid, Set<Uuid>>? = null,
): List<Tool> = buildList {
    if (allowedMessages == null) {
        add(conversationSearchTool { query ->
            if (assistantIds.isEmpty() || query.isBlank()) return@conversationSearchTool emptyList()
            // Recheck the source before exposing even a snippet. Cache only within this call.
            val sources = object : LinkedHashMap<Uuid, Conversation?>(4, 0.75f, true) {
                override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Uuid, Conversation?>) = size > 2
            }
            search(query, assistantIds).take(50).mapNotNull { hit ->
                val id = hit.conversationId.toUuidOrNull() ?: return@mapNotNull null
                val chat = sources.getOrPut(id) { load(id) } ?: return@mapNotNull null
                if (chat.assistantId !in assistantIds || chat.isolatedStory) return@mapNotNull null
                val node = chat.messageNodes.firstOrNull { it.id.toString() == hit.nodeId } ?: return@mapNotNull null
                val original = node.messages.firstOrNull { it.id.toString() == hit.messageId && it.isDialogue() }
                    ?: return@mapNotNull null
                val text = original.recallText()
                val excerpt = hit.snippet.removePrefix("...").removeSuffix("...").replace("[", "").replace("]", "")
                if (excerpt.isBlank() || !text.replace("[", "").replace("]", "").contains(excerpt)) return@mapNotNull null
                hit.copy(title = safeMemoryText(chat.title), updateAt = chat.updateAt)
            }
        })
    }
    add(conversationReadTool(load, assistantIds, allowedMessages))
}

private fun conversationReadTool(
    load: suspend (Uuid) -> Conversation?,
    assistantIds: Set<Uuid>,
    allowedMessages: Map<Uuid, Set<Uuid>>? = null,
): Tool = Tool(
    name = "conversation_read",
    description = """
        Read the messages of one conversation in full, by position.
        Use it when a message you were given was cut off, or a search snippet needs its surrounding context.
        Positions are zero-based. Supply message_id for an exact version, with before/after for surrounding messages on the selected branch.
        If a message has next_text_offset, call with its message_id and that text_offset to keep reading.
    """.trimIndent(),
    parameters = {
        InputSchema.Obj(
            properties = buildJsonObject {
                put("conversation_id", buildJsonObject {
                    put("type", "string")
                    put("description", "Id of the conversation")
                })
                put("message_id", buildJsonObject {
                    put("type", "string")
                    put("description", "Exact message ID from a search hit. If present, offset and limit are ignored.")
                })
                put("before", buildJsonObject {
                    put("type", "integer")
                    put("description", "Messages before the exact hit (0–4, default: 0)")
                })
                put("after", buildJsonObject {
                    put("type", "integer")
                    put("description", "Messages after the exact hit (0–4, default: 0)")
                })
                put("text_offset", buildJsonObject {
                    put("type", "integer")
                    put("description", "Continuation offset returned for the exact message; omits neighbors")
                })
                put("offset", buildJsonObject {
                    put("type", "integer")
                    put("description", "Position of the first message to return (default: 0)")
                })
                put("limit", buildJsonObject {
                    put("type", "integer")
                    put(
                        "description",
                        "Maximum number of messages to return (default: $READ_DEFAULT_LIMIT, max: $READ_MAX_LIMIT)"
                    )
                })
            },
            required = listOf("conversation_id")
        )
    },
    execute = {
        val args = it.jsonObject
        val conversation = args["conversation_id"]?.jsonPrimitive?.contentOrNull
            ?.let { id -> runCatching { Uuid.parse(id) }.getOrNull() }
            ?.let { id -> load(id) }
            ?.takeIf { conversation ->
                conversation.assistantId in assistantIds && conversation.isolatedStory == false &&
                    (allowedMessages == null || conversation.id in allowedMessages)
            }
            ?: error("conversation not found")
        val offset = (args["offset"]?.jsonPrimitive?.intOrNull ?: 0).coerceAtLeast(0)
        val limit = (args["limit"]?.jsonPrimitive?.intOrNull ?: READ_DEFAULT_LIMIT).coerceIn(1, READ_MAX_LIMIT)
        val allowed = allowedMessages?.get(conversation.id).orEmpty()
        val messages = conversation.currentMessages.filter { it.isDialogue() }
        val messageId = args["message_id"]?.let {
            it.jsonPrimitive.contentOrNull?.toUuidOrNull()?.toString() ?: error("message not found")
        }
        val textOffset = (args["text_offset"]?.jsonPrimitive?.intOrNull ?: 0).coerceAtLeast(0)
        require(textOffset == 0 || messageId != null) { "message_id required for continuation" }
        val canRead: (UIMessage) -> Boolean = { allowedMessages == null || it.id in allowed }
        val selected = if (messageId == null) {
            messages.withIndex().drop(offset).take(limit).filter { canRead(it.value) }
        } else {
            val original = conversation.memorySourceMessage(MemorySource(conversation.id.toString(), messageId))
                ?.takeIf { canRead(it) && it.isDialogue() }
                ?: error("message not found")
            val position = messages.indexOfFirst { it.id == original.id }
            val before = (args["before"]?.jsonPrimitive?.intOrNull ?: 0).coerceIn(0, 4)
            val after = (args["after"]?.jsonPrimitive?.intOrNull ?: 0).coerceIn(0, 4)
            // Never present selected-branch context as context for an inactive variant.
            if (position < 0 || textOffset > 0) listOf(IndexedValue(position, original))
            else messages.withIndex().drop((position - before).coerceAtLeast(0))
                .take((position + after).coerceAtMost(messages.lastIndex) - (position - before).coerceAtLeast(0) + 1)
                .filter { canRead(it.value) }
        }
        val payload = buildJsonObject {
            put("title", safeMemoryText(conversation.title).ifBlank { "Untitled" })
            put("conversation_id", conversation.id.toString())
            if (allowedMessages == null && selected.none { it.index < 0 }) put("total", messages.size)
            put("messages", buildJsonArray {
                selected.forEach { (position, message) ->
                    val text = message.recallText()
                    if (text.isBlank()) return@forEach
                    val isAnchor = message.id.toString() == messageId
                    val page = conversationTextPage(
                        text,
                        if (isAnchor) textOffset else 0,
                        when {
                            isAnchor -> READ_MESSAGE_LENGTH
                            messageId != null -> 200
                            else -> (4_000 / limit).coerceAtMost(1_000)
                        },
                    )
                    add(buildJsonObject {
                        if (isAnchor) put("anchor", true)
                        if (position >= 0) put("position", position)
                        put("message_id", message.id.toString())
                        put("role", message.role.name)
                        put("selected", position >= 0)
                        put("created_at", message.createdAt.toString())
                        put("date", message.createdAt.date.toString())
                        put("text", page.text)
                        if (page.nextOffset != null) put("next_text_offset", page.nextOffset)
                    })
                }
            })
        }
        listOf(UIMessagePart.Text(payload.toString()))
    }
)

internal fun Conversation.memorySourceMessage(source: MemorySource): UIMessage? {
    if (source.conversationId != id.toString()) return null
    val messageId = source.messageId.toUuidOrNull() ?: return null
    return getMessageNodeByMessageId(messageId)?.messages?.firstOrNull { it.id == messageId }
}

private fun String.toUuidOrNull(): Uuid? = runCatching { Uuid.parse(this) }.getOrNull()

/** 当前分支上用户和助手的消息，位置编号以这个列表为准 */
internal fun Conversation.dialogueMessages(): List<UIMessage> =
    currentMessages.filter { it.role == MessageRole.USER || it.role == MessageRole.ASSISTANT }

private fun UIMessage.isDialogue() = !isSynthetic && !isContextCheckpoint &&
    (role == MessageRole.USER || role == MessageRole.ASSISTANT)

private fun UIMessage.recallText() =
    safeMemoryText(parts.filterIsInstance<UIMessagePart.Text>().joinToString("\n") { it.text })

internal data class ConversationTextPage(val text: String, val nextOffset: Int?)

/** Offsets are UTF-16 positions. Keep surrogate pairs intact across tool responses. */
internal fun conversationTextPage(text: String, offset: Int, pageSize: Int): ConversationTextPage {
    require(pageSize >= 2)
    var start = offset.coerceIn(0, text.length)
    if (start in 1 until text.length && text[start].isLowSurrogate() && text[start - 1].isHighSurrogate()) start--
    var end = start + pageSize.coerceAtMost(text.length - start)
    if (end in 1 until text.length && text[end - 1].isHighSurrogate() && text[end].isLowSurrogate()) end--
    return ConversationTextPage(text.substring(start, end), end.takeIf { it < text.length })
}

// Disabling the tool must also stop replay of its previously stored arguments and results.
internal fun List<UIMessage>.withoutConversationAccess(): List<UIMessage> = map { message ->
    message.copy(parts = message.parts.map { part ->
        if (part is UIMessagePart.Tool && part.toolName in conversationToolNames) {
            part.copy(input = "{}", output = listOf(UIMessagePart.Text("History access disabled.")))
        } else part
    })
}

private val conversationToolNames = setOf("recent_chats", "conversation_search", "conversation_read")
