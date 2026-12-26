package me.rerere.rikkahub.ui.pages.chat

import androidx.compose.animation.AnimatedVisibility
import me.rerere.rikkahub.data.rp.StAction
import me.rerere.rikkahub.data.rp.RpExtensionEngine
import me.rerere.ai.ui.UIMessagePart
import androidx.compose.runtime.produceState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListItemInfo
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.ContainedLoadingIndicator
import androidx.compose.foundation.background
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.adaptive.currentWindowDpSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.material3.TextButton
import me.rerere.rikkahub.ui.theme.ReadingTheme
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalScrollCaptureInProgress
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import dev.chrisbanes.haze.HazeState
import me.rerere.rikkahub.ui.components.ai.chatHazeSource
import java.time.LocalDate
import kotlin.math.roundToInt
import kotlin.uuid.Uuid
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.datetime.toJavaLocalDateTime
import me.rerere.rikkahub.R
import me.rerere.ai.ui.UIMessage
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.getAssistantById
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.MessageNode
import me.rerere.rikkahub.data.model.withConversation
import me.rerere.rikkahub.service.ChatError
import me.rerere.rikkahub.ui.components.message.ChatMessage
import me.rerere.rikkahub.ui.components.ui.ErrorCardsDisplay
import me.rerere.rikkahub.ui.hooks.ImeLazyListAutoScroller
import me.rerere.rikkahub.ui.theme.ChatFontProvider
import me.rerere.rikkahub.ui.theme.LocalReadingTheme
import me.rerere.rikkahub.ui.theme.readingTitleStyle
import me.rerere.rikkahub.utils.plus
import me.rerere.rikkahub.utils.toLocalString
import me.rerere.ui.components.ListSelectableItem

private const val TAG = "ChatList"
private const val LoadingIndicatorKey = "LoadingIndicator"
private const val ScrollBottomKey = "ScrollBottomKey"

