package me.rerere.rikkahub.ui.pages.chat

import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.DrawerState
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PermanentNavigationDrawer
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.adaptive.currentWindowDpSize
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import me.rerere.rikkahub.data.rp.RpConfig
import kotlinx.coroutines.flow.first
import me.rerere.rikkahub.data.rp.TavernRuntime
import me.rerere.rikkahub.data.rp.tavernButtons
import me.rerere.rikkahub.ui.pages.extensions.rememberTavernHelperEnabled
import me.rerere.ui.components.RikkaConfirmDialog
import me.rerere.ui.toast.ToastType
import dev.chrisbanes.haze.HazeState
import me.rerere.rikkahub.ui.components.ai.chatHazeSource
import dev.chrisbanes.haze.rememberHazeState
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.ProviderSetting
import me.rerere.ai.ui.UIMessagePart
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Delete01
import me.rerere.hugeicons.stroke.LeftToRightListBullet
import me.rerere.hugeicons.stroke.Menu03
import me.rerere.hugeicons.stroke.MessageAdd01
import me.rerere.hugeicons.stroke.MoreVertical
import me.rerere.hugeicons.stroke.Share04
import me.rerere.hugeicons.stroke.Setting07
import me.rerere.rikkahub.R
import me.rerere.rikkahub.Screen
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.findProvider
import me.rerere.rikkahub.data.datastore.getSelectedASRProvider
import me.rerere.rikkahub.data.datastore.isNotConfigured
import me.rerere.rikkahub.data.files.FilesManager
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.model.Conversation
import androidx.compose.foundation.selection.toggleable
import me.rerere.rikkahub.data.model.compactStart
import me.rerere.rikkahub.data.repository.WorkspaceRepository
import me.rerere.rikkahub.service.BackgroundShellStatus
import me.rerere.rikkahub.service.chatMetadataOwnerKey
import me.rerere.rikkahub.service.ChatError
import me.rerere.rikkahub.service.SessionActivity
import me.rerere.rikkahub.ui.components.ai.BackgroundTasksSheet
import me.rerere.rikkahub.ui.components.ai.ChatAttachmentPickerActions
import me.rerere.rikkahub.ui.components.ai.ChatInput
import me.rerere.rikkahub.ui.components.ai.ModelListSheet
import me.rerere.rikkahub.ui.components.ai.rememberModelListState
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import me.rerere.ai.provider.ModelAbility
import me.rerere.rikkahub.ui.components.ai.ReasoningPicker
import me.rerere.rikkahub.ui.components.ai.ChatTopBarCapsule
import me.rerere.rikkahub.ui.components.ai.FilesPicker
import me.rerere.rikkahub.ui.components.ai.SearchMode
import me.rerere.rikkahub.ui.components.ai.completion.WorkspaceCompletionProvider
import me.rerere.rikkahub.ui.components.ai.rememberChatAttachmentPickerActions
import me.rerere.rikkahub.ui.context.LocalNavController
import me.rerere.rikkahub.ui.context.LocalToaster
import me.rerere.rikkahub.ui.context.Navigator
import me.rerere.rikkahub.ui.hooks.ChatInputState
import me.rerere.rikkahub.ui.hooks.EditStateContent
import me.rerere.rikkahub.ui.hooks.useEditState
import me.rerere.rikkahub.ui.pages.setting.components.QuickModelConnection
import me.rerere.rikkahub.ui.pages.chat.live.GptLiveCallDialog
import me.rerere.rikkahub.ui.context.LocalASRState
import me.rerere.rikkahub.ui.context.LocalTTSState
import me.rerere.asr.ASRStatus
import me.rerere.rikkahub.ui.theme.LocalReadingTheme
import me.rerere.rikkahub.ui.theme.readingTitleStyle
import me.rerere.rikkahub.utils.base64Decode
import me.rerere.rikkahub.utils.navigateToChatPage
import org.koin.androidx.compose.koinViewModel
import org.koin.compose.koinInject
import org.koin.core.parameter.parametersOf
import kotlin.uuid.Uuid

