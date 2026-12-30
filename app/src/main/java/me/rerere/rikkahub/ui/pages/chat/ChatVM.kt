package me.rerere.rikkahub.ui.pages.chat

import android.app.Application
import android.content.Context
import android.util.Log
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.core.net.toUri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import me.rerere.ai.provider.Model
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.ai.ui.isEmptyInputMessage
import me.rerere.rikkahub.BuildConfig
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.draft.ComposerDraftStore
import me.rerere.rikkahub.data.files.FilesManager
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.model.Avatar
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.MessageNode
import me.rerere.rikkahub.data.model.NodeFavoriteTarget
import me.rerere.rikkahub.data.model.getAssistantOf
import me.rerere.rikkahub.data.model.getChatModelOf
import me.rerere.rikkahub.data.repository.FavoriteRepository
import me.rerere.rikkahub.data.rp.RpConfig
import me.rerere.rikkahub.data.rp.RpWorld
import me.rerere.rikkahub.data.rp.RpCharacterCard
import me.rerere.rikkahub.data.model.HybridCardReview
import me.rerere.rikkahub.data.rp.RpImportConfirmation
import me.rerere.rikkahub.data.model.CardAction
import me.rerere.rikkahub.data.ai.tools.local.LocalToolOption
import me.rerere.rikkahub.service.BackgroundShellManager
import me.rerere.rikkahub.service.BackgroundShellTask
import me.rerere.rikkahub.service.ChatError
import me.rerere.rikkahub.service.ChatService
import me.rerere.rikkahub.service.SessionActivity
import me.rerere.rikkahub.service.applyChatEditorChanges
import me.rerere.rikkahub.ui.hooks.writeStringPreference
import me.rerere.rikkahub.ui.hooks.ChatInputState
import me.rerere.rikkahub.utils.UiState
import me.rerere.rikkahub.utils.UpdateChecker
import java.util.Locale
import kotlin.uuid.Uuid

private const val TAG = "ChatVM"

