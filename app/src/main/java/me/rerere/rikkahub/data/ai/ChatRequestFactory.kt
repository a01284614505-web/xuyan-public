package me.rerere.rikkahub.data.ai

import android.content.Context
import android.util.Log
import android.widget.Toast
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Clock
import kotlin.uuid.Uuid
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import me.rerere.ai.agent.AgentHooks
import me.rerere.ai.agent.AgentRequest
import me.rerere.ai.agent.RetryPolicy
import me.rerere.ai.agent.StepRequest
import me.rerere.ai.agent.expandNotices
import me.rerere.ai.agent.withRetry
import me.rerere.ai.core.MessageRole
import me.rerere.ai.core.ReasoningLevel
import me.rerere.ai.core.Tool
import me.rerere.ai.provider.Model
import me.rerere.ai.ui.StreamChunk
import me.rerere.ai.ui.StreamChunkHandler
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import me.rerere.ai.provider.ModelAbility
import me.rerere.ai.provider.Modality
import me.rerere.ai.provider.DeferredAttachmentContext
import me.rerere.ai.provider.ProviderManager
import me.rerere.ai.provider.ProviderSetting
import me.rerere.ai.provider.TextGenerationParams
import me.rerere.ai.provider.providers.openai.supportsPersistentReasoning
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.ai.ui.withoutStaleContextCheckpoints
import me.rerere.ai.ui.withoutPersistentRunTransport
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.ai.prompts.buildMemoryPrompt
import me.rerere.rikkahub.data.ai.tools.ChatToolFactory
import me.rerere.rikkahub.data.ai.tools.attachmentReader
import me.rerere.rikkahub.data.ai.tools.extractDeferredDocument
import me.rerere.rikkahub.data.files.FileFolders
import me.rerere.rikkahub.data.ai.tools.findForbiddenMemoryContent
import me.rerere.rikkahub.data.ai.tools.withoutExpiredMemorySnapshots
import me.rerere.rikkahub.data.ai.tools.withoutConversationAccess
import me.rerere.rikkahub.data.ai.transformers.Base64ImageToLocalFileTransformer
import me.rerere.rikkahub.data.ai.transformers.InputMessageTransformer
import me.rerere.rikkahub.data.ai.transformers.OutputMessageTransformer
import me.rerere.rikkahub.data.ai.transformers.PlaceholderTransformer
import me.rerere.rikkahub.data.ai.transformers.PromptInjectionTransformer
import me.rerere.rikkahub.data.ai.transformers.RegexOutputTransformer
import me.rerere.rikkahub.data.ai.transformers.TemplateTransformer
import me.rerere.rikkahub.data.ai.transformers.ThinkTagTransformer
import me.rerere.rikkahub.data.ai.transformers.TimeReminderTransformer
import me.rerere.rikkahub.data.ai.transformers.WorkspaceReminderTransformer
import me.rerere.rikkahub.data.ai.transformers.onGenerationFinish
import me.rerere.rikkahub.data.ai.transformers.transformThinkTags
import me.rerere.rikkahub.data.ai.transformers.transforms
import me.rerere.rikkahub.data.ai.transformers.visualTransforms
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.requireChatProvider
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.service.companion.allowedInstruction
import me.rerere.rikkahub.service.companion.withoutBubbleEnvelope
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.MemorySource
import me.rerere.rikkahub.data.model.bindConfig
import me.rerere.rikkahub.data.model.getAssistantOf
import me.rerere.rikkahub.data.model.WritingIdentity
import me.rerere.rikkahub.data.model.writingRequest
import me.rerere.rikkahub.data.model.withChatKnowledge
import me.rerere.rikkahub.data.model.activeChatWorld
import me.rerere.rikkahub.data.model.writingForAssistant
import me.rerere.rikkahub.data.rp.RpProfile
import me.rerere.rikkahub.data.rp.RpWorld
import me.rerere.rikkahub.data.model.getChatModelOf
import me.rerere.rikkahub.data.model.withCorePersona
import me.rerere.rikkahub.data.model.withRpDraft
import me.rerere.rikkahub.data.repository.MemoryGraphRepository
import me.rerere.rikkahub.data.repository.MemoryRepository
import me.rerere.rikkahub.data.repository.WorkspaceRepository
import me.rerere.rikkahub.data.repository.memoryId
import me.rerere.rikkahub.data.rp.sampling
import me.rerere.rikkahub.data.rp.RpAssembler
import me.rerere.rikkahub.data.rp.RpConfig
import me.rerere.rikkahub.data.plugin.TavernHelperPlugin
import me.rerere.rikkahub.data.rp.tavernForPrompt
import me.rerere.rikkahub.data.rp.worldInputWindow

private const val TAG = "ChatRequestFactory"

/**
 * 一轮对话的请求上下文，按会话固定的配置解析一次。
 *
 * 正常对话和压缩用同一份上下文组装请求。记忆在每次组装时读取，归档后下一步会停止注入。
 */
