package me.rerere.rikkahub.data.sync.importer

import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.rp.RpImportPreflight
import me.rerere.rikkahub.data.model.ConversationConfig
import me.rerere.rikkahub.utils.JsonInstant
import me.rerere.rikkahub.data.model.MessageNode
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.UUID
import kotlin.time.Instant as KotlinInstant
import kotlin.uuid.Uuid

/**
 * Imports Operit's native JSON chat archive (archiveType=operit_chat_archive).
 *
 * The archive stores one base message plus optional regenerated variants for each
 * turn. Those variants are represented as RikkaHub MessageNode branches, preserving
 * Operit's selectedVariantIndex instead of flattening or discarding alternatives.
 */
object OperitImporter {
    private val archiveJson = Json {
        ignoreUnknownKeys = true
        explicitNulls = false
    }

    /** Copy SAF input on an IO dispatcher and stop before filling the cache. */
    suspend fun copyArchive(input: InputStream, output: OutputStream) {
        val buffer = ByteArray(64 * 1024)
        var total = 0L
        while (true) {
            currentCoroutineContext().ensureActive()
            val count = input.read(buffer)
            if (count < 0) break
            total += count
            require(total <= MAX_ARCHIVE_BYTES) { "Operit JSON 不能超过 16 MiB，请在原应用分批导出会话" }
            output.write(buffer, 0, count)
        }
    }