@Composable
fun ChatList(
    innerPadding: PaddingValues,
    conversation: Conversation,
    state: LazyListState,
    previewListState: LazyListState,
    selectionState: ChatSelectionState,
    scrollAnchor: ChatScrollAnchorState,
    loading: Boolean,
    compressing: Boolean = false,
    processingStatus: String? = null,
    previewMode: Boolean,
    settings: Settings,
    hazeState: HazeState,
    errors: List<ChatError> = emptyList(),
    onDismissError: (Uuid) -> Unit = {},
    onClearAllErrors: () -> Unit = {},
    onRecompress: (UIMessage) -> Unit = {},
    onRegenerate: (UIMessage) -> Unit = {},
    onEdit: (UIMessage) -> Unit = {},
    onForkMessage: (UIMessage) -> Unit = {},
    onDelete: (UIMessage) -> Unit = {},
    onUpdateMessage: (MessageNode) -> Unit = {},
    onClickSuggestion: (String) -> Unit = {},
    onStoryChoice: (Uuid, String, Boolean) -> Boolean = { _, _, _ -> false },
    onTranslate: ((UIMessage, java.util.Locale) -> Unit)? = null,
    onClearTranslation: (UIMessage) -> Unit = {},
    onJumpToMessage: (Int) -> Unit = {},
    onToolApproval: ((toolCallId: String, approved: Boolean, reason: String) -> Unit)? = null,
    onToolAnswer: ((toolCallId: String, answer: String) -> Unit)? = null,
    onToggleFavorite: ((MessageNode) -> Unit)? = null,
    onConversationSystemPromptChange: ((String?) -> Unit)? = null,
    rpContent: (@Composable () -> Unit)? = null,
    activeReplyMessageId: Uuid? = null,
) {
    var located by remember(conversation.id) { mutableStateOf<Uuid?>(null) }
    LaunchedEffect(located, previewMode) {
        if (!previewMode && located != null) {
            delay(1500)
            located = null
        }
    }
    val previewProgress = rememberPreviewSwipeProgress(previewMode)
    val layoutDirection = LocalLayoutDirection.current
    val layoutDirectionSign = if (layoutDirection == LayoutDirection.Rtl) -1f else 1f
    // 概览页只在露出来的时候组合，平时不占资源
    val showPreview by remember { derivedStateOf { previewProgress.value > 0f } }
    val showNormal by remember { derivedStateOf { previewProgress.value < 1f } }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .clipToBounds(),
    ) {
        // 两页像翻页一样整体平移：聊天页向左滑出，概览页从右侧跟进
        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    val p = previewProgress.value
                    translationX = -p * size.width * layoutDirectionSign
                    alpha = if (showNormal) 1f - p * 0.4f else 0f
                },
        ) {
            ChatListNormal(
                located = located,
                innerPadding = innerPadding,
                conversation = conversation,
                state = state,
                scrollAnchor = scrollAnchor,
                loading = loading,
                compressing = compressing,
                processingStatus = processingStatus,
                activeReplyMessageId = activeReplyMessageId,
                settings = settings,
                hazeState = hazeState,
                errors = errors,
                onDismissError = onDismissError,
                onClearAllErrors = onClearAllErrors,
                onRecompress = onRecompress,
                onRegenerate = onRegenerate,
                onEdit = onEdit,
                onForkMessage = onForkMessage,
                onDelete = onDelete,
                onUpdateMessage = onUpdateMessage,
                onClickSuggestion = onClickSuggestion,
                onStoryChoice = onStoryChoice,
                onTranslate = onTranslate,
                onClearTranslation = onClearTranslation,
                onToolApproval = onToolApproval,
                onToolAnswer = onToolAnswer,
                onToggleFavorite = onToggleFavorite,
                onConversationSystemPromptChange = onConversationSystemPromptChange,
                rpContent = rpContent,
                selectionState = selectionState,
            )
        }

        if (showPreview) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        val p = previewProgress.value
                        translationX = (1f - p) * size.width * layoutDirectionSign
                        alpha = 0.4f + p * 0.6f
                    },
            ) {
                ChatListPreview(
                    innerPadding = innerPadding,
                    conversation = conversation,
                    chatListState = state,
                    listState = previewListState,
                    settings = settings,
                    hazeState = hazeState,
                    onJumpToMessage = { index ->
                        conversation.messageNodes.getOrNull(index)?.let {
                            located = it.id
                            onJumpToMessage(index)
                        }
                    },
                )
            }
        }
    }
}

// 顶部渐隐：消息滚到标题栏下面时逐渐透明，从状态栏一直淡出到标题栏下沿之外，保证标题可读。
// 让内容自己变透明而不是盖一层背景色，背景图和动态渐变背景才不会被盖住。
internal fun Modifier.topFadingEdge(height: Dp): Modifier = this
    .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
    .drawWithCache {
        val fadeHeight = height.toPx()
        val brush = Brush.verticalGradient(
            0f to Color.Transparent,
            0.6f to Color.Black.copy(alpha = 0.15f),
            1f to Color.Black,
            startY = 0f,
            endY = fadeHeight,
        )
        onDrawWithContent {
            drawContent()
            drawRect(brush, size = Size(size.width, fadeHeight), blendMode = BlendMode.DstIn)
        }
    }