@Composable
fun ChatPage(id: Uuid, text: String?, files: List<Uri>, nodeId: Uuid? = null) {
    val vm: ChatVM = koinViewModel(
        parameters = {
            parametersOf(id.toString())
        }
    )
    val filesManager: FilesManager = koinInject()
    val navController = LocalNavController.current
    val scope = rememberCoroutineScope()

    val setting by vm.settings.collectAsStateWithLifecycle()
    val conversation by vm.conversation.collectAsStateWithLifecycle()
    val loadingJob by vm.conversationJob.collectAsStateWithLifecycle()
    val processingStatus by vm.processingStatus.collectAsStateWithLifecycle()
    val currentChatModel by vm.currentChatModel.collectAsStateWithLifecycle()
    val assistant by vm.assistant.collectAsStateWithLifecycle()
    val errors by vm.errors.collectAsStateWithLifecycle()

    // 新会话发出第一条消息前，跟随抽屉当前选中的文件夹（#2133）
    val drawerVm: ChatDrawerVM = koinViewModel(viewModelStoreOwner = LocalContext.current as ComponentActivity)
    val selectedFolderId by drawerVm.selectedFolderId.collectAsStateWithLifecycle()
    LaunchedEffect(selectedFolderId) {
        vm.updateDraftFolder(selectedFolderId)
    }

    val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)
    val softwareKeyboardController = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current

    // Handle back press when drawer is open
    BackHandler(enabled = drawerState.isOpen) {
        scope.launch {
            drawerState.close()
        }
    }

    // Clear input focus so popup transitions cannot reopen the keyboard.
    LaunchedEffect(drawerState.isOpen) {
        if (drawerState.isOpen) {
            focusManager.clearFocus(force = true)
            softwareKeyboardController?.hide()
        }
    }

    val windowAdaptiveInfo = currentWindowDpSize()
    val isBigScreen =
        windowAdaptiveInfo.width > windowAdaptiveInfo.height && windowAdaptiveInfo.width >= 1100.dp

    // 进入大屏（永久抽屉）模式时重置抽屉状态为关闭，
    // 避免从横屏旋转回竖屏后，模态抽屉残留为打开状态且无法关闭（#1304）
    LaunchedEffect(isBigScreen) {
        if (isBigScreen && drawerState.isOpen) {
            drawerState.close()
        }
    }

    val startVoiceMode = rememberVoiceModeStarter(vm, setting)

    val inputState = vm.inputState
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(vm, lifecycleOwner) {
        var active = false
        fun setActive(next: Boolean) {
            if (active != next) {
                active = next
                vm.setDuplexViewActive(next)
            }
        }
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> setActive(true)
                Lifecycle.Event.ON_STOP -> {
                    setActive(false)
                    vm.flushComposerDraft()
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        setActive(lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            setActive(false)
            vm.flushComposerDraft()
        }
    }
    LaunchedEffect(inputState, conversation.id) {
        androidx.compose.runtime.snapshotFlow { inputState.textContent.text.toString() }
            .collect { if (it.isNotEmpty()) me.rerere.rikkahub.service.companion.ProactiveScheduler.typing(conversation.id) }
    }

    // 初始化输入状态（处理传入的 files 和 text 参数）
    LaunchedEffect(files, text) {
        if (files.isNotEmpty()) {
            val localFiles = filesManager.createChatFilesByContents(files)
            val contentTypes = files.mapNotNull { file ->
                filesManager.getFileMimeType(file)
            }
            val parts = buildList {
                localFiles.forEachIndexed { index, file ->
                    val type = contentTypes.getOrNull(index)
                    if (type?.startsWith("image/") == true) {
                        add(UIMessagePart.Image(url = file.toString()))
                    } else if (type?.startsWith("video/") == true) {
                        add(UIMessagePart.Video(url = file.toString()))
                    } else if (type?.startsWith("audio/") == true) {
                        add(UIMessagePart.Audio(url = file.toString()))
                    }
                }
            }
            inputState.messageContent = (inputState.messageContent + parts).distinct()
        }
        text?.base64Decode()?.let { decodedText ->
            if (decodedText.isNotEmpty()) {
                val oldText = inputState.textContent.text.toString()
                if (oldText.isEmpty()) inputState.setMessageText(decodedText)
                else if (oldText != decodedText && !oldText.endsWith("\n" + decodedText)) inputState.appendText(decodedText)
            }
        }
    }

    val chatListState = rememberLazyListState()
    LaunchedEffect(nodeId, conversation.messageNodes.size) {
        if (!vm.chatListInitialized && conversation.messageNodes.isNotEmpty()) {
            if (nodeId != null) {
                val index = conversation.messageNodes.indexOfFirst { it.id == nodeId }
                if (index >= 0) {
                    chatListState.scrollToItem(index)
                }
            } else {
                chatListState.requestScrollToItem(conversation.currentMessages.size + 5)
            }
            vm.chatListInitialized = true
        }
    }

    when {
        isBigScreen -> {
            PermanentNavigationDrawer(
                drawerContent = {
                    ChatDrawerContent(
                        navController = navController,
                        current = conversation,
                        vm = vm,
                        settings = setting
                    )
                }
            ) {
                ChatPageContent(
                    onStartVoiceMode = startVoiceMode,
                    inputState = inputState,
                    loadingJob = loadingJob,
                    processingStatus = processingStatus,
                    setting = setting,
                    conversation = conversation,
                    drawerState = drawerState,
                    navController = navController,
                    vm = vm,
                    chatListState = chatListState,
                    assistant = assistant,
                    currentChatModel = currentChatModel,
                    bigScreen = true,
                    errors = errors,
                    onDismissError = { vm.dismissError(it) },
                    onClearAllErrors = { vm.clearAllErrors() },
                )
            }
        }

        else -> {
            ModalNavigationDrawer(
                drawerState = drawerState,
                drawerContent = {
                    ChatDrawerContent(
                        navController = navController,
                        current = conversation,
                        vm = vm,
                        settings = setting,
                        drawerState = drawerState,
                    )
                }
            ) {
                ChatPageContent(
                    onStartVoiceMode = startVoiceMode,
                    inputState = inputState,
                    loadingJob = loadingJob,
                    processingStatus = processingStatus,
                    setting = setting,
                    conversation = conversation,
                    drawerState = drawerState,
                    navController = navController,
                    vm = vm,
                    chatListState = chatListState,
                    assistant = assistant,
                    currentChatModel = currentChatModel,
                    bigScreen = false,
                    errors = errors,
                    onDismissError = { vm.dismissError(it) },
                    onClearAllErrors = { vm.clearAllErrors() },
                )
            }
            BackHandler(drawerState.isOpen) {
                scope.launch { drawerState.close() }
            }
        }
    }
}