    suspend fun importFile(
        file: File,
        assistantId: Uuid,
        shouldImportConversation: suspend (Uuid) -> Boolean = { true },
        onConversation: suspend (Conversation) -> Boolean,
    ): OperitImportResult {
        require(file.isFile) { "Operit archive file does not exist" }
        require(file.length() <= MAX_ARCHIVE_BYTES) { "Operit JSON 不能超过 16 MiB，请在原应用分批导出会话" }

        val archive = run {
            val json = try {
                RpImportPreflight.parse(file.readText(Charsets.UTF_8), limit = MAX_ARCHIVE_BYTES.toInt())
            } catch (_: Exception) {
                throw IllegalArgumentException("无效的 Operit 聊天 JSON")
            }
            // Reject cross-kind roots before the first existence check or database callback.
            val selected = RpImportPreflight.requirePureOperit(json)
            try {
                archiveJson.decodeFromJsonElement<OperitArchiveDto>(selected)
            } catch (_: Exception) {
                // Do not expose a malformed JSON excerpt (which could contain chat text or credentials).
                throw IllegalArgumentException("无效的 Operit 聊天 JSON")
            }
        }
        require(archive.archiveType == ARCHIVE_TYPE) { "This is not an Operit native chat archive" }
        require(archive.formatVersion == CURRENT_FORMAT_VERSION) {
            "Unsupported Operit archive version: ${archive.formatVersion}"
        }

        var imported = 0
        var existing = 0
        var empty = 0
        var skippedMessages = 0

        // Validate archive identity and bounds before any database mutation.
        require(archive.chats.size <= 1000 && archive.chats.sumOf { it.messages.size.toLong() } <= 20_000L) { "Operit 会话过多，请分批导出" }
        require(archive.chats.all { it.id.isNotBlank() && it.id.length <= 256 } && archive.chats.map { it.id }.distinct().size == archive.chats.size) { "Operit 会话 ID 无效或重复" }
        val prepared = mutableListOf<Conversation>()
        archive.chats.forEachIndexed { chatIndex, chat ->
            currentCoroutineContext().ensureActive()
            val conversationId = stableUuid("operit:chat:${chat.id}")
            if (!shouldImportConversation(conversationId)) {
                existing++
                return@forEachIndexed
            }
            if (chat.messages.isEmpty()) {
                empty++
                return@forEachIndexed
            }

            require(chat.messages.all { it.baseMessage.timestamp in 0L..253402300799999L }) { "Operit 消息时间戳不合法" }
            val chatCreatedAt = parseLocalDateTime(chat.createdAt)
                ?: chat.messages.mapNotNull { it.baseMessage.timestamp.takeIf { time -> time > 0L } }.minOrNull()?.let(Instant::ofEpochMilli)
                ?: Instant.EPOCH
            val nodes = chat.messages.mapIndexedNotNull { messageIndex, archivedMessage ->
                val base = archivedMessage.baseMessage
                val role = base.sender.toMessageRole()
                if (role == null || base.displayMode != "NORMAL") {
                    skippedMessages++
                    return@mapIndexedNotNull null
                }

                val indices = archivedMessage.variants.map { it.variantIndex }
                require(indices.size <= 32 && indices.all { it > 0 } && indices.distinct().size == indices.size) { "Operit 回复版本无效或过多" }
                require(indices.isEmpty() || role == MessageRole.ASSISTANT) { "Operit 非助手消息不能包含重生成版本" }
                require(base.selectedVariantIndex == 0 || base.selectedVariantIndex in indices) { "Operit 当前选中回复缺失" }
                val messageFallbackTime = base.timestamp.takeIf { it > 0L }?.let(Instant::ofEpochMilli) ?: chatCreatedAt
                val variants = buildList {
                    add(0 to base.asUiMessage(
                        role = role,
                        chatId = chat.id,
                        messageIndex = messageIndex,
                        variantIndex = 0,
                        fallbackTime = messageFallbackTime,
                    ))
                    archivedMessage.variants
                        .filter { it.variantIndex > 0 }
                        .sortedBy { it.variantIndex }
                        .forEach { variant ->
                            add(variant.variantIndex to variant.asUiMessage(
                                role = role,
                                chatId = chat.id,
                                messageIndex = messageIndex,
                                fallbackTime = messageFallbackTime,
                            ))
                        }
                }
                val selectedIndex = variants.indexOfFirst { it.first == base.selectedVariantIndex }
                    .takeIf { it >= 0 } ?: 0
                val node = MessageNode(
                    id = stableUuid("operit:node:${chat.id}:${messageIndex}:${base.timestamp}"),
                    messages = variants.map { it.second },
                    selectIndex = selectedIndex,
                )
                // A Room row stores every regeneration in one serialized column. Avoid unreadable CursorWindow rows.
                require(JsonInstant.encodeToString(node.messages).toByteArray(Charsets.UTF_8).size <= 512 * 1024) {
                    "Operit 单条消息及其重生成版本合计过大，无法保证本机数据库安全读取"
                }
                node
            }

            if (nodes.isEmpty()) {
                empty++
            } else {
                prepared += Conversation(
                        id = conversationId,
                        assistantId = assistantId,
                        title = chat.title.ifBlank { chat.characterCardName?.takeIf { it.isNotBlank() } ?: "Operit conversation ${chatIndex + 1}" },
                        messageNodes = nodes,
                        isPinned = chat.pinned,
                        createAt = chatCreatedAt,
                        updateAt = parseLocalDateTime(chat.updatedAt)
                            ?: chat.messages.mapNotNull { it.baseMessage.timestamp.takeIf { time -> time > 0L } }.maxOrNull()?.let(Instant::ofEpochMilli)
                            ?: chatCreatedAt,
                        // Preserve RP privacy boundaries without pretending the external character card was imported.
                        config = ConversationConfig(
                            wasStory = !chat.characterCardName.isNullOrBlank() || !chat.characterGroupId.isNullOrBlank(),
                            rpOpeningConsumed = true,
                        ),
                    )
            }
        }

        // Only begin writes after every new conversation has passed validation. Each repository insert is atomic.
        prepared.forEach { conversation ->
            currentCoroutineContext().ensureActive()
            if (onConversation(conversation)) imported++ else existing++
        }
        return OperitImportResult(
            importedConversations = imported,
            skippedExistingConversations = existing,
            skippedEmptyConversations = empty,
            skippedMessages = skippedMessages,
        )
    }

    private fun OperitMessageDto.asUiMessage(
        role: MessageRole,
        chatId: String,
        messageIndex: Int,
        variantIndex: Int,
        fallbackTime: Instant,
    ): UIMessage {
        val timestamp = timestamp.takeIf { it > 0L }?.let(Instant::ofEpochMilli) ?: fallbackTime
        val metadata: JsonObject = buildJsonObject {
            put("source", "Operit")
            if (roleName.isNotBlank()) put("operitRoleName", roleName)
            if (provider.isNotBlank()) put("operitProvider", provider)
            if (modelName.isNotBlank()) put("operitModelName", modelName)
            put("operitTimestampEpochMs", timestamp.toEpochMilli())
            put("operitVariantIndex", variantIndex)
            put("operitInputTokens", inputTokens)
            put("operitOutputTokens", outputTokens)
            put("operitCachedInputTokens", cachedInputTokens)
            put("operitSentAt", sentAt)
            put("operitOutputDurationMs", outputDurationMs)
            put("operitWaitDurationMs", waitDurationMs)
            put("operitCompletedAt", completedAt)
        }
        return UIMessage(
            id = stableUuid("operit:message:${chatId}:${messageIndex}:${timestamp.toEpochMilli()}:${variantIndex}"),
            role = role,
            parts = listOf(UIMessagePart.Text(content, metadata)),
            createdAt = KotlinInstant.fromEpochMilliseconds(timestamp.toEpochMilli())
                .toLocalDateTime(TimeZone.currentSystemDefault()),
        )
    }