@Composable
private fun ChatListNormal(
    located: Uuid?,
    innerPadding: PaddingValues,
    conversation: Conversation,
    state: LazyListState,
    scrollAnchor: ChatScrollAnchorState,
    loading: Boolean,
    compressing: Boolean,
    processingStatus: String? = null,
    activeReplyMessageId: Uuid? = null,
    settings: Settings,
    hazeState: HazeState,
    errors: List<ChatError>,
    onDismissError: (Uuid) -> Unit,
    onClearAllErrors: () -> Unit,
    onRecompress: (UIMessage) -> Unit,
    onRegenerate: (UIMessage) -> Unit,
    onEdit: (UIMessage) -> Unit,
    onForkMessage: (UIMessage) -> Unit,
    onDelete: (UIMessage) -> Unit,
    onUpdateMessage: (MessageNode) -> Unit,
    onClickSuggestion: (String) -> Unit,
    onStoryChoice: (Uuid, String, Boolean) -> Boolean,
    onTranslate: ((UIMessage, java.util.Locale) -> Unit)?,
    onClearTranslation: (UIMessage) -> Unit,
    onToolApproval: ((toolCallId: String, approved: Boolean, reason: String) -> Unit)? = null,
    onToolAnswer: ((toolCallId: String, answer: String) -> Unit)? = null,
    onToggleFavorite: ((MessageNode) -> Unit)? = null,
    onConversationSystemPromptChange: ((String?) -> Unit)? = null,
    rpContent: (@Composable () -> Unit)? = null,
    selectionState: ChatSelectionState,
) {
    val scope = rememberCoroutineScope()
    val loadingState by rememberUpdatedState(loading)
    var isRecentScroll by remember { mutableStateOf(false) }
    val conversationUpdated by rememberUpdatedState(conversation)
    val density = LocalDensity.current
    val activity = LocalContext.current as? me.rerere.rikkahub.RouteActivity

    DisposableEffect(Unit) {
        val listener: (Boolean) -> Boolean = { isVolumeUp ->
            if (settings.displaySetting.enableVolumeKeyScroll) {
                // 列表视口包含标题栏和输入区遮住的部分，翻页时只按可见区域计算
                val coveredPx = with(density) {
                    (innerPadding.calculateTopPadding() + 32.dp + innerPadding.calculateBottomPadding()).toPx()
                }
                val scrollAmount = (state.layoutInfo.viewportSize.height - coveredPx) *
                    settings.displaySetting.volumeKeyScrollRatio
                scope.launch { state.scrollBy(if (isVolumeUp) -scrollAmount else scrollAmount) }
                true
            } else false
        }
        activity?.volumeKeyListeners?.add(listener)
        onDispose {
            activity?.volumeKeyListeners?.remove(listener)
        }
    }

    fun List<LazyListItemInfo>.isAtBottom(): Boolean {
        val lastItem = lastOrNull() ?: return false
        val inputBarHeight = with(density) { innerPadding.calculateBottomPadding().toPx() }
        val lastPos = lastItem.offset + lastItem.size
        val inputPos = (state.layoutInfo.viewportEndOffset - inputBarHeight.roundToInt())
        // println("lastPos = $lastPos, inputPos = $inputPos  | ${lastPos <= inputPos - 8}")
        return lastPos <= inputPos - 8
    }

    // 聊天选择
    val selectedItems = selectionState.selectedItems
    var showExportSheet by remember { mutableStateOf(false) }

    // 自动跟随键盘滚动
    ImeLazyListAutoScroller(lazyListState = state)

    // 发送后用户消息置顶，最后一条消息把下面不够一屏的部分用空白补上
    val lastNodeMinHeight = scrollAnchor.rememberLastNodeMinHeight(
        listState = state,
        nodes = conversation.messageNodes,
        bottomKey = ScrollBottomKey,
    )

    val assistant = remember(
        settings.assistants,
        conversation.assistantId,
        conversation.config,
        conversation.modeInjectionIds,
        conversation.lorebookIds,
    ) {
        // 工作区等配置在会话开始后以会话上固定的为准
        settings.getAssistantById(conversation.assistantId)?.withConversation(conversation)
    }
    val modelById = remember(settings.providers) {
        settings.providers
            .flatMap { it.models }
            .associateBy { it.id }
    }
    val lastMessageIndex = conversation.messageNodes.lastIndex
    val waitingForInput = processingStatus == me.rerere.rikkahub.service.DuplexIdleStatus
    val activeReplyIndex = activeReplyMessageId?.let { id ->
        conversation.messageNodes.indexOfLast { it.currentMessage.id == id }.takeIf { it >= 0 }
    } ?: lastMessageIndex

    Box(
        modifier = Modifier
            .fillMaxSize(),
    ) {
        // 自动滚动到底部；发送过消息后改为用户消息置顶，回复不再跟随
        if (settings.displaySetting.enableAutoScroll) {
            LaunchedEffect(state) {
                snapshotFlow { state.layoutInfo.visibleItemsInfo }.collect { visibleItemsInfo ->
                    // println("is bottom = ${visibleItemsInfo.isAtBottom()}, scroll = ${state.isScrollInProgress}, can_scroll = ${state.canScrollForward}, loading = $loading")
                    if (!state.isScrollInProgress && loadingState && scrollAnchor.nodeId == null) {
                        if (visibleItemsInfo.isAtBottom()) {
                            state.requestScrollToItem(conversationUpdated.messageNodes.lastIndex + 10)
                            // Log.i(TAG, "ChatList: scroll to ${conversationUpdated.messageNodes.lastIndex}")
                        }
                    }
                }
            }
        }

        // 判断最近是否滚动
        LaunchedEffect(state.isScrollInProgress) {
            if (state.isScrollInProgress) {
                isRecentScroll = true
                delay(1500)
                isRecentScroll = false
            } else {
                delay(1500)
                isRecentScroll = false
            }
        }

        val rp = conversation.config?.rp?.enabled == true
        var book by rememberSaveable(conversation.id.toString()) { mutableStateOf(false) }
        var preview by remember(conversation.id) { mutableStateOf<MessageNode?>(null) }
        val reading = if (rp && book) ReadingTheme.BOOK else LocalReadingTheme.current
        preview?.let { node ->
            if (rp && !loading && !compressing) {
                StoryDraftDialog(conversation.id, node, onUpdateMessage) { preview = null }
            }
        }
        LaunchedEffect(rp, loading, compressing) {
            if (!rp || loading || compressing) preview = null
        }
        val horizontalPadding = when {
            !reading.active -> 16.dp
            currentWindowDpSize().width < 360.dp -> 10.dp
            else -> 16.dp
        }
        ChatFontProvider(displaySetting = settings.displaySetting) {
            LazyColumn(
                state = state,
                // 顶部留白放进 contentPadding，让消息可以滚动到透明标题栏下面
                contentPadding = PaddingValues(horizontal = horizontalPadding) + PaddingValues(
                    top = innerPadding.calculateTopPadding() + 12.dp,
                    bottom = (if (reading.glass) 12.dp else 24.dp) + innerPadding.calculateBottomPadding(),
                ),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(if (reading.active) 18.dp else 12.dp),
                modifier = Modifier
                    .fillMaxSize()
                    .topFadingEdge(innerPadding.calculateTopPadding() + 24.dp)
                    .chatHazeSource(state = hazeState),
            ) {
            itemsIndexed(
                items = conversation.messageNodes,
                key = { index, item -> item.id },
            ) { index, node ->
                Column(
                    modifier = (if (index == lastMessageIndex) Modifier.chatAnchorMinHeight(lastNodeMinHeight) else Modifier)
                        .then(if (node.id == located) Modifier.background(
                            MaterialTheme.colorScheme.primary.copy(alpha = 0.10f), MaterialTheme.shapes.medium
                        ) else Modifier),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    if (reading.active) {
                        val day = node.currentMessage.createdAt.toJavaLocalDateTime().toLocalDate()
                        val previousDay = conversation.messageNodes.getOrNull(index - 1)
                            ?.currentMessage?.createdAt?.toJavaLocalDateTime()?.toLocalDate()
                        if (day != previousDay) {
                            val today = LocalDate.now()
                            Text(
                                text = if (day == today) stringResource(R.string.chat_page_today)
                                else day.toLocalString(includeYear = day.year != today.year),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.align(Alignment.CenterHorizontally).padding(vertical = 6.dp),
                            )
                        }
                    }
                    val story = conversation.config?.rp
                    val original = node.currentMessage
                    val generatingNode = loading && !compressing && !waitingForInput && index == activeReplyIndex
                    val finished = !generatingNode
                    val depth = conversation.messageNodes.subList(index + 1, conversation.messageNodes.size).count { following ->
                        val item = following.currentMessage
                        !item.isContextCheckpoint && (!item.isSynthetic || item.isRpOpening) &&
                            item.role in listOf(me.rerere.ai.core.MessageRole.USER, me.rerere.ai.core.MessageRole.ASSISTANT)
                    }
                    val rendered by androidx.compose.runtime.key(original.id, original.parts, finished, story?.extensions, depth) {
                        produceState<RpRendered?>(null) {
                            if (story != null && story.enabled && finished && !original.isContextCheckpoint &&
                                (!original.isSynthetic || original.isRpOpening)
                            ) value = withContext(Dispatchers.Default) { renderStory(story, original, depth) }
                        }
                    }
                    ListSelectableItem(
                        key = node.id,
                        onSelectChange = {
                            if (!selectedItems.contains(node.id)) {
                                selectedItems.add(node.id)
                            } else {
                                selectedItems.remove(node.id)
                            }
                        },
                        selectedKeys = selectedItems,
                        enabled = selectionState.selecting,
                    ) {
                        CompositionLocalProvider(
                            LocalInteractiveStory provides if (rp && finished && story?.extensions?.interactiveHtml == true &&
                                node.role == me.rerere.ai.core.MessageRole.ASSISTANT && !original.isContextCheckpoint
                            ) InteractiveStory(if (!loading && !compressing && !selectionState.selecting && index == lastMessageIndex) {
                                { action -> when (action) {
                                    is StAction.Send -> onStoryChoice(original.id, action.line, action.asCharacter)
                                    is StAction.Draft -> { onClickSuggestion(action.line); true }
                                    StAction.Trigger -> false
                                } }
                            } else null) else null,
                            LocalStaticRpBeauty provides (rp && finished &&
                                story?.extensions?.let { ext ->
                                    (ext.rulesEnabled && ext.visualRulesEnabled && ext.rules.any { it.enabled && it.staticHtml }) ||
                                        (ext.directMarkup && original.role == me.rerere.ai.core.MessageRole.ASSISTANT)
                                } == true),
                            LocalDirectRpMarkup provides (rp && finished && story?.extensions?.directMarkup == true &&
                                original.role == me.rerere.ai.core.MessageRole.ASSISTANT),
                            LocalReadingTheme provides reading,
                            LocalStoryPreview provides if (rp && !loading && !compressing) {
                                { candidate: MessageNode -> preview = candidate }
                            } else null,
                        ) {
                            ChatMessage(
                                storyReading = rp && book,
                                renderedParts = rendered?.parts,
                                onRecompress = { onRecompress(node.currentMessage) },
                                compressionBusy = loading,
                                node = node,
                                model = node.currentMessage.modelId?.let(modelById::get)
                                    ?: node.currentMessage.snapshotModel(),
                                assistant = assistant,
                                loading = generatingNode,
                                onRegenerate = {
                                    onRegenerate(node.currentMessage)
                                },
                                onEdit = {
                                    onEdit(node.currentMessage)
                                },
                                onFork = {
                                    onForkMessage(node.currentMessage)
                                },
                                onDelete = {
                                    onDelete(node.currentMessage)
                                },
                                onShare = {
                                    // 默认选中从第一条到这一条
                                    selectionState.start(
                                        conversation.messageNodes.map { it.id }
                                            .subList(0, conversation.messageNodes.indexOf(node) + 1)
                                    )
                                },
                                onUpdate = {
                                    onUpdateMessage(it)
                                },
                                isFavorite = node.isFavorite,
                                onToggleFavorite = onToggleFavorite?.let { toggle -> { toggle(node) } },
                                onTranslate = onTranslate,
                                onClearTranslation = onClearTranslation,
                                onToolApproval = onToolApproval,
                                onToolAnswer = onToolAnswer,
                                lastMessage = index == lastMessageIndex || generatingNode,
                            )
                        }
                    }
                    if (original.proactive || original.sequenceId != null) {
                        Text(
                            text = buildString {
                                if (original.proactive) append("主动消息 · ")
                                append(original.createdAt.time.toString().take(5))
                                if (!finished) append(" · 发送中")
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    rendered?.let { output ->
                        output.status.forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
                        output.warnings.take(3).forEach {
                            Text(it, style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        output.choices?.let { options ->
                            var clicked by remember(original.id, original.parts) { mutableStateOf(false) }
                            val actionable = !loading && !compressing && !selectionState.selecting && index == lastMessageIndex && !clicked
                            if (actionable && story != null) {
                                Text(options.heading, style = MaterialTheme.typography.titleSmall)
                                options.options.forEachIndexed { number, option ->
                                    androidx.compose.material3.OutlinedButton(
                                        onClick = {
                                            if (!clicked) {
                                                val template = story.extensions.rules.firstOrNull { it.enabled && it.choiceTemplate }
                                                val line = RpExtensionEngine.choiceLine(story, option)
                                                if (template?.choiceDraft == true) onClickSuggestion(line)
                                                else clicked = onStoryChoice(original.id, line, !template?.choiceSpeaker.isNullOrBlank())
                                            }
                                        },
                                        modifier = Modifier.fillMaxWidth(),
                                    ) { Text("${number + 1}  $option", Modifier.fillMaxWidth()) }
                                }
                                Text(options.tips, style = MaterialTheme.typography.bodySmall)
                            } else if (clicked || conversation.messageNodes.getOrNull(index + 1)?.currentMessage?.isRpDirection == true) {
                                Text("已选定剧情走向", style = MaterialTheme.typography.labelMedium)
                            }
                        }
                    }
                    if (rp && !selectionState.selecting && node.role == me.rerere.ai.core.MessageRole.ASSISTANT &&
                        !node.currentMessage.isContextCheckpoint
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (index == lastMessageIndex) TextButton(onClick = {
                                state.requestScrollToItem(state.firstVisibleItemIndex, state.firstVisibleItemScrollOffset)
                                book = !book
                            }) { Text(if (book) "聊天" else "阅读") }
                            if (!loading && !compressing && node.messages.size > 1) {
                                TextButton(onClick = { preview = node }) {
                                    Text(if (node.currentMessage.isRpOpening) "开场白 ${node.selectIndex + 1}/${node.messages.size}" else "版本与拼稿")
                                }
                            }
                        }
                    }
                    // 加载行放在最后一条消息的 item 里，置顶补的空白才会在它下面，而不是把它挤到输入框上面
                    if (loading && index == (if (waitingForInput || compressing) lastMessageIndex else activeReplyIndex)) {
                        ChatLoadingIndicator(
                            processingStatus = processingStatus,
                            modifier = Modifier.align(Alignment.CenterHorizontally),
                        )
                    }
                }
            }

            if (!loading && !compressing && rpContent != null && conversation.messageNodes.none { node ->
                    node.messages.any { it.role == me.rerere.ai.core.MessageRole.USER && !it.isSynthetic }
                }) {
                item(key = "ConversationRp") { rpContent() }
            }

            if (!loading && assistant?.allowConversationSystemPrompt == true && onConversationSystemPromptChange != null) {
                item(key = "ConversationSystemPrompt") {
                    ConversationSystemPromptButton(
                        customSystemPrompt = conversation.customSystemPrompt,
                        onSystemPromptChange = onConversationSystemPromptChange,
                    )
                }
            }

            // 还没有消息时没有地方放加载行，单独占一项
            if (loading && conversation.messageNodes.isEmpty()) {
                item(LoadingIndicatorKey) {
                    ChatLoadingIndicator(processingStatus = processingStatus)
                }
            }

            // 为了能正确滚动到这
            item(ScrollBottomKey) {
                Spacer(
                    Modifier
                        .fillMaxWidth()
                        .height(5.dp)
                )
            }
            }
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            if (conversation.messageNodes.isEmpty() && !loading && reading.active &&
                assistant?.allowConversationSystemPrompt != true
            ) {
                Column(
                    modifier = Modifier.align(Alignment.Center).padding(horizontal = 20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text("续", style = readingTitleStyle(MaterialTheme.typography.displaySmall), color = MaterialTheme.colorScheme.primary)
                    Text(
                        text = "今天想聊些什么？",
                        style = readingTitleStyle(MaterialTheme.typography.headlineSmallEmphasized),
                        textAlign = TextAlign.Center,
                    )
                }
            }
            // 错误消息卡片
            ErrorCardsDisplay(
                errors = errors,
                onDismissError = onDismissError,
                onClearAllErrors = onClearAllErrors,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .zIndex(5f)
            )

            // 完成选择
            ChatSelectionToolbar(
                state = selectionState,
                allIds = conversation.messageNodes.map { it.id },
                onConfirm = {
                    selectionState.selecting = false
                    if (conversation.messageNodes.any { it.id in selectedItems }) {
                        showExportSheet = true
                    }
                },
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .offset(y = -(48).dp),
            )

            // 导出对话框
            ChatExportSheet(
                visible = showExportSheet,
                onDismissRequest = {
                    showExportSheet = false
                    selectedItems.clear()
                },
                conversation = conversation,
                selectedMessages = conversation.messageNodes.filter { it.id in selectedItems }
                    .map { it.currentMessage }
            )

            val captureProgress = LocalScrollCaptureInProgress.current

            // 消息快速跳转
            MessageJumper(
                show = isRecentScroll && !state.isScrollInProgress && settings.displaySetting.showMessageJumper && !captureProgress,
                onLeft = settings.displaySetting.messageJumperOnLeft,
                scope = scope,
                state = state
            )

            // Suggestion
            if (conversation.chatSuggestions.isNotEmpty() && !captureProgress) {
                ChatSuggestionsRow(
                    conversation = conversation,
                    onClickSuggestion = onClickSuggestion,
                    modifier = Modifier.align(Alignment.BottomCenter)
                )
            }
        }
    }
}

// 压缩时也用这一行，processingStatus 显示的是压缩中
@Composable
private fun ChatLoadingIndicator(processingStatus: String?, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier.padding(8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (processingStatus != me.rerere.rikkahub.service.DuplexIdleStatus) {
            ContainedLoadingIndicator(modifier = Modifier.size(28.dp))
        }
        AnimatedVisibility(
            visible = processingStatus != null,
        ) {
            Text(
                text = processingStatus ?: "",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

private data class RpRendered(
    val parts: List<UIMessagePart>,
    val status: List<String>,
    val choices: RpExtensionEngine.Choices?,
    val warnings: List<String>,
)

private suspend fun renderStory(
    config: me.rerere.rikkahub.data.rp.RpConfig,
    message: me.rerere.ai.ui.UIMessage,
    depth: Int,
): RpRendered? {
    if (message.role !in listOf(me.rerere.ai.core.MessageRole.USER, me.rerere.ai.core.MessageRole.ASSISTANT)) return null
    val user = message.role == me.rerere.ai.core.MessageRole.USER
    val status = mutableListOf<String>()
    val warnings = linkedSetOf<String>()
    var choices: RpExtensionEngine.Choices? = null
    val parts = message.parts.map { part ->
        if (part !is UIMessagePart.Text) part else {
            val view = RpExtensionEngine.viewCompatible(config, part.text, user, depth = depth)
            view.status?.let { status.add(it) }
            warnings.addAll(view.warnings)
            val result = if (user || choices != null) null else RpExtensionEngine.choices(config, view.text)
            if (result != null) choices = result
            val text = result?.text ?: view.text
            val displayed = if (!user && config.extensions.directMarkup) {
                try { me.rerere.rikkahub.data.rp.RpStaticBeauty.directMarkdown(text) }
                catch (_: RuntimeException) { warnings += "直接 HTML/SVG 排版超限，保留原文"; text }
            } else text
            part.copy(text = displayed)
        }
    }
    return RpRendered(parts, status, choices, warnings.toList())
}
