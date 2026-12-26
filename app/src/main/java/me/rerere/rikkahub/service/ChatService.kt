package me.rerere.rikkahub.service

import android.app.Application
import android.util.Log
import androidx.annotation.StringRes
import androidx.core.net.toUri
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlin.uuid.Uuid
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import me.rerere.rikkahub.data.model.MessageDeliveryOptions
import me.rerere.rikkahub.service.companion.withoutBubbleEnvelope
import me.rerere.rikkahub.service.companion.DigestIndex
import me.rerere.rikkahub.service.companion.ProactiveScheduler
import me.rerere.rikkahub.service.companion.sequenceParts
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.completeWith
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.combine
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import me.rerere.ai.agent.AgentEvent
import me.rerere.ai.agent.AgentFinishReason
import me.rerere.ai.agent.RetryAttempt
import me.rerere.ai.agent.runAgent
import me.rerere.ai.core.MessageRole
import me.rerere.ai.provider.BuiltInTools
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.ModelAbility
import me.rerere.ai.ui.ToolApprovalState
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.ai.ui.isEmptyInputMessage
import me.rerere.common.android.Logging
import me.rerere.rikkahub.AppScope
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.ai.compressionSource
import me.rerere.rikkahub.data.ai.ChatRequestFactory
import me.rerere.rikkahub.data.ai.ChatTurnContext
import me.rerere.rikkahub.data.ai.ConversationMetaGenerator
import me.rerere.rikkahub.data.ai.MemoryConsolidationScheduler
import me.rerere.rikkahub.data.ai.TranslationHandler
import me.rerere.rikkahub.data.ai.mcp.McpManager
import me.rerere.rikkahub.data.ai.prompts.buildCompressPrompt
import me.rerere.rikkahub.data.ai.tools.DEFAULT_MODEL_DRAFT_TOOL
import me.rerere.rikkahub.data.ai.tools.InvalidMcpServerNamesException
import me.rerere.rikkahub.data.ai.tools.ModelConfigurationTools
import me.rerere.rikkahub.data.ai.tools.shouldUseExternalWebSearch
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.datastore.getCurrentAssistant
import me.rerere.rikkahub.data.event.AppEvent
import me.rerere.rikkahub.data.event.AppEventBus
import me.rerere.rikkahub.data.files.FilesManager
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.bindConfig
import me.rerere.rikkahub.data.model.cancelInterruptedTools
import me.rerere.rikkahub.data.model.deleteMessage
import me.rerere.rikkahub.data.model.editMessage
import me.rerere.rikkahub.data.model.fillModelSnapshots
import me.rerere.rikkahub.data.model.fork
import me.rerere.rikkahub.data.model.getAssistantOf
import me.rerere.rikkahub.data.model.getChatModelOf
import me.rerere.rikkahub.data.model.getStoredAssistantOf
import me.rerere.rikkahub.data.model.insertContextCheckpoint
import me.rerere.rikkahub.data.model.isAwaitingToolApproval
import me.rerere.rikkahub.data.model.lastContextTokens
import me.rerere.rikkahub.data.model.localFileUrls
import me.rerere.rikkahub.data.model.replaceUserRegexes
import me.rerere.rikkahub.data.model.selectBranch
import me.rerere.rikkahub.data.model.saveStoryDraft
import me.rerere.rikkahub.data.model.toMessageNode
import me.rerere.rikkahub.data.model.withAssistantUpdate
import me.rerere.rikkahub.data.model.withNodeFavorite
import me.rerere.rikkahub.data.model.withAssistantGreetings
import me.rerere.rikkahub.data.model.withRpDraft
import me.rerere.rikkahub.data.model.withRpConfig
import me.rerere.rikkahub.data.model.withToolApproval
import me.rerere.rikkahub.data.model.withTranslation
import me.rerere.rikkahub.data.model.withoutConversationFields
import me.rerere.rikkahub.data.model.withoutUnresumableToolCalls
import me.rerere.rikkahub.data.draft.ComposerDraftStore
import me.rerere.rikkahub.data.repository.ConversationRepository
import me.rerere.rikkahub.data.repository.FolderRepository
import me.rerere.rikkahub.data.rp.RpConfig
import me.rerere.rikkahub.data.rp.RpMvu
import me.rerere.rikkahub.data.rp.TavernRuntime
import me.rerere.rikkahub.data.rp.TavernRuntimeState
import me.rerere.rikkahub.data.rp.enabledTavernScripts
import me.rerere.rikkahub.data.rp.tavernHistory
import me.rerere.rikkahub.data.rp.tavernCheckpoint
import me.rerere.rikkahub.data.rp.tavernMigrate
import me.rerere.rikkahub.data.rp.withTavernCheckpoint
import me.rerere.rikkahub.data.rp.tavernButtons
import me.rerere.rikkahub.data.rp.resetTavernState
import me.rerere.rikkahub.data.rp.tavernFork
import me.rerere.rikkahub.web.BadRequestException
import me.rerere.rikkahub.web.NotFoundException

private const val TAG = "ChatService"

// 一轮回复里连续调用工具可以跑很久，每隔这么久把已经执行完的步骤落一次库
private val TurnCheckpointInterval = 30.seconds

data class ChatError(
    val id: Uuid = Uuid.random(),
    val title: String? = null,
    val error: Throwable,
    val conversationId: Uuid? = null,
    val timestamp: Long = System.currentTimeMillis(),
    val solution: ChatErrorSolution? = null,
)

enum class ChatErrorSolution {
    CheckFastModelSettings,
}