@Composable
private fun ChatPageContent(
    onStartVoiceMode: () -> Unit,
    inputState: ChatInputState,
    loadingJob: Job?,
    processingStatus: String? = null,
    setting: Settings,
    bigScreen: Boolean,
    conversation: Conversation,
    drawerState: DrawerState,
    navController: Navigator,
    vm: ChatVM,
    chatListState: LazyListState,
    assistant: Assistant,
    currentChatModel: Model?,
    errors: List<ChatError>,
    onDismissError: (Uuid) -> Unit,
    onClearAllErrors: () -> Unit,
) {
    val preview = me.rerere.rikkahub.ui.astraPreview
    // Histories, model settings, and ordinary drafts can change without replacing
    // the owner. Only a new creation/assistant invalidates open setting selectors.
    val metadataTargetKey = conversation.chatMetadataOwnerKey()
    var showModelConnection by remember(metadataTargetKey) { mutableStateOf(false) }
    if (showModelConnection) {
        QuickModelConnection(
            onConnected = { model ->
                vm.setChatModel(model, conversation)
                showModelConnection = false
            },
            onBack = { showModelConnection = false },
            onManageProviders = {
                showModelConnection = false
                navController.navigate(Screen.SettingProvider) { launchSingleTop = true }
            },
        )
        return
    }

    val scope = rememberCoroutineScope()
    val workspaceRepository: WorkspaceRepository = koinInject()
    val sessionActivity by vm.sessionActivity.collectAsStateWithLifecycle()
    val activeReplyMessageId by vm.replyMessageId.collectAsStateWithLifecycle()

    val pageOwner = vm.tavernPageOwner.collectAsStateWithLifecycle().value
    val favorites by vm.favoriteNodes.collectAsStateWithLifecycle()
    var showLiveCall by remember(conversation.id) { mutableStateOf(false) }
    val liveLegacyVoice by vm.voiceSession.state.collectAsStateWithLifecycle()
    val liveDictation by LocalASRState.current.state.collectAsStateWithLifecycle()
    val liveOldTtsSpeaking by LocalTTSState.current.isSpeaking.collectAsStateWithLifecycle()
    val liveCallBlocked = loadingJob != null || liveLegacyVoice.isActive || liveOldTtsSpeaking ||
        liveDictation.status !in listOf(ASRStatus.Idle, ASRStatus.Error)
    var showJournal by remember(conversation.id) { mutableStateOf(false) }
    var showHybrid by remember(conversation.id) { mutableStateOf(false) }
    var showRpEditor by remember(conversation.id) { mutableStateOf(false) }
    var discussion by remember(conversation, loadingJob) { mutableStateOf(false) }
    var rewrite by remember(conversation, loadingJob) { mutableStateOf<me.rerere.ai.ui.UIMessage?>(null) }
    var previewMode by rememberSaveable { mutableStateOf(false) }
    // Only the selected tail, after native layout and a completed send/receive checkpoint.
    val tail = conversation.messageNodes.lastOrNull()
    val checkpoint = conversation.config?.rp?.extensions?.tavernCheckpoints?.lastOrNull()
    val tavernEnabled = rememberTavernHelperEnabled()
    if (tavernEnabled && !previewMode && tail != null && checkpoint != null) {
        val message = tail.currentMessage
        val user = message.role == me.rerere.ai.core.MessageRole.USER
        val prior = if (user) TavernRuntime.MESSAGE_SENT else TavernRuntime.MESSAGE_RECEIVED
        val rendered = if (user) TavernRuntime.USER_RENDERED else TavernRuntime.CHARACTER_RENDERED
        if ("$prior:${message.id}" in checkpoint.events && "$rendered:${message.id}" !in checkpoint.events) {
            LaunchedEffect(conversation.id, tail.id, message.id, checkpoint.lineage) {
                androidx.compose.runtime.snapshotFlow {
                    chatListState.layoutInfo.visibleItemsInfo.any { it.key == tail.id }
                }.first { it }
                vm.tavernMessageRendered(message.id, user, checkpoint.lineage)
            }
        }
    }
    val selectionState = rememberChatSelectionState()
    var showDeleteConfirm by remember { mutableStateOf(false) }
    var historyCleanup by remember(conversation.id) {
        mutableStateOf<me.rerere.rikkahub.data.model.HistoryCleanupKind?>(null)
    }
    val historyCleanupToaster = LocalToaster.current
    var forkTarget by remember(conversation.id, conversation.messageNodes, conversation.config) { mutableStateOf<me.rerere.ai.ui.UIMessage?>(null) }
    var forking by remember(conversation.id) { mutableStateOf(false) }
    fun createBranch(selected: me.rerere.ai.ui.UIMessage, compact: Boolean) {
        if (forking) return
        forkTarget = null
        forking = true
        scope.launch {
            try {
                val fork = vm.forkMessage(selected, compact, conversation)
                if (vm.conversation.value == conversation) navigateToChatPage(navController, chatId = fork.id)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                historyCleanupToaster.show("创建失败，请重新选择消息", type = ToastType.Warning)
            } finally {
                forking = false
            }
        }
    }
    forkTarget?.let { selected ->
        var compact by remember(selected.id) { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { forkTarget = null },
            title = { Text("创建分支") },
            text = {
                Column {
                    androidx.compose.foundation.layout.Row(
                        modifier = Modifier.fillMaxWidth().toggleable(
                            value = compact,
                            role = androidx.compose.ui.semantics.Role.Checkbox,
                            onValueChange = { compact = it },
                        ),
                        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                    ) {
                        androidx.compose.material3.Checkbox(checked = compact, onCheckedChange = null)
                        Text("只携带压缩后的对话", modifier = Modifier.padding(12.dp))
                    }
                    Text(if (compact) "保留最近的有效摘要和之后的消息。原对话不变。" else "复制到这条消息为止的完整对话。")
                }
            },
            confirmButton = { TextButton(onClick = { createBranch(selected, compact) }) { Text("创建") } },
            dismissButton = { TextButton(onClick = { forkTarget = null }) { Text("取消") } },
        )
    }
    val hazeState = rememberHazeState()
    val openModelConnection = { showModelConnection = true }
    val picker = rememberModelListState(
        currentChatModel?.id, setting.providers, me.rerere.ai.provider.ModelType.CHAT,
        ownerKey = metadataTargetKey,
    )
    ModelListSheet(state = picker, onSelect = { vm.setChatModel(it, conversation) })
    var showFilesSheet by remember(metadataTargetKey) { mutableStateOf(false) }
    var fullscreenRequested by remember(conversation.id) { mutableStateOf(false) }
    var showReasoningPicker by remember(metadataTargetKey) { mutableStateOf(false) }
    val attachmentPickerActions = rememberChatAttachmentPickerActions(
        inputState = inputState,
        setting = setting,
        onAttachmentAdded = { showFilesSheet = false },
    )
    val allowAudioVideoAttachments =
        currentChatModel?.findProvider(setting.providers) is ProviderSetting.Google

    val completionProviders = remember(assistant.workspaceId, conversation.workspaceCwd, workspaceRepository) {
        assistant.workspaceId?.let { workspaceId ->
            listOf(
                WorkspaceCompletionProvider(
                    workspaceId = workspaceId.toString(),
                    repository = workspaceRepository,
                    currentCwd = conversation.workspaceCwd,
                )
            )
        }.orEmpty()
    }

    // 列表滚到标题栏下面时才显示胶囊背景，空页面或在顶部时按钮直接浮在背景上
    // 概览页有自己的列表，切过去后跟着它判断
    val previewListState = rememberLazyListState()
    val followReply = setting.displaySetting.run { enableAutoScroll && followReplyAfterSend }
    val chatScrollAnchor = remember(conversation.id, followReply) { ChatScrollAnchorState(followReply) }
    val listScrolledUnderTopBar by remember(chatListState, previewListState) {
        derivedStateOf {
            if (previewMode) previewListState.canScrollBackward else chatListState.canScrollBackward
        }
    }

    TTSAutoPlay(vm = vm, setting = setting, conversation = conversation)

    BackHandler(previewMode) {
        previewMode = false
    }

    ChatImageHost(conversation, setting) {
    AssistantWallpaperTheme(assistant = assistant) {
    Surface(
        color = MaterialTheme.colorScheme.background,
        modifier = Modifier.fillMaxSize()
    ) {
        AssistantBackground(assistant = assistant, modifier = Modifier.chatHazeSource(hazeState, zIndex = 0f))
        Scaffold(
            topBar = {
                Column {
                TopBar(
                    identity = if (preview || LocalReadingTheme.current.glass) setting.corePersona?.name.orEmpty().ifBlank { assistant.name.ifBlank { currentChatModel?.displayName ?: "助手" } } else null,
                    chooseModel = { if (setting.isNotConfigured()) openModelConnection() else picker.open() },
                    settings = setting,
                    conversation = conversation,
                    bigScreen = bigScreen,
                    drawerState = drawerState,
                    hazeState = hazeState,
                    showCapsuleBackground = listScrolledUnderTopBar,
                    onJournal = { showJournal = true },
                    onOpenRp = { showHybrid = true },
                    onDiscuss = if (conversation.config?.rp?.enabled == true && !liveCallBlocked && !inputState.isEditing()) {
                        { discussion = true }
                    } else null,
                    onNewChat = {
                        vm.endConversation()
                        navigateToChatPage(navController)
                    },
                    onShowOverview = {
                        selectionState.selecting = false
                        previewMode = true
                    },
                    onExport = {
                        // 跟消息上的分享一样进入多选，默认全选，用户可以再挑
                        previewMode = false
                        selectionState.start(conversation.messageNodes.map { it.id })
                    },
                    onDelete = {
                        showDeleteConfirm = true
                    },
                    onHistoryCleanup = { historyCleanup = it },
                    onUpdateTitle = { target, title ->
                        vm.updateTitle(title, target)
                    }
                )
                StoryPortrait(conversation.id.toString(), conversation.config?.rp, refresh = showRpEditor)
                }
            },
            bottomBar = {
                val messageQueue by vm.messageQueue.collectAsStateWithLifecycle()
                val voiceState by vm.voiceSession.state.collectAsStateWithLifecycle()
                val backgroundTasks by vm.backgroundTasks.collectAsStateWithLifecycle()
                var showBackgroundTasks by remember { mutableStateOf(false) }
                if (showBackgroundTasks) {
                    BackgroundTasksSheet(
                        tasks = backgroundTasks,
                        onStop = vm::stopBackgroundTask,
                        onDismiss = { showBackgroundTasks = false },
                    )
                }
                Column {
                    if (!inputState.isEditing()) inputState.quote?.let { quote ->
                        androidx.compose.foundation.layout.Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                            Text("引用 · " + quote.body.take(150), modifier = Modifier.weight(1f), maxLines = 2,
                                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                            TextButton(onClick = { inputState.quote = null }) { Text("取消引用") }
                        }
                    }
                    BackgroundDraftReview(conversation = conversation, idle = loadingJob == null)
                    val persistent = currentChatModel?.persistentReasoning == true
                    val modeAvailable = currentChatModel != null && assistant.id == conversation.assistantId &&
                        assistant.messageDelivery.realtimeAvailable(conversation.isolatedStory, persistent)
                    val realtime = modeAvailable && assistant.messageDelivery.realtimeEnabled(conversation.isolatedStory, persistent)
                    ChatInput(
                        fullscreenRequested = fullscreenRequested,
                        onFullscreenRequestConsumed = { fullscreenRequested = false },
                        onStartVoiceMode = onStartVoiceMode,
                        voiceState = voiceState,
                        onStopVoiceMode = vm.voiceSession::stop,
                        state = inputState,
                        messageQueue = messageQueue,
                        onRemoveQueuedMessage = vm::removeQueuedMessage,
                        queueConversationId = conversation.id,
                        metadataTargetKey = metadataTargetKey,
                        onBeginEditQueuedMessage = vm::beginScopedQueuedMessageEdit,
                        onFinishEditQueuedMessage = vm::finishScopedQueuedMessageEdit,
                        onResumeMessageQueue = vm::resumeMessageQueue,
                        runningBackgroundTasks = backgroundTasks.count { it.status == BackgroundShellStatus.RUNNING },
                        onShowBackgroundTasks = { showBackgroundTasks = true },
                        loading = loadingJob != null,
                        settings = setting,
                        assistant = assistant,
                        chatModel = currentChatModel,
                        hazeState = hazeState,
                        completionProviders = completionProviders,
                        onCancelClick = {
                            vm.stopGeneration()
                        },
                        onSendClick = {
                            if (setting.isNotConfigured() || currentChatModel == null) {
                                openModelConnection()
                                return@ChatInput
                            }
                            if (inputState.isEditing()) {
                                vm.handleMessageEdit(
                                    parts = inputState.getContents(),
                                    messageId = inputState.editingMessage!!,
                                )
                                inputState.clearInput()
                            } else {
                                if (realtime) {
                                    chatScrollAnchor.followRealtime()
                                } else chatScrollAnchor.anchorNextUserMessage(conversation.messageNodes)
                                vm.submitComposer()
                            }
                        },
                        onLongSendClick = {
                            if (inputState.isEditing()) {
                                vm.handleMessageEdit(
                                    parts = inputState.getContents(),
                                    messageId = inputState.editingMessage!!,
                                )
                                inputState.clearInput()
                            } else {
                                if (realtime) {
                                    chatScrollAnchor.followRealtime()
                                } else chatScrollAnchor.anchorNextUserMessage(conversation.messageNodes)
                                vm.submitComposer(answer = false)
                            }
                        },
                        onUpdateChatModel = { vm.setChatModel(it, conversation) },
                        onUpdateAssistant = { vm.updateAssistant(conversation, assistant, it) },
                        onMoreClick = {
                            showFilesSheet = true
                        },
                    )
                }
            },
            containerColor = Color.Transparent,
        ) { innerPadding ->
            ChatList(
                innerPadding = innerPadding,
                conversation = favorites?.let { ids ->
                    conversation.copy(messageNodes = conversation.messageNodes.map { node ->
                        if (node.isFavorite == (node.id in ids)) node else node.copy(isFavorite = node.id in ids)
                    })
                } ?: conversation,
                onToggleFavorite = vm::toggleMessageFavorite,
                state = chatListState,
                previewListState = previewListState,
                selectionState = selectionState,
                scrollAnchor = chatScrollAnchor,
                loading = loadingJob != null,
                compressing = sessionActivity == SessionActivity.Compressing,
                processingStatus = processingStatus,
                activeReplyMessageId = activeReplyMessageId,
                previewMode = previewMode,
                settings = setting,
                hazeState = hazeState,
                errors = errors,
                onDismissError = onDismissError,
                onClearAllErrors = onClearAllErrors,
                onRecompress = vm::recompressCheckpoint,
                onRegenerate = {
                    if (conversation.config?.rp?.enabled == true && it.role == me.rerere.ai.core.MessageRole.ASSISTANT &&
                        !it.isSynthetic && !it.isRpDirection && !it.isContextCheckpoint
                    ) {
                        if (loadingJob == null) rewrite = it
                    } else {
                        chatScrollAnchor.anchorTurnOf(conversation.messageNodes, it.id)
                        vm.regenerateAtMessage(it)
                    }
                },
                onEdit = {
                    inputState.beginEditing(it.id, it.parts)
                },
                onQuoteMessage = if (inputState.isEditing()) null else { selected ->
                    if (!inputState.isEditing() && vm.conversation.value.id == conversation.id) {
                        inputState.quote = me.rerere.rikkahub.data.draft.ReplyQuote.from(conversation, selected)
                    }
                },
                onForkMessage = { selected ->
                    if (conversation.compactStart(selected.id) > 0) forkTarget = selected
                    else createBranch(selected, false)
                },
                onDelete = {
                    if (loadingJob != null) {
                        vm.showDeleteBlockedWhileGeneratingError()
                    } else {
                        vm.deleteMessage(it)
                    }
                },
                onUpdateMessage = { newNode ->
                    vm.selectMessageNode(conversation.id, newNode.id, newNode.selectIndex, newNode.currentMessage.id)
                },
                onRetryTavernMvu = vm::retryPendingTavernMvu,
                tavernPageOwner = pageOwner,
                onTavernPageAction = { expected, source, mutation, text, signed, revision ->
                    vm.submitTavernPageOutcome(pageOwner, expected, source, mutation, text, signed, revision).also { outcome ->
                        if (vm.tavernPageOwner.value === pageOwner) {
                            if (outcome.queued) chatScrollAnchor.anchorNextUserMessage(expected.messageNodes)
                            if (mutation != null || text != null) historyCleanupToaster.show(outcome.feedback)
                        }
                    }
                },
                onStoryChoice = { source, text, signed, branch ->
                    val sent = vm.sendStoryChoice(source, text, signed, branch)
                    if (sent) chatScrollAnchor.anchorNextUserMessage(conversation.messageNodes)
                    sent
                },
                onClickSuggestion = { suggestion ->
                    if (inputState.isEditing()) inputState.clearInput()
                    inputState.setMessageText(suggestion)
                },
                onTranslate = { message, locale ->
                    vm.translateMessage(message, locale)
                },
                onClearTranslation = { message ->
                    vm.clearTranslationField(message.id)
                },
                onJumpToMessage = { index ->
                    previewMode = false
                    scope.launch {
                        chatListState.requestScrollToItem(index)
                    }
                },
                onToolApproval = { toolCallId, approved, reason ->
                    vm.handleToolApproval(conversation, toolCallId, approved, reason)
                },
                onToolAnswer = { toolCallId, answer ->
                    vm.handleToolAnswer(conversation, toolCallId, answer)
                },
                onConversationSystemPromptChange = { newPrompt ->
                    vm.updateConversationSystemPrompt(newPrompt, conversation)
                },
            )
        }

        if (showJournal && !conversation.isolatedStory) {
            me.rerere.rikkahub.ui.pages.memory.CompanionJournalDialog(conversation, assistant) { showJournal = false }
        }
        if (discussion) {
            RpDiscussionDialog(
                provider = { vm.discuss(conversation, it) },
                onDismiss = { discussion = false },
                onSelected = {
                    if (vm.conversation.value == conversation && !inputState.isEditing() && vm.conversationJob.value == null) {
                        inputState.appendText(it)
                    }
                    discussion = false
                },
            )
        }
        rewrite?.let { message ->
            RpRewriteDialog(
                previous = message.rpMacroSeed,
                preview = { vm.previewRewrite(conversation, message, it) },
                onDismiss = { rewrite = null },
                send = { seed ->
                    rewrite = null
                    chatScrollAnchor.anchorTurnOf(conversation.messageNodes, message.id)
                    vm.rewrite(conversation, message, seed)
                },
            )
        }
        if (showHybrid) {
            HybridDialog(
                conversation, assistant, loadingJob != null,
                currentChatModel?.abilities?.contains(ModelAbility.TOOL) == true && currentChatModel?.persistentReasoning != true,
                vm, onClose = { showHybrid = false },
                onEditor = { showHybrid = false; showRpEditor = true },
                onCreated = { navigateToChatPage(navController, chatId = it.id) },
            )
        }
        if (showRpEditor) {
            // Capture the editor's original conversation/configuration, not a recomposed or
            // newly selected conversation when an asynchronous sheet action completes.
            val editorId = conversation.id
            val editorBasis = remember(editorId) { conversation.config?.rp ?: RpConfig() }
            androidx.compose.runtime.key(editorId) {
                RpEditor(
                    config = editorBasis,
                    defaultUser = setting.displaySetting.userNickname,
                    defaultCharacter = assistant.name,
                    assistantSystemPrompt = assistant.systemPrompt,
                    generating = loadingJob != null,
                    onDismiss = { showRpEditor = false },
                    onSave = { rp ->
                        check(vm.conversationJob.value == null) { "请先停止生成再保存 RP 设置" }
                        vm.updateConversationRp(editorId, editorBasis, rp)
                    },
                    onPreview = { rp -> vm.previewConversationRp(editorId, editorBasis, rp) },
                    conversationId = editorId.toString(),
                    supportsAskUser = currentChatModel?.abilities?.contains(ModelAbility.TOOL) == true && currentChatModel?.persistentReasoning != true,
                    modelContextLength = currentChatModel?.contextLength,
                    assistantMaxTokens = assistant.maxTokens,
                    budgetMeasuredTokens = currentChatModel?.let {
                        me.rerere.ai.provider.actualContextTokens(conversation.currentMessages, it)
                    },
                    globalRequestBudget = setting.networkSetting.maxEstimatedInputTokens,
                    globalRequestBudgetStrict = setting.networkSetting.budgetStrictApproval,
                    hasHistory = conversation.messageNodes.isNotEmpty() || conversation.config?.storyFork != null,
                    onNewStory = { rp -> navigateToChatPage(navController, chatId = vm.startStory(editorId, editorBasis, rp).id) },
                )
            }
        }

        historyCleanup?.let { kind ->
            val tools = kind == me.rerere.rikkahub.data.model.HistoryCleanupKind.TOOLS
            AlertDialog(
                onDismissRequest = { historyCleanup = null },
                title = { Text(if (tools) "清除工具调用与返回" else "清除搜索结果") },
                text = {
                    Text("仅清除当前会话所有版本中已结束的" +
                        (if (tools) "工具调用及返回（包括搜索工具）" else "网页搜索与网页读取记录") +
                        "；保留聊天正文、引用、分支及尚未完成的工具。已经写成正文或摘要的信息不会被自动删除。" +
                        "不会影响其他会话。此操作不可撤销。")
                },
                confirmButton = {
                    TextButton(
                        enabled = loadingJob == null,
                        onClick = {
                            historyCleanup = null
                            scope.launch {
                                try {
                                    val count = vm.cleanupHistory(kind)
                                    historyCleanupToaster.show(if (count == 0) "没有可清理的记录" else "已清理 $count 项记录")
                                } catch (e: kotlinx.coroutines.CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    historyCleanupToaster.show(e.message ?: "清理失败", type = ToastType.Warning)
                                }
                            }
                        }
                    ) { Text("清除") }
                },
                dismissButton = { TextButton(onClick = { historyCleanup = null }) { Text("取消") } },
            )
        }

        RikkaConfirmDialog(
            show = showDeleteConfirm,
            title = stringResource(R.string.confirm_delete),
            confirmText = stringResource(R.string.delete),
            dismissText = stringResource(R.string.cancel),
            onConfirm = {
                showDeleteConfirm = false
                scope.launch {
                    vm.deleteConversation(conversation).join()
                    navigateToChatPage(navController)
                }
            },
            onDismiss = { showDeleteConfirm = false },
            text = { Text(stringResource(R.string.chat_page_delete_conversation_confirm)) },
        )

        if (showLiveCall) GptLiveCallDialog(blockedByOtherAudio = liveCallBlocked, onDismiss = { showLiveCall = false })
        if (showReasoningPicker) {
            ReasoningPicker(
                reasoningLevel = assistant.reasoningLevel,
                onDismissRequest = { showReasoningPicker = false },
                onUpdateReasoningLevel = { vm.updateAssistant(conversation, assistant, assistant.copy(reasoningLevel = it)) },
            )
        }
        if (showFilesSheet) {
            ChatFilesPickerSheet(
                inputState = inputState,
                setting = setting,
                conversation = conversation,
                assistant = assistant,
                chatModel = currentChatModel,
                vm = vm,
                attachmentPickerActions = attachmentPickerActions,
                onStartVoiceMode = onStartVoiceMode,
                onStartLiveCall = { showLiveCall = true },
                liveCallBlocked = liveCallBlocked,
                onChooseModel = { if (setting.isNotConfigured()) openModelConnection() else picker.open() },
                onExpandInput = { fullscreenRequested = true },
                onConfigureReasoning = { showReasoningPicker = true },
                onDismiss = { showFilesSheet = false },
            )
        }
    }
    }
    }
}

