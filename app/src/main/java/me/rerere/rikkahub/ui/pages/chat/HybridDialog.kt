package me.rerere.rikkahub.ui.pages.chat

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import me.rerere.rikkahub.data.ai.tools.local.LocalToolOption
import me.rerere.rikkahub.data.model.*
import me.rerere.rikkahub.data.rp.*

@Composable
internal fun HybridDialog(
    conversation: Conversation,
    assistant: Assistant,
    generating: Boolean,
    supportsTools: Boolean,
    vm: ChatVM,
    onClose: () -> Unit,
    onEditor: () -> Unit,
    onCreated: (Conversation) -> Unit,
) {
    val contextForToast = androidx.compose.ui.platform.LocalContext.current
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    val source = remember { conversation }
    val scope = rememberCoroutineScope()
    val writing = source.writingForAssistant(assistant)
    val rp = source.config?.rp
    var busy by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<String?>(null) }
    var library by remember { mutableStateOf(false) }
    var picking by remember { mutableStateOf(false) }
    var world by remember { mutableStateOf<RpConfig?>(null) }
    var draft by remember { mutableStateOf<String?>(null) }
    var pending by remember { mutableStateOf<RpImportConfirmation<HybridCardReview, Conversation>?>(null) }
    var grants by remember { mutableStateOf(emptySet<LocalToolOption>()) }
    val ready = conversation === source && !generating && !conversation.isAwaitingToolApproval
    val currentReady by rememberUpdatedState(ready)
    val allowed = if (supportsTools && assistant.id == source.assistantId)
        writingOptions.keys.intersect(assistant.localTools.toSet()) else emptySet()

    fun runAction(block: suspend () -> Unit) {
        if (busy || !currentReady || !lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) return
        busy = true
        failure = null
        scope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failure = (e.message ?: "操作失败").take(500)
            } finally {
                busy = false
            }
        }
    }

    fun preview(text: String) = runAction {
        pending?.cancel()
        pending = null
        draft = text
        picking = false
        grants = emptySet()
        val result = withContext(Dispatchers.Default) { reviewCardMessage(text) }
        if (currentReady) pending = RpImportConfirmation(HybridCardReview(result.first, result.second, false), source)
    }

    DisposableEffect(source) { onDispose { pending?.cancel() } }
    if (library && ready) {
        RpCardLibraryDialog(onClose = { library = false }, applyLabel = "选取并预览用途") { card ->
            library = false
            runAction {
                pending?.cancel()
                pending = null
                draft = null
                grants = emptySet()
                val (checked, report) = withContext(Dispatchers.Default) { validateHybridCard(card.source.toString()) }
                if (currentReady) pending = RpImportConfirmation(HybridCardReview(checked, report, true), source)
            }
        }
        return
    }

    val ticket = pending
    val book = world
    fun confirm(action: CardAction) = runAction {
        val review = checkNotNull(ticket)
        check(pending === review && vm.conversation.value === source)
        val chosen = if (action == CardAction.WRITE) grants else emptySet()
        pending = null
        val created = vm.applyCard(source, review, action, chosen)
        currentCoroutineContext().ensureActive()
        if (currentReady && vm.conversation.value === source &&
            lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)
        ) {
            onClose()
            if (created != null) onCreated(created)
            else android.widget.Toast.makeText(contextForToast, "已存入角色库（相同卡片自动去重）", android.widget.Toast.LENGTH_SHORT).show()
        }
    }

    AlertDialog(
        onDismissRequest = { if (!busy) { pending?.cancel(); onClose() } },
        title = { Text(when {
            book != null -> "会话世界书"
            ticket != null -> "核对角色和用途"
            picking -> "选择已完成的助手消息"
            draft != null -> "编辑角色卡副本"
            else -> "角色与知识"
        }) },
        text = {
            val scroll = rememberScrollState()
            LaunchedEffect(ticket, picking, book != null, draft != null) { scroll.scrollTo(0) }
            Column(Modifier.fillMaxWidth().verticalScroll(scroll),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                failure?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                when {
                    !ready -> Text("正在生成、等待审批或会话已变化。请完成后重新打开。")
                    book != null -> {
                        Text("仅绑定可信资料。相对条目作为系统参考资料，深度条目可模拟用户或助手。普通对话无预设出口。")
                        if (book.world?.chatRolePlacement == false) Text("旧绑定仍只发送系统参考资料。重新导入后可使用分层角色。")
                        val settings by vm.settings.collectAsState()
                        val window = worldInputWindow(settings.getChatModelOf(source)?.contextLength, assistant.maxTokens)
                        RpWorldEditor(book, false, {}, window, onPageChange = { scope.launch { scroll.scrollTo(0) } }) {
                            world = book.copy(world = it)
                        }
                        if (book.world != null) {
                            val preview by produceState("", book, window, source) {
                                value = ""
                                value = withContext(Dispatchers.Default) {
                                    val history = source.currentMessages
                                    val warnings = linkedSetOf<String>()
                                    val profile = writing?.profile ?: RpProfile(user = "用户", character = assistant.name.ifBlank { "助手" })
                                    val messages = history.withChatKnowledge(book.world, profile, history, window, warnings)
                                    val ids = history.map { it.id }.toSet()
                                    val added = messages.withIndex().filter { it.value.id !in ids }
                                    buildString {
                                        append("当前分支试算（未含系统前缀和上下文裁剪）· 新增 ${added.size} 条")
                                        for ((index, msg) in added.take(8)) append("\n#${index + 1} ${msg.role} · ${msg.toText().take(96)}")
                                        warnings.take(12).forEach { append("\n$it") }
                                        if (warnings.size > 12 || added.size > 8) append("\n仅展示部分结果")
                                    }
                                }
                            }
                            Text(preview, style = MaterialTheme.typography.bodySmall)
                        }
                        Button(enabled = !busy, onClick = {
                            runAction { vm.updateChatWorld(source, book.world); onClose() }
                        }) { Text("保存到本会话") }
                    }
                    ticket != null -> {
                        val (card, report) = ticket.value
                        Text(card.profile.character, style = MaterialTheme.typography.titleMedium)
                        Text(report)
                        var full by remember(ticket) { mutableStateOf(false) }
                        TextButton(onClick = { full = !full }) { Text(if (full) "收起 JSON" else "预览将保存的 JSON（已过滤凭据）") }
                        if (full) {
                            OutlinedTextField(card.source.toString(), {}, readOnly = true, maxLines = 8)
                        }
                        Text("资料 · ${card.profile.description}\n性格 · ${card.profile.personality}")
                        Text("故事场景 · ${card.profile.scenario}\n开场 · ${card.openings.firstOrNull { it.isNotBlank() }.orEmpty()}")
                        Text(card.warnings.joinToString("\n"), style = MaterialTheme.typography.bodySmall)
                        val save = if (draft != null) "入库并" else ""
                        if (!ticket.value.fromLibrary) {
                            TextButton(enabled = !busy, onClick = { ticket.cancel(); pending = null; grants = emptySet() }) {
                                Text("查看或编辑完整 JSON")
                            }
                            FilledTonalButton(enabled = !busy, onClick = { confirm(CardAction.SAVE) }) { Text("仅保存到角色库") }
                        }
                        Text("新会话沿用当前模型（不支持持续推理），不带历史、记忆、世界书或脚本。原会话不变。入库后若新建失败，可从库重试。")
                        Text("故事 · 基础预设，使用卡片开场。工具关闭，可在 RP 设置单独开启提问。")
                        Button(enabled = !busy, onClick = { confirm(CardAction.STORY) }) { Text("${save}新开 RP 故事") }
                        Text("创作 · 仅姓名、资料与性格，无剧情或预设。下列工具来自助手「${assistant.name}」，按原审批。")
                        if (allowed.isEmpty()) Text("没有可用的创作工具")
                        allowed.forEach { option ->
                            Row {
                                Checkbox(option in grants, enabled = !busy, onCheckedChange = {
                                    grants = if (it) grants + option else grants - option
                                })
                                Text(writingOptions.getValue(option), Modifier.padding(top = 12.dp))
                            }
                        }
                        Button(enabled = !busy && allowed.containsAll(grants), onClick = { confirm(CardAction.WRITE) }) {
                            Text("${save}确认新开角色创作")
                        }
                    }
                    draft != null -> {
                        OutlinedTextField(draft.orEmpty(), {
                            if (it.length <= CARD_EDIT_LIMIT) { draft = it; failure = null }
                            else failure = "超过编辑上限"
                        }, enabled = !busy, minLines = 5, maxLines = 12)
                        Button(enabled = !busy, onClick = { preview(draft.orEmpty()) }) { Text("重新预检并预览") }
                    }
                    picking -> {
                        Text("只接受单段完整 JSON 或单个 JSON 围栏，最多 128 Ki 字符。不会改动原消息。")
                        val candidates = remember(source) {
                            source.currentMessages.mapIndexedNotNull { index, message ->
                                message.cardText()?.let { index + 1 to it }
                            }.asReversed()
                        }
                        if (candidates.isEmpty()) Text("没有已完成的纯文本回复")
                        var count by remember { mutableIntStateOf(10) }
                        candidates.take(count).forEach { (index, text) ->
                            FilledTonalButton(enabled = !busy, onClick = { preview(text) }) {
                                Text("第 ${index} 条 · ${text.take(96)}")
                            }
                        }
                        if (count < candidates.size) TextButton(onClick = { count += 10 }) { Text("更早的消息") }
                    }
                    else -> {
                        Text(when {
                            writing != null -> "角色创作 · ${writing.profile.character} · 无剧情预设\n助手「${assistant.name}」工具 · " +
                                source.writingTools(assistant).intersect(allowed).joinToString { writingOptions.getValue(it) }.ifEmpty { "关闭" }
                            source.isolatedStory -> "隔离故事 · ${rp?.profile?.character.orEmpty()} · 预设顺序 ${rp?.preset?.selectedOrder ?: "无"}\n提问许可见本会话 RP 设置"
                            else -> "普通聊天 · ${assistant.name} · 工具沿用助手及会话设置"
                        })
                        if (writing == null) FilledTonalButton(onClick = onEditor) { Text("RP 设置与剧情编辑") }
                        FilledTonalButton(onClick = { picking = true }) { Text("从消息选择角色卡") }
                        FilledTonalButton(onClick = { library = true }) { Text("从角色库开始创作或故事") }
                        if (source.canBindChatWorld()) {
                            val bound = source.config?.chatWorld
                            FilledTonalButton(onClick = { world = RpConfig(world = bound) }) {
                                Text("会话世界书 · " + when (bound?.enabled) { true -> "开启"; false -> "关闭"; null -> "未绑定" })
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(enabled = !busy, onClick = { ticket?.cancel(); onClose() }) { Text("关闭") } },
    )
}
