package me.rerere.rikkahub.ui.pages.chat

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.SecondaryScrollableTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.ArrowLeft01
import me.rerere.hugeicons.stroke.Download01
import me.rerere.hugeicons.stroke.PencilEdit01
import me.rerere.hugeicons.stroke.Menu03
import me.rerere.rikkahub.ui.components.ui.AutoAIIcon
import me.rerere.rikkahub.ui.components.ui.longPressReorder
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.rerere.rikkahub.data.rp.embeddedBook
import me.rerere.rikkahub.data.rp.currentImportWarnings
import me.rerere.rikkahub.data.rp.RpCharacterCard
import me.rerere.rikkahub.data.rp.basicRpPreset
import me.rerere.rikkahub.data.rp.withCard
import me.rerere.rikkahub.data.rp.replacePreset
import me.rerere.rikkahub.data.rp.restoreRole
import me.rerere.rikkahub.data.rp.requiresHistoryConsent
import me.rerere.rikkahub.data.rp.forIndependentStory
import me.rerere.rikkahub.data.rp.RpMvuOptions
import me.rerere.rikkahub.data.rp.openingMessages
import me.rerere.rikkahub.data.rp.RpAssembler
import me.rerere.rikkahub.data.rp.worldInputWindow
import me.rerere.rikkahub.ui.pages.extensions.DocumentImport
import me.rerere.rikkahub.data.rp.RpConfig
import me.rerere.rikkahub.data.rp.RpEntry
import me.rerere.rikkahub.data.rp.RpImportPreflight
import me.rerere.rikkahub.data.rp.RpImportConfirmation
import me.rerere.rikkahub.data.rp.RpPreset
import me.rerere.rikkahub.data.rp.RpOrderItem
import me.rerere.rikkahub.data.rp.TavernRuntimeState
import me.rerere.rikkahub.ui.components.ui.CardGroup
import me.rerere.rikkahub.ui.theme.readingBackdrop
import me.rerere.rikkahub.ui.theme.readingPageContainer

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
fun RpEditor(
    config: RpConfig,
    defaultUser: String,
    defaultCharacter: String,
    assistantSystemPrompt: String,
    generating: Boolean,
    onDismiss: () -> Unit,
    onSave: suspend (RpConfig) -> Unit,
    onPreview: suspend (RpConfig) -> RpAssembler.Result,
    assistantDefaults: Boolean = false,
    onNewStory: (suspend (RpConfig) -> Unit)? = null,
    conversationId: String? = null,
    supportsAskUser: Boolean = false,
    modelContextLength: Int? = null,
    assistantMaxTokens: Int? = null,
    budgetMeasuredTokens: Long? = null,
    globalRequestBudget: Int = 96000,
    globalRequestBudgetStrict: Boolean = false,
    hasHistory: Boolean = false,
) {
    val initial = config.copy(preset = config.preset ?: basicRpPreset(), profile = config.profile.copy(
        user = config.profile.user.ifBlank { defaultUser },
        character = config.profile.character.ifBlank { defaultCharacter },
    ))
    var pickWorld by remember { mutableStateOf(false) }
    var pickExtensions by remember { mutableStateOf(false) }
    var page by remember { mutableStateOf(1) }
    var importing by remember { mutableStateOf(false) }
    var discard by remember { mutableStateOf(false) }
    var confirmStory by remember { mutableStateOf(false) }
    var draft by remember { mutableStateOf(initial) }
    var cardChoice by remember { mutableStateOf<RpImportConfirmation<RpCharacterCard, RpConfig>?>(null) }
    val changingStoryRole = draft.requiresHistoryConsent(initial, hasHistory)
    var inheritHistory by remember(draft.card, hasHistory) { mutableStateOf(false) }
    fun selectCard(card: RpCharacterCard) {
        if (draft.card != card && (draft.world != null || draft.extensions.mvu != RpMvuOptions())) {
            cardChoice = RpImportConfirmation(card, draft)
        } else draft = draft.withCard(card)
    }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var showErrorDetails by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var showBudget by remember { mutableStateOf(false) }
    var showReport by remember { mutableStateOf(false) }
    var showProfile by remember { mutableStateOf(false) }
    var showCardLibrary by remember { mutableStateOf(false) }
    var showRoleCardPreview by remember { mutableStateOf(false) }
    var showRoleDocument by remember { mutableStateOf(false) }
    var showMigration by remember { mutableStateOf(false) }
    var migrationText by remember { mutableStateOf("") }
    var pendingCard by remember { mutableStateOf<RpImportConfirmation<Pair<RpCharacterCard, RpImportPreflight.Report>, RpConfig>?>(null) }
    var pendingPreset by remember { mutableStateOf<RpImportConfirmation<Pair<RpPreset, RpImportPreflight.Report>, RpConfig>?>(null) }
    var editing by remember { mutableStateOf<RpEntry?>(null) }
    var preview by remember { mutableStateOf<RpAssembler.Result?>(null) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null && !busy) {
            val before = draft
            busy = true
            pendingPreset = null
            pendingCard = null
            errorMessage = null
            scope.launch {
                try {
                    val (preset, report) = withContext(Dispatchers.IO) {
                        try {
                            val caller = currentCoroutineContext()
                            context.contentResolver.openInputStream(uri)?.use {
                                RpImportPreflight.preset(it, checkCancelled = { caller.ensureActive() })
                            } ?: error("无法打开预设文件，请确认文件已下载到本机。")
                        } catch (e: SecurityException) {
                            throw IllegalArgumentException("无法读取所选文件，请重新选择并允许访问。", e)
                        }
                    }
                    if (draft == before) pendingPreset = RpImportConfirmation(preset to report, before)
                    else errorMessage = "草稿已改变，请重新选择预设"
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    errorMessage = "预设导入失败：${(e.message ?: "无法解析所选文件").take(1200)}"
                    showErrorDetails = true
                } finally { busy = false }
            }
        }
    }
    val cardLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null && !busy) {
            val before = draft
            busy = true
            pendingPreset = null
            pendingCard = null
            errorMessage = null
            scope.launch {
                try {
                    val selected = withContext(Dispatchers.IO) {
                        val caller = currentCoroutineContext()
                        context.contentResolver.openInputStream(uri)?.use {
                            RpImportPreflight.card(it, checkCancelled = { caller.ensureActive() })
                        } ?: error("无法读取角色卡")
                    }
                    if (draft == before) pendingCard = RpImportConfirmation(selected, before)
                    else errorMessage = "草稿已改变，请重新选择角色卡"
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    errorMessage = e.message ?: "角色卡导入失败"
                } finally { busy = false }
            }
        }
    }
    val preset = draft.preset
    val order = preset?.orders?.find { it.id == preset.selectedOrder }
    fun changeOrder(items: List<RpOrderItem>) {
        if (preset == null || order == null) return
        draft = draft.copy(preset = preset.copy(orders = preset.orders.map {
            if (it.id == order.id) it.copy(items = items) else it
        }))
    }
    val rows = remember(order, preset) {
        val ids = order?.items.orEmpty().mapTo(hashSetOf()) { it.identifier }
        order?.items.orEmpty() + preset?.entries.orEmpty().filterNot { it.identifier in ids }.map { RpOrderItem(it.identifier) }
    }
    val entries = remember(preset) { preset?.entries.orEmpty().associateBy { it.identifier } }
    fun move(from: Int, to: Int) {
        if (from in rows.indices && to in rows.indices && from != to)
            changeOrder(rows.toMutableList().apply { add(to, removeAt(from)) })
    }
    fun leave() {
        if (!busy) { if (draft == initial) onDismiss() else discard = true }
    }
    fun save(newStory: Boolean) {
        if (busy || generating || (!newStory && changingStoryRole && !inheritHistory)) return
        confirmStory = false
        busy = true
        scope.launch {
            try {
                if (newStory) checkNotNull(onNewStory)(draft.forIndependentStory()) else if (assistantDefaults) onSave(draft.copy(extensions = draft.extensions.copy(
                    tavernScripts = emptyList(), tavernRuntimeState = TavernRuntimeState(), tavernCheckpoints = emptyList(),
                ))) else onSave(draft)
                onDismiss()
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { errorMessage = e.message ?: "保存失败" }
            finally { busy = false }
        }
    }
    fun requestSave() {
        discard = false
        if (changingStoryRole || (hasHistory && draft.enabled && initial.openingIndex != draft.openingIndex)) {
            inheritHistory = false
            confirmStory = true
        } else save(false)
    }
    // 每个 RP 页面分别保留滚动位置（含新增美化页）。
    val lists = listOf(rememberLazyListState(), rememberLazyListState(), rememberLazyListState(), rememberLazyListState(), rememberLazyListState())
    Dialog(onDismissRequest = ::leave, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Surface(Modifier.fillMaxSize(), color = readingPageContainer()) {
            Column(Modifier.fillMaxSize().readingBackdrop()
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
                .imePadding().padding(horizontal = 12.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = ::leave) { Icon(HugeIcons.ArrowLeft01, "返回") }
                    Text(if (assistantDefaults) "助手默认 RP · 新会话" else "RP 设置 · 仅本会话", Modifier.weight(1f),
                        style = MaterialTheme.typography.titleMedium, maxLines = 1)
                    Box {
                        IconButton(enabled = !busy, onClick = { importing = true }) { Icon(HugeIcons.Download01, "导入") }
                        DropdownMenu(
                            expanded = importing,
                            onDismissRequest = { importing = false },
                            shape = RoundedCornerShape(22.dp),
                            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 1f),
                            shadowElevation = 8.dp,
                        ) {
                            DropdownMenuItem(text = { Text("预设文件（支持无后缀）") }, onClick = {
                                importing = false
                                launcher.launch(arrayOf("*/*"))
                            })
                            if (!assistantDefaults) DropdownMenuItem(text = { Text("世界书") }, onClick = {
                                importing = false
                                pickWorld = true
                                page = 2
                            })
                            DropdownMenuItem(text = { Text("美化正则") }, onClick = { importing = false; pickExtensions = true; page = 4 })
                            DropdownMenuItem(text = { Text("快捷回复") }, onClick = { importing = false; pickExtensions = true; page = 3 })
                        }
                    }
                    TextButton(enabled = !busy && !generating && (!draft.enabled || order != null), onClick = ::requestSave) { Text("保存") }
                }
                val tabs = listOf("角色", "预设", "世界书", "扩展", "美化")
                    .mapIndexed { index, label -> index to label }.filter { !assistantDefaults || it.first != 2 }
                SecondaryScrollableTabRow(
                    selectedTabIndex = tabs.indexOfFirst { it.first == page }.coerceAtLeast(0),
                    edgePadding = 0.dp,
                    minTabWidth = 64.dp,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    tabs.forEach { (index, label) ->
                        Tab(selected = page == index, onClick = { page = index },
                            text = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) })
                    }
                }
                if (generating) Text("生成中无法保存 RP 设置，请先停止生成。", color = MaterialTheme.colorScheme.error)
                errorMessage?.let { msg ->
                    TextButton(onClick = { showErrorDetails = true }) { Text(msg, maxLines = 2, overflow = TextOverflow.Ellipsis) }
                }
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                key(page) {
                val listState = lists[page]
                val drag = rememberReorderableLazyListState(listState) { from, to ->
                    move(rows.indexOfFirst { it.identifier == from.key }, rows.indexOfFirst { it.identifier == to.key })
                }
                LazyColumn(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    state = listState,
                    contentPadding = WindowInsets.navigationBars.only(WindowInsetsSides.Bottom).asPaddingValues(),
                    verticalArrangement = Arrangement.spacedBy(if (page == 1) 3.dp else 8.dp),
                ) {
                    if (page == 0 || page == 1) item {
                        CardGroup {
                            item(
                                headlineContent = { Text("启用 RP") },
                                supportingContent = { Text("隔离普通身份、记忆、Dreaming、搜索及工具；保留本轮输入和有效历史/摘要。") },
                                onClick = { if (order != null && !busy) draft = draft.copy(enabled = !draft.enabled) },
                                trailingContent = { Switch(checked = draft.enabled, enabled = order != null && !busy, onCheckedChange = { draft = draft.copy(enabled = it) }) },
                            )
                            if (onNewStory != null && draft.enabled && draft.card != null) item(
                                headlineContent = { Text("用当前配置另开存档") },
                                supportingContent = { Text("沿用角色、预设和选中开场，原存档不变。") },
                                onClick = { if (order != null) save(true) },
                            )
                            item(
                                headlineContent = { Text("Responses 兼容模式 · 合并系统消息") },
                                supportingContent = { Text("仅当网关不支持历史中的系统消息时开启。所有系统规则将前置到 instructions，失去深度和后置位置。") },
                                onClick = { if (!busy) draft = draft.copy(responsesMergeSystems = !draft.responsesMergeSystems) },
                                trailingContent = { Switch(checked = draft.responsesMergeSystems, enabled = !busy, onCheckedChange = { draft = draft.copy(responsesMergeSystems = it) }) },
                            )
                        }
                    }
                    if (page == 4 && !assistantDefaults && conversationId != null) item {
                        if (draft.card != initial.card || draft.profile.character != initial.profile.character || !config.enabled) {
                            Text("角色立绘：请先启用 RP 并保存角色设置，再回来配置当前角色。",
                                style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp))
                        } else {
                            // Bind to the persisted role, not a draft with an unsaved identity.
                            PortraitSettings(conversationId, config)
                        }
                    }
                    if (page == 3 || page == 4) item {
                        if (!draft.enabled) {
                            TextButton(enabled = order != null, onClick = { draft = draft.copy(enabled = true) }) {
                                Text(if (order == null) "请先在预设页选择顺序" else "RP 未开启 · 点此启用")
                            }
                        }
                        RpExtensionPanel(draft, pickExtensions, { pickExtensions = false }, allowTavernScripts = !assistantDefaults, beautyOnly = page == 4,
                            conversationId = conversationId.takeUnless { assistantDefaults }, supportsAskUser = supportsAskUser) { draft = draft.copy(extensions = it) }
                    }
                    if (page == 0) item {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            val currentCard = draft.card
                            Text(currentCard?.profile?.character ?: "角色资料",
                                Modifier.weight(1f).clickable(enabled = currentCard != null, onClickLabel = "查看角色卡内容") { showRoleCardPreview = true },
                                style = MaterialTheme.typography.titleMedium,
                                color = if (currentCard != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                                maxLines = 2, overflow = TextOverflow.Ellipsis)
                            IconButton(enabled = !busy, onClick = { showCardLibrary = true },
                                modifier = Modifier.semantics { contentDescription = "打开酒馆角色卡库" }) {
                                AutoAIIcon(name = "tavern")
                            }
                            IconButton(onClick = { showProfile = !showProfile }) { Icon(HugeIcons.PencilEdit01, "编辑角色") }
                        }
                        if (!assistantDefaults && conversationId != null) {
                            TextButton(onClick = { page = 4 }) { Text("立绘设置") }
                        }
                    }
                    if (page == 0) item {
                        CardGroup {
                            item(
                                headlineContent = { Text("从当前助手迁移人设") },
                                supportingContent = { Text("RP 不自动读取普通助手提示词。预览并复制到本会话角色描述；不删除源内容，顶部保存后生效。") },
                                onClick = {
                                    if (!busy) {
                                        if (assistantSystemPrompt.isBlank()) errorMessage = "当前助手提示词为空，没有可迁移的人设"
                                        else { migrationText = assistantSystemPrompt; showMigration = true }
                                    }
                                },
                            )
                            if (draft.enabled && draft.profile.description.isBlank() && draft.profile.personality.isBlank()) {
                                item(headlineContent = { Text("注意：RP 角色描述与性格均为空") },
                                    supportingContent = { Text("助手原有人设不会自动发送。请迁移人设或填写资料，并在请求预览中确认。") },
                                    onClick = { showProfile = true })
                            }

                            if (draft.enabled && order != null && preset != null) {
                                val fields = listOf(
                                    Triple("角色描述", draft.profile.description, "charDescription" to "description"),
                                    Triple("性格", draft.profile.personality, "charPersonality" to "personality"),
                                    Triple("场景", draft.profile.scenario, "scenario" to "scenario"),
                                    Triple("用户身份", draft.profile.persona, "personaDescription" to "persona"),
                                )
                                val missing = fields.filter { (_, value, names) ->
                                    value.isNotBlank() && order.items.filter { it.enabled }.none { ref ->
                                        val entry = preset.entries.find { it.identifier == ref.identifier }
                                        entry != null && !entry.hasTriggers && entry.role in listOf("system", "user", "assistant") &&
                                            ((entry.marker && entry.position == 0 && entry.identifier == names.first) ||
                                                (!entry.marker && (entry.position == 0 || (entry.position == 1 && entry.depth == 0)) &&
                                                    entry.content.contains("{{${names.second}}}", ignoreCase = true)))
                                    }
                                }.map { it.first }
                                if (missing.isNotEmpty()) {
                                    item(headlineContent = { Text("资料未找到启用的对应注入") },
                                        supportingContent = { Text("${missing.joinToString("、")}已填写，但当前顺序中没有可用的对应插槽或资料宏；请检查预设与请求预览。") },
                                        onClick = { showProfile = true })
                                }
                            }
                            item(headlineContent = { Text("兼容报告") }, onClick = { showReport = !showReport })
                            item(headlineContent = { Text(if (assistantDefaults) "预览助手默认组装（无会话历史）" else "预览模型请求消息") }, supportingContent = { Text(if (assistantDefaults) "仅本地组装默认 RP 消息，不调用模型。开场将在新会话中插入。" else "不调用模型；使用已保存历史，不含尚未发送的输入框草稿。") }, onClick = {
                                if (!busy) scope.launch {
                                    busy = true
                                    errorMessage = null
                                    try {
                                        check(!changingStoryRole || !draft.extensions.mvu.enabled || inheritHistory) {
                                            "预览会回放原故事变量，请先保存并确认继承，或另开存档。"
                                        }
                                        preview = onPreview(draft)
                                    } catch (e: Exception) {
                                        if (e is CancellationException) throw e
                                        errorMessage = e.message ?: "预览失败"
                                    } finally { busy = false }
                                }
                            })
                        }
                    }
                    if (page == 2 && !assistantDefaults) item {
                        CardGroup {
                            formItem {
                                RpWorldEditor(draft, pickWorld, { pickWorld = false },
                                    draft.worldInputWindow(modelContextLength, assistantMaxTokens),
                                    onPageChange = { scope.launch { listState.scrollToItem(0) } }) { draft = draft.copy(world = it) }
                            }
                        }
                    }
                    if (page == 0) draft.card?.let { card ->
                        item {
                            CardGroup {
                                formItem {
                                    Text("角色卡：${card.profile.character} · ${card.version}", style = MaterialTheme.typography.titleSmallEmphasized)
                                    Text("非空开场保存在同一首楼，仅发送选中项。已有剧情不会自动改写。", style = MaterialTheme.typography.bodySmall)
                                    card.warnings.filter {
                                        it.startsWith("依赖缺失") && !it.startsWith("依赖缺失：角色 system_prompt / post_history_instructions 覆盖语义尚未实现")
                                    }.forEach { Text(it, color = MaterialTheme.colorScheme.error) }
                                    if (card.systemPrompt.isNotBlank()) {
                                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                            Column(Modifier.weight(1f)) {
                                                Text("使用角色系统提示")
                                                Text("覆盖启用的 system main 插槽；若不存在则追加在历史前。默认关闭。", style = MaterialTheme.typography.bodySmall)
                                            }
                                            Switch(draft.useCardSystemPrompt, onCheckedChange = { draft = draft.copy(useCardSystemPrompt = it) })
                                        }
                                    }
                                    if (card.postHistoryInstructions.isNotBlank()) {
                                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                            Column(Modifier.weight(1f)) {
                                                Text("使用角色后置指令")
                                                Text("覆盖启用的 system 后置插槽；若不存在则追加在历史后。默认关闭。", style = MaterialTheme.typography.bodySmall)
                                            }
                                            Switch(draft.useCardPostHistoryInstructions, onCheckedChange = { draft = draft.copy(useCardPostHistoryInstructions = it) })
                                        }
                                    }
                                    if (card.systemPrompt.isNotBlank() || card.postHistoryInstructions.isNotBlank()) {
                                        Text("{{original}} 引用对应插槽的预设正文。没有正文时按空值处理。请在请求预览核对来源、角色与位置。关闭或不兼容的插槽不会被绕过。换卡需重新确认。", style = MaterialTheme.typography.bodySmall)
                                    }
                                    val openings = draft.openingMessages()
                                    if (openings.isNotEmpty()) {
                                        var chooseOpening by remember(card) { mutableStateOf(false) }
                                        Box {
                                            TextButton(onClick = { chooseOpening = true }, enabled = !busy) {
                                                Text(if (draft.openingIndex == 0) "主开场 · 选择" else "备选 ${draft.openingIndex} · 选择")
                                            }
                                            DropdownMenu(expanded = chooseOpening, onDismissRequest = { chooseOpening = false }) {
                                                openings.forEachIndexed { index, _ ->
                                                    DropdownMenuItem(text = { Text(if (index == 0) "主开场" else "备选 $index") },
                                                        onClick = { draft = draft.copy(openingIndex = index); chooseOpening = false })
                                                }
                                            }
                                        }
                                        Text(openings.getOrNull(draft.openingIndex).orEmpty().take(4000).ifBlank { "（空开场）" })
                                    }
                                }
                            }
                        }
                    }
                    if (page == 0 && showProfile) item {
                        CardGroup {
                            formItem {
                                val p = draft.profile
                                if (p != initial.profile || draft.card != initial.card) {
                                    Text(if (assistantDefaults) "保存只影响以后新建的会话。" else "保存只影响此会话后续生成。取消可保留原快照，已有楼层、其他分支不变。")
                                    val old = initial.profile
                                    SelectionContainer {
                                        Text("保存前 · ${old.character} / ${old.user}\n描述：${old.description}\n性格：${old.personality}\n场景：${old.scenario}\n身份：${old.persona}", style = MaterialTheme.typography.bodySmall)
                                    }
                                    TextButton(onClick = { draft = draft.restoreRole(initial) }) { Text("恢复原角色和身份") }
                                    Text("待保存的资料")
                                }
                                RpField("用户名称 · {{user}}", p.user) { draft = draft.copy(profile = p.copy(user = it)) }
                                RpField("角色名称 · {{char}}", p.character) { draft = draft.copy(profile = p.copy(character = it)) }
                                RpField("角色描述 · {{description}}", p.description) { draft = draft.copy(profile = p.copy(description = it)) }
                                RpField("性格 · {{personality}}", p.personality) { draft = draft.copy(profile = p.copy(personality = it)) }
                                RpField("场景 · {{scenario}}", p.scenario) { draft = draft.copy(profile = p.copy(scenario = it)) }
                                RpField("用户身份 · {{persona}}", p.persona) { draft = draft.copy(profile = p.copy(persona = it)) }
                            }
                        }
                    }
                    if (page == 0 && showReport) item {
                        val warnings = preset?.let {
                            it.currentImportWarnings() + RpAssembler.diagnostics(it) +
                                (if (order != null) RpAssembler.compatibilityReportWarnings(draft.copy(enabled = true),
                                    worldContextTokens = draft.copy(enabled = true).worldInputWindow(modelContextLength, assistantMaxTokens)) else emptyList())
                        }.orEmpty().distinct()
                        SelectionContainer {
                            Text((listOf(
                                "支持相对排序、system/user/assistant、基础资料宏。按连续正文深度注入，按 injection_order 升序，同序按 assistant/user/system 分组。",
                                "示例通过 dialogueExamples 系统资料槽发送；世界书单独绑定，未支持的位置和触发器跳过并报告。角色系统/后置指令需单独启用，角色深度注保留但不应用。",
                                "正则需在扩展页确认。世界书递归次数可调。任意脚本及部分高级宏未支持；依赖缺失表示该卡尚不可按原设计游玩。",
                                "RP 跳过普通提示词注入、模板、OCR、时间/工作区提醒及助手正则；保留本地文档转换。历史宏仅取本支正文，未知宏原样可见。",
                                "源配置只作数据保留；密钥字段过滤，不执行脚本、不更换 API。",
                            ) + warnings).joinToString("\n\n"), style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    if (page == 1 && preset != null) item {
                        CardGroup {
                            item(
                                headlineContent = { Text("当前预设", style = MaterialTheme.typography.titleMediumEmphasized) },
                                supportingContent = {
                                    Text(if (order == null) "请先选择一套顺序"
                                        else "已启用 ${rows.count { it.enabled }} / ${rows.size} 条 · 长按左侧排序，点名称编辑")
                                },
                                trailingContent = {
                                    TextButton(enabled = !busy, onClick = { launcher.launch(arrayOf("*/*")) }) { Text("导入") }
                                },
                            )
                            item(headlineContent = { Text("使用基础角色预设") },
                                supportingContent = { Text("清除预设美化、宏绑定和采样授权，保留角色卡与人工规则。") },
                                onClick = { if (!busy) draft = draft.replacePreset(basicRpPreset(), includeBeauty = false) })
                            if (preset.orders.size > 1) formItem(headlineContent = { Text("预设顺序") }) {
                                var chooseOrder by remember(preset.orders) { mutableStateOf(false) }
                                Box {
                                    TextButton(onClick = { chooseOrder = true }, enabled = !busy) {
                                        Text(preset.selectedOrder ?: "选择顺序", maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                    DropdownMenu(expanded = chooseOrder, onDismissRequest = { chooseOrder = false }) {
                                        preset.orders.forEach { candidate ->
                                            DropdownMenuItem(text = { Text(candidate.id, maxLines = 1, overflow = TextOverflow.Ellipsis) }, onClick = {
                                                draft = draft.copy(preset = preset.copy(selectedOrder = candidate.id))
                                                chooseOrder = false
                                            })
                                        }
                                    }
                                }
                            }
                        }
                    }
                    if ((page == 0 || page == 1) && !assistantDefaults) item {
                        RpContextBudgetSummary(
                            measuredTokens = budgetMeasuredTokens,
                            budgetOverride = draft.requestBudgetOverride,
                            globalBudget = globalRequestBudget,
                            enabled = !busy,
                            onClick = { showBudget = true },
                        )
                    }
                    if (page == 1 && preset != null) item {
                        Spacer(Modifier.height(10.dp))
                        Text("提示词编排", modifier = Modifier.padding(horizontal = 4.dp),
                            style = MaterialTheme.typography.titleSmallEmphasized, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (page == 1 && order != null) {
                        itemsIndexed(rows, key = { _, ref -> ref.identifier }) { index, ref ->
                            val entry = entries[ref.identifier]
                            ReorderableItem(state = drag, key = ref.identifier) { dragging ->
                                Surface(
                                    color = when {
                                        dragging -> MaterialTheme.colorScheme.secondaryContainer
                                        ref.enabled -> MaterialTheme.colorScheme.surfaceContainerHigh
                                        else -> MaterialTheme.colorScheme.surfaceContainerLow
                                    },
                                    contentColor = when {
                                        dragging -> MaterialTheme.colorScheme.onSecondaryContainer
                                        ref.enabled -> MaterialTheme.colorScheme.onSurface
                                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                    shape = MaterialTheme.shapes.medium,
                                ) {
                                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                        Box(Modifier.size(48.dp).then(longPressReorder(dragging)).semantics {
                                            customActions = buildList {
                                                if (index > 0) add(CustomAccessibilityAction("上移") { move(index, index - 1); true })
                                                if (index < rows.lastIndex) add(CustomAccessibilityAction("下移") { move(index, index + 1); true })
                                            }
                                        }, contentAlignment = Alignment.Center) {
                                            Icon(HugeIcons.Menu03, "长按排序", Modifier.size(18.dp))
                                        }
                                        Box(Modifier.weight(1f).heightIn(min = 48.dp).clickable(enabled = entry != null) { editing = entry },
                                            contentAlignment = Alignment.CenterStart) {
                                            Text(entry?.name ?: ref.identifier, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                                style = MaterialTheme.typography.bodyMedium)
                                        }
                                        Switch(checked = ref.enabled, enabled = entry != null, onCheckedChange = { enabled ->
                                            changeOrder(rows.map { if (it.identifier == ref.identifier) it.copy(enabled = enabled) else it })
                                        })
                                        IconButton(enabled = entry != null, onClick = { editing = entry }) {
                                            Icon(HugeIcons.PencilEdit01, "编辑", Modifier.size(18.dp))
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                }
            }
        }
    }
    if (showBudget && !assistantDefaults) RpContextBudgetDialog(
        measuredTokens = budgetMeasuredTokens,
        budgetOverride = draft.requestBudgetOverride,
        strictOverride = draft.requestBudgetStrictOverride,
        globalBudget = globalRequestBudget,
        globalStrict = globalRequestBudgetStrict,
        onBudgetChange = { draft = draft.copy(requestBudgetOverride = it) },
        onStrictChange = { draft = draft.copy(requestBudgetStrictOverride = it) },
        onDismiss = { showBudget = false },
    )
    if (showErrorDetails && errorMessage != null) AlertDialog(
        onDismissRequest = { showErrorDetails = false },
        title = { Text("操作未完成") },
        text = { Text(errorMessage.orEmpty(), Modifier.verticalScroll(rememberScrollState())) },
        confirmButton = { TextButton(onClick = { showErrorDetails = false; errorMessage = null }) { Text("关闭") } },
    )
    pendingPreset?.let { review ->
        val (value, report) = review.value
        val before = review.snapshot
        val hasBeautyAttachment = report.attachments.any { it.kind == RpImportPreflight.Kind.REGEX }
        var includeBeauty by remember(review) { mutableStateOf(true) }
        AlertDialog(
            onDismissRequest = { review.cancel(); pendingPreset = null },
            title = { Text("预设导入检查") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    if (hasBeautyAttachment) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Switch(checked = includeBeauty, onCheckedChange = { includeBeauty = it })
                            Text("同时应用预设自带美化", Modifier.padding(start = 8.dp))
                        }
                        Text("只补入安全的静态 HTML/CSS 显示规则，保留原有规则及开关；不导入请求过滤、脚本或联网权限。", style = MaterialTheme.typography.bodySmall)
                    }
                    Text(report.describe())
                    Text("预设条目 ${value.entries.size}；顺序方案 ${value.orders.size}。确认后点保存生效。")
                    Text("新预设的互动权限、采样参数及扩展绑定需重新确认。")
                    val warnings = value.importWarnings
                    if (warnings.isNotEmpty()) {
                        Text("兼容提示 ${warnings.size} 条", style = MaterialTheme.typography.titleSmall)
                        // Never measure a concatenated tens-of-thousands-character Text in a dialog.
                        // Render a bounded initial summary; the preset's report retains all entries.
                        warnings.take(20).forEach { warning ->
                            Text(warning.take(320), style = MaterialTheme.typography.bodySmall)
                        }
                        if (warnings.size > 20) Text("其余 ${warnings.size - 20} 条可在导入后的兼容报告中查看。",
                            style = MaterialTheme.typography.bodySmall)
                    }
                }
            },
            confirmButton = { TextButton(onClick = {
                if (pendingPreset === review) {
                    pendingPreset = null
                    if (review.consume(draft) == null) errorMessage = "草稿已改变，请重新选择预设"
                    else {
                        if (hasBeautyAttachment && includeBeauty) {
                            busy = true
                            scope.launch {
                                try {
                                    val next = withContext(Dispatchers.Default) { before.replacePreset(value, true) }
                                    if (draft == before) {
                                        draft = next
                                        page = 1
                                    } else errorMessage = "草稿已改变，请重试导入"
                                } catch (e: CancellationException) { throw e }
                                catch (e: Exception) { errorMessage = e.message ?: "预设导入失败" }
                                finally { busy = false }
                            }
                        } else { draft = before.replacePreset(value, false); page = 1 }
                    }
                }
            }) { Text(if (hasBeautyAttachment && includeBeauty) "导入预设和美化" else "导入预设") } },
            dismissButton = { TextButton(onClick = { review.cancel(); pendingPreset = null }) { Text("取消") } },
        )
    }
    if (discard) AlertDialog(onDismissRequest = { discard = false }, title = { Text("有未保存的修改") },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("放弃") }
            TextButton(enabled = !busy && !generating && (!draft.enabled || order != null), onClick = ::requestSave) { Text("保存") }
        },
        dismissButton = { TextButton(onClick = { discard = false }) { Text("继续编辑") } })
    if (confirmStory) AlertDialog(
        onDismissRequest = { confirmStory = false; inheritHistory = false },
        title = { Text("当前对话已有剧情") },
        text = { Column(Modifier.verticalScroll(rememberScrollState())) {
            Text("更新保留已有剧情，未编辑的独立首楼可能随选择更新。另开存档从所选开场开始。")
            if (changingStoryRole) {
                Text("继续原故事会保留旧角色的楼层变量，启用 MVU 时会回放。不同意继承请另开存档或取消。")
                Text("同意继承原故事变量")
                Switch(checked = inheritHistory, onCheckedChange = { inheritHistory = it })
            }
        } },
        confirmButton = {
            TextButton(enabled = !changingStoryRole || inheritHistory, onClick = { save(false) }) { Text("更新当前会话") }
        },
        dismissButton = {
            TextButton(onClick = { confirmStory = false; inheritHistory = false }) { Text("取消") }
            if (onNewStory != null && draft.enabled && draft.card != null) {
                TextButton(onClick = { save(true) }) { Text("另开存档") }
            }
        },
    )
    cardChoice?.let { choice ->
        val before = choice.snapshot
        var keepWorld by remember(choice) { mutableStateOf(false) }
        var keepMvu by remember(choice) { mutableStateOf(false) }
        fun cancel() { choice.cancel(); cardChoice = null }
        AlertDialog(
            onDismissRequest = ::cancel,
            title = { Text("换卡时保留哪些设置？") },
            text = { Column(Modifier.verticalScroll(rememberScrollState())) {
                before.world?.let { book ->
                    when (book.cardBound) {
                        true -> Text("解绑原卡内嵌世界书，原卡内容不变。")
                        false -> Text("继续使用手动绑定的通用世界书。")
                        null -> {
                            Text("旧世界书来源不明，默认解绑。保留为通用世界书？")
                            Text(book.source, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Switch(checked = keepWorld, onCheckedChange = { keepWorld = it })
                        }
                    }
                }
                if (before.extensions.mvu != RpMvuOptions()) {
                    Text("沿用原 MVU 开关、初始值与约束")
                    Switch(checked = keepMvu, onCheckedChange = { keepMvu = it })
                }
            } },
            confirmButton = { TextButton(onClick = {
                if (cardChoice === choice) {
                    cardChoice = null
                    val card = choice.consume(draft)
                    if (card == null) errorMessage = "草稿已改变，请重新选择角色卡"
                    else draft = before.withCard(card, keepWorld, keepMvu)
                }
            }) { Text("确认换卡") } },
            dismissButton = { TextButton(onClick = ::cancel) { Text("取消") } },
        )
    }
    if (showRoleCardPreview) draft.card?.let { card ->
        AlertDialog(onDismissRequest = { showRoleCardPreview = false },
            title = { Text(card.profile.character.ifBlank { "角色卡内容" }, maxLines = 2, overflow = TextOverflow.Ellipsis) },
            text = { Column(Modifier.verticalScroll(rememberScrollState())) {
                Text("角色卡原始资料，仅查看，不组装模型请求或执行脚本。", style = MaterialTheme.typography.bodySmall)
                RpCardContentPreview(card)
            } },
            confirmButton = { TextButton(onClick = { showRoleCardPreview = false }) { Text("完成") } })
    }
    if (showCardLibrary) {
        val basis = remember { draft }
        RpCardLibraryDialog(
            onClose = { showCardLibrary = false },
            applyLabel = if (assistantDefaults) "绑定助手默认 RP 草稿" else "绑定当前对话草稿",
            onImportSingle = {
                showCardLibrary = false
                cardLauncher.launch(arrayOf("*/*"))
            },
            onImportDocument = { showCardLibrary = false; showRoleDocument = true },
        ) { card ->
            if (draft == basis) {
                selectCard(card)
                page = 0
                showProfile = true
                showReport = false
            } else errorMessage = "草稿已改变，请重新选择角色卡"
            showCardLibrary = false
        }
    }
    if (showRoleDocument) {
        val basis = remember { draft }
        AlertDialog(onDismissRequest = { showRoleDocument = false }, title = { Text("从文档导入角色描述") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("仅更新当前 RP 草稿的角色描述，不作为角色卡入库。确认导入后仍需保存当前 RP 草稿。")
                    DocumentImport(basis.profile.description, role = true, enabled = !busy) { result ->
                        if (draft == basis) {
                            draft = draft.withDocumentDescription(result)
                            page = 0
                            showProfile = true
                        } else errorMessage = "草稿已改变，请重新导入文档"
                        showRoleDocument = false
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showRoleDocument = false }) { Text("返回") } })
    }
    pendingCard?.let { review ->
        val (card, report) = review.value
        AlertDialog(
            onDismissRequest = { review.cancel(); pendingCard = null },
            title = { Text("导入预览 · ${card.profile.character}") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(report.describe())
                    if (!assistantDefaults && card.embeddedBook != null) Text("含世界书。导入后点击「读取卡内世界书」单独确认。")
                    draft.world?.let { Text("当前世界书 ${it.source}，换卡时确认绑定。") }
                    Text("版本 ${card.version}；确认只更新草稿，顶部保存后生效。保留现有预设与 RP 启用状态；如需开启 RP，请使用顶部开关。")
                    Text("描述：${card.profile.description.take(3000)}")
                    Text("性格：${card.profile.personality.take(2000)}")
                    Text("场景：${card.profile.scenario.take(2000)}")
                    Text("用户身份：${card.profile.persona.take(1000)}")
                    Text("主开场：${card.firstMessage.take(2000)}")
                    Text("备选开场 ${card.alternateGreetings.size} 条；示例：${card.examples.take(2000)}")
                    Text("长文本预览截取，保存的源 JSON 与字段不截断。")
                    Text(card.warnings.joinToString("\n\n"), color = MaterialTheme.colorScheme.error)
                }
            },
            confirmButton = { TextButton(onClick = {
                if (pendingCard === review) {
                    pendingCard = null
                    if (review.consume(draft) == null) errorMessage = "草稿已改变，请重新选择角色卡"
                    else {
                        selectCard(card)
                        page = 0
                        showReport = false
                        showProfile = false
                    }
                }
            }) { Text("确认导入草稿") } },
            dismissButton = { TextButton(onClick = { review.cancel(); pendingCard = null }) { Text("取消") } },
        )
    }
    if (showMigration) {
        AlertDialog(
            onDismissRequest = { showMigration = false },
            title = { Text("迁移助手人设到当前 RP 会话") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("仅复制提示词，不读取记忆、工具或全局身份。请删去不适用于角色的内容；未知宏会保留并报告。")
                    if (draft.profile.description.isNotBlank()) Text("已有角色描述：只能追加或取消，不会覆盖原文。")
                    OutlinedTextField(value = migrationText, onValueChange = { migrationText = it }, label = { Text("待迁移内容（可编辑）") }, modifier = Modifier.fillMaxWidth())
                    Text("确认仅更新草稿；还需在主设置页面点击保存。")
                }
            },
            confirmButton = {
                TextButton(enabled = migrationText.isNotBlank(), onClick = {
                    val old = draft.profile.description
                    val text = migrationText.trim()
                    if (old.isNotBlank() && old.contains(text)) errorMessage = "角色描述已包含这些内容，未重复追加"
                    else {
                        draft = draft.copy(profile = draft.profile.copy(description = if (old.isBlank()) text else old + "\n\n" + text))
                        errorMessage = null
                        showProfile = true
                    }
                    showMigration = false
                }) { Text(if (draft.profile.description.isBlank()) "复制到角色描述" else "追加到角色描述") }
            },
            dismissButton = { TextButton(onClick = { showMigration = false }) { Text("取消") } },
        )
    }
    editing?.let { entry ->
        RpEntryDialog(entry, onDismiss = { editing = null }) { updated ->
            draft = draft.copy(preset = draft.preset?.let { current ->
                current.copy(entries = current.entries.map { if (it.identifier == updated.identifier) updated else it })
            })
            editing = null
        }
    }
    preview?.let { result ->
        val messages = result.messages
        Dialog(onDismissRequest = { preview = null }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
            Surface(Modifier.fillMaxWidth(0.96f).fillMaxHeight(0.9f), shape = MaterialTheme.shapes.extraLarge) {
                Column(Modifier.padding(16.dp)) {
                    Text("请求消息预览 · ${messages.size} 条", style = MaterialTheme.typography.titleMediumEmphasized)
                    TextButton(onClick = { preview = null }) { Text("关闭") }
                    LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        result.projection?.let { note -> item { Text(note, style = MaterialTheme.typography.bodySmall) } }
                        item { Text("只取本支有效历史，未选开场、其他候选和分支均排除。场外作者笔记不发送，不猜测正文中的心理活动。", style = MaterialTheme.typography.bodySmall) }
                        itemsIndexed(messages) { index, message ->
                            Text(result.sources.getOrNull(index).orEmpty(), color = MaterialTheme.colorScheme.primary)
                            SelectionContainer { Text("${index + 1}. ${message.role}\n${message.toText()}\n[内容部件：${message.parts.size}；工具：${message.getTools().size}]，非文本部件保留") }
                        }
                        if (result.warnings.isNotEmpty()) {
                            item { Text("未注入与兼容说明", style = MaterialTheme.typography.titleSmallEmphasized) }
                            itemsIndexed(result.warnings) { _, reason -> Text(reason, style = MaterialTheme.typography.bodySmall) }
                        }
                    }
                }
            }
        }
    }
}