@Composable
private fun ChatFilesPickerSheet(
    inputState: ChatInputState,
    setting: Settings,
    conversation: Conversation,
    assistant: Assistant,
    chatModel: Model?,
    vm: ChatVM,
    attachmentPickerActions: ChatAttachmentPickerActions,
    onChooseModel: () -> Unit,
    onExpandInput: () -> Unit,
    onConfigureReasoning: () -> Unit,
    onStartVoiceMode: () -> Unit,
    onStartLiveCall: () -> Unit,
    liveCallBlocked: Boolean,
    onDismiss: () -> Unit,
) {
    val voiceState by vm.voiceSession.state.collectAsStateWithLifecycle()
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    var showCompressDialog by remember { mutableStateOf(false) }

    fun dismissAll() {
        showCompressDialog = false
        onDismiss()
    }

    val filesSheetState = rememberBottomSheetState(
        initialValue = SheetValue.Hidden,
        enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded)
    )
    ModalBottomSheet(
        sheetState = filesSheetState,
        onDismissRequest = { dismissAll() },
    ) {
        TextButton(onClick = { dismissAll(); onChooseModel() }, modifier = Modifier.fillMaxWidth()) {
            Text("选择模型 · " + (chatModel?.displayName ?: "未选择"), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        TextButton(onClick = { dismissAll(); onExpandInput() }, modifier = Modifier.fillMaxWidth()) {
            Text("全屏编辑")
        }
        if (chatModel?.abilities?.contains(ModelAbility.REASONING) == true) {
            TextButton(onClick = { dismissAll(); onConfigureReasoning() }, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.setting_provider_page_reasoning) + " · " + assistant.reasoningLevel.name)
            }
        }
        val generateImage = LocalChatImage.current
        if (generateImage != null) {
            TextButton(onClick = {
                dismissAll()
                generateImage(null, inputState.textContent.text.toString())
            }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.chat_image_generate)) }
        }
        val rp = conversation.config?.rp
        val tavernEnabled = rememberTavernHelperEnabled()
        val scriptJob by vm.conversationJob.collectAsStateWithLifecycle()
        if (rp?.enabled == true && tavernEnabled && scriptJob == null && !inputState.isEditing()) {
            val owner = vm.tavernPageOwner.collectAsStateWithLifecycle().value
            androidx.compose.runtime.key(owner) {
                TavernPageMenu(conversation) { draft ->
                    if (vm.tavernPageOwner.value === owner && vm.conversation.value == conversation &&
                        vm.conversationJob.value == null && !inputState.isEditing()) {
                        inputState.appendText(draft)
                        dismissAll()
                        me.rerere.rikkahub.data.rp.TavernPageSubmitOutcome.SAVED
                    } else me.rerere.rikkahub.data.rp.TavernPageSubmitOutcome.REJECTED
                }
            }
        }
        TextButton(enabled = !liveCallBlocked, onClick = {
            dismissAll()
            focusManager.clearFocus(force = true)
            keyboardController?.hide()
            onStartLiveCall()
        }, modifier = Modifier.fillMaxWidth()) { Text("GPT-Live 实时语音通话") }
        var scriptButtons by remember(conversation.id) {
            mutableStateOf<List<me.rerere.rikkahub.data.rp.TavernVisibleButton>>(emptyList())
        }
        LaunchedEffect(rp, conversation.messageNodes, scriptJob, tavernEnabled) {
            scriptButtons = if (!tavernEnabled || scriptJob != null || rp == null) emptyList()
                else kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                    rp.tavernButtons(conversation.currentMessages, tavernEnabled)
                }
        }
        if (tavernEnabled && scriptButtons.isNotEmpty()) {
            val buttonScope = rememberCoroutineScope()
            var buttonDialog by remember(conversation.id) { mutableStateOf(false) }
            var invoking by remember(conversation.id) { mutableStateOf(false) }
            TextButton(onClick = { buttonDialog = true }, modifier = Modifier.fillMaxWidth(), enabled = scriptJob == null) {
                Text("RP 脚本按钮")
            }
            if (buttonDialog) AlertDialog(
                onDismissRequest = { if (!invoking) buttonDialog = false },
                title = { Text("运行已启用的 RP 脚本按钮") },
                text = {
                    androidx.compose.foundation.lazy.LazyColumn {
                        items(scriptButtons.size) { i ->
                            val button = scriptButtons[i]
                            TextButton(enabled = !invoking && scriptJob == null && !inputState.isEditing(), onClick = {
                                invoking = true
                                buttonScope.launch {
                                    try {
                                        if (vm.runTavernButton(button.scriptId, button.label)) {
                                            buttonDialog = false
                                        }
                                    } finally { invoking = false }
                                }
                            }) {
                                Text("${button.scriptName} · ${button.label}")
                            }
                        }
                    }
                },
                confirmButton = { TextButton(onClick = { buttonDialog = false }, enabled = !invoking) { Text("关闭") } },
            )
        }
        if (rp != null && rp.enabled && rp.extensions.repliesEnabled && rp.extensions.replies.isNotEmpty()) {
            var repliesOpen by remember { mutableStateOf(false) }
            TextButton(onClick = { repliesOpen = true }, modifier = Modifier.fillMaxWidth()) { Text("快捷回复") }
            if (repliesOpen) AlertDialog(
                onDismissRequest = { repliesOpen = false },
                title = { Text("填入草稿") },
                text = {
                    androidx.compose.foundation.lazy.LazyColumn {
                        items(rp.extensions.replies.size) { i ->
                            TextButton(onClick = {
                                me.rerere.rikkahub.data.rp.RpExtensionEngine.draft(rp, i)?.let { inputState.appendText(it) }
                                repliesOpen = false
                                dismissAll()
                            }) { Text(rp.extensions.replies[i].label) }
                        }
                    }
                },
                confirmButton = { TextButton(onClick = { repliesOpen = false }) { Text("取消") } },
            )
        }
        FilesPicker(
            conversation = conversation,
            state = inputState,
            assistant = assistant,
            chatModel = chatModel,
            mcpManager = vm.mcpManager,
            onCompressContext = vm::handleCompressContext,
            onUpdateAssistant = { vm.updateAssistant(conversation, assistant, it) },
            onUpdateWorkspaceCwd = { vm.updateWorkspaceCwd(it, conversation) },
            onUpdateSearchMode = { mode ->
                vm.updateSearch(
                    enableWebSearch = mode == SearchMode.LOCAL,
                    builtInSearch = mode == SearchMode.BUILT_IN,
                    expected = conversation,
                )
            },
            onUpdateSearchService = { index ->
                vm.updateSettings { it.copy(searchServiceSelected = index) }
            },
            showCompressDialog = showCompressDialog,
            onShowCompressDialogChange = { showCompressDialog = it },
            onDismiss = { dismissAll() },
            onTakePic = attachmentPickerActions.onTakePicture,
            onPickImage = attachmentPickerActions.onPickImage,
            onPickVideo = attachmentPickerActions.onPickVideo,
            onPickAudio = attachmentPickerActions.onPickAudio,
            onPickFile = attachmentPickerActions.onPickFile,
            onSketch = attachmentPickerActions.onSketch,
            onStartVoiceMode = if (
                setting.getSelectedASRProvider()?.supportsServerVadVoiceMode == true &&
                voiceState.phase == VoicePhase.Off
            ) {
                {
                    dismissAll()
                    focusManager.clearFocus(force = true)
                    keyboardController?.hide()
                    onStartVoiceMode()
                }
            } else null,
        )
    }
}