class ChatTurnContext(
    val settings: Settings,
    val assistant: Assistant,
    val model: Model,
    val providerSetting: ProviderSetting,
    val conversationId: Uuid,
    val conversationSystemPrompt: String?,
    val workspaceCwd: String?,
    val tools: List<Tool>,
    val rp: RpConfig = RpConfig(),
    val isolatedStory: Boolean = false,
    val budgetTurnId: String = Uuid.random().toString(),
    val budgetPromptSource: me.rerere.ai.provider.BudgetPromptSource? = null,
    val attachments: DeferredAttachmentContext? = null,
    val writing: WritingIdentity? = null,
    val chatWorld: RpWorld? = null,
    val worldTrigger: String = "normal",
) {
    internal val worldOverflowNotified = AtomicBoolean(false)
    internal var presetMacroTransaction: me.rerere.rikkahub.data.rp.RpPresetMacroTransaction? = null
}

/** 把会话变成发给模型的请求：系统提示词、上下文裁剪、输入输出转换都在这里 */
class ChatRequestFactory(
    private val context: Context,
    private val providerManager: ProviderManager,
    private val usageRecorder: UsageRecorder,
    private val chatToolFactory: ChatToolFactory,
    private val memoryRepository: MemoryRepository,
    private val memoryGraphRepository: MemoryGraphRepository,
    templateTransformer: TemplateTransformer,
    workspaceRepository: WorkspaceRepository,
    private val settingsStore: me.rerere.rikkahub.data.datastore.SettingsStore,
) {
    private val inputTransformers: List<InputMessageTransformer> = listOf(
        TimeReminderTransformer,
        PromptInjectionTransformer,
        PlaceholderTransformer,
        templateTransformer,
        WorkspaceReminderTransformer(workspaceRepository),
    )

    private val outputTransformers: List<OutputMessageTransformer> = listOf(
        ThinkTagTransformer,
        Base64ImageToLocalFileTransformer,
        RegexOutputTransformer,
    )

    /** 解析本轮的助手、模型、记忆和工具；MCP 服务名不合法时抛出 InvalidMcpServerNamesException */
    suspend fun createContext(
        settings: Settings,
        conversation: Conversation,
        sourceMessages: List<UIMessage> = conversation.currentMessages,
        rpMacroSeed: Int? = null,
        worldTrigger: String = "normal",
    ): ChatTurnContext {
        // 模型、思考级别、搜索、工具等以会话上固定的配置为准
        val base = settings.getAssistantOf(conversation)
        val writing = conversation.writingForAssistant(base)
        // Keep isolation local to the turn: sanitized values must never be saved back to a shared assistant.
        val assistant = if (conversation.isolatedStory) base.copy(
            systemPrompt = "", enableMemory = false, autoConsolidateMemory = false,
            enableRecentChatsReference = false, enableWebSearch = false,
            mcpServers = emptySet(), localTools = emptyList(), workspaceId = null,
            enabledSkills = emptySet(), modeInjectionIds = emptySet(), lorebookIds = emptySet(),
            enableTimeReminder = false, regexes = emptyList(),
        ) else base
        val selectedModel = settings.getChatModelOf(conversation)
            ?: throw IllegalStateException("No chat model selected")
        val model = if (conversation.isolatedStory) selectedModel.copy(tools = emptySet()) else selectedModel
        val provider = model.requireChatProvider(settings.providers)
        val attachmentContext = DeferredAttachmentContext(
            context.filesDir.resolve(FileFolders.UPLOAD), conversation.id, assistant.id,
            readerEnabled = !conversation.isolatedStory && !model.persistentReasoning && ModelAbility.TOOL in model.abilities,
            vision = Modality.IMAGE in model.inputModalities,
            initialAudioVideo = provider is ProviderSetting.Google,
            extractComplex = ::extractDeferredDocument,
        )
        withContext(Dispatchers.IO) { attachmentContext.updateSelectedHistory(sourceMessages) }
        return ChatTurnContext(
            settings = settings,
            assistant = assistant,
            model = model,
            providerSetting = provider,
            conversationId = conversation.id,
            attachments = attachmentContext,
            budgetPromptSource = me.rerere.ai.provider.BudgetPromptSource(
                conversationTitle = conversation.title.take(160), assistantName = assistant.name.take(100),
                modelName = model.displayName.ifBlank { model.modelId }.take(100),
            ),
            conversationSystemPrompt = conversation.customSystemPrompt,
            rp = conversation.config?.rp?.copy(macroSeed = rpMacroSeed, macroPickSeed = conversation.id.toString().hashCode(),
                macroModelName = model.modelId,
                macroSwipeCount = sourceMessages.lastOrNull()?.let { message -> conversation.getMessageNodeByMessageId(message.id)?.messages?.size },
                macroSwipeIndex = sourceMessages.lastOrNull()?.let { message -> conversation.getMessageNodeByMessageId(message.id)?.messages?.indexOfFirst { it.id == message.id }?.takeIf { it >= 0 }?.plus(1) }) ?: RpConfig(),
            isolatedStory = conversation.isolatedStory,
            writing = writing,
            worldTrigger = worldTrigger,
            chatWorld = conversation.activeChatWorld()?.takeIf { !conversation.isolatedStory || writing != null },
            workspaceCwd = conversation.workspaceCwd,
            tools = if (conversation.isolatedStory) isolatedTools(conversation, model, base) else chatToolFactory.createTools(
                settings = settings,
                assistant = assistant,
                model = model,
                conversationId = conversation.id,
                workspaceCwd = conversation.workspaceCwd,
                memorySource = sourceMessages.lastOrNull { it.role == MessageRole.USER }
                    ?.takeIf { !it.isSynthetic && it.toText().isNotBlank() && findForbiddenMemoryContent(it.toText()) == null }
                    ?.let { MemorySource(conversation.id.toString(), it.id.toString()) },
            ) + (if (attachmentContext.exposesReader()) listOf(attachmentReader(attachmentContext)) else emptyList()) +
                (if (me.rerere.rikkahub.data.ai.subagents.canDelegateSubagents(settings.networkSetting.subagents, model, conversation.isolatedStory)) {
                    listOf(me.rerere.rikkahub.data.ai.subagents.subagentTool(
                        settingsStore, context.noBackupFilesDir.resolve("subagent-execution-markers"), conversation.id,
                        model, provider, usageRecorder.wrap(providerManager.getProviderByType(provider, interactiveBudget = true),
                            UsageTag(UsageSource.CHAT, assistant.id, conversation.id)), assistant,
                        me.rerere.ai.provider.BudgetPromptSource(conversation.title.take(160), assistant.name.take(100),
                            model.displayName.ifBlank { model.modelId }.take(100)),
                        memberProvider = { route ->
                            usageRecorder.wrap(providerManager.getProviderByType(route.provider, interactiveBudget = true),
                                UsageTag(UsageSource.CHAT, route.assistant.id, conversation.id))
                        },
                    ))
                } else emptyList()),
        )
    }

    /**
     * 本轮交给 runAgent 的请求和钩子。[messages] 的最后一条是助手消息时从它继续，否则新建一条助手消息。
     * [processingStatus] 用来显示 OCR 这类输入转换的进度；[takePendingParts] 取出要在请求模型前写进助手消息的通知。
     * [pauseAfterTools] 在一批工具执行完之后调用，返回 true 时这次运行以 Paused 结束。
     */
    fun createAgent(
        turn: ChatTurnContext,
        messages: List<UIMessage>,
        processingStatus: MutableStateFlow<String?>,
        takePendingParts: suspend () -> List<UIMessagePart> = { emptyList() },
        freshReply: Boolean = false,
        sequenceInstruction: String = "",
        pauseAfterTools: suspend (UIMessage) -> Boolean = { false },
        protectedHistoryFrom: Uuid? = null,
    ): Pair<AgentRequest, AgentHooks> {
        require(freshReply || messages.lastOrNull()?.let { it.role == MessageRole.ASSISTANT && it.isPersistentReasoningRun } != true) {
            "持续推理任务不能跨请求续跑，请发送新的用户消息。"
        }
        val persistent = turn.model.persistentReasoning
        if (persistent) {
            require(supportsPersistentReasoning(turn.providerSetting, turn.model)) {
                "持续推理仅支持 HTTPS OpenAI 兼容 Responses API 的 GPT-6.3 Astra。请关闭模型高级设置中的持续推理或切换模型。"
            }
            require(!turn.rp.enabled && !turn.isolatedStory && !freshReply && sequenceInstruction.isEmpty() &&
                turn.assistant.streamOutput && messages.lastOrNull()?.let { it.role == MessageRole.USER && !it.isSynthetic } == true) {
                "持续推理仅支持普通聊天中的新用户消息和流式输出，不支持 RP、连续回复、实时交流、续写或重新生成。"
            }
            require(turn.tools.isEmpty() && turn.model.tools.isEmpty()) {
                "此版本持续推理仅支持 OpenAI 内置时钟。请关闭助手及模型的其他工具。"
            }
            processingStatus.value = "持续推理单次运行中；可随时停止，断线后不自动恢复。"
        }
        val request = AgentRequest(
            provider = usageRecorder.wrap(
                providerManager.getProviderByType(turn.providerSetting, interactiveBudget = true),
                UsageTag(UsageSource.CHAT, turn.assistant.id, turn.conversationId),
            ),
            providerSetting = turn.providerSetting,
            messages = messages,
            tools = turn.tools,
            stream = turn.assistant.streamOutput,
            retry = if (persistent) RetryPolicy.NONE else turn.settings.retryPolicy(),
            maxSteps = if (persistent) 1 else 256,
            continueLast = !freshReply,
        )
        val hooks = object : AgentHooks {
            override suspend fun prepareStep(messages: List<UIMessage>): StepRequest {
                Log.i(TAG, "prepareStep: ${turn.model.id}")
                val original = buildStep(turn, messages, processingStatus, protectedHistoryFrom = protectedHistoryFrom,
                    macroTransaction = turn.presetMacroTransaction)
                val base = if (persistent) original.copy(params = original.params.copy(persistentReasoning = true)) else original
                val step = if (freshReply) base.forFreshReply(messages) else base
                val deliveryInstruction = turn.assistant.messageDelivery.allowedInstruction(
                    sequenceInstruction, turn.rp.enabled || turn.isolatedStory,
                )
                if (deliveryInstruction.isEmpty()) return step
                val current = step.messages
                val first = current.firstOrNull()
                val updated = if (first?.role == MessageRole.SYSTEM) {
                    listOf(first.copy(parts = first.parts + UIMessagePart.Text("\n$deliveryInstruction"))) + current.drop(1)
                } else listOf(UIMessage.system(deliveryInstruction).copy(isSynthetic = true)) + current
                return step.copy(messages = updated)
            }

            override suspend fun previewStep(message: UIMessage, newPartsFrom: Int) =
                message.transformNewParts(newPartsFrom) {
                    it.visualTransforms(outputTransformers, context, turn.model, turn.assistant, turn.settings)
                }

            override suspend fun finishStep(message: UIMessage, newPartsFrom: Int) =
                message.transformNewParts(newPartsFrom) {
                    it.transforms(outputTransformers, context, turn.model, turn.assistant, turn.settings)
                        .visualTransforms(outputTransformers, context, turn.model, turn.assistant, turn.settings)
                        .onGenerationFinish(outputTransformers, context, turn.model, turn.assistant, turn.settings)
                }

            override suspend fun pendingParts() = takePendingParts()

            override suspend fun shouldPause(message: UIMessage) = pauseAfterTools(message)
        }
        return request to hooks
    }

    /**
     * 生成压缩摘要。
     *
     * 请求按正常对话组装（系统提示词、工具定义、参数和 sessionId 都相同），只在末尾追加压缩指令，
     * 与正常对话使用同一份历史过滤；一轮搜索首次转为历史记录时，请求前缀也会相应变化。
     * 工具定义必须保留：它属于请求前缀，去掉或改动 tool_choice 都会让缓存失效。
     */
    suspend fun generateCompressionSummary(
        turn: ChatTurnContext,
        messages: List<UIMessage>,
        compressPrompt: String,
        rebuildFromOriginals: Boolean = false,
    ): String {
        // 组装请求要把全部历史过一遍输入转换器，长对话要算好几秒：不能放在调用方的主线程上，
        // 这段纯计算里也检查不到取消。放进独立的协程，调用方取消时 await 立刻返回、不用等它算完；
        // 没算完的那份同时被取消，在下一个挂起点停下，最迟在发出请求之前
        val work = CoroutineScope(Dispatchers.IO).async { requestCompressionSummary(turn, messages, compressPrompt, rebuildFromOriginals) }
        return try {
            kotlinx.coroutines.withTimeoutOrNull(300_000L) { work.await() }
                ?: error("压缩超时，原对话已保留，请重试")
        } finally {
            work.cancel()
        }
    }

    private suspend fun requestCompressionSummary(
        turn: ChatTurnContext,
        messages: List<UIMessage>,
        compressPrompt: String,
        rebuildFromOriginals: Boolean,
    ): String {
        val (requestMessages, params) = buildStep(
            turn, messages,
            contextMessageLimit = if (rebuildFromOriginals) 0 else turn.assistant.contextMessageLimit,
            allowAttachmentRead = false,
        )
        // 压缩指令不经过输入转换器，模板转换器会把其中的花括号当成模板语法
        currentCoroutineContext().ensureActive()
        val result = withRetry(
            policy = turn.settings.retryPolicy(),
            onRetry = { Log.w(TAG, "Compression request failed (${it.cause.javaClass.simpleName}), retrying in ${it.delay}") },
        ) {
            usageRecorder.wrap(
                providerManager.getProviderByType(turn.providerSetting),
                UsageTag(UsageSource.COMPRESSION, turn.assistant.id, turn.conversationId),
            ).streamText(
                providerSetting = turn.providerSetting,
                messages = requestMessages + UIMessage.user(compressPrompt),
                // 助手的输出上限是给聊天回复定的，结构化摘要写不完会被截断；max_tokens 不属于请求前缀，改了不影响缓存
                params = params.copy(maxTokens = null, budgetMeasurementSupplied = true,
                    budgetMeasuredContextTokens = null, budgetTurnId = null),
            ).collectCompressionReply(turn.model)
        }
        return result.compressionSummaryOrNull()
            ?: error(context.getString(R.string.chat_page_compress_invalid_summary))
    }

    private fun StepRequest.forFreshReply(history: List<UIMessage>): StepRequest =
        if (messages.lastOrNull()?.role == MessageRole.ASSISTANT && history.lastOrNull()?.getTools().isNullOrEmpty()) {
            copy(messages = messages + UIMessage.user("接着上文另发一条消息，不要重复上一条。").copy(isSynthetic = true))
        } else this

    internal suspend fun previewRewrite(turn: ChatTurnContext, prefix: List<UIMessage>) =
        buildStep(turn, prefix).forFreshReply(prefix).messages

    internal suspend fun discuss(
        settings: Settings,
        conversation: Conversation,
        request: me.rerere.rikkahub.data.rp.RpDiscussion.Request,
    ): String {
        val rp = requireNotNull(conversation.config?.rp?.takeIf { it.enabled })
        val model = settings.getChatModelOf(conversation) ?: error("请先选择模型")
        val provider = model.requireChatProvider(settings.providers)
        val messages = me.rerere.rikkahub.data.rp.discussionMessages(rp, request)
        val result = usageRecorder.wrap(
            providerManager.getProviderByType(provider, interactiveBudget = true),
            UsageTag(UsageSource.CHAT, conversation.assistantId, conversation.id),
        ).generateText(
            providerSetting = provider,
            messages = messages,
            // Fresh transport session. No custom bodies, agent loop, tools or persisted reasoning.
            params = TextGenerationParams(
                model = model.copy(tools = emptySet(), persistentReasoning = false, customBodies = emptyList()),
                tools = emptyList(),
                sessionId = Uuid.random().toString(),
                customHeaders = settings.getAssistantOf(conversation).customHeaders + model.customHeaders,
                budgetOverride = rp.requestBudgetOverride,
                budgetStrictOverride = rp.requestBudgetStrictOverride,
            ),
        )
        check(result.message.parts.none { it is UIMessagePart.Tool || it is UIMessagePart.ServerTool }) { "场外讨论不允许工具调用" }
        return result.message.parts.filterIsInstance<UIMessagePart.Text>().joinToString("\n") { it.text }
    }

    /** Local preview only: uses exactly the RP request path, without invoking a provider. */
    suspend fun previewRp(settings: Settings, conversation: Conversation, rp: RpConfig): RpAssembler.Result {
        require(rp.enabled) { "请先导入并启用 RP" }
        val bound = conversation.bindConfig(settings)
        val snapshot = bound.withRpDraft(rp, settings.getAssistantOf(bound).presetMessages)
        val selected = snapshot.currentMessages
        val hidden = snapshot.messageNodes.sumOf { it.messages.size - 1 }
        lateinit var report: RpAssembler.Result
        val turn = createContext(settings, snapshot)
        val step = buildStep(turn, selected, reportRp = { report = it })
        val count = step.messages.count { it.role == MessageRole.SYSTEM }
        val mode = when (val provider = turn.providerSetting) {
            is ProviderSetting.OpenAI -> when {
                !provider.useResponseApi -> "Chat Completions 按原顺序发送"
                step.params.responsesMergeSystems -> "Responses 将系统消息全部前置到 instructions，深度位置失效"
                else -> "Responses 将开头连续的系统消息写入 instructions，后续系统消息保留在 input 原位"
            }
            is ProviderSetting.Claude -> "Claude 按顺序合并到顶层 system，无法保留历史中的位置"
            is ProviderSetting.Google -> if (Modality.IMAGE in turn.model.outputModalities)
                "Gemini 图像输出模式可能不发送系统指令，请使用文本模型"
                else "Gemini 按顺序合并到顶层系统指令，无法保留历史中的位置"
            else -> "请确认所选服务商支持多条系统消息"
        }
        val overrides = step.params.customBody.any { it.key in setOf(
            "instructions", "input", "messages", "system", "systemInstruction", "system_instruction", "contents"
        ) }
        val branch = snapshot.config?.storyFork
        return report.copy(projection = "组装了 $count 条系统消息。$mode。以下为转换前的顺序，不代表服务端用量。",
            warnings = report.warnings + listOfNotNull(
                if (rp.preset?.entries?.any { entry -> Regex("""(?i)\{\{(?:random|roll)(?::|\s)""").containsMatchIn(entry.content) } == true)
                    "预览的随机宏仅作示意；正式生成及重新生成会使用新的随机种子，工具续接和自动重试沿用该轮种子。" else null,
                if (selected.any { it.isContextCheckpoint && it.contextCheckpointStale })
                    "已有剧情摘要因较早版本变化而失效；未发送旧摘要，可重新压缩当前路线" else null,
            if (overrides) "自定义请求体可能覆盖消息或系统指令，请检查助手及模型设置" else null,
            if (hidden > 0) "当前路径外的 $hidden 个候选版本未注入" else null,
            branch?.let { "IF 快照来自第 ${it.floor} 楼第 ${it.variant} 版，只读取本支剧情" },
        ))
    }

    /** 一步请求实际发出的消息和参数；正常对话和压缩共用，二者的请求前缀必须一致才能命中提示词缓存 */
    /** Use the same persona and RP assembly without constructing tools or accessing a workspace. */
    internal suspend fun companionContext(
        settings: Settings,
        conversation: Conversation,
        model: Model,
        history: List<UIMessage>,
    ): List<UIMessage> {
        val assistant = settings.getAssistantOf(conversation)
        val deferred = DeferredAttachmentContext(context.filesDir.resolve(FileFolders.UPLOAD), conversation.id, assistant.id,
            readerEnabled = false, vision = false)
        val raw = history.map { it.withoutPersistentRunTransport() }
        val safeHistory = withContext(Dispatchers.IO) {
            deferred.project(raw, raw, allowFirstMedia = false, allowReader = false)
        }.withoutStaleContextCheckpoints()
        val rp = conversation.config?.rp ?: RpConfig()
        val knowledgeWindow = worldInputWindow(model.contextLength, assistant.maxTokens)
        if (conversation.isolatedStory) {
            if (rp.enabled) return me.rerere.rikkahub.data.rp.assembleRpRequest(
                rp.tavernForPrompt(safeHistory, TavernHelperPlugin.snapshot(context).enabled).copy(macroPickSeed = conversation.id.toString().hashCode(), macroModelName = model.modelId), safeHistory, mvuHistory = safeHistory,
                worldContextTokens = rp.worldInputWindow(model.contextLength, assistant.maxTokens)).messages
            val identity = conversation.writingForAssistant(assistant)
            return identity?.writingRequest(safeHistory)?.withChatKnowledge(
                conversation.activeChatWorld(), identity.profile, safeHistory, knowledgeWindow) ?: safeHistory
        }
        val persona = checkNotNull(settings.withCorePersona().corePersona)
        val system = buildString {
            if (assistant.enableMemory) {
                val files = memoryGraphRepository.modelFiles(assistant.memoryId, assistant.id)
                appendLine(me.rerere.rikkahub.data.repository.companionPrompt(files))
                appendLine(memoryGraphRepository.stylePrompt(assistant.memoryId, assistant.id, safeHistory.lastOrNull()?.toText().orEmpty()))
            }
            appendLine(persona.taskPrompt(assistant, conversation.customSystemPrompt))
            val core = persona.renderPrompt()
            if (findForbiddenMemoryContent(core) == null) append(core)
        }
        return (listOf(UIMessage.system(system).copy(isSynthetic = true)) + safeHistory).transforms(
            transformers = listOf(PromptInjectionTransformer, PlaceholderTransformer),
            context = context, model = model, assistant = assistant, settings = settings,
            processingStatus = MutableStateFlow(null),
        ).withChatKnowledge(conversation.activeChatWorld(),
            RpProfile(user = "用户", character = assistant.name.ifBlank { "助手" }), safeHistory, knowledgeWindow)
    }

    private suspend fun buildStep(
        turn: ChatTurnContext,
        messages: List<UIMessage>,
        processingStatus: MutableStateFlow<String?> = MutableStateFlow(null),
        contextMessageLimit: Int = turn.assistant.contextMessageLimit,
        reportRp: ((RpAssembler.Result) -> Unit)? = null,
        protectedHistoryFrom: Uuid? = null,
        allowAttachmentRead: Boolean = true,
        macroTransaction: me.rerere.rikkahub.data.rp.RpPresetMacroTransaction? = null,
    ): StepRequest {
        val assistant = turn.assistant
        // Sanitize only assistant transport envelopes on the outbound copy. Historical
        // messages, their IDs, user text, tool parts and selected variants remain intact.
        val filtered = messages.map { it.withoutPersistentRunTransport().withoutBubbleEnvelope() }
        val outboundHistory = if (turn.rp.enabled || !assistant.enableRecentChatsReference) {
            filtered.withoutConversationAccess()
        } else filtered
        var rpReport: RpAssembler.Result? = null
        val requestMessages = if (turn.rp.enabled) {
            val history = outboundHistory.withoutExpiredMemorySnapshots("denied")
                .limitContextKeepingToolBoundary(contextMessageLimit, protectedHistoryFrom).withContinuationHint()
                .expandNotices()
            val rp = turn.rp.tavernForPrompt(messages, TavernHelperPlugin.snapshot(context).enabled)
            val evaluated = if (macroTransaction == null) rp else rp.copy(
                macroBaseline = macroTransaction.baseline, macroSeed = macroTransaction.seed, macroClockMillis = macroTransaction.clockMillis)
            me.rerere.rikkahub.data.rp.assembleRpRequest(evaluated, history, mvuHistory = messages,
                worldTrigger = turn.worldTrigger,
                worldContextTokens = turn.rp.worldInputWindow(turn.model.contextLength, assistant.maxTokens)).also { rpReport = it }.messages
        } else if (turn.isolatedStory) {
            val history = outboundHistory.withoutExpiredMemorySnapshots("denied")
                .limitContextKeepingToolBoundary(contextMessageLimit, protectedHistoryFrom).withContinuationHint()
                .expandNotices()
            // A stale/deleted writing grant cannot reactivate ordinary memory or persona on a
            // disabled story. Valid writing uses only its confirmed identity; tools are separate.
            turn.writing?.writingRequest(history) ?: history
        } else {
            val memoryRevision = if (assistant.enableMemory) memoryGraphRepository.revision(assistant.memoryId, assistant.id) else "denied"
            val currentMessages = outboundHistory.withoutExpiredMemorySnapshots(memoryRevision)
            buildList {
                // 人格与文风放在最后一段：离生成最近、权重最大。前面是记忆和工具说明这些
                // 英文脚手架，放在前面会把模型的思考语言和语感带偏。
                val system = buildString {
                    val persona = checkNotNull(turn.settings.withCorePersona().corePersona)
                    // 记忆
                    if (assistant.enableMemory) {
                        val memories = memoryGraphRepository.modelFiles(assistant.memoryId, assistant.id)
                        append(buildMemoryPrompt(memories))
                        append(me.rerere.rikkahub.data.repository.companionPrompt(memories))
                        val currentUserText = messages.lastOrNull { it.role == MessageRole.USER && !it.isSynthetic }?.toText().orEmpty()
                        val style = memoryGraphRepository.stylePrompt(assistant.memoryId, assistant.id, currentUserText)
                        if (style.isNotBlank()) { appendLine(); append(style) }
                    }
                    val taskPrompt = persona.taskPrompt(assistant, turn.conversationSystemPrompt)
                    if (taskPrompt.isNotBlank()) {
                        if (isNotEmpty()) appendLine()
                        append(taskPrompt)
                    }
                    val corePrompt = persona.renderPrompt()
                    if (corePrompt.isNotBlank() && findForbiddenMemoryContent(corePrompt) == null) {
                        if (isNotEmpty()) appendLine()
                        append(corePrompt)
                    }
                }
                if (system.isNotBlank()) {
                    add(UIMessage.system(prompt = system).copy(isSynthetic = true))
                }
                addAll(currentMessages.limitContextKeepingToolBoundary(contextMessageLimit, protectedHistoryFrom).withContinuationHint())
            }.transforms(
                transformers = inputTransformers,
                context = context,
                model = turn.model,
                assistant = assistant,
                settings = turn.settings,
                processingStatus = processingStatus,
                workspaceCwd = turn.workspaceCwd,
            ).expandNotices()
        }
        val knowledgeWindow = worldInputWindow(turn.model.contextLength, assistant.maxTokens)
        val enriched = requestMessages.withChatKnowledge(
            turn.chatWorld, turn.writing?.profile ?: RpProfile(user = "用户", character = assistant.name.ifBlank { "助手" }),
            filtered, knowledgeWindow, worldTrigger = turn.worldTrigger,
        )
        val attachments = turn.attachments ?: DeferredAttachmentContext(
            context.filesDir.resolve(FileFolders.UPLOAD), turn.conversationId, turn.assistant.id,
            readerEnabled = false, vision = Modality.IMAGE in turn.model.inputModalities,
        )
        val projectedMessages = withContext(Dispatchers.IO) {
            attachments.project(enriched, messages, allowFirstMedia = allowAttachmentRead,
                allowReader = allowAttachmentRead && turn.tools.any { it.name == DeferredAttachmentContext.READ_TOOL })
        }
        rpReport?.let { report ->
            reportRp?.invoke(report.copy(messages = projectedMessages))
            // Only real AgentHooks.prepareStep passes a transaction. All other callers
            // (preview, summary, rewrite inspection) can read state without staging writes.
            macroTransaction?.stage(report.presetMacroValues)
            // Preview is side-effect free. Ordinary generation shows the optional overflow
            // notification once per turn, including retries/tools, without exposing lore text.
            val usage = report.worldBudget
            if (reportRp == null && turn.rp.world?.overflowAlert == true &&
                usage?.overflow == true && turn.worldOverflowNotified.compareAndSet(false, true)
            ) withContext(Dispatchers.Main) {
                Toast.makeText(context, context.getString(R.string.rp_world_overflow_toast, usage.activeEntries, usage.estimatedTokensUsed),
                    Toast.LENGTH_LONG).show()
            }
        }
        val sampling = if (turn.rp.enabled && turn.rp.extensions.presetSampling) turn.rp.preset?.sampling() else null
        val params = TextGenerationParams(
            model = turn.model,
            temperature = sampling?.temperature ?: assistant.temperature,
            topP = sampling?.topP ?: assistant.topP,
            maxTokens = sampling?.maxTokens?.let { minOf(it, assistant.maxTokens ?: it) } ?: assistant.maxTokens,
            tools = turn.tools,
            reasoningLevel = assistant.reasoningLevel,
            customHeaders = buildList {
                addAll(assistant.customHeaders)
                addAll(turn.model.customHeaders)
            },
            customBody = if (turn.isolatedStory && !turn.rp.enabled) emptyList() else buildList {
                // A writing session has an explicit tool allowlist. Raw custom body keys
                // could overwrite tools/messages/input after standard request assembly.
                addAll(assistant.customBodies)
                addAll(turn.model.customBodies)
            },
            sessionId = turn.conversationId.toString(),
            budgetTurnId = turn.budgetTurnId,
            budgetPromptSource = turn.budgetPromptSource,
            budgetMeasurementSupplied = true,
            budgetMeasuredContextTokens = me.rerere.ai.provider.actualContextTokens(messages, turn.model),
            responsesMergeSystems = turn.rp.enabled && turn.rp.responsesMergeSystems,
            budgetOverride = if (turn.rp.enabled) turn.rp.requestBudgetOverride else null,
            budgetStrictOverride = if (turn.rp.enabled) turn.rp.requestBudgetStrictOverride else null,
            budgetCheckpointId = messages.lastOrNull { it.isContextCheckpoint && !it.contextCheckpointStale }?.id?.toString(),
        )
        return StepRequest(projectedMessages, params)
    }
}