    private fun String.toMessageRole(): MessageRole? = when (lowercase()) {
        "user" -> MessageRole.USER
        "ai", "assistant" -> MessageRole.ASSISTANT
        else -> null
    }

    private fun parseLocalDateTime(value: String?): Instant? {
        if (value.isNullOrBlank()) return null
        return runCatching {
            LocalDateTime.parse(value)
                .atZone(ZoneId.systemDefault())
                .toInstant()
                .takeIf { it.toEpochMilli() in 0L..253402300799999L }
        }.getOrNull()
    }

    private fun stableUuid(value: String): Uuid =
        Uuid.parse(UUID.nameUUIDFromBytes(value.toByteArray(Charsets.UTF_8)).toString())

    private const val ARCHIVE_TYPE = "operit_chat_archive"
    private const val CURRENT_FORMAT_VERSION = 2
    const val MAX_ARCHIVE_BYTES = 16L * 1024L * 1024L
}

@Serializable
private data class OperitArchiveDto(
    val archiveType: String,
    val formatVersion: Int,
    val chats: List<OperitChatDto>,
)

@Serializable
private data class OperitChatDto(
    val id: String,
    val title: String = "",
    val messages: List<OperitArchivedMessageDto>,
    val createdAt: String? = null,
    val updatedAt: String? = null,
    val characterCardName: String? = null,
    val characterGroupId: String? = null,
    val pinned: Boolean = false,
)

@Serializable
private data class OperitArchivedMessageDto(
    val baseMessage: OperitMessageDto,
    val variants: List<OperitVariantDto> = emptyList(),
)

@Serializable
private data class OperitMessageDto(
    val sender: String,
    val displayMode: String = "NORMAL",
    val content: String = "",
    val timestamp: Long = 0L,
    val roleName: String = "",
    val selectedVariantIndex: Int = 0,
    val provider: String = "",
    val modelName: String = "",
    val inputTokens: Long = 0L,
    val outputTokens: Long = 0L,
    val cachedInputTokens: Long = 0L,
    val sentAt: Long = 0L,
    val outputDurationMs: Long = 0L,
    val waitDurationMs: Long = 0L,
    val completedAt: Long = 0L,
)

@Serializable
private data class OperitVariantDto(
    val variantIndex: Int,
    val content: String,
    val roleName: String = "",
    val provider: String = "",
    val modelName: String = "",
    val inputTokens: Long = 0L,
    val outputTokens: Long = 0L,
    val cachedInputTokens: Long = 0L,
    val sentAt: Long = 0L,
    val outputDurationMs: Long = 0L,
    val waitDurationMs: Long = 0L,
    val completedAt: Long = 0L,
) {
    fun asUiMessage(
        role: MessageRole,
        chatId: String,
        messageIndex: Int,
        fallbackTime: Instant,
    ): UIMessage {
        // Native hydration retains the base message timestamp for all selected versions; sentAt is preserved in metadata.
        val timestamp = fallbackTime
        val metadata = buildJsonObject {
            put("source", "Operit")
            if (roleName.isNotBlank()) put("operitRoleName", roleName)
            if (provider.isNotBlank()) put("operitProvider", provider)
            if (modelName.isNotBlank()) put("operitModelName", modelName)
            put("operitTimestampEpochMs", timestamp.toEpochMilli())
            put("operitVariantIndex", variantIndex)
            put("operitInputTokens", inputTokens)
            put("operitOutputTokens", outputTokens)
            put("operitCachedInputTokens", cachedInputTokens)
            put("operitSentAt", sentAt)
            put("operitOutputDurationMs", outputDurationMs)
            put("operitWaitDurationMs", waitDurationMs)
            put("operitCompletedAt", completedAt)
        }
        return UIMessage(
            id = Uuid.parse(UUID.nameUUIDFromBytes(
                "operit:message:${chatId}:${messageIndex}:${timestamp.toEpochMilli()}:${variantIndex}".toByteArray(Charsets.UTF_8)
            ).toString()),
            role = role,
            parts = listOf(UIMessagePart.Text(content, metadata)),
            createdAt = KotlinInstant.fromEpochMilliseconds(timestamp.toEpochMilli())
                .toLocalDateTime(TimeZone.currentSystemDefault()),
        )
    }
}

data class OperitImportResult(
    val importedConversations: Int,
    val skippedExistingConversations: Int,
    val skippedEmptyConversations: Int,
    val skippedMessages: Int,
)