@Composable
private fun TopBar(
    identity: String?,
    chooseModel: () -> Unit,
    settings: Settings,
    conversation: Conversation,
    drawerState: DrawerState,
    bigScreen: Boolean,
    hazeState: HazeState,
    showCapsuleBackground: Boolean,
    onJournal: () -> Unit,
    onOpenRp: () -> Unit,
    onDiscuss: (() -> Unit)?,
    onNewChat: () -> Unit,
    onShowOverview: () -> Unit,
    onExport: () -> Unit,
    onDelete: () -> Unit,
    onHistoryCleanup: (me.rerere.rikkahub.data.model.HistoryCleanupKind) -> Unit,
    onUpdateTitle: (Conversation, String) -> Unit
) {
    val scope = rememberCoroutineScope()
    val toaster = LocalToaster.current
    // Keep the identity from when the sheet was opened, not whichever chat the
    // same ID happens to point to when the dialog's confirmation later runs.
    var titleTarget by remember(conversation.id) { mutableStateOf<Conversation?>(null) }
    val titleState = useEditState<String> { title ->
        titleTarget?.let { onUpdateTitle(it, title) }
        titleTarget = null
    }

    val effectSetting = LocalReadingTheme.current.inputEffect(settings.displaySetting)
    CenterAlignedTopAppBar(
        colors = TopAppBarDefaults.topAppBarColors(
            containerColor = Color.Transparent,
            scrolledContainerColor = Color.Transparent,
        ),
        navigationIcon = {
            if (!bigScreen) {
                ChatTopBarCapsule(
                    hazeState = hazeState,
                    displaySetting = effectSetting,
                    showBackground = showCapsuleBackground,
                    modifier = Modifier.padding(start = 8.dp, end = 4.dp),
                ) {
                    IconButton(
                        onClick = {
                            scope.launch { drawerState.open() }
                        }
                    ) {
                        Icon(HugeIcons.Menu03, "Messages")
                    }
                }
            }
        },
        title = {
            if (identity != null && LocalReadingTheme.current.glass) {
                ChatTopBarCapsule(
                    hazeState = hazeState,
                    displaySetting = effectSetting,
                    showBackground = true,
                    modifier = Modifier.widthIn(max = 180.dp),
                ) {
                    TextButton(onClick = chooseModel) {
                        Text("$identity ﹀", maxLines = 1, overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.titleSmall)
                    }
                }
            } else if (identity != null) {
                Surface(
                    onClick = chooseModel,
                    shape = androidx.compose.foundation.shape.CircleShape,
                    color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.88f),
                ) {
                    Box(Modifier.heightIn(min = 48.dp).padding(horizontal = 14.dp),
                        contentAlignment = androidx.compose.ui.Alignment.Center) {
                        Text("$identity ﹀", maxLines = 1, overflow = TextOverflow.Ellipsis,
                            style = readingTitleStyle(MaterialTheme.typography.titleMedium))
                    }
                }
            } else {
                val editTitleWarning = stringResource(R.string.chat_page_edit_title_warning)
                Surface(
                    onClick = {
                        if (conversation.messageNodes.isNotEmpty()) {
                            titleTarget = conversation
                            titleState.open(conversation.title)
                        } else {
                            toaster.show(editTitleWarning, type = ToastType.Warning)
                        }
                    },
                    color = Color.Transparent,
                ) {
                    Text(
                        text = conversation.title.ifBlank {
                            if (conversation.messageNodes.isEmpty()) stringResource((if (me.rerere.rikkahub.BuildConfig.APPLICATION_ID == "app.xuyan.rpplay1") R.string.rpplay_application_label else R.string.xuyan_application_label))
                            else stringResource(R.string.chat_page_new_chat)
                        },
                        maxLines = 1,
                        style = readingTitleStyle(MaterialTheme.typography.titleLargeEmphasized),
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        },
        actions = {
            ChatTopBarCapsule(
                hazeState = hazeState,
                displaySetting = effectSetting,
                showBackground = showCapsuleBackground,
                modifier = Modifier.padding(start = 4.dp, end = 8.dp),
            ) {
                IconButton(onClick = onNewChat) {
                    Icon(HugeIcons.MessageAdd01, stringResource(R.string.chat_page_new_chat))
                }
                ChatPageMenu(
                    rename = if (identity != null) ({
                        titleTarget = conversation
                        titleState.open(conversation.title)
                    }) else null,
                    enabled = conversation.messageNodes.isNotEmpty(),
                    onJournal = onJournal.takeUnless { conversation.isolatedStory },
                    onOpenRp = onOpenRp,
                    onDiscuss = onDiscuss,
                    onEndChat = onNewChat,
                    onShowOverview = onShowOverview,
                    onExport = onExport,
                    onDelete = onDelete,
                    onHistoryCleanup = onHistoryCleanup,
                )
            }
        },
    )
    titleState.EditStateContent { title, onUpdate ->
        AlertDialog(
            onDismissRequest = {
                titleState.dismiss()
                titleTarget = null
            },
            title = {
                Text(stringResource(R.string.chat_page_edit_title))
            },
            text = {
                OutlinedTextField(
                    value = title,
                    onValueChange = onUpdate,
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        titleState.confirm()
                    }
                ) {
                    Text(stringResource(R.string.chat_page_save))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        titleState.dismiss()
                        titleTarget = null
                    }
                ) {
                    Text(stringResource(R.string.chat_page_cancel))
                }
            }
        )
    }
}