class ChatService internal constructor(
    private val context: Application,
    private val appScope: AppScope,
    private val appEventBus: AppEventBus,
    private val settingsStore: SettingsStore,
    private val conversationRepo: ConversationRepository,
    private val requestFactory: ChatRequestFactory,
    private val memoryConsolidationScheduler: MemoryConsolidationScheduler,
    private val translationHandler: TranslationHandler,
    private val metaGenerator: ConversationMetaGenerator,
    val mcpManager: McpManager,
    private val filesManager: FilesManager,
    private val folderRepository: FolderRepository,
    private val backgroundShellManager: BackgroundShellManager,
    private val modelConfigurationTools: ModelConfigurationTools,
) {
    private val composerDraftStore by lazy { ComposerDraftStore(context) }

    /** 一次 agent 运行发给模型的消息，和回复要写进的节点 */
    private class ReplyTarget(val history: List<UIMessage>, val nodeId: Uuid, val fresh: Boolean) {
        /** 接着已有的助手消息写时是它的 id，新开回复时为空 */
        val continuedMessageId: Uuid? get() = if (fresh) null else history.lastOrNull()?.takeIf { it.role == MessageRole.ASSISTANT && !it.isRpDirection }?.id
    }

    private fun replyTargetOf(conversation: Conversation, regenerateNodeId: Uuid?): ReplyTarget {
        val nodes = conversation.messageNodes
        val history = if (regenerateNodeId != null) {
            val index = nodes.indexOfFirst { it.id == regenerateNodeId }
            check(index != -1) { "Message node $regenerateNodeId not found" }
            conversation.currentMessages.take(index)
        } else {
            conversation.currentMessages
        }
        val nodeId = when {
            regenerateNodeId != null -> regenerateNodeId
            history.lastOrNull()?.let { it.role == MessageRole.ASSISTANT && !it.isRpDirection } == true -> nodes[history.lastIndex].id
            else -> Uuid.random()
        }
        return ReplyTarget(history, nodeId, fresh = regenerateNodeId != null)
    }

    /** 一轮生成的结果 */
    private sealed interface TurnResult {
        data class Finished(val reason: AgentFinishReason) : TurnResult

        /** 没能完成：错误已经报告给用户，消息队列也已暂停 */
        data object Failed : TurnResult
    }

    private val digestIndex by lazy { DigestIndex(context) }

    private suspend fun dispatchTavernEvent(
        session: ConversationSession,
        event: String,
        messageId: Uuid? = null,
        args: JsonArray = JsonArray(emptyList()),
        targetScriptId: String? = null,
    ) = session.tavernEventMutex.withLock {
        dispatchTavernEventLocked(session, event, messageId, args, targetScriptId)
    }

    /** Serialized with sent inputs. Scripts never get a raw model stream, tools, hidden context or settings. */
    private suspend fun dispatchTavernEventLocked(
        session: ConversationSession,
        event: String,
        messageId: Uuid? = null,
        args: JsonArray = JsonArray(emptyList()),
        targetScriptId: String? = null,
    ) {
        val snapshot = session.state.value
        val rp = snapshot.config?.rp ?: return
        if (rp.enabledTavernScripts().isEmpty()) return
        val incarnation = session.incarnation
        try {
            // Do not expose a streamed partial reply when another event arrives during generation.
            fun visibleSnapshot(conversation: Conversation): List<UIMessage> =
                conversation.currentMessages.filterNot { message ->
                    session.getJob() != null && message.id == session.replyMessageId.value &&
                        message.id != session.tavernCompletedReplyId &&
                        !(event == TavernRuntime.MESSAGE_RECEIVED && message.id == messageId)
                }
            val full = visibleSnapshot(snapshot)
            val history = rp.tavernHistory(full)
            val index = messageId?.let { id -> history.messages.indexOfFirst { it.id == id.toString() } }
            // Never run a completion hook for a hidden/nonselected variant.
            if (index != null && index < 0) return
            val length = if (index == null) history.messages.size else index + 1
            val isNewMessage = event == TavernRuntime.MESSAGE_SENT || event == TavernRuntime.MESSAGE_RECEIVED
            val eventKey = if (isNewMessage && messageId != null) "$event:$messageId" else null
            val exact = rp.tavernCheckpoint(history, length)?.takeIf { it.length == length }
            if (eventKey != null && eventKey in exact?.events.orEmpty()) return
            val replayBefore = isNewMessage || event == TavernRuntime.MESSAGE_EDITED
            val from = if (index != null && replayBefore) index else length
            val state = rp.tavernCheckpoint(history, from)?.state ?: TavernRuntimeState()
            val runtimeConfig = rp.copy(extensions = rp.extensions.copy(tavernRuntimeState = state))
            val selected = history.messages.take(length)
            val fullPrefix = if (length == 0) emptyList() else full.take(history.sourceIndices[length - 1] + 1)
            val mvuData = if (!rp.extensions.mvu.enabled) emptyMap() else {
                val mvu = RpMvu.replay(rp, fullPrefix)
                selected.indices.toList().takeLast(128).mapNotNull { i ->
                    mvu.dataAtFloor(history.sourceIndices[i])?.let { data -> selected[i].id to data }
                }.toMap()
            }
            val result = TavernRuntime.dispatch(
                runtimeConfig, selected, event,
                args = if (index == null) args else JsonArray(
                    listOf(JsonPrimitive(index)) + (if (event == TavernRuntime.MESSAGE_RECEIVED) listOf(JsonPrimitive("normal")) else emptyList()) + args
                ),
                targetScriptId = targetScriptId, mvuData = mvuData,
            )
            val installed = session.tryUpdate { latest ->
                val live = latest.config ?: return@tryUpdate null
                if (session.incarnation != incarnation || live.rp != rp ||
                    rp.tavernHistory(visibleSnapshot(latest)).lineages.last() != history.lineages.last()
                ) return@tryUpdate null
                latest.copy(config = live.copy(rp = rp.withTavernCheckpoint(history, length, result.state, eventKey)))
            }
            if (installed != null) session.flush()
            if (result.errors.isNotEmpty()) {
                addError(IllegalStateException("RP 扩展脚本执行未完成： " +
                    result.errors.entries.joinToString("；") { (id, error) -> "${id.take(48)}: ${error.take(140)}" }),
                    session.id)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The user's already-sent and model's completed text must survive a broken plugin.
            Log.w(TAG, "RP script hook failed", e)
            addError(IllegalStateException("RP 扩展脚本执行失败，已保留聊天记录。"), session.id)
        }
    }

    suspend fun runTavernButton(conversationId: Uuid, scriptId: String, label: String) =
        withLoadedSession(conversationId, createIfMissing = false) { session ->
            session.tavernEventMutex.withLock {
                val snapshot = session.state.value
                if (session.getJob() != null || snapshot.isAwaitingToolApproval ||
                    snapshot.config?.rp?.tavernButtons(snapshot.currentMessages)?.none {
                        it.scriptId == scriptId && it.label == label
                    } != false
                ) return@withLock false
                dispatchTavernEventLocked(session, TavernRuntime.buttonEvent(label), targetScriptId = scriptId)
                true
            }
        }

    private fun duplexOptions(session: ConversationSession): MessageDeliveryOptions? {
        if (!session.isInitialized) return null
        val conversation = session.state.value
        val assistant = settingsStore.settingsFlow.value.getAssistantOf(conversation)
        return assistant.messageDelivery.takeIf {
            assistant.id == conversation.assistantId &&
                it.realtimeEnabled(conversation.isolatedStory || conversation.config?.rp?.enabled == true)
        }
    }

    internal fun companionBusy(conversationId: Uuid? = null) = sessionManager.snapshot().any {
        (conversationId == null || it.id == conversationId) && (it.getJob() != null || it.submittingMessage != null || it.inbox.state.value.items.isNotEmpty() || it.duplexUnread.value.isNotEmpty())
    }

    internal suspend fun appendCompanion(expected: Conversation, message: UIMessage, authorized: () -> Boolean) =
        sessionManager.withSession(expected.id, backgroundOnly = true) { session ->
            session.initialize(load = { loadConversation(expected.id) })
            session.appendCompanion(expected, message, authorized)
        }

    private fun scheduleDigest(id: Uuid, delaySeconds: Long, trigger: String) {
        appScope.launch(Dispatchers.IO) {
            runCatching { digestIndex.queue(id, delaySeconds, trigger) }
        }
    }

    private val conversationStore = object : ConversationStore {
        override suspend fun prepareWrite(): (Conversation) -> Conversation {
            // 会话落库即视为开始，此时把助手的配置固定到会话上
            val settings = settingsStore.awaitLoaded()
            return { it.bindConfig(settings).fillModelSnapshots(settings).copy(newConversation = false) }
        }

        override suspend fun write(previous: Conversation?, current: Conversation) {
            if (previous == null && !conversationRepo.existsConversationById(current.id)) {
                conversationRepo.insertConversation(current)
            } else {
                conversationRepo.updateConversation(current)
            }
            if (previous?.messageNodes !== current.messageNodes) {
                digestIndex.written(current)
                val checkpoint = current.messageNodes.lastOrNull { it.currentMessage.isContextCheckpoint }?.let { node ->
                    previous?.messageNodes?.lastOrNull { it.currentMessage.isContextCheckpoint } != node
                } == true
                scheduleDigest(current.id, if (checkpoint) 0 else 3, if (checkpoint) "上下文检查点" else "新消息")
            }
            if (previous != null && previous.messageNodes !== current.messageNodes) {
                withContext(Dispatchers.IO) { deleteUnreferencedFiles(previous, current) }
                val currentNodeIds = current.messageNodes.mapTo(HashSet()) { it.id }
                val removedNodeIds = previous.messageNodes.map { it.id }.filterNot { it in currentNodeIds }
                if (removedNodeIds.isNotEmpty()) conversationRepo.deleteNodeFavorites(current.id, removedNodeIds)
            }
        }
    }

    private val sessionManager = ConversationSessionManager(
        scope = appScope,
        store = conversationStore,
        createInitialConversation = { id ->
            Conversation.ofId(id, assistantId = settingsStore.settingsFlow.value.getCurrentAssistant().id)
        },
        onGenerationFinished = ::onSessionGenerationFinished,
        onSessionRemoved = memoryConsolidationScheduler::onConversationLeft,
    )

    // 错误状态
    private val _errors = MutableStateFlow<List<ChatError>>(emptyList())
    val errors: StateFlow<List<ChatError>> = _errors.asStateFlow()

    fun addError(
        error: Throwable,
        conversationId: Uuid? = null,
        title: String? = null,
        solution: ChatErrorSolution? = null,
    ) {
        if (error is CancellationException) return
        _errors.update {
            it + ChatError(title = title, error = error, conversationId = conversationId, solution = solution)
        }
    }

    fun dismissError(id: Uuid) {
        _errors.update { list -> list.filter { it.id != id } }
    }

    fun clearAllErrors() {
        _errors.value = emptyList()
    }

    // 生成完成流
    private val _generationDoneFlow = MutableSharedFlow<Uuid>()
    val generationDoneFlow: SharedFlow<Uuid> = _generationDoneFlow.asSharedFlow()

    fun cleanup() = runCatching { sessionManager.cleanup() }

    init {
        appScope.launch {
            backgroundShellManager.noticeEvents.collect { event ->
                when (event) {
                    is BackgroundShellNoticeEvent.Posted -> postNotice(event.conversationId, event.key, event.notice)
                    is BackgroundShellNoticeEvent.Withdrawn ->
                        sessionManager.get(event.conversationId)?.inbox?.withdraw(event.key)
                }
            }
        }
    }

    private fun onSessionGenerationFinished(session: ConversationSession, cause: Throwable?) {
        // 取消只来自停止（已自行暂停）或删除，这里再暂停会盖掉停止后用户发送时恢复的队列
        if (cause != null && cause !is CancellationException) session.inbox.pause()
        if (session.state.value.isAwaitingToolApproval) {
            session.inbox.failReplyWaiters(context.getString(R.string.chat_page_voice_tool_approval))
        }
        appScope.launch {
            // 先压缩再处理收件箱：压缩任务结束时会再回到这里
            if (cause == null && session.duplexUnread.value.isEmpty() && launchAutoCompressIfNeeded(session) != null) return@launch
            if (session.existsInDatabase) scheduleDigest(session.id, 120, "空闲")
            dispatchInbox(session.id)
        }
    }

    // 保留 UI/Web 的入口，生命周期和状态查询统一交给 SessionManager。
    fun addConversationReference(conversationId: Uuid) {
        sessionManager.acquire(conversationId)
    }

    /** Actual started chat screen(s), not merely a ViewModel retained on the navigation stack. */
    fun setDuplexViewActive(conversationId: Uuid, active: Boolean) {
        sessionManager.get(conversationId)?.duplexViewCount?.update {
            if (active) it + 1 else (it - 1).coerceAtLeast(0)
        }
    }

    fun endConversation(conversationId: Uuid) {
        ProactiveScheduler.navigation()
        scheduleDigest(conversationId, 0, "结束会话")
        memoryConsolidationScheduler.onConversationLeft(conversationId)
    }

    fun removeConversationReference(conversationId: Uuid) {
        sessionManager.release(conversationId)
        scheduleDigest(conversationId, 0, "离开会话")
    }

    fun getConversationFlow(conversationId: Uuid): StateFlow<Conversation> =
        sessionManager.getConversationFlow(conversationId)

    /** 会话的最新内容：已加载的以内存为准，否则读数据库 */
    suspend fun getConversation(conversationId: Uuid): Conversation? =
        sessionManager.get(conversationId)?.takeIf { it.isInitialized }?.state?.value
            ?: conversationRepo.getConversationById(conversationId)

    /** Existing conversations only; the worker never enters the chat generation/tool loop. */
    suspend fun backgroundTargetAvailable(id: Uuid, createdAt: String): Boolean =
        sessionManager.withSession(id, backgroundOnly = true) { session ->
            session.initialize(load = { loadConversation(id) })
            synchronized(session) {
                session.existsInDatabase && !session.state.value.isolatedStory && session.state.value.createAt.toEpochMilli().toString() == createdAt &&
                    session.canStartNextTurn && session.inbox.state.value.items.isEmpty() &&
                    session.submittingMessage == null
            }
        }

    suspend fun deliverBackgroundMessage(id: Uuid, createdAt: String, taskId: Uuid, text: String, authorized: () -> Boolean): Boolean =
        sessionManager.withSession(id, backgroundOnly = true) { session ->
            session.initialize(load = { loadConversation(id) })
            session.appendBackgroundMessage(taskId, createdAt, text, authorized)
        }

    fun getGenerationJobStateFlow(conversationId: Uuid): Flow<Job?> =
        sessionManager.getGenerationJobStateFlow(conversationId)

    fun getProcessingStatusFlow(conversationId: Uuid): StateFlow<String?> =
        sessionManager.getProcessingStatusFlow(conversationId)

    fun getReplyMessageIdFlow(conversationId: Uuid): StateFlow<Uuid?> =
        sessionManager.getReplyMessageIdFlow(conversationId)

    fun getGenerationStartedAtFlow(conversationId: Uuid): StateFlow<Long?> =
        sessionManager.getGenerationStartedAtFlow(conversationId)

    fun getConversationJobs(): Flow<Map<Uuid, Job?>> = sessionManager.getConversationJobs()

    /** 任务槽里的任务在做什么，槽空着时是 null */
    fun getActivityFlow(conversationId: Uuid): Flow<SessionActivity?> =
        sessionManager.getActivityFlow(conversationId)

    private fun launchGenerationJob(
        conversationId: Uuid,
        keepAliveInBackground: Boolean = true,
        activity: SessionActivity = SessionActivity.Generating,
        block: suspend () -> Unit,
    ): Job {
        if (!keepAliveInBackground) return appScope.launch(start = CoroutineStart.LAZY) { block() }

        return appScope.launch(start = CoroutineStart.LAZY) {
            val generationId = Uuid.random()
            val foregroundStarted = ChatGenerationForegroundService.acquire(
                context = context,
                generationId = generationId,
                conversationId = conversationId,
                activity = activity,
            )
            try {
                block()
            } finally {
                if (foregroundStarted) {
                    ChatGenerationForegroundService.release(context, generationId)
                }
            }
        }
    }

    // ---- 初始化对话 ----

    suspend fun initializeConversation(conversationId: Uuid) {
        ProactiveScheduler.navigation()
        withLoadedSession(conversationId) { session ->
            settingsStore.selectAssistant(session.state.value.assistantId)
            if (session.existsInDatabase) {
                dispatchTavernEvent(session, TavernRuntime.CHAT_CHANGED)
                digestIndex.opened(conversationId)
                scheduleDigest(conversationId, 3, "打开会话")
            }
        }
    }

    suspend fun persistComposerConversation(conversationId: Uuid): Boolean {
        if (!composerDraftStore.hasDraft(conversationId)) return false
        return try {
            withLoadedSession(conversationId) { session ->
                if (!session.existsInDatabase && composerDraftStore.hasDraft(conversationId)) {
                    session.flushComposerDraft { composerDraftStore.hasDraft(conversationId) }
                }
                session.existsInDatabase
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            Log.w(TAG, "Could not persist composer draft conversation", e)
            false
        }
    }

    /** The navigation entry can disappear before its ViewModel's first save finishes. Keep the
     * exact initialized session alive until this last draft-only history save completes. */
    fun persistComposerConversationOnLeave(conversationId: Uuid) {
        if (!composerDraftStore.hasDraft(conversationId)) return
        val session = sessionManager.acquire(conversationId)
        appScope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                ensureInitialized(session)
                if (!session.existsInDatabase) session.flushComposerDraft { composerDraftStore.hasDraft(conversationId) }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Log.w(TAG, "Could not persist composer draft on leaving chat", e)
            } finally { session.release() }
        }
    }

    private suspend fun ensureInitialized(session: ConversationSession) {
        session.initialize(
            load = { loadConversation(session.id) },
            create = { newConversation(session.id) },
        )
    }

    /** 持有会话引用并确保已加载后执行 [block]；[createIfMissing] 为 false 时数据库里没有就抛 NotFoundException */
    private suspend fun <T> withLoadedSession(
        conversationId: Uuid,
        createIfMissing: Boolean = true,
        block: suspend (ConversationSession) -> T,
    ): T = sessionManager.withSession(conversationId) { session ->
        session.initialize(
            load = { loadConversation(conversationId) },
            create = {
                if (!createIfMissing) throw NotFoundException("Conversation not found")
                newConversation(conversationId)
            },
        )
        block(session)
    }

    // 新建对话, 并添加预设消息
    private suspend fun newConversation(conversationId: Uuid): Conversation {
        val settings = settingsStore.awaitLoaded()
        val assistant = settings.getCurrentAssistant()
        val conversation = Conversation.ofId(
            id = conversationId,
            assistantId = assistant.id,
            newConversation = true
        ).bindConfig(settings, inheritRp = true)
        val rp = checkNotNull(conversation.config).rp.resetTavernState()
        return if (rp.enabled) conversation.withRpConfig(rp) else conversation.withAssistantGreetings(rp, assistant.presetMessages)
    }

    // 引入会话配置之前创建的会话没有固定配置，加载时按助手当前的值补上，之后不再随助手变化。
    private suspend fun loadConversation(conversationId: Uuid): Conversation? {
        val conversation = conversationRepo.getConversationById(conversationId) ?: return null
        // settingsFlow 在启动初期还是占位值，固定配置必须基于真实设置
        val bound = conversation.bindConfig(settingsStore.awaitLoaded())
        if (bound !== conversation) conversationRepo.updateConversationConfig(bound)
        return bound
    }

    /**
     * 加载会话后在最新状态上修改并落库。
     * 删除消息或切换分支也可能解除工具审批阻塞，落库后重新检查队列。
     */
    private suspend fun mutate(conversationId: Uuid, transform: (Conversation) -> Conversation): Conversation =
        withLoadedSession(conversationId) { session ->
            session.update(transform)
            session.flush().also { dispatchInbox(conversationId) }
        }

    // 只删上次落库时引用、这次落库不再引用的文件；只在内存里出现过的文件宁可漏删也不误删
    private fun deleteUnreferencedFiles(previous: Conversation, current: Conversation) {
        val session = sessionManager.get(current.id)
        val queuedFiles = (session?.inbox?.state?.value?.messages.orEmpty() +
            listOfNotNull(session?.submittingMessage))
            .flatMap { it.parts }.localFileUrls().map { it.toUri() }
        val retainedFiles = (current.files + queuedFiles).toSet()
        val candidates = previous.files.filter { it !in retainedFiles }
        if (candidates.isEmpty()) return
        val draftFiles = composerDraftStore.referencedFileUrls().map { it.toUri() }.toSet()
        val deletedFiles = candidates.filter { it !in draftFiles }
        if (deletedFiles.isNotEmpty()) {
            filesManager.deleteChatFiles(deletedFiles)
            Log.w(TAG, "deleteUnreferencedFiles: $deletedFiles")
        }
    }

    // ---- 发送消息 ----

    fun getInboxFlow(conversationId: Uuid): StateFlow<InboxState> =
        sessionManager.getInboxFlow(conversationId)

    /** 删除收件箱里的一项：用户输入连同只被它引用的附件一起删，通知直接丢弃 */
    fun removeInboxItem(conversationId: Uuid, itemId: Uuid) {
        (sessionManager.get(conversationId)?.inbox?.remove(itemId) as? QueuedMessage)
            ?.let { previous ->
                composerDraftStore.completeSubmission(conversationId, previous.id)
                cleanupQueuedAttachments(previous)
            }
        dispatchInbox(conversationId)
    }

    fun beginEditQueuedMessage(conversationId: Uuid, messageId: Uuid): QueuedMessage? =
        sessionManager.get(conversationId)?.inbox?.beginEdit(messageId)

    fun finishEditQueuedMessage(
        conversationId: Uuid,
        messageId: Uuid,
        parts: List<UIMessagePart>? = null
    ) {
        sessionManager.get(conversationId)?.inbox?.finishEdit(messageId, parts)
            ?.let { previous ->
                if (parts != null) composerDraftStore.updatePending(conversationId, messageId, parts)
                cleanupQueuedAttachments(previous)
            }
        dispatchInbox(conversationId)
    }

    private fun cleanupQueuedAttachments(previous: QueuedMessage) {
        val candidates = previous.parts.localFileUrls()
        if (candidates.isEmpty()) return
        appScope.launch {
            try {
                // 未打开的会话及未选中的分支也可能引用同一附件。
                val persistedReferences =
                    candidates.filter { conversationRepo.hasFileReference(it) }.toSet()
                // 数据库查询挂起期间队列可能已推进，删除前重新读取内存引用。
                val currentSessions = sessionManager.snapshot()
                val unusedFiles = unreferencedQueuedAttachmentUrls(
                    previous = previous,
                    conversations = currentSessions.map { it.state.value },
                    pendingMessages = currentSessions.flatMap {
                        it.inbox.state.value.messages + listOfNotNull(it.submittingMessage)
                    },
                ) - persistedReferences - composerDraftStore.referencedFileUrls()
                if (unusedFiles.isNotEmpty()) {
                    filesManager.deleteChatFiles(unusedFiles.map { it.toUri() })
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                // 无法确认引用时保留文件，避免误删。
                Log.w(TAG, "Failed to clean queued attachments", e)
            }
        }
    }

    fun resumeInbox(conversationId: Uuid) {
        sessionManager.get(conversationId)?.inbox?.resume()
        dispatchInbox(conversationId)
    }

    fun interruptWith(conversationId: Uuid, expected: Job, parts: List<UIMessagePart>): Boolean =
        interruptWith(conversationId, expected, parts, composerMessageId = null)

    fun interruptWith(conversationId: Uuid, expected: Job, parts: List<UIMessagePart>, composerMessageId: Uuid?): Boolean {
        ProactiveScheduler.input(conversationId)
        if (parts.isEmptyInputMessage()) return false
        val session = sessionManager.get(conversationId) ?: return false
        synchronized(session) {
            if (session.getJob() !== expected || !expected.isActive || session.submittingMessage != null) return false
            val id = session.inbox.insertInterruption(parts, composerMessageId ?: Uuid.random())
            val jobs = session.cancelJobs()
            appScope.launch {
                jobs.forEach { it.join() }
                if (sessionManager.get(conversationId) !== session) return@launch
                synchronized(session) dispatch@{
                    if (!session.canStartNextTurn) return@dispatch
                    val item = session.inbox.takeInterruption(id) ?: return@dispatch
                    session.submittingMessage = item
                    sendQueuedMessage(session, item)
                }
            }
        }
        return true
    }

    fun sendStoryChoice(conversationId: Uuid, source: Uuid, text: String, signed: Boolean): Boolean {
        ProactiveScheduler.input(conversationId)
        val session = sessionManager.get(conversationId) ?: return false
        synchronized(session) {
            val current = session.state.value
            if (current.config?.rp?.enabled != true || current.currentMessages.lastOrNull()?.id != source ||
                !session.canStartNextTurn || session.submittingMessage != null ||
                session.inbox.state.value.messages.isNotEmpty() || current.isAwaitingToolApproval ||
                text.isBlank() || text.length > 4200
            ) return false
            session.inbox.resume()
            session.inbox.enqueue(listOf(UIMessagePart.Text(text)), storySource = source, asCharacter = signed)
            return dispatchInbox(conversationId) != null
        }
    }

    fun sendMessage(conversationId: Uuid, content: List<UIMessagePart>, answer: Boolean = true) =
        sendMessage(conversationId, content, answer, composerMessageId = null)

    fun sendMessage(conversationId: Uuid, content: List<UIMessagePart>, answer: Boolean, composerMessageId: Uuid?) {
        ProactiveScheduler.input(conversationId)
        if (content.isEmptyInputMessage()) return
        val session = sessionManager.getOrCreate(conversationId)
        synchronized(session) {
            if (canDeliverDuplexInput(
                    realtime = duplexOptions(session) != null,
                    running = session.duplexRunning,
                    awaitingApproval = session.state.value.isAwaitingToolApproval,
                    queueHasMessages = session.inbox.state.value.messages.isNotEmpty(),
                )
            ) {
                // A new user send explicitly resumes an empty paused queue. Older queued
                // edits/voice/story requests cannot be overtaken; those retain FIFO behavior.
                session.inbox.resume()
                val conversation = session.state.value
                val assistant = settingsStore.settingsFlow.value.getStoredAssistantOf(conversation)
                val processed = if (conversation.isolatedStory || conversation.config?.rp?.enabled == true) content
                    else content.replaceUserRegexes(assistant)
                val message = UIMessage(id = composerMessageId ?: Uuid.random(), role = MessageRole.USER, parts = processed)
                val incarnation = session.incarnation
                // Dispatch immediately into durable history instead of waiting for the current model response.
                // The job is not the model job, so stopping the latter cannot discard the user's sent input.
                appScope.launch(start = CoroutineStart.UNDISPATCHED) {
                    try {
                        val accepted = session.tavernEventMutex.withLock {
                            session.appendDuplexInput(incarnation, message, answer) {
                                sessionManager.get(conversationId) === session
                            }.also { accepted ->
                                if (accepted) {
                                    composerDraftStore.completeSubmission(conversationId, message.id)
                                    dispatchTavernEventLocked(session, TavernRuntime.MESSAGE_SENT, message.id)
                                }
                            }
                        }
                        if (accepted) dispatchInbox(conversationId)
                        else composerDraftStore.failSubmission(conversationId, message.id)
                    } catch (e: Exception) {
                        if (e is CancellationException) throw e
                        val stored = runCatching {
                            conversationRepo.getConversationById(conversationId)?.messageNodes
                                ?.any { n -> n.messages.any { it.id == message.id } } == true
                        }.getOrDefault(false)
                        if (stored) composerDraftStore.completeSubmission(conversationId, message.id)
                        else composerDraftStore.failSubmission(conversationId, message.id)
                        addError(e, conversationId, title = context.getString(R.string.error_title_send_message))
                    }
                }
                return
            }
            // 没有排队的用户输入时，新消息就是用户要继续的意思；等待中的通知跟着这一轮发出
            if (session.inbox.state.value.messages.isEmpty()) session.inbox.resume()
            session.inbox.enqueue(content, answer, messageId = composerMessageId ?: Uuid.random())
            dispatchInbox(conversationId)
        }
    }

    /** Enqueue immediately; the result belongs to this item even after edits or later turns. */
    fun enqueueVoiceMessage(conversationId: Uuid, text: String): Deferred<String?> {
        ProactiveScheduler.input(conversationId)
        val session = sessionManager.getOrCreate(conversationId)
        val reply = CompletableDeferred<String?>()
        synchronized(session) {
            check(text.isNotBlank()) { context.getString(R.string.chat_page_voice_empty) }
            check(!session.inbox.state.value.paused || session.inbox.state.value.messages.isEmpty()) {
                context.getString(R.string.chat_page_voice_resume_queue)
            }
            check(!session.state.value.isAwaitingToolApproval) {
                context.getString(R.string.chat_page_voice_tools_before_resume)
            }
            if (session.inbox.state.value.messages.isEmpty()) session.inbox.resume()
            session.inbox.enqueue(listOf(UIMessagePart.Text(text)), reply = reply)
            dispatchInbox(conversationId)
        }
        return reply
    }

    /**
     * 放入一条运行时通知，例如后台命令结束。
     * 正在生成时这一轮在下一步请求模型前取走；空闲时主动开一轮，不用等用户再发消息。
     */
    fun postNotice(conversationId: Uuid, key: String, notice: UIMessagePart.Notice) {
        sessionManager.getOrCreate(conversationId).inbox.post(key, notice)
        dispatchInbox(conversationId)
    }

    /** 会话空闲时从收件箱开始下一轮：先发用户输入，只剩通知时单独开一轮 */
    private fun dispatchInbox(conversationId: Uuid): Job? {
        val session = sessionManager.get(conversationId) ?: return null
        synchronized(session) {
            if (!session.canStartNextTurn) return null
            if (!session.inbox.state.value.paused && session.duplexUnread.value.isNotEmpty()) {
                // Already-visible input predates any newly queued turn. Consume it before
                // later queued messages/notices; a mode change must not answer it twice.
                // A message may arrive at the boundary between the last check and job completion.
                val job = launchGenerationJob(conversationId = conversationId) {
                    if (duplexOptions(session) != null) runDuplex(session)
                    else runTurn(session)
                    _generationDoneFlow.emit(conversationId)
                }
                session.setJob(job)
                return job
            }
            return when (val queued = session.inbox.takeNext() ?: return null) {
                is InboxTurn.Message -> {
                    session.submittingMessage = queued.message
                    sendQueuedMessage(session, queued.message)
                }

                InboxTurn.Notices -> sendQueuedNotices(session)
            }
        }
    }

    private fun sendQueuedMessage(session: ConversationSession, queued: QueuedMessage): Job {
        val conversationId = session.id
        // 新消息开始初始化前就清掉旧回复，初始化失败或任务启动前取消也不能留下旧预览。
        session.replyMessageId.value = null
        val job = launchGenerationJob(
            conversationId = conversationId,
            keepAliveInBackground = queued.answer,
        ) {
            try {
                ensureInitialized(session)
                finishInterruptedPendingTools(session)

                val assistant = settingsStore.awaitLoaded().getStoredAssistantOf(session.state.value)
                val processedContent = if (session.state.value.config?.rp?.enabled == true) queued.parts
                    else queued.parts.replaceUserRegexes(assistant)

                // 添加消息到列表
                val previousIds = session.state.value.currentMessages.mapTo(HashSet()) { it.id }
                // 等待中的通知存成用户消息之前的节点：写进回复的话，重新生成时就丢了。
                // 不回复时留在收件箱，这一轮结束后单独开一轮
                val notices = if (queued.answer) session.inbox.takeNotices() else emptyList()
                session.update {
                    if (queued.storySource != null) check(it.config?.rp?.enabled == true &&
                        it.currentMessages.lastOrNull()?.id == queued.storySource) { "剧情已切换，请重新选择" }
                    it.copy(
                        messageNodes = it.messageNodes +
                            listOfNotNull(notices.takeIf { n -> n.isNotEmpty() }?.toNoticeNode()) +
                            UIMessage(
                                id = queued.id,
                                role = if (queued.asCharacter) MessageRole.ASSISTANT else MessageRole.USER,
                                isRpDirection = queued.asCharacter,
                                parts = processedContent,
                            ).toMessageNode(),
                    )
                }
                session.flush()
                composerDraftStore.completeSubmission(conversationId, queued.id)
                session.submittingMessage = null
                dispatchTavernEvent(session, TavernRuntime.MESSAGE_SENT, queued.id)

                // 开始补全
                val result = if (!queued.answer) null
                    else if (queued.reply == null && duplexOptions(session) != null) runDuplex(session)
                    else runTurn(session)

                queued.reply?.completeWith(runCatching {
                    check(result != TurnResult.Failed) { context.getString(R.string.chat_page_voice_generation_failed) }
                    check((result as? TurnResult.Finished)?.reason !is AgentFinishReason.AwaitingApproval) {
                        context.getString(R.string.chat_page_voice_tool_approval)
                    }
                    session.state.value.currentMessages
                        .filter { it.id !in previousIds && it.role == MessageRole.ASSISTANT }
                        .joinToString("\n") { it.toText() }
                })
                // Voice owns playback, including when its observer has already left the page.
                // The ordinary autoplay collector must not read a late voice reply again.
                if (queued.reply == null) _generationDoneFlow.emit(conversationId)
            } catch (e: Exception) {
                queued.reply?.completeExceptionally(e)
                e.printStackTrace()
                reportFailure(session, e, R.string.error_title_send_message)
            }
        }
        job.invokeOnCompletion { cause ->
            if (composerDraftStore.isPending(conversationId, queued.id)) {
                appScope.launch {
                    val stored = runCatching {
                        conversationRepo.getConversationById(conversationId)?.messageNodes
                            ?.any { node -> node.messages.any { it.id == queued.id } } == true
                    }.getOrDefault(false)
                    if (stored) composerDraftStore.completeSubmission(conversationId, queued.id)
                    else composerDraftStore.failSubmission(conversationId, queued.id)
                }
            }
            if (cause != null) queued.reply?.completeExceptionally(cause)
            synchronized(session) {
                if (session.submittingMessage?.id == queued.id) session.submittingMessage = null
            }
        }
        session.setJob(job)
        return job
    }

    /** 只有通知在等时开的一轮：通知存成一个 user 节点，模型的回复是它的下一个节点 */
    private fun sendQueuedNotices(session: ConversationSession): Job {
        val conversationId = session.id
        session.replyMessageId.value = null
        val job = launchGenerationJob(conversationId = conversationId) {
            try {
                // 通知来自已经开始过的会话；会话刚被删除时不能重新创建
                session.initialize(
                    load = { loadConversation(conversationId) },
                    create = { throw NotFoundException("Conversation not found") },
                )
                // 加载前不知道是否在等审批；审批后执行完工具，这一轮会自己取走通知
                if (session.state.value.isAwaitingToolApproval) return@launchGenerationJob
                val notices = session.inbox.takeNotices()
                if (notices.isEmpty()) return@launchGenerationJob
                // 存成 user 节点：重新生成和分支都和普通消息一样
                session.update { it.copy(messageNodes = it.messageNodes + notices.toNoticeNode()) }
                session.flush()
                runTurn(session)
                _generationDoneFlow.emit(conversationId)
            } catch (e: NotFoundException) {
                Log.w(TAG, "sendQueuedNotices: conversation $conversationId not found, dropping notices")
                session.inbox.takeNotices()
            } catch (e: Exception) {
                reportFailure(session, e, R.string.error_title_generation)
            }
        }
        session.setJob(job)
        return job
    }

    private fun List<UIMessagePart.Notice>.toNoticeNode() =
        UIMessage(role = MessageRole.USER, parts = this).toMessageNode()

    // 发送、重新生成和审批失败时报告错误并暂停队列，排队的消息等用户处理完再继续
    private fun reportFailure(session: ConversationSession, error: Exception, @StringRes title: Int) {
        if (error is CancellationException) throw error
        session.inbox.pause()
        addError(error, session.id, title = context.getString(title))
    }

    // ---- 重新生成消息 ----

    /** 重新生成用户消息时去掉它之后的节点再回复；重新生成助手消息时在它的节点上新开一个分支 */
    fun regenerateAtMessage(conversationId: Uuid, messageId: Uuid) {
        ProactiveScheduler.input(conversationId)
        val session = sessionManager.getOrCreate(conversationId)
        synchronized(session) {
            val previousJob = session.getJob()
            val job = launchGenerationJob(conversationId = conversationId) {
                try {
                    previousJob?.join()
                    session.replyMessageId.value = null
                    ensureInitialized(session)
                    val node = session.state.value.getMessageNodeByMessageId(messageId)
                        ?: return@launchGenerationJob

                    if (node.role == MessageRole.USER) {
                        session.tryUpdate { conversation ->
                            val index = conversation.messageNodes.indexOfFirst { it.id == node.id }
                            // 查找之后这条消息被删掉了
                            if (index == -1) return@tryUpdate null
                            conversation.copy(messageNodes = conversation.messageNodes.take(index + 1))
                        } ?: return@launchGenerationJob
                        session.flush()
                        runTurn(session)
                    } else {
                        runTurn(session, regenerateNodeId = node.id)
                    }

                    _generationDoneFlow.emit(conversationId)
                } catch (e: Exception) {
                    reportFailure(session, e, R.string.error_title_regenerate_message)
                }
            }

            session.setJob(job)
        }
    }

    // ---- 处理工具调用审批 ----

    fun handleToolApproval(
        conversationId: Uuid,
        toolCallId: String,
        approved: Boolean,
        reason: String = "",
        answer: String? = null,
    ) {
        ProactiveScheduler.input(conversationId)
        val session = sessionManager.getOrCreate(conversationId)
        synchronized(session) {
            val previousJob = session.getJob()

            val hasOtherPendingTools = session.state.value.currentMessages.any { message ->
                message.getTools().any { it.isPending && it.toolCallId != toolCallId }
            }

            val job = launchGenerationJob(
                conversationId = conversationId,
                keepAliveInBackground = !hasOtherPendingTools,
            ) {
                try {
                    afterPreviousGeneration(previousJob) {
                        ensureInitialized(session)
                        val updated = session.tryUpdate { latest ->
                            val draft = latest.currentMessages.asSequence()
                                .flatMap { it.getTools().asSequence() }
                                .firstOrNull {
                                    it.isPending && it.toolCallId == toolCallId && it.toolName == DEFAULT_MODEL_DRAFT_TOOL
                                }
                            val newApprovalState = when {
                                draft != null && approved -> {
                                    if (!modelConfigurationTools.acceptApproval(conversationId, draft, reason)) {
                                        return@tryUpdate null
                                    }
                                    ToolApprovalState.Approved
                                }
                                answer != null -> ToolApprovalState.Answered(answer)
                                approved -> ToolApprovalState.Approved
                                else -> ToolApprovalState.Denied(reason)
                            }
                            latest.withToolApproval(toolCallId, newApprovalState)
                        }
                            ?: return@afterPreviousGeneration
                        session.flush()

                        // Resume the approved assistant node, not the latest user node.
                        // New input may already be durably visible below it. Keep that suffix
                        // outside the provider's tool call/result continuation, even on restart.
                        if (!updated.isAwaitingToolApproval) {
                            val resumeNode = updated.messageNodes.lastOrNull { node ->
                                node.currentMessage.getTools().any { it.toolCallId == toolCallId }
                            }
                            val resumeIndex = updated.messageNodes.indexOfLast { it.id == resumeNode?.id }
                            if (resumeIndex >= 0) {
                                val suffix = updated.currentMessages.drop(resumeIndex + 1)
                                    .filter { it.role == MessageRole.USER && !it.isSynthetic }.map { it.id }
                                // In a live session the set already distinguishes send-only input.
                                // After process restart, recover the persisted user suffix.
                                val restored = suffix - session.duplexInputKnown.value
                                if (restored.isNotEmpty()) {
                                    session.duplexUnread.update { it + restored }
                                }
                            }
                            if (duplexOptions(session) != null && resumeNode != null) {
                                runDuplex(session, resumeNode.id)
                            } else runTurn(session, resumeNodeId = resumeNode?.id)
                        }

                        _generationDoneFlow.emit(conversationId)
                    }
                } catch (e: Exception) {
                    reportFailure(session, e, R.string.error_title_tool_approval)
                }
            }

            session.setJob(job, cancelPrevious = false)
        }
    }

    // ---- 生成回复 ----

    private suspend fun deliverSequence(
        session: ConversationSession,
        node: Uuid,
        raw: UIMessage,
        options: MessageDeliveryOptions,
    ) {
        currentCoroutineContext().ensureActive()
        val (first, rest) = raw.sequenceParts(options.maxBubbles, false)
        session.update {
            it.upsertMessage(node, if (rest.isEmpty()) first else first.copy(sequenceId = raw.id, rpMvuUpdates = emptyList()))
        }
        session.flush()
        session.tavernCompletedReplyId = first.id
        dispatchTavernEvent(session, TavernRuntime.MESSAGE_RECEIVED, first.id)
        if (rest.isEmpty()) return
        var previous = raw.id
        for ((index, text) in rest.withIndex()) {
            session.processingStatus.value = "正在发送 ${index + 2}/${rest.size + 1}"
            delay(options.delayMs())
            currentCoroutineContext().ensureActive()
            val current = session.state.value
            val stillEnabled = settingsStore.settingsFlow.value.getAssistantOf(current).messageDelivery
                .enabled(current.isolatedStory || current.config?.rp?.enabled == true)
            // A settings toggle is not a user cancellation. Keep all not-yet-sent prose together.
            val body = if (stillEnabled) text else rest.drop(index).joinToString("\n\n")
            val next = UIMessage.assistant(body).copy(
                modelId = raw.modelId, sequenceId = raw.id, storySources = raw.storySources,
                rpMvuUpdates = if (!stillEnabled || index == rest.lastIndex) raw.rpMvuUpdates else emptyList(),
            )
            val added = session.tryUpdate { latest ->
                if (latest.currentMessages.lastOrNull()?.id != previous) null else latest.upsertMessage(next.id, next)
            } ?: break
            previous = added.currentMessages.last().id
            session.replyMessageId.value = previous
            session.flush()
            session.tavernCompletedReplyId = next.id
            dispatchTavernEvent(session, TavernRuntime.MESSAGE_RECEIVED, next.id)
            if (!stillEnabled) break
        }
    }

    /** One model call per complete visible message; no API calls while waiting for input. */
    private suspend fun runDuplex(session: ConversationSession, initialResumeNodeId: Uuid? = null): TurnResult {
        session.duplexRunning = true
        var resumeNodeId = initialResumeNodeId
        var resumeAfterToolMessageId: Uuid? = null
        var followups = 0
        var last: TurnResult = TurnResult.Failed
        try {
            while (true) {
                val delivery = duplexOptions(session) ?: return if (last == TurnResult.Failed) runTurn(session, resumeNodeId = resumeNodeId) else last
                val step = DuplexStep()
                step.resumeAfterToolMessageId = resumeAfterToolMessageId
                last = runTurn(session, duplex = step, resumeNodeId = resumeNodeId)
                resumeNodeId = null
                val reason = (last as? TurnResult.Finished)?.reason
                val yielded = reason == AgentFinishReason.Paused && step.yieldedToolMessageId != null
                if (reason != AgentFinishReason.Completed && !yielded) return last
                session.duplexUnread.update { unread ->
                    (unread - step.observed).filterTo(mutableSetOf()) { id ->
                        session.state.value.currentMessages.any { it.id == id }
                    }
                }
                session.duplexInputKnown.update { it - step.observed }
                // A tool batch is complete and persisted. Refresh the conversation snapshot and
                // start a separate reply after the new user messages, not after the entire agent run.
                resumeAfterToolMessageId = step.yieldedToolMessageId.takeIf { yielded }
                if (yielded) {
                    followups = 0
                    continue
                }
                // A fresh user event may have arrived during the old request; it gets the next snapshot.
                if (session.duplexUnread.value.isNotEmpty()) {
                    followups = 0
                    continue
                }
                // Older explicitly queued messages are dispatched in FIFO order before optional waiting.
                if (session.inbox.state.value.messages.isNotEmpty()) return last
                val naturalFollowup = step.next.delayMillis != null && followups < delivery.maxBubbles - 1
                val waitMillis = if (naturalFollowup) step.next.delayMillis?.takeIf { it > 0L } ?: delivery.delayMs()
                    else delivery.realtimeWaitSeconds.coerceIn(0, 120) * 1_000L
                // Waiting does not keep an HTTP connection or ask the model again.
                // Only a real incoming message restarts a waiting turn; leave the page,
                // background the app, disable realtime, or press Stop to end the wait.
                if (waitMillis <= 0) return last
                val lifecycle = ProcessLifecycleOwner.get().lifecycle
                if (session.duplexViewCount.value <= 0 || !lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return last
                session.replyMessageId.value = null
                session.processingStatus.value = if (naturalFollowup) "正在等待" else DuplexIdleStatus
                val wake = withTimeoutOrNull(waitMillis) {
                    combine(
                        session.duplexUnread, session.duplexViewCount, lifecycle.currentStateFlow,
                        settingsStore.settingsFlow, session.state,
                    ) { unread, views, state, _, _ ->
                        when {
                            views <= 0 || !state.isAtLeast(Lifecycle.State.STARTED) || duplexOptions(session) == null -> false
                            unread.isNotEmpty() -> true
                            else -> null
                        }
                    }.first { it != null }
                }
                if (wake == false) return last
                if (session.duplexUnread.value.isNotEmpty()) followups = 0
                else if (naturalFollowup) followups++ else return last
            }
        } finally {
            session.duplexRunning = false
            session.processingStatus.value = null
            if (currentCoroutineContext().isActive && (last as? TurnResult.Finished)?.reason == AgentFinishReason.Completed) {
                sessionManager.launchWithSession(session.id) { generateTitle(session.id) }
                sessionManager.launchWithSession(session.id) { generateSuggestion(session.id) }
                if (settingsStore.settingsFlow.value.getAssistantOf(session.state.value).enableMemory) {
                    memoryConsolidationScheduler.onTurnFinished(session.state.value)
                }
            }
        }
    }

    /**
     * 生成一轮回复：请求模型、执行工具，直到模型不再调用工具、有工具需要审批或达到步数上限。
     *
     * 默认接着当前分支的末尾回复；[regenerateNodeId] 不为空时只发送这个节点之前的消息，回复作为它的新分支。
     * 发送的最后一条是助手消息时从它继续（比如审批之后），回复写回那条消息。
     * 开了自动压缩时，工具执行完发现上下文占用达到阈值就在这里压缩，之后的步骤写进检查点后面新的一条回复。
     * 失败时报告错误、暂停消息队列并返回 [TurnResult.Failed]；取消时直接抛出。
     */
    private suspend fun runTurn(
        session: ConversationSession,
        regenerateNodeId: Uuid? = null,
        duplex: DuplexStep? = null,
        resumeNodeId: Uuid? = null,
    ): TurnResult {
        val conversationId = session.id
        // 先清理上一轮状态；确定历史后，仅为真正的续写恢复消息 ID。
        session.replyMessageId.value = null
        session.tavernCompletedReplyId = null
        // 生成开始前失败时通知只用来取消 Live Update，用不到发送者名称
        var senderName = ""
        try {
            val settings = settingsStore.awaitLoaded()
            // 清掉上一轮的建议；没法继续执行的工具调用发给模型会被拒绝，先去掉。
            // 重新生成时只清理要发给模型的节点，被重新生成的节点保持原样，旧回复留作分支
            val conversation = session.tavernEventMutex.withLock { session.update { latest ->
                val untilNode = regenerateNodeId
                    ?.let { nodeId -> latest.messageNodes.indexOfFirst { it.id == nodeId } }
                    ?.takeIf { it != -1 }
                    ?: latest.messageNodes.size
                latest.copy(chatSuggestions = emptyList()).withoutUnresumableToolCalls(untilNode)
            } }

            val anchorNodeId = conversation.messageNodes.lastOrNull()?.id
            var target = when {
                resumeNodeId != null -> ReplyTarget(conversation.approvalResumeHistory(resumeNodeId), resumeNodeId, fresh = false)
                duplex == null -> replyTargetOf(conversation, regenerateNodeId)
                else -> ReplyTarget(conversation.currentMessages, Uuid.random(), fresh = true)
            }
            val observedUserIds = target.history.filter { it.role == MessageRole.USER && !it.isSynthetic }
                .mapTo(mutableSetOf()) { it.id }
            duplex?.observed = observedUserIds
            // 接着上一条助手消息写时就是它，否则等第一次输出。要在 createContext 之前换掉，
            // 它会挂起也可能失败，期间或失败后不能还指着上一轮的回复
            session.replyMessageId.value = target.continuedMessageId
            // 中途压缩把检查点插在回复之后；重新生成较早的消息时后面还有别的节点，不压缩
            val canCompress = duplex == null && (regenerateNodeId == null || conversation.messageNodes.lastOrNull()?.id == regenerateNodeId) &&
                (resumeNodeId == null || conversation.messageNodes.lastOrNull()?.id == resumeNodeId)

            val turn = requestFactory.createContext(settings, conversation, sourceMessages = target.history)
            senderName = if (turn.assistant.useAssistantAvatar) {
                turn.assistant.name.ifEmpty { context.getString(R.string.assistant_page_default_assistant) }
            } else {
                turn.model.displayName
            }
            warnIfToolsUnavailable(turn, conversationId)

            val options = turn.assistant.messageDelivery
            val sequence = duplex == null && options.enabled(turn.rp.enabled || conversation.isolatedStory) &&
                canCompress && target.continuedMessageId == null
            var finishReason: AgentFinishReason? = null
            // 上一段是压缩后新开的；摘要加系统提示词本身就超过阈值时再压也没用，这一轮不再压缩
            var afterCompression = false
            var compressionUseless = false
            var lastCheckpoint = TimeSource.Monotonic.markNow()
            try {
                while (true) {
                    val replyNodeId = target.nodeId
                    val freshReply = afterCompression
                    val (request, hooks) = requestFactory.createAgent(
                        turn = turn,
                        messages = target.history,
                        processingStatus = session.processingStatus,
                        takePendingParts = session.inbox::takeNotices,
                        freshReply = target.fresh,
                        sequenceInstruction = if (duplex != null) DuplexStep.INSTRUCTION else if (sequence) options.instruction() else "",
                        protectedHistoryFrom = duplex?.resumeAfterToolMessageId,
                        pauseAfterTools = pause@{ message ->
                            // This hook runs only after every tool in the current model-issued
                            // batch has a result. Never send half a call batch or replay a tool.
                            if (duplex != null && duplex.hasIncomingInput(
                                    session.duplexUnread.value, session.state.value.currentMessages)) {
                                duplex.yieldedToolMessageId = message.id
                                return@pause true
                            }
                            if (!canCompress || compressionUseless) return@pause false
                            // 同一条回复只试一次，压缩失败后接着它写时不再重试
                            if (message.id == session.autoCompressedReplyId) return@pause false
                            if (!reachesAutoCompressThreshold(turn.model, message.contextTokens())) return@pause false
                            if (freshReply && (message.stepCount ?: 0) <= 1) {
                                compressionUseless = true
                                return@pause false
                            }
                            true
                        },
                    )
                    finishReason = null
                    runAgent(request, hooks).flowOn(Dispatchers.IO).collect { event ->
                        when (event) {
                            is AgentEvent.MessageUpdated -> {
                                // 生成过程中只有网络重试的提示会留着，收到新内容说明重试已经成功
                                session.processingStatus.value = null
                                val preview = when {
                                    duplex != null -> previewDuplexMessage(event.message)
                                    sequence -> event.message.sequenceParts(options.maxBubbles, true).first
                                    else -> event.message
                                }
                                // Update the same node in place, even if a newer user message
                                // was appended before the first visible delta. This is a UI snapshot,
                                // not an insertion into the agent's immutable request history.
                                if (preview != null) {
                                    session.update { latest ->
                                        if (duplex != null) latest.upsertDuplexReply(replyNodeId, anchorNodeId, preview)
                                        else latest.upsertMessage(replyNodeId, preview)
                                    }
                                    session.replyMessageId.value = preview.id
                                    appEventBus.tryEmit(AppEvent.ChatGenerationUpdate(conversationId, preview, senderName))
                                } else if (duplex != null) {
                                    session.update { it.removeDuplexPreview(replyNodeId, event.message.id) }
                                    session.replyMessageId.value = null
                                }
                                // 平时等这一轮结束才落库，中途进程崩溃或被杀时整轮的操作都没了 (#2377)。
                                // 工具执行完是完整的一步，只在这里存，不会把生成到一半的内容写进库
                                if (event.message.endsWithExecutedTool() &&
                                    lastCheckpoint.elapsedNow() >= TurnCheckpointInterval
                                ) {
                                    lastCheckpoint = TimeSource.Monotonic.markNow()
                                    saveTurnCheckpoint(session)
                                }
                            }

                            is AgentEvent.Retrying -> {
                                logRetry(event.attempt)
                                session.processingStatus.value = retryStatus(event.attempt)
                            }

                            is AgentEvent.Finished -> {
                                Log.i(TAG, "runTurn: finished (${event.reason})")
                                finishReason = event.reason
                                val liveRp = session.state.value.config?.rp?.takeIf { it.enabled && turn.rp.enabled } ?: RpConfig()
                                if (duplex != null && event.reason == AgentFinishReason.Completed) {
                                    val delivery = parseDuplexMessage(event.message)
                                    duplex.next = delivery.next
                                    delivery.message?.let { message ->
                                        val completed = RpMvu.complete(liveRp, message)
                                        session.update { it.upsertDuplexReply(replyNodeId, anchorNodeId, completed) }
                                        session.replyMessageId.value = completed.id
                                        session.flush()
                                        session.tavernCompletedReplyId = completed.id
                                        dispatchTavernEvent(session, TavernRuntime.MESSAGE_RECEIVED, completed.id)
                                        appEventBus.tryEmit(AppEvent.ChatGenerationUpdate(conversationId, completed, senderName))
                                    } ?: run {
                                        session.update { it.removeDuplexPreview(replyNodeId, event.message.id) }
                                        session.replyMessageId.value = null
                                    }
                                } else if (sequence && event.reason == AgentFinishReason.Completed) {
                                    deliverSequence(session, replyNodeId, RpMvu.complete(liveRp, event.message), options)
                                } else if (sequence || duplex != null) {
                                    // Never move an approval node below already-sent user messages.
                                    // Approval resumption targets its original node explicitly.
                                    session.update { latest ->
                                        if (duplex != null) {
                                            val visible = if (event.reason == AgentFinishReason.Paused &&
                                                duplex.yieldedToolMessageId != null
                                            ) parseDuplexMessage(event.message).message
                                            else previewDuplexMessage(event.message)
                                            visible?.let {
                                                latest.upsertDuplexReply(replyNodeId, anchorNodeId, it)
                                            } ?: latest.removeDuplexPreview(replyNodeId, event.message.id)
                                        } else latest.upsertMessage(replyNodeId, event.message)
                                    }
                                } else if (event.reason == AgentFinishReason.Completed) {
                                    val completed = RpMvu.complete(liveRp, event.message.withoutBubbleEnvelope())
                                    session.update { it.upsertMessage(replyNodeId, completed) }
                                    if (liveRp.enabled) {
                                        session.tavernCompletedReplyId = completed.id
                                        session.flush()
                                        dispatchTavernEvent(session, TavernRuntime.MESSAGE_RECEIVED, completed.id)
                                    }
                                }
                            }
                        }
                    }
                    if (finishReason != AgentFinishReason.Paused || duplex?.yieldedToolMessageId != null) break

                    afterCompression = compressMidTurn(session)
                    // 压缩成功：检查点在末尾，新开一条回复；失败：接着刚才那条回复写
                    target = replyTargetOf(session.state.value, regenerateNodeId = null)
                    session.replyMessageId.value = target.continuedMessageId
                }
            } finally {
                withContext(NonCancellable) {
                    session.processingStatus.value = null
                    // 可能被取消了，或者意外结束，兜底保存
                    val finished = session.finishGeneration()
                    // 生成结束：取消 Live Update 通知，后台时发送完成通知
                    appEventBus.emit(
                        AppEvent.ChatGenerationEnded(
                            conversationId = conversationId,
                            senderName = senderName,
                            contentPreview = finished.currentMessages.lastOrNull()
                                ?.toText()?.take(50)?.trim() ?: "",
                        )
                    )
                }
            }

            val reason = checkNotNull(finishReason)
            if (duplex == null && reason == AgentFinishReason.Completed) {
                // Normal-mode fallback (including approval resumption) acknowledges only
                // the user IDs in its actual immutable snapshot, never the tail that came later.
                session.duplexUnread.update { it - observedUserIds }
                session.duplexInputKnown.update { it - observedUserIds }
            }
            // 等待审批时这一轮还没结束，标题、建议和记忆整理等审批之后再做
            if (duplex == null && reason !is AgentFinishReason.AwaitingApproval) {
                sessionManager.launchWithSession(conversationId) { generateTitle(conversationId) }
                sessionManager.launchWithSession(conversationId) { generateSuggestion(conversationId) }
                if (turn.assistant.enableMemory) memoryConsolidationScheduler.onTurnFinished(session.state.value)
            }
            return TurnResult.Finished(reason)
        } catch (e: CancellationException) {
            appEventBus.tryEmit(AppEvent.ChatGenerationEnded(conversationId, senderName, null))
            throw e
        } catch (e: InvalidMcpServerNamesException) {
            session.inbox.pause()
            addError(
                error = IllegalStateException(
                    context.getString(R.string.error_mcp_invalid_server_name, e.names.joinToString(", "))
                ),
                conversationId = conversationId,
            )
            return TurnResult.Failed
        } catch (e: Exception) {
            // 兜底取消 Live Update 通知（生成开始前失败时上面的 finally 不会执行）
            appEventBus.tryEmit(AppEvent.ChatGenerationEnded(conversationId, senderName, null))
            session.inbox.pause()
            e.printStackTrace()
            addError(e, conversationId, title = context.getString(R.string.error_title_generation))
            Logging.log(TAG, "runTurn: $e")
            Logging.log(TAG, e.stackTraceToString())
            return TurnResult.Failed
        } catch (e: OutOfMemoryError) {
            // 组装请求体时一次性分配上百 MB（多张大图的 base64）会 OOM。它不是 Exception，
            // 不接住就只会落到 AppScope 打日志，界面看不到任何错误 (#2365)。
            // 抛出后那块大分配已随栈展开释放，可以继续运行
            appEventBus.tryEmit(AppEvent.ChatGenerationEnded(conversationId, senderName, null))
            session.inbox.pause()
            Log.e(TAG, "runTurn: out of memory", e)
            Logging.log(TAG, "runTurn: $e")
            addError(
                IllegalStateException(
                    "Out of memory while building the request. The conversation likely contains too many " +
                        "or too large images; remove some of them or start a new conversation.",
                    e
                ),
                conversationId,
                title = context.getString(R.string.error_title_generation)
            )
            return TurnResult.Failed
        }
    }

    // 中途落库只是多一层保险，失败了不影响这一轮继续，结束时还会再存一次
    private suspend fun saveTurnCheckpoint(session: ConversationSession) {
        try {
            session.flush()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Failed to save turn checkpoint for ${session.id}", e)
        }
    }

    // 模型不支持工具调用时，搜索和 MCP 工具都不会生效，提醒一下
    private fun warnIfToolsUnavailable(turn: ChatTurnContext, conversationId: Uuid) {
        if (ModelAbility.TOOL in turn.model.abilities) return
        if (shouldUseExternalWebSearch(turn.assistant, turn.model) ||
            mcpManager.getAllAvailableTools(turn.assistant).isNotEmpty()
        ) {
            addError(
                IllegalStateException(context.getString(R.string.tools_warning)),
                conversationId,
                title = context.getString(R.string.error_title_tool_unavailable)
            )
        }
    }

    private fun logRetry(attempt: RetryAttempt) {
        Log.w(
            TAG,
            "Provider connection failed, retrying in ${attempt.delay} (${attempt.retry}/${attempt.maxRetries})",
            attempt.cause,
        )
    }

    private fun retryStatus(attempt: RetryAttempt): String {
        val reason = when (attempt.cause) {
            is UnknownHostException -> R.string.chat_generation_network_unknown_host
            is SocketTimeoutException -> R.string.chat_generation_network_timeout
            is ConnectException, is NoRouteToHostException -> R.string.chat_generation_network_unreachable
            else -> R.string.chat_generation_network_disconnected
        }
        return context.getString(
            R.string.chat_generation_network_retrying,
            context.getString(reason),
            attempt.retry,
            attempt.maxRetries,
        )
    }

    private suspend fun finishInterruptedPendingTools(session: ConversationSession) {
        session.tryUpdate { it.cancelInterruptedTools(session.replyMessageId.value) }
        session.flush()
    }

    // ---- 生成标题 ----

    suspend fun generateTitle(
        conversationId: Uuid,
        force: Boolean = false
    ): Unit = withContext(Dispatchers.IO) {
        withLoadedSession<Unit>(conversationId) { session ->
            val incarnation = session.incarnation
            val conversation = session.state.value
            if (!force && conversation.title.isNotBlank()) return@withLoadedSession

            val settings = settingsStore.awaitLoaded()
            // 关掉自动生成后只跳过对话结束时的自动调用，手动重新生成照常执行
            if (!force && !settings.enableAutoTitle) return@withLoadedSession

            runCatching {
                val title = metaGenerator.generateTitle(settings, conversation)
                // 只写标题这一列：这时可能已经在生成下一轮，不能把还没生成完的内容一起落库。
                // 生成期间会话被删除的话不写入
                session.updateMetadata(
                    transform = { it.copy(title = title) },
                    persist = { conversationRepo.updateTitle(conversationId, title) },
                    expectedIncarnation = incarnation,
                )
            }.onFailure {
                it.printStackTrace()
                addError(
                    error = it,
                    conversationId = conversationId,
                    title = context.getString(R.string.error_title_generate_title),
                    solution = ChatErrorSolution.CheckFastModelSettings,
                )
            }
        }
    }

    // ---- 生成建议 ----

    private suspend fun generateSuggestion(conversationId: Uuid): Unit = withContext(Dispatchers.IO) {
        sessionManager.withSession<Unit>(conversationId) { session ->
            runCatching {
                val settings = settingsStore.awaitLoaded()
                if (!settings.enableSuggestion) return@runCatching

                // 上一轮的建议在这一轮开始时已经清掉了
                ensureInitialized(session)
                val incarnation = session.incarnation
                val suggestions = metaGenerator.generateSuggestions(settings, session.state.value)
                    ?: return@runCatching

                // 只写建议这一列，理由同标题
                session.updateMetadata(
                    transform = { it.copy(chatSuggestions = suggestions) },
                    persist = { conversationRepo.updateChatSuggestions(conversationId, suggestions) },
                    expectedIncarnation = incarnation,
                )
            }.onFailure {
                it.printStackTrace()
            }
        }
    }

    // ---- 压缩对话历史 ----

    /**
     * 开始把上一个检查点之后的消息压缩成摘要检查点，不等它完成。
     *
     * 压缩和生成一样在会话的任务槽里跑：聊天页显示压缩中，切换对话、离开页面都不影响，停止生成可以取消；
     * 失败报告到这个对话的错误里。返回失败只表示没能开始，比如正在生成。
     *
     * [keepRecentMessages] 为 0 时压缩全部消息，请求和上一轮对话前缀一致，缓存命中最好；
     * 大于 0 时最近的这些消息不参与压缩、留在检查点之后，对话已经超出模型上下文、整段发不出去时用来缩小压缩请求。
     */
    suspend fun compressConversation(
        conversationId: Uuid,
        additionalPrompt: String,
        keepRecentMessages: Int = 0,
    ): Result<Unit> = runCatching {
        withLoadedSession(conversationId) { session ->
            synchronized(session) {
                // 生成中的回复还没写完，压缩不到它，检查点也不能插到它前面。
                // 等审批时允许压缩：保留区可以把待审批的工具留在检查点之后
                check(session.getJob() == null) { context.getString(R.string.chat_page_compress_blocked_generating) }
                launchCompressionJob(
                    session = session,
                    additionalPrompt = additionalPrompt,
                    keepRecentMessages = keepRecentMessages,
                    clearSuggestions = true,
                ) { result ->
                    // 停止生成取消的不算失败，addError 会忽略
                    result.onFailure { e ->
                        addError(e, session.id, title = context.getString(R.string.error_title_compress_conversation))
                    }
                }
            }
        }
    }

    suspend fun recompressCheckpoint(conversationId: Uuid, messageId: Uuid): Result<Unit> = runCatching {
        withLoadedSession(conversationId) { session ->
            synchronized(session) {
                check(session.getJob() == null) { context.getString(R.string.chat_page_compress_blocked_generating) }
                launchCompressionJob(session, "", 0, false, retryMessageId = messageId) { result ->
                    result.onFailure {
                        addError(it, session.id, title = context.getString(R.string.error_title_compress_conversation))
                    }
                }
            }
        }
    }

    private suspend fun replaceCompressionCheckpoint(session: ConversationSession, messageId: Uuid) {
        val incarnation = session.incarnation
        val conversation = session.state.value
        val nodes = conversation.messageNodes
        val index = nodes.indexOfFirst { it.currentMessage.id == messageId && it.currentMessage.isContextCheckpoint }
        check(index >= 0) { context.getString(R.string.chat_page_compress_conversation_changed) }
        check(nodes.drop(index + 1).none { it.currentMessage.isContextCheckpoint }) {
            context.getString(R.string.chat_page_compress_use_latest)
        }
        val previous = nodes.take(index).indexOfLast { it.currentMessage.isContextCheckpoint }
        check(index > previous + 1) { context.getString(R.string.chat_page_compress_nothing_to_compress) }
        check(nodes.subList(previous + 1, index).none { node ->
            node.currentMessage.getTools().any { it.isPending || it.canResumeExecution }
        }) { context.getString(R.string.chat_page_compress_handle_pending_tools) }
        // Take on the original node list BEFORE request assembly drops history preceding the previous checkpoint.
        val source = conversation.currentMessages.compressionSource(index)
        val turn = requestFactory.createContext(settingsStore.awaitLoaded(), conversation, sourceMessages = source)
        val summary = requestFactory.generateCompressionSummary(
            turn = turn,
            messages = source,
            rebuildFromOriginals = true,
            compressPrompt = buildCompressPrompt(
                additionalPrompt = "",
                locale = Locale.getDefault().displayName,
                // Old checkpoints have no origin flag; an actual assistant continuation is evidence.
                midTurn = nodes.getOrNull(index + 1)?.role == MessageRole.ASSISTANT,
            ),
        )
        session.commitCompression(incarnation) { latest ->
            check(latest.messageNodes.take(index + 1) == nodes.take(index + 1) &&
                latest.messageNodes.drop(index + 1).none { it.currentMessage.isContextCheckpoint } &&
                latest.config == conversation.config && latest.assistantId == conversation.assistantId &&
                latest.customSystemPrompt == conversation.customSystemPrompt &&
                latest.modeInjectionIds == conversation.modeInjectionIds && latest.lorebookIds == conversation.lorebookIds &&
                latest.workspaceCwd == conversation.workspaceCwd &&
                settingsStore.settingsFlow.value.getAssistantOf(latest) == turn.assistant &&
                settingsStore.settingsFlow.value.getChatModelOf(latest) == turn.model
            ) { context.getString(R.string.chat_page_compress_conversation_changed) }
            val target = latest.messageNodes[index]
            val replacement = target.currentMessage.copy(parts = listOf(UIMessagePart.Text(summary)), translation = null)
            latest.copy(messageNodes = latest.messageNodes.toMutableList().also { result ->
                result[index] = target.copy(messages = target.messages.toMutableList().also {
                    it[target.selectIndex] = replacement
                })
            })
        }
    }

    /**
     * 回复结束后上下文占用达到设置的比例时开一个任务自动压缩，返回这个任务；不需要压缩时返回 null。
     * 上一轮失败或被停止时队列是暂停的，这时不压缩，等用户恢复队列、下一轮结束后再看。
     */
    private fun launchAutoCompressIfNeeded(session: ConversationSession): Job? {
        synchronized(session) {
            val settings = settingsStore.settingsFlow.value
            if (!settings.enableAutoCompress || !session.isInitialized) return null
            if (!session.canStartNextTurn || session.inbox.state.value.paused || session.duplexUnread.value.isNotEmpty()) return null
            val conversation = session.state.value
            val reply = conversation.currentMessages.lastOrNull { it.role == MessageRole.ASSISTANT } ?: return null
            if (reply.id == session.autoCompressedReplyId) return null
            // 已经压缩过的话检查点在回复之后，这里取到的是 null
            val model = settings.getChatModelOf(conversation) ?: return null
            if (!reachesAutoCompressThreshold(model, conversation.lastContextTokens())) return null

            session.autoCompressedReplyId = reply.id
            return launchCompressionJob(
                session = session,
                additionalPrompt = "",
                keepRecentMessages = 0,
                // 建议是这一轮刚生成的，自动压缩不清掉
                clearSuggestions = false,
            ) { result ->
                result.onFailure { e ->
                    Log.w(TAG, "Auto compression failed", e)
                    // 这一轮的回复已经完成，压缩失败不暂停队列；取消时 addError 会忽略
                    addError(e, session.id, title = context.getString(R.string.error_title_auto_compress))
                }
            }
        }
    }

    /**
     * 开一个压缩任务占住任务槽，调用方须持有会话锁并确认槽是空的。
     *
     * 和生成共用任务槽：期间界面显示加载中，新消息照常排队、压缩完再发，停止生成能取消它，
     * 重新生成会取消它，审批会排在它后面。[onResult] 恰好调用一次，取消时收到 CancellationException。
     * 失败只交给 [onResult]，任务本身正常结束，免得被当成生成失败暂停收件箱。
     */
    private fun launchCompressionJob(
        session: ConversationSession,
        additionalPrompt: String,
        keepRecentMessages: Int,
        clearSuggestions: Boolean,
        retryMessageId: Uuid? = null,
        onResult: (Result<Unit>) -> Unit,
    ): Job {
        // 成功回调之后、任务结束之前被取消的话完成回调还会再报一次取消，只认第一次
        val delivered = AtomicBoolean(false)
        val deliver = { result: Result<Unit> -> if (delivered.compareAndSet(false, true)) onResult(result) }
        val job = launchGenerationJob(conversationId = session.id, activity = SessionActivity.Compressing) {
            session.processingStatus.value = context.getString(R.string.chat_page_compressing)
            try {
                if (retryMessageId != null) {
                    replaceCompressionCheckpoint(session, retryMessageId)
                } else {
                    insertCompressionCheckpoint(session, additionalPrompt, keepRecentMessages, clearSuggestions)
                }
                deliver(Result.success(Unit))
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                deliver(Result.failure(e))
            } finally {
                session.processingStatus.value = null
            }
        }
        // 包括任务还没进入函数体就被取消的情况
        job.invokeOnCompletion { cause -> if (cause != null) deliver(Result.failure(cause)) }
        session.setJob(job, activity = SessionActivity.Compressing)
        return job
    }

    private fun reachesAutoCompressThreshold(model: Model, contextTokens: Int?): Boolean {
        val settings = settingsStore.settingsFlow.value
        if (!settings.enableAutoCompress || contextTokens == null || model.contextLength <= 0) return false
        return contextTokens >= model.contextLength * settings.autoCompressThreshold
    }

    /**
     * 一轮回复的中途压缩上下文：这时回复里的工具都已经执行完，把到它为止的全部消息压成检查点。
     * 在生成任务里直接做，任务槽和前台服务一直占着，停止生成同样能取消。
     *
     * @return 是否压缩成功；失败时报告错误，这一轮照常继续
     */
    private suspend fun compressMidTurn(session: ConversationSession): Boolean {
        val reply = session.state.value.currentMessages.lastOrNull { it.role == MessageRole.ASSISTANT }
        session.autoCompressedReplyId = reply?.id
        // 压缩前把已经生成的内容存下来
        session.finishGeneration()
        session.setActivity(SessionActivity.Compressing)
        session.processingStatus.value = context.getString(R.string.chat_page_compressing)
        return try {
            insertCompressionCheckpoint(
                session = session,
                additionalPrompt = "",
                keepRecentMessages = 0,
                clearSuggestions = false,
                midTurn = true,
            )
            true
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            Log.w(TAG, "Mid-turn compression failed", e)
            addError(e, session.id, title = context.getString(R.string.error_title_auto_compress))
            false
        } finally {
            session.processingStatus.value = null
            // 被取消时任务槽可能已经换成别的任务，不能改它的状态
            if (currentCoroutineContext().isActive) session.setActivity(SessionActivity.Generating)
        }
    }

    /**
     * 把上一个检查点之后、最近 [keepRecentMessages] 条之前的消息压缩成摘要检查点。
     * 只在占着任务槽的任务里调用：期间别的生成开始时会先取消它，提交时不用再检查是否在生成。
     */
    private suspend fun insertCompressionCheckpoint(
        session: ConversationSession,
        additionalPrompt: String,
        keepRecentMessages: Int,
        clearSuggestions: Boolean,
        midTurn: Boolean = false,
    ) {
        val incarnation = session.incarnation
        val conversation = session.state.value
        val nodes = conversation.messageNodes
        val checkpointIndex = nodes.indexOfLast { it.currentMessage.isContextCheckpoint }
        // 压缩范围是 (checkpointIndex, endIndex)，之后的节点原样保留
        val endIndex = nodes.size - keepRecentMessages.coerceAtLeast(0)
        // 上一个检查点之后没有可压缩的消息
        if (endIndex <= checkpointIndex + 1) {
            throw IllegalStateException(
                context.getString(
                    if (keepRecentMessages > 0) {
                        R.string.chat_page_compress_not_enough_messages
                    } else {
                        R.string.chat_page_compress_nothing_to_compress
                    }
                )
            )
        }
        // 未完成的工具调用没有结果，请求会被服务端拒绝；压到检查点之前也再不会执行。
        // 保留区里的不发给压缩请求，压缩后照常留在检查点之后，不用检查
        check(nodes.subList(checkpointIndex + 1, endIndex).none { node ->
            node.currentMessage.getTools().any { it.isPending || it.canResumeExecution }
        }) { context.getString(R.string.chat_page_compress_handle_pending_tools) }

        // 必须和对话用同一个模型、同一套请求组装，才能命中提示词缓存
        val turn = requestFactory.createContext(settingsStore.awaitLoaded(), conversation)
        val summary = requestFactory.generateCompressionSummary(
            turn = turn,
            messages = conversation.currentMessages.compressionSource(endIndex),
            compressPrompt = buildCompressPrompt(
                additionalPrompt = additionalPrompt,
                locale = Locale.getDefault().displayName,
                midTurn = midTurn,
            ),
        )

        // 原消息原样保留，摘要插在压缩范围的最后一条消息之后。摘要生成期间对话可能已变化，
        // 因此按节点定位插入到最新状态。
        session.commitCompression(incarnation) { latest ->
            check(latest.messageNodes == nodes && latest.config == conversation.config &&
                latest.assistantId == conversation.assistantId && latest.customSystemPrompt == conversation.customSystemPrompt &&
                latest.modeInjectionIds == conversation.modeInjectionIds && latest.lorebookIds == conversation.lorebookIds &&
                latest.workspaceCwd == conversation.workspaceCwd &&
                settingsStore.settingsFlow.value.getAssistantOf(latest) == turn.assistant &&
                settingsStore.settingsFlow.value.getChatModelOf(latest) == turn.model
            ) { context.getString(R.string.chat_page_compress_conversation_changed) }
            val updated = latest.insertContextCheckpoint(
                afterNodeId = nodes[endIndex - 1].id,
                summary = summary,
            ) ?: throw IllegalStateException(
                context.getString(R.string.chat_page_compress_conversation_changed)
            )
            if (clearSuggestions) updated.copy(chatSuggestions = emptyList()) else updated
        }
    }

    // ---- 聊天页配置 ----

    /**
     * 聊天页对助手的修改：会话持有的字段只改当前会话，其余写回助手设置。
     *
     * @param update 接收会话视角下的助手，返回修改后的助手
     */
    suspend fun updateChatAssistant(conversationId: Uuid, update: (Assistant) -> Assistant) {
        withLoadedSession(conversationId) { session ->
            val settings = settingsStore.awaitLoaded()
            val conversation = session.state.value
            val stored = settings.getStoredAssistantOf(conversation)
            val updated = update(settings.getAssistantOf(conversation))
            val assistant = updated.withoutConversationFields(conversation, stored)
            session.updateMetadata(
                transform = { it.withAssistantUpdate(updated, settings) },
                persist = conversationRepo::updateConversationConfig,
            )
            if (assistant != stored) {
                settingsStore.update { latest ->
                    latest.copy(assistants = latest.assistants.map { if (it.id == assistant.id) assistant else it })
                }
            }
        }
    }

    /**
     * 切换搜索方式，传 null 的一项保持不变。
     * 模型内置搜索在会话开始前是模型自身的开关，开始后固定在会话上。
     */
    suspend fun updateChatSearch(
        conversationId: Uuid,
        enableWebSearch: Boolean? = null,
        builtInSearch: Boolean? = null,
    ) {
        withLoadedSession(conversationId) { session ->
            val conversation = session.state.value
            if (conversation.config != null) {
                session.updateMetadata(
                    transform = {
                        it.copy(
                            config = it.config?.let { config ->
                                config.copy(
                                    enableWebSearch = enableWebSearch ?: config.enableWebSearch,
                                    builtInSearch = builtInSearch ?: config.builtInSearch,
                                )
                            }
                        )
                    },
                    persist = conversationRepo::updateConversationConfig,
                )
                return@withLoadedSession
            }
            settingsStore.update { settings ->
                val assistant = settings.getAssistantOf(conversation)
                val model = settings.getChatModelOf(conversation)
                settings.copy(
                    assistants = if (enableWebSearch == null) {
                        settings.assistants
                    } else {
                        settings.assistants.map {
                            if (it.id == assistant.id) it.copy(enableWebSearch = enableWebSearch) else it
                        }
                    },
                    providers = if (builtInSearch == null || model == null) {
                        settings.providers
                    } else {
                        settings.providers.map { provider ->
                            provider.editModel(
                                model.copy(
                                    tools = if (builtInSearch) {
                                        model.tools + BuiltInTools.Search
                                    } else {
                                        model.tools - BuiltInTools.Search
                                    }
                                )
                            )
                        }
                    },
                )
            }
        }
    }

    // 工作目录和配置一起按列落库；还没落过库的新会话先留在内存里，发出第一条消息时一起写入
    suspend fun updateWorkspaceCwd(conversationId: Uuid, workspaceCwd: String?) {
        withLoadedSession(conversationId) { session ->
            session.updateMetadata(
                transform = { it.copy(workspaceCwd = workspaceCwd) },
                persist = conversationRepo::updateConversationConfig,
            )
        }
    }

    suspend fun startStory(sourceId: Uuid, rp: RpConfig): Conversation {
        require(rp.enabled && rp.card != null)
        val source = withLoadedSession(sourceId) { it.state.value }
        val settings = settingsStore.awaitLoaded()
        val base = Conversation.ofId(Uuid.random(), source.assistantId, newConversation = true)
            .bindConfig(settings)
        val snapshot = checkNotNull(source.config ?: base.config)
        val story = base.copy(
            title = rp.profile.character,
            folderId = source.folderId,
            config = snapshot.copy(rp = RpConfig(), storyFork = null, rpOpeningConsumed = false, wasStory = true),
        ).withRpConfig(rp.resetTavernState())
        val persisted = conversationStore.prepareWrite()(story)
        conversationRepo.insertConversation(persisted)
        return persisted
    }

    suspend fun updateConversationRp(conversationId: Uuid, rp: RpConfig) {
        val preset = rp.preset
        require(!rp.enabled || preset == null || preset.orders.any { it.id == preset.selectedOrder }) {
            "请先导入预设并选择顺序方案"
        }
        withLoadedSession(conversationId) { session ->
            val settings = settingsStore.awaitLoaded()
            if (rp.enabled) {
                me.rerere.rikkahub.data.ai.WeeklyDream(context).stop(conversationId)
                me.rerere.rikkahub.service.background.BackgroundTasks.get(context).cancelConversation(conversationId.toString())
            }
            session.tavernEventMutex.withLock {
                session.update { latest ->
                    val safe = rp.tavernMigrate(latest.config?.rp, latest.currentMessages)
                    latest.bindConfig(settings).withRpDraft(safe, settings.getAssistantOf(latest).presetMessages)
                }
                session.flush()
                dispatchTavernEventLocked(session, TavernRuntime.INIT)
            }
        }
    }

    suspend fun previewConversationRp(conversationId: Uuid, rp: RpConfig) =
        withLoadedSession(conversationId) { session ->
            requestFactory.previewRp(settingsStore.awaitLoaded(), session.state.value, rp)
        }

    suspend fun updateConversationSystemPrompt(conversationId: Uuid, systemPrompt: String?) {
        updateColumn(
            conversationId = conversationId,
            transform = { it.copy(customSystemPrompt = systemPrompt) },
            persist = { conversationRepo.updateCustomSystemPrompt(conversationId, systemPrompt) },
        )
    }

    suspend fun updateTitle(conversationId: Uuid, title: String) {
        updateColumn(
            conversationId = conversationId,
            transform = { it.copy(title = title) },
            persist = { conversationRepo.updateTitle(conversationId, title) },
        )
    }

    /**
     * 用户在聊天页改的单列字段：已落库的会话只写这一列，生成中也不会顺带写入还没生成完的回复；
     * 还没落过库的新会话整份落库，留下记录（没有内容的新会话仍然不写）。
     */
    private suspend fun updateColumn(
        conversationId: Uuid,
        transform: (Conversation) -> Conversation,
        persist: suspend () -> Unit,
    ) {
        withLoadedSession(conversationId) { session ->
            session.updateMetadata(transform, persist = { persist() })
            if (!session.existsInDatabase) session.flush()
        }
    }

    // ---- 会话元数据 ----

    private suspend fun updateConversationMetadata(
        conversationId: Uuid,
        transform: (Conversation) -> Conversation,
        persist: suspend (Conversation) -> Unit,
    ) {
        withLoadedSession(conversationId, createIfMissing = false) { session ->
            session.updateMetadata(transform, persist)
        }
    }

    suspend fun toggleConversationPinned(conversationId: Uuid) {
        updateConversationMetadata(
            conversationId = conversationId,
            transform = { it.copy(isPinned = !it.isPinned) },
            persist = { conversationRepo.updatePinStatus(conversationId, it.isPinned) },
        )
    }

    suspend fun moveConversationToAssistant(conversationId: Uuid, assistantId: Uuid) {
        updateConversationMetadata(
            conversationId = conversationId,
            // 文件夹属于助手，移动后清除原助手的文件夹归属。
            transform = { it.copy(assistantId = assistantId, folderId = null) },
            persist = { conversationRepo.updateConversationAssistant(conversationId, it.assistantId) },
        )
    }

    /**
     * 移动会话到文件夹（folderId 为 null 表示移出到未归类）。
     * 有 session 的会话先改内存，免得之后整份落库时写回旧的文件夹；没有的只改这一列，不必加载整个会话。
     */
    suspend fun moveConversationToFolder(conversationId: Uuid, folderId: Uuid?) {
        if (sessionManager.get(conversationId) == null) {
            conversationRepo.updateConversationFolderId(conversationId, folderId)
            // 写库期间页面可能刚好打开了这个会话，加载时读到的可能是旧值，再同步一次内存
            if (sessionManager.get(conversationId) == null) return
        }
        updateConversationMetadata(
            conversationId = conversationId,
            transform = { it.copy(folderId = folderId) },
            persist = { conversationRepo.updateConversationFolderId(conversationId, folderId) },
        )
    }

    /**
     * 还没开始的新会话跟随抽屉里选中的文件夹，首次落库时归入；已经落库的会话不受影响，移动走 [moveConversationToFolder]。
     */
    suspend fun updateDraftConversationFolder(conversationId: Uuid, folderId: Uuid?) {
        val folder = folderId?.let { folderRepository.getFolderById(it) }
        withLoadedSession(conversationId) { session ->
            session.updateDraft { latest ->
                // 文件夹属于助手：已被删除或不属于会话的助手时不归入
                val target = folder?.takeIf { it.assistantId == latest.assistantId }?.id
                if (latest.folderId == target) latest else latest.copy(folderId = target)
            }
        }
    }

    /**
     * 文件夹内是否存在正在生成回复的会话。
     * 仅活跃 session 可能在生成；内存态 folderId 为权威（移动会先同步内存态）。
     */
    fun hasGeneratingConversationInFolder(folderId: Uuid): Boolean {
        return sessionManager.snapshot().any { it.isGenerating && it.state.value.folderId == folderId }
    }

    /**
     * 删除文件夹（folder_id 归属会被清空，会话本身保留）。
     * 已加载的会话先改内存再删库，之后落库不会写回已删除的文件夹。
     */
    suspend fun deleteFolder(folderId: Uuid) {
        sessionManager.snapshot()
            .filter { it.isInitialized && it.state.value.folderId == folderId }
            .forEach { session ->
                // 这一列由下面删文件夹时统一清空，这里只改内存，不让会话因此变成有未落库的修改
                session.updateMetadata(
                    transform = { if (it.folderId == folderId) it.copy(folderId = null) else it },
                    persist = {},
                )
            }
        folderRepository.deleteFolder(folderId)
    }

    // ---- 删除会话 ----

    /**
     * 删除会话：停掉生成后在会话的写锁内删库，内存换成一个还没落过库的新会话。
     * 还停在这个会话上的页面看到的是空会话，之后再发消息会新建记录，不会写回已删除的那条。
     */
    suspend fun deleteConversation(conversationId: Uuid) {
        composerDraftStore.discard(conversationId)
        me.rerere.rikkahub.data.ai.WeeklyDream(context).stop(conversationId)
        me.rerere.rikkahub.service.background.BackgroundTasks.get(context).cancelConversation(conversationId.toString())
        val session = sessionManager.getOrCreate(conversationId)
        discardQueuedMessages(session)
        session.replace(newConversation(conversationId), existsInDatabase = false) { previous ->
            conversationRepo.getConversationById(conversationId)?.let { conversationRepo.deleteConversation(it) }
            // 数据库那份不知道只在内存里出现过的附件
            previous?.let { filesManager.deleteChatFiles(it.files) }
        }
        // Close the approval race between initial revocation and replace's durable deletion.
        me.rerere.rikkahub.service.background.BackgroundTasks.get(context).cancelConversation(conversationId.toString())
        withContext(Dispatchers.IO) { digestIndex.forget(conversationId) }
        sessionManager.removeIfIdle(session)
        // 后台命令随会话一起终止, 撤销删除也不会恢复; 终止要等宽限期, 不阻塞删除
        appScope.launch { backgroundShellManager.killConversation(conversationId) }
    }

    suspend fun deleteConversationsOfAssistant(assistantId: Uuid) {
        val persisted = conversationRepo.getConversationsOfAssistant(assistantId).first().map { it.id }
        val loaded = sessionManager.snapshot()
            .filter { it.isInitialized && it.state.value.assistantId == assistantId }
            .map { it.id }
        (persisted + loaded).distinct().forEach { deleteConversation(it) }
    }

    private fun discardQueuedMessages(session: ConversationSession) {
        session.inbox.pause()
        session.inbox.state.value.messages.forEach { queued ->
            (session.inbox.remove(queued.id) as? QueuedMessage)?.let(::cleanupQueuedAttachments)
        }
        session.inbox.takeNotices()
    }

    // ---- 翻译消息 ----

    fun translateMessage(
        conversationId: Uuid,
        message: UIMessage,
        targetLanguage: Locale
    ) {
        appScope.launch(Dispatchers.IO) {
            sessionManager.withSession<Unit>(conversationId) { session ->
                try {
                    ensureInitialized(session)
                    val settings = settingsStore.awaitLoaded()

                    val messageText = message.parts.filterIsInstance<UIMessagePart.Text>()
                        .joinToString("\n\n") { it.text }
                        .trim()

                    if (messageText.isBlank()) return@withSession

                    // Set loading state for translation
                    val loadingText = context.getString(R.string.translating)
                    session.update { it.withTranslation(message.id, loadingText) }

                    translationHandler.translateText(
                        settings = settings,
                        sourceText = messageText,
                        targetLanguage = targetLanguage
                    ) { translatedText ->
                        // Update translation field in real-time
                        session.update { it.withTranslation(message.id, translatedText) }
                    }.collect { /* Final translation already handled in onStreamUpdate */ }

                    session.flush()
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    // Clear translation field on error
                    if (session.isInitialized) session.update { it.withTranslation(message.id, null) }
                    addError(e, conversationId, title = context.getString(R.string.error_title_translate_message))
                }
            }
        }
    }

    suspend fun clearTranslationField(conversationId: Uuid, messageId: Uuid) {
        mutate(conversationId) { it.withTranslation(messageId, null) }
    }

    // ---- 消息操作 ----

    suspend fun editMessage(
        conversationId: Uuid,
        messageId: Uuid,
        parts: List<UIMessagePart>
    ) {
        if (parts.isEmptyInputMessage()) return
        val settings = settingsStore.awaitLoaded()

        withLoadedSession(conversationId) { session ->
            session.tavernEventMutex.withLock {
                val before = session.state.value
                val node = before.getMessageNodeByMessageId(messageId)
                val changed = session.update { conversation ->
                    conversation.editMessage(messageId, parts.replaceUserRegexes(settings.getStoredAssistantOf(conversation)))
                }
                session.flush()
                val edited = node?.let { original -> changed.messageNodes.firstOrNull { it.id == original.id }?.currentMessage }
                if (node != null && edited != null && edited.id != node.currentMessage.id) {
                    dispatchTavernEventLocked(session, TavernRuntime.MESSAGE_EDITED, edited.id)
                }
            }
            dispatchInbox(conversationId)
        }
    }

    suspend fun saveStoryDraft(
        conversationId: Uuid,
        node: me.rerere.rikkahub.data.model.MessageNode,
        text: String,
        sources: List<Uuid>,
    ) {
        mutate(conversationId) { it.saveStoryDraft(node, text, sources) }
    }

    suspend fun forkConversationAtMessage(
        conversationId: Uuid,
        messageId: Uuid
    ): Conversation {
        val source = withLoadedSession(conversationId) { it.state.value }
        val existingTitles = conversationRepo.getTitlesOfAssistant(source.assistantId)
        val fork = source.fork(messageId, existingTitles, copyFile = ::copyChatFile)
            ?: throw NotFoundException("Message not found")
        // 新会话直接落库，打开时再从数据库加载
        val safeFork = fork.config?.let { config ->
            fork.copy(config = config.copy(rp = config.rp.tavernFork(fork.currentMessages)))
        } ?: fork
        val forkConversation = conversationStore.prepareWrite()(safeFork)
        conversationRepo.insertConversation(forkConversation)
        memoryConsolidationScheduler.onConversationForked(forkConversation)
        return forkConversation
    }

    private fun copyChatFile(url: String): String =
        filesManager.createChatFilesByContents(listOf(url.toUri())).firstOrNull()?.toString() ?: url

    suspend fun selectMessageNode(
        conversationId: Uuid,
        nodeId: Uuid,
        selectIndex: Int
    ) {
        withLoadedSession(conversationId) { session ->
            session.tavernEventMutex.withLock {
                val before = session.state.value
                val targetNode = before.messageNodes.firstOrNull { it.id == nodeId }
                    ?: throw NotFoundException("Message node not found")
                if (selectIndex !in targetNode.messages.indices) throw BadRequestException("Invalid selectIndex")
                if (targetNode.selectIndex != selectIndex) {
                    val changed = session.update { conversation ->
                        val live = conversation.messageNodes.firstOrNull { it.id == nodeId }
                            ?: throw NotFoundException("Message node not found")
                        if (selectIndex !in live.messages.indices) throw BadRequestException("Invalid selectIndex")
                        conversation.selectBranch(nodeId, selectIndex)
                    }
                    session.flush()
                    changed.messageNodes.firstOrNull { it.id == nodeId }?.currentMessage?.let {
                        dispatchTavernEventLocked(session, TavernRuntime.MESSAGE_SWIPED, it.id)
                    }
                }
            }
            dispatchInbox(conversationId)
        }
    }

    // 收藏记录在单独的表里，节点上的标记只用于显示，不需要落库
    suspend fun setNodeFavorite(conversationId: Uuid, nodeId: Uuid, favorite: Boolean) {
        val session = sessionManager.get(conversationId)?.takeIf { it.isInitialized } ?: return
        session.updateMetadata(transform = { it.withNodeFavorite(nodeId, favorite) }, persist = {})
    }

    suspend fun cleanupHistory(
        conversationId: Uuid,
        kind: me.rerere.rikkahub.data.model.HistoryCleanupKind,
    ): Int = withLoadedSession(conversationId, createIfMissing = false) { session ->
        ProactiveScheduler.input(conversationId)
        session.cleanupHistory(kind)
    }

    suspend fun deleteMessage(
        conversationId: Uuid,
        messageId: Uuid,
        failIfMissing: Boolean = true,
    ) {
        withLoadedSession(conversationId) { session ->
            session.tavernEventMutex.withLock {
                val before = session.state.value
                val index = before.config?.rp?.tavernHistory(before.currentMessages)?.messages
                    ?.indexOfFirst { it.id == messageId.toString() } ?: -1
                session.update { conversation ->
                    conversation.deleteMessage(messageId)
                        ?: if (failIfMissing) throw NotFoundException("Message not found") else conversation
                }
                session.flush()
                if (index >= 0) dispatchTavernEventLocked(
                    session, TavernRuntime.MESSAGE_DELETED, args = JsonArray(listOf(JsonPrimitive(index))),
                )
            }
            dispatchInbox(conversationId)
        }
    }

    suspend fun deleteMessage(
        conversationId: Uuid,
        message: UIMessage,
    ) {
        deleteMessage(conversationId, message.id, failIfMissing = false)
    }

    // 停止当前会话生成任务（不清理会话缓存）
    suspend fun stopGeneration(conversationId: Uuid) {
        ProactiveScheduler.input(conversationId)
        val session = sessionManager.get(conversationId) ?: return
        val jobs = synchronized(session) {
            session.inbox.pause()
            session.duplexUnread.value = emptySet()
            session.cancelJobs()
        }
        if (jobs.isEmpty()) return
        jobs.forEach { it.join() }
        if (session.isInitialized) finishInterruptedPendingTools(session)
    }
}

// 一批工具按顺序执行，最后一个有了结果就是都执行完了；模型开始回复后末尾是新内容，不再成立
private fun UIMessage.endsWithExecutedTool(): Boolean =
    (parts.lastOrNull() as? UIMessagePart.Tool)?.isExecuted == true