private const val CONTINUATION_HINT =
    "The conversation history before this point was replaced by the summary above. " +
        "If a task was in progress, continue it from where it left off: do not reply to the summary itself, " +
        "and do not ask the user to repeat anything."

/**
 * 检查点后面不是用户消息时（一轮中途压缩，后面直接是助手的回复或什么都没有），告诉模型接着干活，
 * 否则它会把摘要当成用户发来的内容去回应。
 *
 * 按"后面不是用户消息"而不是"在末尾"判断：这一轮之后的请求里检查点仍然带着这段话，前缀不变，不影响提示词缓存。
 */
internal fun List<UIMessage>.withContinuationHint(): List<UIMessage> {
    val index = indexOfLast { it.isContextCheckpoint }
    if (index < 0 || getOrNull(index + 1)?.role == MessageRole.USER) return this
    val checkpoint = this[index]
    return toMutableList().also {
        it[index] = checkpoint.copy(parts = checkpoint.parts + UIMessagePart.Text(CONTINUATION_HINT))
    }
}

internal fun isCompleteSummary(reason: String?): Boolean =
    reason?.lowercase() in setOf("stop", "end_turn", "stop_sequence", "completed")

internal suspend fun Flow<StreamChunk>.collectCompressionReply(model: Model): UIMessage {
    val handler = StreamChunkHandler(model)
    var reply = UIMessage(role = MessageRole.ASSISTANT, parts = emptyList(), modelId = model.id)
    var finished = false
    collect { chunk ->
        currentCoroutineContext().ensureActive()
        if (finished) return@collect
        if (chunk is StreamChunk.Finish) {
            val reason = chunk.finishReason ?: throw java.io.IOException("压缩连接中断，请重试")
            check(isCompleteSummary(reason)) { "摘要未完成，请重试" }
            finished = true
        }
        reply = handler.handle(listOf(reply), chunk).single()
    }
    if (!finished) throw java.io.IOException("压缩连接中断，请重试")
    return reply
}