// 空对话仍可新建会话和打开 RP 设置；概览、导出和删除需要已有内容。
@Composable
private fun ChatPageMenu(
    rename: (() -> Unit)?,
    enabled: Boolean,
    onJournal: (() -> Unit)?,
    onOpenRp: () -> Unit,
    onDiscuss: (() -> Unit)?,
    onEndChat: () -> Unit,
    onShowOverview: () -> Unit,
    onExport: () -> Unit,
    onDelete: () -> Unit,
    onHistoryCleanup: (me.rerere.rikkahub.data.model.HistoryCleanupKind) -> Unit,
) {
    var manage by remember { mutableStateOf(false) }
    var expanded by remember { mutableStateOf(false) }

    @Composable
    fun MenuItem(
        text: String,
        icon: ImageVector,
        index: Int,
        count: Int,
        destructive: Boolean = false,
        itemEnabled: Boolean = enabled,
        onClick: () -> Unit,
    ) {
        DropdownMenuItem(
            text = { Text(text) },
            onClick = {
                expanded = false
                onClick()
            },
            shape = MenuDefaults.itemShape(index = index, count = count).shape,
            leadingIcon = { Icon(icon, contentDescription = null) },
            enabled = itemEnabled,
            colors = if (destructive) {
                val errorColor = MaterialTheme.colorScheme.error
                MenuDefaults.itemColors(textColor = errorColor, leadingIconColor = errorColor)
            } else {
                MenuDefaults.itemColors()
            },
        )
    }

    Box {
        IconButton(onClick = { manage = false; expanded = true }) {
            Icon(HugeIcons.MoreVertical, stringResource(R.string.more_options))
        }
        DropdownMenu(
            shape = androidx.compose.foundation.shape.RoundedCornerShape(22.dp),
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 1f),
            shadowElevation = 8.dp,
            expanded = expanded,
            onDismissRequest = { expanded = false },
        ) {
            if (!manage) {
                val count = if (onDiscuss == null) 3 else 4
                MenuItem("对话列表", HugeIcons.LeftToRightListBullet, 0, count, onClick = onShowOverview)
                if (onDiscuss != null) MenuItem("场外讨论", HugeIcons.LeftToRightListBullet, 1, count, itemEnabled = true, onClick = onDiscuss)
                MenuItem("角色卡 · 世界书 · RP 设置", HugeIcons.Setting07, count - 2, count, itemEnabled = true, onClick = onOpenRp)
                MenuItem("会话管理", HugeIcons.MoreVertical, count - 1, count, itemEnabled = enabled || onJournal != null) {
                    manage = true
                    expanded = true
                }
            } else {
                MenuItem("返回", HugeIcons.Menu03, 0, 1, itemEnabled = true) { manage = false; expanded = true }
                if (onJournal != null) MenuItem("陪伴手记与目标", HugeIcons.LeftToRightListBullet, 0, 1, itemEnabled = true, onClick = onJournal)
                if (rename != null) MenuItem(stringResource(R.string.chat_page_edit_title), HugeIcons.LeftToRightListBullet, 0, 1, onClick = rename)
                MenuItem("清除工具调用与返回", HugeIcons.Delete01, 0, 1, destructive = true) {
                    onHistoryCleanup(me.rerere.rikkahub.data.model.HistoryCleanupKind.TOOLS)
                }
                MenuItem("清除搜索结果", HugeIcons.Delete01, 0, 1, destructive = true) {
                    onHistoryCleanup(me.rerere.rikkahub.data.model.HistoryCleanupKind.SEARCH)
                }
                MenuItem("结束并新建会话", HugeIcons.MessageAdd01, 0, 1, onClick = onEndChat)
                MenuItem(stringResource(R.string.export_title), HugeIcons.Share04, 0, 1, onClick = onExport)
                MenuItem(stringResource(R.string.delete), HugeIcons.Delete01, 0, 1, destructive = true, onClick = onDelete)
            }
        }
    }
}