internal fun RpConfig.withDocumentDescription(value: String) =
    copy(profile = profile.copy(description = value))

@Composable
private fun RpField(label: String, value: String, onChange: (String) -> Unit) {
    OutlinedTextField(value = value, onValueChange = onChange, label = { Text(label) },
        modifier = Modifier.fillMaxWidth(), maxLines = 8)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RpEntryDialog(entry: RpEntry, onDismiss: () -> Unit, onSave: (RpEntry) -> Unit) {
    var edit by remember(entry) { mutableStateOf(entry) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("编辑条目") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                RpField("名称", edit.name) { edit = edit.copy(name = it) }
                Text("${edit.identifier} · ${if (edit.marker) "插槽正文由资料提供" else "正文"}")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("system", "user", "assistant").forEach { role ->
                        FilterChip(selected = edit.role == role, onClick = { edit = edit.copy(role = role) }, label = { Text(role) })
                    }
                }
                if (!edit.marker) DocumentImport(edit.content) { edit = edit.copy(content = it) }
                if (!edit.marker) RpField("内容", edit.content) { edit = edit.copy(content = it) }
                Text("位置=${edit.position} · depth=${edit.depth} · order=${edit.injectionOrder}；导入值保留。其他深度/触发器不执行。")
            }
        },
        confirmButton = { TextButton(onClick = { onSave(edit) }) { Text("完成") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}