/**
 * 取出压缩请求回复里的摘要正文。
 *
 * 指令要求不调用工具，模型仍可能发起调用。这时附带的文本只是"我先看看文件"之类的说明，
 * 当成摘要保存会让之后的请求丢掉全部历史，所以返回 null 交给调用方报错。
 * 压缩请求不经过输出转换器，正文开头的 <think> 思考内容也要在这里剥掉，否则会存进摘要。
 */
internal fun UIMessage.compressionSummaryOrNull(): String? {
    if (getTools().isNotEmpty()) return null
    val text = listOf(this)
        .transformThinkTags(now = Clock.System.now(), generationFinished = true)
        .single()
        .toText()
        .replace("\r\n", "\n")
        .trim()
    // A complete envelope rejects chat prose/refusals without banning words that may be quoted in a summary.
    val start = "[Summary of previous conversation]"
    val end = "[End of summary]"
    if (!text.startsWith("$start\n") || !text.endsWith("\n$end")) return null
    val summary = text.removeSuffix(end).trimEnd()
    val sections = Regex("(?m)^## (.+)$").findAll(summary).toList()
    val firstHeading = sections.firstOrNull()?.range?.first ?: return null
    if (summary.substring(start.length, firstHeading).isNotBlank()) return null
    val required = listOf("User Goals", "Key Context", "Current State")
    if (sections.map { it.groupValues[1] }.filter { it in required } != required) return null
    val bodies = sections.mapIndexed { index, section ->
        val next = sections.getOrNull(index + 1)?.range?.first ?: summary.length
        summary.substring(section.range.last + 1, next).trim()
    }
    if (bodies.any { it.isBlank() }) return null
    // Reject formulaic apologies/refusals used in place of a section, even if wrapped in headings.
    // Check whole section bodies, never occurrences inside factual prose or quoted roleplay dialogue.
    val refusalOnly = Regex(
        "(?is)^(?:[-*]\\s*)?(?:sorry[.! ]*|i[’']?m sorry[.! ]*|" +
            "(?:i (?:cannot|can[’']t|am unable to)|i[’']m unable to) " +
            "(?:(?:provide|write|generate|create) (?:a |the |this )?(?:structured )?summary|summari[sz]e).{0,200}|" +
            "(?:抱歉|對不起|对不起|很抱歉)[。！!\\s]*|(?:抱歉[，, ]*)?(?:我)?(?:无法|無法|不能)" +
            "(?:(?:提供|生成|撰写|撰寫)(?:摘要|总结|總結)|总结|總結|压缩|壓縮).{0,100})$",
    )
    if (bodies.any { refusalOnly.matches(it) }) return null
    return summary
}

/**
 * 输出转换只处理这一步新生成的 part：之前步骤的内容已经处理过，再处理一遍会让正则这类改写叠加，
 * 也能让每一步开头的 <think> 都被识别出来。
 */
internal suspend fun UIMessage.transformNewParts(
    newPartsFrom: Int,
    transform: suspend (List<UIMessage>) -> List<UIMessage>,
): UIMessage {
    val transformed = transform(listOf(copy(parts = parts.drop(newPartsFrom)))).single()
    return transformed.copy(parts = parts.take(newPartsFrom) + transformed.parts)
}

/** 标题、建议、记忆整理这类后台请求的参数：只带模型自己的自定义请求头和请求体 */
internal fun backgroundTextGenerationParams(
    model: Model,
    sessionId: Uuid,
    reasoningLevel: ReasoningLevel = ReasoningLevel.AUTO,
): TextGenerationParams = TextGenerationParams(
    model = model,
    reasoningLevel = reasoningLevel,
    customHeaders = model.customHeaders,
    customBody = model.customBodies,
    sessionId = sessionId.toString(),
)

internal fun Settings.retryPolicy() =
    if (networkSetting.enableAutoRetry) RetryPolicy.NETWORK else RetryPolicy.NONE