class ChatVM(
    id: String,
    private val context: Application,
    private val settingsStore: SettingsStore,
    private val chatService: ChatService,
    val updateChecker: UpdateChecker,
    private val filesManager: FilesManager,
    private val favoriteRepository: FavoriteRepository,
    private val backgroundShellManager: BackgroundShellManager,
) : ViewModel() {
    private val _conversationId: Uuid = Uuid.parse(id)
    val conversation: StateFlow<Conversation> = chatService.getConversationFlow(_conversationId)
    var chatListInitialized by mutableStateOf(false) // 聊天列表是否已经滚动到底部

    // Kept outside SavedStateHandle/Bundle (large RP drafts must not exceed binder limits).
    private val composerDraftStore = ComposerDraftStore(context)
    val inputState = ChatInputState().apply {
        restoreComposerDraft(composerDraftStore.active(_conversationId))
    }
    private var draftConversationPersisted = false

    val voiceSession = VoiceSessionController(viewModelScope, context::getString) {
        chatService.enqueueVoiceMessage(_conversationId, it)
    }

    // 异步任务 (从ChatService获取，响应式)
    val conversationJob: StateFlow<Job?> =
        chatService
            .getGenerationJobStateFlow(_conversationId)
            .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    val sessionActivity: StateFlow<SessionActivity?> =
        chatService
            .getActivityFlow(_conversationId)
            .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    fun setDuplexViewActive(active: Boolean) = chatService.setDuplexViewActive(_conversationId, active)

    val replyMessageId: StateFlow<Uuid?> = chatService.getReplyMessageIdFlow(_conversationId)

    val processingStatus: StateFlow<String?> =
        chatService
            .getProcessingStatusFlow(_conversationId)

    val conversationJobs = chatService
        .getConversationJobs()
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyMap())

    init {
        // 添加对话引用
        chatService.addConversationReference(_conversationId)

        // 初始化对话
        launchConversationEdit {
            chatService.initializeConversation(_conversationId)
            recoverComposerDraft()
        }

        viewModelScope.launch {
            snapshotFlow { inputState.composerDraft() }.collect { draft ->
                composerDraftStore.save(_conversationId, draft)
                if (!draft.isEmpty && !draftConversationPersisted) {
                    // Make a new draft-only chat discoverable in the drawer after switching away.
                    draftConversationPersisted = chatService.persistComposerConversation(_conversationId)
                }
            }
        }
        viewModelScope.launch {
            composerDraftStore.recoveryChanges.collect { id ->
                if (id == _conversationId) recoverComposerDraft()
            }
        }

        // 记住对话ID, 方便下次启动恢复
        context.writeStringPreference("lastConversationId", _conversationId.toString())
    }

    override fun onCleared() {
        flushComposerDraft()
        voiceSession.stop()
        super.onCleared()
        // 移除对话引用
        chatService.removeConversationReference(_conversationId)
    }

    // 用户设置
    val settings: StateFlow<Settings> =
        settingsStore.settingsFlow.stateIn(viewModelScope, SharingStarted.Eagerly, Settings.dummy())

    // 流式输出时会话每个 chunk 都在变，助手和模型只取决于下面这几个字段
    private val configuredConversation = conversation.distinctUntilChanged { old, new ->
        old.assistantId == new.assistantId && old.config == new.config &&
            old.modeInjectionIds == new.modeInjectionIds && old.lorebookIds == new.lorebookIds
    }

    // 会话视角下的助手：会话开始后，模型、思考级别、搜索等以会话上固定的配置为准
    val assistant: StateFlow<Assistant> = combine(settings, configuredConversation) { settings, conversation ->
        settings.getAssistantOf(conversation)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, settings.value.getAssistantOf(conversation.value))

    // 当前模型
    val currentChatModel: StateFlow<Model?> = combine(settings, configuredConversation) { settings, conversation ->
        settings.getChatModelOf(conversation)
    }.stateIn(viewModelScope, SharingStarted.Lazily, settings.value.getChatModelOf(conversation.value))

    // 错误状态
    val errors: StateFlow<List<ChatError>> = chatService.errors

    fun endConversation() = chatService.endConversation(_conversationId)

    fun dismissError(id: Uuid) = chatService.dismissError(id)

    fun clearAllErrors() = chatService.clearAllErrors()

    val messageQueue = chatService.getInboxFlow(_conversationId)

    fun removeQueuedMessage(id: Uuid) = chatService.removeInboxItem(_conversationId, id)

    fun beginEditQueuedMessage(id: Uuid) = chatService.beginEditQueuedMessage(_conversationId, id)

    fun finishEditQueuedMessage(id: Uuid, parts: List<UIMessagePart>?) =
        chatService.finishEditQueuedMessage(_conversationId, id, parts)

    fun beginScopedQueuedMessageEdit(id: Uuid) = chatService.beginScopedQueuedMessageEdit(_conversationId, id)

    fun finishScopedQueuedMessageEdit(edit: me.rerere.rikkahub.service.QueuedMessageEdit, parts: List<UIMessagePart>?) =
        chatService.finishScopedQueuedMessageEdit(edit, parts)

    fun resumeMessageQueue() = chatService.resumeInbox(_conversationId)

    // 这个会话启动的后台命令，按启动时间排序
    val backgroundTasks: StateFlow<List<BackgroundShellTask>> = backgroundShellManager.tasks
        .map { tasks -> tasks.values.filter { it.conversationId == _conversationId }.sortedBy { it.startedAt } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    suspend fun stopBackgroundTask(id: String) = backgroundShellManager.stop(id)

    // 生成完成
    val generationDoneFlow: SharedFlow<Uuid> = chatService.generationDoneFlow

    // MCP管理器
    val mcpManager = chatService.mcpManager

    // 更新设置
    fun updateSettings(fn: (Settings) -> Settings): Job {
        return viewModelScope.launch {
            var oldSettings: Settings? = null
            var newSettings: Settings? = null
            settingsStore.update { old ->
                fn(old).also { new ->
                    oldSettings = old
                    newSettings = new
                }
            }
            // 检查用户头像是否有变化，如果有则删除旧头像
            checkUserAvatarDelete(oldSettings ?: return@launch, newSettings ?: return@launch)
        }
    }

    // 检查用户头像删除
    private fun checkUserAvatarDelete(oldSettings: Settings, newSettings: Settings) {
        val oldAvatar = oldSettings.displaySetting.userAvatar
        val newAvatar = newSettings.displaySetting.userAvatar

        if (oldAvatar is Avatar.Image && oldAvatar != newAvatar) {
            filesManager.deleteChatFiles(listOf(oldAvatar.url.toUri()))
        }
    }

    /** Surface storage/load errors in this chat instead of crashing the Activity. */
    private fun launchConversationEdit(block: suspend () -> Unit): Job = viewModelScope.launch {
        try {
            block()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            chatService.addError(e, _conversationId)
        }
    }

    // 聊天页对助手的修改：新会话直接改助手，会话开始后只改当前会话
    fun updateAssistant(expected: Conversation, displayed: Assistant, edited: Assistant) {
        launchConversationEdit {
            chatService.updateChatAssistant(_conversationId, expected) {
                it.applyChatEditorChanges(displayed, edited)
            }
        }
    }

    /** A chat-page mode switch is a deliberate assistant preference, not a stale
     * copy of the other conversation settings. Keep the RP permission independent. */
    fun setRealtimeDelivery(conversationId: Uuid, expectedAssistantId: Uuid, enabled: Boolean) {
        if (_conversationId != conversationId) return
        viewModelScope.launch {
            settingsStore.update { settings ->
                val current = conversation.value
                if (current.id != conversationId || current.assistantId != expectedAssistantId) return@update settings
                val model = settings.getChatModelOf(current)
                val assistant = settings.assistants.firstOrNull { it.id == expectedAssistantId } ?: return@update settings
                if (enabled && (model == null || !assistant.messageDelivery.realtimeAvailable(
                        current.isolatedStory, model.persistentReasoning))) return@update settings
                settings.copy(assistants = settings.assistants.map {
                    if (it.id == expectedAssistantId) it.copy(messageDelivery = it.messageDelivery.copy(realtime = enabled)) else it
                })
            }
        }
    }

    // 新会话开始前归入抽屉里选中的文件夹
    suspend fun updateDraftFolder(folderId: Uuid?) {
        chatService.updateDraftConversationFolder(_conversationId, folderId)
    }

    // 设置聊天模型
    fun setChatModel(model: Model, expected: Conversation = conversation.value) {
        launchConversationEdit {
            chatService.updateChatAssistant(_conversationId, expected) { it.copy(chatModelId = model.id) }
        }
    }

    // 切换搜索方式
    fun updateSearch(enableWebSearch: Boolean, builtInSearch: Boolean, expected: Conversation = conversation.value) {
        launchConversationEdit {
            chatService.updateChatSearch(_conversationId, enableWebSearch, builtInSearch, expected)
        }
    }

    // Update checker
    val updateState = settingsStore.settingsFlow
        .map { settings ->
            updateChecker.supported &&
                !BuildConfig.IS_PLAY_STORE &&
                !settings.init &&
                settings.displaySetting.updateCheckDisabledUntilEpochMillis <= System.currentTimeMillis()
        }
        .distinctUntilChanged()
        .flatMapLatest { enabled ->
            if (enabled) updateChecker.updateState else flowOf(UiState.Loading)
        }
        .stateIn(
            viewModelScope,
            SharingStarted.WhileSubscribed(stopTimeoutMillis = 5_000),
            UiState.Loading,
        )

    fun flushComposerDraft() {
        val draft = inputState.composerDraft()
        if (composerDraftStore.save(_conversationId, draft, durable = true) &&
            !draft.isEmpty && !draftConversationPersisted) chatService.persistComposerConversationOnLeave(_conversationId)
    }

    private fun recoverComposerDraft() {
        val messageIds = conversation.value.messageNodes.flatMap { node -> node.messages.map { it.id } }.toSet()
        val recovered = composerDraftStore.recover(_conversationId, messageIds, inputState.composerDraft())
        if (recovered != inputState.composerDraft()) inputState.restoreComposerDraft(recovered)
    }

    /** Transfer ownership to the inbox only after a durable recovery copy exists. */
    fun submitComposer(answer: Boolean = true, interruptJob: Job? = null): Boolean {
        if (inputState.isEditing()) return false
        val input = inputState.getContents()
        if (input.isEmptyInputMessage()) return false
        val draft = inputState.composerDraft()
        val parts = if (draft.quote == null) input else draft.quote.resolve(conversation.value, input)
            ?: run {
                chatService.addError(IllegalStateException("引用已失效，请取消或重新选择"), _conversationId)
                return false
            }
        val messageId = Uuid.random()
        if (!composerDraftStore.beginSubmission(_conversationId, messageId, draft)) {
            chatService.addError(IllegalStateException("草稿保存失败，请重试"), _conversationId)
            return false
        }
        val accepted = try {
            if (interruptJob != null) {
                chatService.interruptWith(_conversationId, interruptJob, parts, composerMessageId = messageId)
            } else {
                chatService.sendMessage(_conversationId, parts, answer, composerMessageId = messageId)
                true
            }
        } catch (e: Exception) {
            chatService.addError(e, _conversationId)
            false
        }
        if (!accepted) {
            composerDraftStore.rejectSubmission(_conversationId, messageId, draft)
            return false
        }
        inputState.clearInput()
        return true
    }

    /**
     * 处理消息发送
     *
     * @param content 消息内容
     * @param answer 是否触发消息生成，如果为false，则仅添加消息到消息列表中
     */
    fun handleMessageSend(content: List<UIMessagePart>,answer: Boolean = true) {
        if (content.isEmptyInputMessage()) return

        chatService.sendMessage(_conversationId, content, answer)
    }

    fun handleMessageEdit(parts: List<UIMessagePart>, messageId: Uuid) {
        if (parts.isEmptyInputMessage()) return

        launchConversationEdit {
            chatService.editMessage(_conversationId, messageId, parts)
        }
    }

    fun handleCompressContext(additionalPrompt: String, keepRecentMessages: Int) {
        viewModelScope.launch {
            chatService.compressConversation(_conversationId, additionalPrompt, keepRecentMessages).onFailure {
                chatService.addError(
                    it,
                    _conversationId,
                    title = context.getString(R.string.error_title_compress_conversation)
                )
            }
        }
    }

    fun recompressCheckpoint(message: UIMessage) {
        viewModelScope.launch {
            chatService.recompressCheckpoint(_conversationId, message.id).onFailure {
                chatService.addError(it, _conversationId, title = context.getString(R.string.error_title_compress_conversation))
            }
        }
    }

    suspend fun forkMessage(message: UIMessage, compact: Boolean = false, expected: Conversation? = null): Conversation {
        return chatService.forkConversationAtMessage(_conversationId, message.id, compact, expected)
    }

    suspend fun cleanupHistory(kind: me.rerere.rikkahub.data.model.HistoryCleanupKind): Int =
        chatService.cleanupHistory(_conversationId, kind)

    fun deleteMessage(message: UIMessage) {
        launchConversationEdit {
            chatService.deleteMessage(_conversationId, message)
        }
    }

    fun showDeleteBlockedWhileGeneratingError() {
        chatService.addError(
            error = IllegalStateException("请先停止生成再删除消息"),
            conversationId = _conversationId,
            title = context.getString(R.string.error_title_operation)
        )
    }

    internal suspend fun discuss(expected: Conversation, request: me.rerere.rikkahub.data.rp.RpDiscussion.Request): String {
        check(expected.id == _conversationId)
        return chatService.discuss(expected, request)
    }

    internal suspend fun previewRewrite(expected: Conversation, message: UIMessage, seed: Int?) =
        chatService.previewRewrite(expected, message, seed)

    internal fun rewrite(expected: Conversation, message: UIMessage, seed: Int?) {
        if (expected.id == _conversationId) chatService.regenerateAtMessage(_conversationId, message.id, expected, seed)
    }

    fun regenerateAtMessage(message: UIMessage) {
        chatService.regenerateAtMessage(_conversationId, message.id)
    }

    fun handleToolApproval(
        displayed: Conversation,
        toolCallId: String,
        approved: Boolean,
        reason: String = ""
    ) {
        chatService.handleToolApproval(_conversationId, toolCallId, approved, reason, displayed = displayed)
    }

    fun handleToolAnswer(
        displayed: Conversation,
        toolCallId: String,
        answer: String,
    ) {
        chatService.handleToolApproval(_conversationId, toolCallId, approved = true, answer = answer, displayed = displayed)
    }

    fun interruptWith(job: Job, parts: List<UIMessagePart>) =
        chatService.interruptWith(_conversationId, job, parts)

    fun stopGeneration() {
        val id = _conversationId
        viewModelScope.launch {
            chatService.stopGeneration(id)
        }
    }

    fun updateTitle(title: String, expected: Conversation = conversation.value) {
        launchConversationEdit {
            chatService.updateTitle(_conversationId, title, expected)
        }
    }

    fun deleteConversation(conversation: Conversation): Job =
        viewModelScope.launch {
            if (conversation.id == _conversationId) {
                if (inputState.isEditing()) inputState.clearInput()
                inputState.clearInput()
                draftConversationPersisted = false
            }
            chatService.deleteConversation(conversation.id)
        }

    fun updatePinnedStatus(conversation: Conversation) {
        viewModelScope.launch {
            chatService.toggleConversationPinned(conversation.id)
        }
    }

    fun moveConversationToAssistant(conversation: Conversation, targetAssistantId: Uuid) {
        viewModelScope.launch {
            chatService.moveConversationToAssistant(conversation.id, targetAssistantId)
            if (conversation.id == _conversationId) {
                settingsStore.selectAssistant(targetAssistantId)
            }
        }
    }

    fun translateMessage(message: UIMessage, targetLanguage: Locale) {
        chatService.translateMessage(_conversationId, message, targetLanguage)
    }

    fun generateTitle(conversation: Conversation, force: Boolean = false) {
        launchConversationEdit {
            chatService.generateTitle(conversation.id, force)
        }
    }

    fun clearTranslationField(messageId: Uuid) {
        launchConversationEdit {
            chatService.clearTranslationField(_conversationId, messageId)
        }
    }

    fun selectMessageNode(conversationId: Uuid, nodeId: Uuid, selectIndex: Int, expectedMessageId: Uuid) {
        launchConversationEdit {
            if (_conversationId != conversationId) return@launchConversationEdit
            chatService.selectMessageNode(conversationId, nodeId, selectIndex, expectedMessageId)
        }
    }

    internal fun retryPendingTavernMvu(source: Uuid) {
        val conversationId = _conversationId
        viewModelScope.launch {
            try {
                if (!chatService.retryPendingTavernMvu(conversationId, source))
                    chatService.addError(IllegalStateException("MVU pending update still needs an enabled Helper and unchanged selected floor"), conversationId)
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: Exception) { chatService.addError(e, conversationId) }
        }
    }

    internal val tavernPageOwner = chatService.tavernPageOwner(_conversationId)

    internal suspend fun submitTavernPageOutcome(owner: Any, expected: Conversation, source: Uuid,
        mutation: me.rerere.rikkahub.data.rp.TavernPageMutation?, text: String?, signed: Boolean,
        revision: Long): me.rerere.rikkahub.data.rp.TavernPageSubmitOutcome =
        if (expected.id != _conversationId || inputState.isEditing())
            me.rerere.rikkahub.data.rp.TavernPageSubmitOutcome.REJECTED
        else chatService.submitTavernPageOutcome(owner, expected, source, mutation, text, signed, revision)

    fun sendStoryChoice(source: Uuid, text: String, signed: Boolean, nativeBranch: List<Uuid>? = null): Boolean =
        chatService.sendStoryChoice(_conversationId, source, text, signed, nativeBranch)

    fun tavernMessageRendered(messageId: Uuid, user: Boolean, lineage: String) {
        launchConversationEdit {
            chatService.tavernMessageRendered(_conversationId, messageId, user, lineage)
        }
    }

    suspend fun runTavernButton(scriptId: String, label: String): Boolean {
        var draft: String? = null
        val committed = chatService.runTavernButton(_conversationId, scriptId, label) { draft = it }
        if (committed && !inputState.isEditing()) draft?.let { inputState.appendText(it) }
        return committed
    }

    private fun requireRpEditorTarget(conversationId: Uuid) {
        check(_conversationId == conversationId) { "已切换会话，请重新打开 RP 设置" }
    }

    internal suspend fun applyCard(
        source: Conversation,
        review: RpImportConfirmation<HybridCardReview, Conversation>,
        action: CardAction,
        tools: Set<LocalToolOption>,
    ): Conversation? {
        requireRpEditorTarget(source.id)
        return chatService.applyCard(source, review, action, tools)
    }

    internal suspend fun updateChatWorld(source: Conversation, world: RpWorld?) {
        requireRpEditorTarget(source.id)
        chatService.updateChatWorld(source, world)
    }

    suspend fun startStory(conversationId: Uuid, expected: RpConfig, rp: RpConfig): Conversation {
        requireRpEditorTarget(conversationId)
        return chatService.startStory(conversationId, expected, rp)
    }

    suspend fun updateConversationRp(conversationId: Uuid, expected: RpConfig, rp: RpConfig) {
        requireRpEditorTarget(conversationId)
        chatService.updateConversationRp(conversationId, expected, rp)
    }

    suspend fun previewConversationRp(conversationId: Uuid, expected: RpConfig, rp: RpConfig): me.rerere.rikkahub.data.rp.RpAssembler.Result {
        requireRpEditorTarget(conversationId)
        return chatService.previewConversationRp(conversationId, expected, rp)
    }

    fun updateConversationSystemPrompt(systemPrompt: String?, expected: Conversation = conversation.value) {
        launchConversationEdit {
            chatService.updateConversationSystemPrompt(_conversationId, systemPrompt, expected)
        }
    }

    fun updateWorkspaceCwd(workspaceCwd: String?, expected: Conversation = conversation.value) {
        launchConversationEdit {
            chatService.updateWorkspaceCwd(_conversationId, workspaceCwd, expected)
        }
    }

    val favoriteNodes = favoriteRepository.listByType(me.rerere.rikkahub.data.model.FavoriteType.NODE)
        .map { rows ->
            rows.mapNotNull { row ->
                me.rerere.rikkahub.data.repository.NodeFavoriteAdapter.decodeRef(row)
                    ?.takeIf { it.conversationId == _conversationId }?.nodeId
            }.toSet()
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    fun toggleMessageFavorite(node: MessageNode) {
        viewModelScope.launch {
            val currentlyFavorited = favoriteRepository.isNodeFavorited(_conversationId, node.id)
            if (currentlyFavorited != node.isFavorite) return@launch
            if (currentlyFavorited) {
                favoriteRepository.removeNodeFavorite(_conversationId, node.id)
            } else {
                favoriteRepository.addNodeFavorite(
                    NodeFavoriteTarget(
                        conversationId = _conversationId,
                        conversationTitle = conversation.value.title,
                        nodeId = node.id,
                        node = node
                    )
                )
            }

            chatService.setNodeFavorite(_conversationId, node.id, favorite = !currentlyFavorited)
        }
    }

}
