package me.rerere.rikkahub.data.ai.tools

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import me.rerere.ai.core.InputSchema
import me.rerere.ai.core.Tool
import me.rerere.ai.provider.Modality
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.ModelType
import me.rerere.ai.provider.ProviderSetting
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.datastore.findModelById
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource
import kotlin.uuid.Uuid

internal const val DEFAULT_MODEL_DRAFT_TOOL = "client_propose_default_chat_model"

@Serializable
data class MemoryModelRollback(val previousModelId: Uuid?, val appliedModelId: Uuid)

@Serializable
data class ChatModelRollback(val previousModelId: Uuid, val appliedModelId: Uuid)

internal fun Settings.restorePreviousChatModel(): Settings {
    val previous = chatModelRollback ?: return this
    if (chatModelId != previous.appliedModelId) return this
    if (findModelById(previous.previousModelId) == null) return copy(chatModelRollback = null)
    return copy(
        chatModelId = previous.previousModelId,
        chatModelRollback = null,
        modelConfigurationOptIn = modelConfigurationOptIn?.let { Uuid.random() },
    )
}

internal class ModelConfigurationTools(
    private val settingsStore: SettingsStore,
    private val probe: suspend (ProviderSetting.OpenAI, Model) -> Boolean,
) {
    internal data class Review(
        val current: String?,
        val target: String,
        val provider: String,
        val host: String,
        val memory: Boolean = false,
    )

    private class Draft(
        val optIn: Uuid,
        val previousModelId: Uuid?,
        val target: ConfiguredChatModel,
        val review: Review,
        var approved: Boolean = false,
    )

    private class Discovery(
        val expiresFrom: TimeMark,
        val drafts: Map<Uuid, Draft>,
    )

    // 单进程草案，过期或重启后重新发现。审批票据只交给本机审批 UI。
    private val discoveries = LinkedHashMap<Uuid, Discovery>()
    private val approvalTickets = LinkedHashMap<Uuid, Pair<Uuid, String>>()

    fun forConversation(conversationId: Uuid): List<Tool> = listOf(
        Tool(
            name = "client_list_model_configuration",
            description = "Read the configured default chat model and discover drafts for changing it. " +
                "Capabilities are configuration metadata, not probe results. This does not make network requests.",
            execute = { listOf(UIMessagePart.Text(discover(conversationId).toString())) },
        ),
        Tool(
            name = "client_list_memory_model_configuration",
            description = "Discover tool-capable memory consolidation model drafts only when requested. " +
                "Use the returned draft_id with client_propose_default_chat_model for local approval. " +
                "The draft determines scope. A memory draft never changes the chat model.",
            execute = { listOf(UIMessagePart.Text(discover(conversationId, memory = true).toString())) },
        ),
        Tool(
            name = DEFAULT_MODEL_DRAFT_TOOL,
            description = "Propose changing the draft-specific default chat or memory consolidation model. Requires the user's explicit " +
                "approval and a successful connection test. Use a draft_id from the matching configuration list.",
            parameters = {
                InputSchema.Obj(
                    properties = buildJsonObject {
                        put("draft_id", buildJsonObject { put("type", "string") })
                    },
                    required = listOf("draft_id"),
                )
            },
            needsApproval = { true },
            execute = { args -> listOf(UIMessagePart.Text(apply(conversationId, args))) },
        ),
    )

    private fun discover(conversationId: Uuid, memory: Boolean = false): JsonObject {
        val settings = settingsStore.settingsFlow.value
        val optIn = settings.modelConfigurationOptIn
            ?: return buildJsonObject { put("status", "disabled") }
        val previousId = if (memory) settings.memoryModelId else settings.chatModelId
        val previous = previousId?.let { settings.findModelById(it) }
        val drafts = settings.providers.asSequence()
            .flatMap { it.models.asSequence() }
            .filter { it.id != previousId && (!memory || me.rerere.ai.provider.ModelAbility.TOOL in it.abilities) }
            .mapNotNull { settings.configurableChatModel(it.id) }
            .distinctBy { it.model.id }
            .take(50)
            .associateBy({ Uuid.random() }) {
                Draft(
                    optIn,
                    previousId,
                    it,
                    Review(
                        previous?.label(),
                        "${it.model.label()} (${it.model.modelId})",
                        it.provider.name,
                        it.provider.baseUrl.toHttpUrlOrNull()!!.host,
                        memory,
                    ),
                )
            }
        synchronized(discoveries) {
            if (discoveries.size >= 16 && conversationId !in discoveries) {
                discoveries.remove(discoveries.keys.first())
            }
            discoveries[conversationId] = Discovery(TimeSource.Monotonic.markNow(), drafts)
        }
        return buildJsonObject {
            put("scope", if (memory) "memory_consolidation" else "default_chat")
            put("current_model", previous?.label()?.take(120)?.let { JsonPrimitive(it) } ?: JsonNull)
            put("candidates", buildJsonArray {
                drafts.forEach { (id, draft) ->
                    add(buildJsonObject {
                        put("draft_id", id.toString())
                        put("model", draft.review.target.take(120))
                        put("provider", draft.review.provider.take(100))
                        put("configured_abilities", buildJsonArray {
                            draft.target.model.abilities.forEach { add(JsonPrimitive(it.name)) }
                        })
                    })
                }
            })
        }
    }

    fun review(args: JsonElement): Review? {
        val id = modelDraftId(args) ?: return null
        val settings = settingsStore.settingsFlow.value
        return synchronized(discoveries) {
            discoveries.values.firstNotNullOfOrNull { it.activeDraft(id) }?.takeIf { it.matches(settings) }?.review
        }
    }

    fun issueApproval(args: JsonElement, toolCallId: String, reviewed: Review): String? {
        val id = modelDraftId(args) ?: return null
        return synchronized(discoveries) {
            if (review(args) != reviewed) return null
            if (approvalTickets.size >= 32) approvalTickets.remove(approvalTickets.keys.first())
            val ticket = Uuid.random()
            approvalTickets[ticket] = id to toolCallId
            ticket.toString()
        }
    }

    fun acceptApproval(conversationId: Uuid, toolCall: UIMessagePart.Tool, ticket: String): Boolean {
        val id = modelDraftId(toolCall.inputAsJson()) ?: return false
        val ticketId = parseUuid(ticket) ?: return false
        return synchronized(discoveries) {
            if (approvalTickets.remove(ticketId) != (id to toolCall.toolCallId)) return false
            val draft = discoveries[conversationId]?.activeDraft(id) ?: return false
            if (!draft.matches(settingsStore.settingsFlow.value) || draft.approved) return false
            draft.approved = true
            true
        }
    }

    private suspend fun apply(conversationId: Uuid, args: JsonElement): String {
        val id = modelDraftId(args) ?: return "草案参数无效。"
        val draft = synchronized(discoveries) {
            val discovery = discoveries[conversationId] ?: return@synchronized null
            discovery.activeDraft(id)?.takeIf { it.approved }?.also {
                discoveries[conversationId] = Discovery(discovery.expiresFrom, discovery.drafts - id)
            }
        } ?: return "草案已失效，请重新发现可选模型。"
        if (!draft.matches(settingsStore.awaitLoaded())) return "配置已变化或授权已撤销，请重新发现可选模型。"

        val connected = try {
            withTimeoutOrNull(30.seconds) { probe(draft.target.provider, draft.target.model) } == true
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }
        if (!connected) return "连接测试失败，模型未切换。"

        currentCoroutineContext().ensureActive()
        if (draft.review.memory) return applyMemory(draft)
        val rollback = ChatModelRollback(requireNotNull(draft.previousModelId), draft.target.model.id)
        var switched = false
        try {
            settingsStore.update { latest ->
                if (!draft.matches(latest)) return@update latest
                switched = true
                latest.copy(
                    chatModelId = draft.target.model.id,
                    chatModelRollback = rollback,
                    modelConfigurationOptIn = Uuid.random(),
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // SettingsStore 在落盘前发布状态，写盘失败时撤销本次修改。
            if (switched) {
                try {
                    settingsStore.update { latest ->
                        if (latest.chatModelRollback === rollback) {
                            latest.copy(
                                chatModelId = rollback.previousModelId,
                                chatModelRollback = null,
                                modelConfigurationOptIn = latest.modelConfigurationOptIn?.let { Uuid.random() },
                            )
                        } else {
                            latest
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // 存储仍不可用。恢复值在内存中已经生效。
                }
            }
            return "保存设置失败，请到模型设置检查当前模型。"
        }
        return if (switched) {
            "连接测试通过，已切换默认聊天模型。可在模型设置撤销。"
        } else {
            "测试期间配置已变化或授权已撤销，默认聊天模型未切换。"
        }
    }

    private suspend fun applyMemory(draft: Draft): String {
        val rollback = MemoryModelRollback(draft.previousModelId, draft.target.model.id)
        var applied = false
        var prior: MemoryModelRollback? = null
        try {
            settingsStore.update { latest ->
                if (!draft.matches(latest)) return@update latest
                prior = latest.memoryModelRollback
                applied = true
                latest.copy(memoryModelId = rollback.appliedModelId, memoryModelRollback = rollback,
                    modelConfigurationOptIn = Uuid.random())
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            if (applied) {
                try {
                    settingsStore.update { latest ->
                        if (latest.memoryModelRollback !== rollback) latest
                        else latest.copy(memoryModelId = rollback.previousModelId, memoryModelRollback = prior)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    return "存储异常，请在模型设置核对整理模型。"
                }
            }
            return "保存失败，未切换整理模型。"
        }
        return if (applied) "已切换专用整理模型，可在模型设置撤销。" else "配置或授权已变化，未切换。"
    }

    private fun Draft.matches(settings: Settings): Boolean =
        settings.modelConfigurationOptIn == optIn &&
            (if (review.memory) settings.memoryModelId else settings.chatModelId) == previousModelId &&
            settings.configurableChatModel(target.model.id) == target

    private fun Discovery.activeDraft(id: Uuid): Draft? =
        if (expiresFrom.elapsedNow() < 10.minutes) drafts[id] else null
}

internal class ConfiguredChatModel(val model: Model, val provider: ProviderSetting.OpenAI) {
    override fun equals(other: Any?): Boolean =
        other is ConfiguredChatModel && model == other.model && provider == other.provider

    override fun hashCode(): Int = 31 * model.hashCode() + provider.hashCode()
}

internal fun Settings.configurableChatModel(id: Uuid): ConfiguredChatModel? {
    val owners = providers.filter { provider -> provider.models.any { it.id == id } }
    val owner = owners.singleOrNull()?.takeIf { it.enabled } ?: return null
    val model = owner.models.singleOrNull { it.id == id } ?: return null
    if (model.type != ModelType.CHAT || Modality.TEXT !in model.inputModalities ||
        Modality.TEXT !in model.outputModalities || model.modelId.isBlank() || model.customBodies.isNotEmpty()
    ) return null
    val provider = (model.providerOverwrite ?: owner) as? ProviderSetting.OpenAI ?: return null
    if (!provider.enabled || !provider.hasSafeProbeEndpoint()) return null
    return ConfiguredChatModel(
        model.copy(providerOverwrite = null),
        provider.copy(models = emptyList()),
    )
}

internal fun ProviderSetting.OpenAI.hasSafeProbeEndpoint(): Boolean {
    val base = baseUrl.toHttpUrlOrNull() ?: return false
    val path = if (useResponseApi) responsesPath else chatCompletionsPath
    val destination = (baseUrl + path).toHttpUrlOrNull() ?: return false
    return base.isHttps && base.username.isEmpty() && base.password.isEmpty() &&
        base.query == null && base.fragment == null && path.startsWith("/") &&
        destination.host == base.host && destination.port == base.port && destination.isHttps &&
        destination.query == null && destination.fragment == null
}

private fun modelDraftId(args: JsonElement): Uuid? {
    val fields = args as? JsonObject ?: return null
    if (fields.keys != setOf("draft_id")) return null
    val value = fields["draft_id"] as? JsonPrimitive ?: return null
    return if (value.isString) parseUuid(value.content) else null
}

private fun parseUuid(value: String): Uuid? =
    if (value.length == 36) runCatching { Uuid.parse(value) }.getOrNull() else null

private fun Model.label(): String = displayName.ifBlank { modelId }
