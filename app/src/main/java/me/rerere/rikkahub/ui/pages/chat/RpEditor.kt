package me.rerere.rikkahub.ui.pages.chat

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.rerere.rikkahub.data.rp.embeddedBook
import me.rerere.rikkahub.data.rp.RpCardImporter
import me.rerere.rikkahub.data.rp.RpCharacterCard
import me.rerere.rikkahub.data.rp.basicRpPreset
import me.rerere.rikkahub.data.rp.withCard
import me.rerere.rikkahub.data.rp.openingMessages
import me.rerere.rikkahub.data.rp.RpAssembler
import me.rerere.rikkahub.data.rp.RpConfig
import me.rerere.rikkahub.data.rp.RpEntry
import me.rerere.rikkahub.data.rp.RpImporter
import me.rerere.rikkahub.data.rp.RpOrderItem
import me.rerere.rikkahub.data.rp.TavernRuntimeState
import me.rerere.rikkahub.ui.components.ui.CardGroup
import me.rerere.rikkahub.ui.theme.readingBackdrop
import me.rerere.rikkahub.ui.theme.readingPageContainer
import java.io.ByteArrayOutputStream

@OptIn(ExperimentalLayoutApi::class)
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
) {
    val initial = config.copy(preset = config.preset ?: basicRpPreset(), profile = config.profile.copy(
        user = config.profile.user.ifBlank { defaultUser },
        character = config.profile.character.ifBlank { defaultCharacter },
    ))
    var pickWorld by remember { mutableStateOf(false) }
    var pickExtensions by remember { mutableStateOf(false) }
    var reviewPreset by remember { mutableStateOf(false) }
    var page by remember { mutableStateOf(1) }
    var importing by remember { mutableStateOf(false) }
    var discard by remember { mutableStateOf(false) }
    var confirmStory by remember { mutableStateOf(false) }
    var draft by remember { mutableStateOf(initial) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var showReport by remember { mutableStateOf(false) }
    var showProfile by remember { mutableStateOf(false) }
    var showMigration by remember { mutableStateOf(false) }
    var migrationText by remember { mutableStateOf("") }
    var pendingCard by remember { mutableStateOf<RpCharacterCard?>(null) }
    var editing by remember { mutableStateOf<RpEntry?>(null) }
    var preview by remember { mutableStateOf<RpAssembler.Result?>(null) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            busy = true
            errorMessage = null
            try {
                val preset = withContext(Dispatchers.IO) {
                    val text = context.contentResolver.openInputStream(uri)?.use { stream ->
                        val output = ByteArrayOutputStream()
                        val buffer = ByteArray(8192)
                        while (true) {
                            val read = stream.read(buffer)
                            if (read < 0) break
                            require(output.size() + read <= RpImporter.MAX_BYTES) { "预设不能超过 2 MiB" }
                            output.write(buffer, 0, read)
                        }
                        output.toByteArray().decodeToString(throwOnInvalidSequence = true)
                    } ?: error("无法读取文件")
                    RpImporter.importPreset(text)
                }
                draft = draft.copy(enabled = draft.enabled && preset.selectedOrder != null, preset = preset,
                    extensions = draft.extensions.copy(rules = emptyList(), rulesEnabled = false, visualRulesEnabled = true, ruleImportIssues = emptyList(), choicesEnabled = false, interactiveHtml = false, presetSampling = false, bindings = emptyMap()))
                val ext = preset.source["extensions"] as? kotlinx.serialization.json.JsonObject
                reviewPreset = (ext?.get("regex_scripts") ?: preset.source["regex_scripts"]) is kotlinx.serialization.json.JsonArray
                page = if (reviewPreset) 4 else 1
                errorMessage = null
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                errorMessage = e.message ?: "导入失败"
            } finally { busy = false }
        }
    }
    val cardLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            busy = true
            errorMessage = null
            try {
                pendingCard = withContext(Dispatchers.IO) {
                    context.contentResolver.openInputStream(uri)?.use {
                        RpCardImporter.importCard(RpCardImporter.readBounded(it))
                    } ?: error("无法读取角色卡")
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                errorMessage = e.message ?: "角色卡导入失败"
            } finally { busy = false }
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
        if (busy || generating) return
        confirmStory = false
        busy = true
        scope.launch {
            try {
                if (newStory) checkNotNull(onNewStory)(draft.copy(extensions = draft.extensions.copy(
                    tavernScripts = draft.extensions.tavernScripts.map { it.copy(enabled = false) },
                    tavernRuntimeState = TavernRuntimeState(), tavernCheckpoints = emptyList(),
                ))) else if (assistantDefaults) onSave(draft.copy(extensions = draft.extensions.copy(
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
        if (onNewStory != null && draft.enabled && draft.card != null &&
            (initial.card != draft.card || initial.openingIndex != draft.openingIndex)
        ) confirmStory = true else save(false)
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
                    Text(if (assistantDefaults) "助手默认 RP" else "RP 设置", Modifier.weight(1f),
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
                            DropdownMenuItem(text = { Text("预设 JSON") }, onClick = {
                                importing = false
                                launcher.launch(arrayOf("application/json", "text/*"))
                            })
                            DropdownMenuItem(text = { Text("角色卡 PNG / JSON") },
                                leadingIcon = { AutoAIIcon(name = "tavern") }, onClick = {
                                    importing = false
                                    cardLauncher.launch(arrayOf("application/json", "text/*", "image/png"))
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
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    listOf("角色", "预设", "世界书", "扩展", "美化").forEachIndexed { index, label ->
                        if (!assistantDefaults || index != 2) {
                            Surface(
                                onClick = { page = index }, modifier = Modifier.weight(1f),
                                shape = MaterialTheme.shapes.medium,
                                color = if (page == index) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerLow,
                                contentColor = if (page == index) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                            ) {
                                Box(Modifier.heightIn(min = 48.dp), contentAlignment = Alignment.Center) {
                                    Text(label, style = MaterialTheme.typography.labelLarge)
                                }
                            }
                        }
                    }
                }
                if (generating) Text("生成中无法保存 RP 设置，请先停止生成。", color = MaterialTheme.colorScheme.error)
                errorMessage?.let { msg ->
                    TextButton(onClick = { errorMessage = null }) { Text(msg, maxLines = 2, overflow = TextOverflow.Ellipsis) }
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
                    if (page == 3 || page == 4) item {
                        if (!draft.enabled) {
                            TextButton(enabled = order != null, onClick = { draft = draft.copy(enabled = true) }) {
                                Text(if (order == null) "请先在预设页选择顺序" else "RP 未开启 · 点此启用")
                            }
                        }
                        RpExtensionPanel(draft, reviewPreset, { reviewPreset = false }, pickExtensions, { pickExtensions = false }, allowTavernScripts = !assistantDefaults, beautyOnly = page == 4) { draft = draft.copy(extensions = it) }
                    }
                    if (page == 0) item {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(draft.card?.profile?.character ?: "角色资料", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                            IconButton(enabled = !busy, onClick = {
                                cardLauncher.launch(arrayOf("application/json", "text/*", "image/png"))
                            }, modifier = Modifier.semantics { contentDescription = "导入酒馆角色卡" }) {
                                AutoAIIcon(name = "tavern")
                            }
                            IconButton(onClick = { showProfile = !showProfile }) { Icon(HugeIcons.PencilEdit01, "编辑角色") }
                        }
                    }
                    if (page == 0 && !assistantDefaults) item {
                        CardGroup(title = { Text("RP 上下文预算调试") }) {
                            item(headlineContent = { Text("当前会话预算") }, supportingContent = {
                                Text(if (draft.requestBudgetOverride == null) "继承全局偏好" else if (draft.requestBudgetOverride == 0) "本会话关闭预算提醒" else "${draft.requestBudgetOverride} tokens")
                            })
                            formItem {
                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                TextButton(onClick = { draft = draft.copy(requestBudgetOverride = null) }) { Text("继承") }
                                TextButton(onClick = { draft = draft.copy(requestBudgetOverride = 0) }) { Text("关闭") }
                                TextButton(onClick = { draft = draft.copy(requestBudgetOverride = draft.requestBudgetOverride?.takeIf { it > 0 } ?: 128000) }) { Text("自定义") }
                            }
                            Text(when (draft.requestBudgetStrictOverride) {
                                true -> "严格审批：超个人预算时暂停"
                                false -> "普通提醒：不暂停发送"
                                null -> "审批方式继承全局"
                            })
                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                TextButton(onClick = { draft = draft.copy(requestBudgetStrictOverride = null) }) { Text("继承") }
                                TextButton(onClick = { draft = draft.copy(requestBudgetStrictOverride = false) }) { Text("仅提醒") }
                                TextButton(onClick = { draft = draft.copy(requestBudgetStrictOverride = true) }) { Text("严格审批") }
                            }
                            if ((draft.requestBudgetOverride ?: 0) > 0) {
                                me.rerere.ui.components.OutlinedNumberInput(
                                    value = draft.requestBudgetOverride ?: 128000, onValueChange = { draft = draft.copy(requestBudgetOverride = it.coerceAtLeast(1)) }, modifier = Modifier.fillMaxWidth())
                            }
                            }
                        }
                    }
                    if (page == 0) item {
                        CardGroup {
                            item(
                                headlineContent = { Text("启用 RP") },
                                supportingContent = { Text("隔离普通身份、记忆、Dreaming、搜索及工具；保留本轮输入和有效历史/摘要。") },
                                onClick = { if (order != null) draft = draft.copy(enabled = !draft.enabled) },
                                trailingContent = { Switch(checked = draft.enabled, enabled = order != null, onCheckedChange = { draft = draft.copy(enabled = it) }) },
                            )
                            item(headlineContent = { Text("使用基础角色预设") },
                                supportingContent = { Text("替换当前预设草稿；启用人设、性格、场景、用户身份、示例和历史插槽，角色卡不变。") },
                                onClick = { draft = draft.copy(preset = basicRpPreset()) })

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
                                    try { preview = onPreview(draft) } catch (e: Exception) {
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
                                RpWorldEditor(draft, pickWorld, { pickWorld = false }) { draft = draft.copy(world = it) }
                            }
                        }
                    }
                    if (page == 0) draft.card?.let { card ->
                        item {
                            CardGroup {
                                formItem {
                                    Text("角色卡：${card.profile.character} · ${card.version}", style = MaterialTheme.typography.titleSmallEmphasized)
                                    Text("非空开场保存在同一首楼，仅发送选中项。已有剧情不会自动改写。", style = MaterialTheme.typography.bodySmall)
                                    card.warnings.filter { it.startsWith("依赖缺失") }.forEach { Text(it, color = MaterialTheme.colorScheme.error) }
                                    draft.openingMessages().forEachIndexed { index, opening ->
                                        FilterChip(selected = draft.openingIndex == index,
                                            onClick = { draft = draft.copy(openingIndex = index) },
                                            label = { Text(if (index == 0) "主开场" else "备选 $index") })
                                        if (draft.openingIndex == index) Text(opening.take(4000).ifBlank { "（空开场）" })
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
                                    TextButton(onClick = { draft = draft.copy(profile = initial.profile, card = initial.card, openingIndex = initial.openingIndex) }) { Text("恢复原角色和身份") }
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
                            it.importWarnings + RpAssembler.diagnostics(it) +
                                (if (order != null) RpAssembler.assemble(draft.copy(enabled = true), emptyList()).warnings else emptyList())
                        }.orEmpty().distinct()
                        SelectionContainer {
                            Text((listOf(
                                "支持相对排序、system/user/assistant、基础资料宏。按连续正文深度注入，按 injection_order 升序，同序按 assistant/user/system 分组。",
                                "示例通过 dialogueExamples 系统资料槽发送；静态世界书单独绑定，其他深度、触发器跳过并报告。角色覆盖指令和深度注保留但不应用。",
                                "正则需在扩展页确认。递归世界书、任意脚本及部分高级宏未支持；依赖缺失表示该卡尚不可按原设计游玩。",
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
                                    TextButton(enabled = !busy, onClick = { launcher.launch(arrayOf("application/json", "text/*")) }) { Text("导入") }
                                },
                            )
                            item(
                                headlineContent = { Text("启用 RP") },
                                supportingContent = { Text("仅影响当前会话或新建会话的 RP 配置；不更改原模型与角色卡。") },
                                trailingContent = {
                                    Switch(checked = draft.enabled, enabled = order != null && !busy, onCheckedChange = { draft = draft.copy(enabled = it) })
                                },
                            )
                            if (preset.orders.size > 1) formItem(headlineContent = { Text("预设顺序") }) {
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    preset.orders.forEach { candidate ->
                                        FilterChip(selected = candidate.id == preset.selectedOrder, onClick = {
                                            draft = draft.copy(preset = preset.copy(selectedOrder = candidate.id))
                                        }, label = { Text(candidate.id, maxLines = 1, overflow = TextOverflow.Ellipsis) })
                                    }
                                }
                            }
                        }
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
    if (discard) AlertDialog(onDismissRequest = { discard = false }, title = { Text("有未保存的修改") },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("放弃") }
            TextButton(enabled = !busy && !generating && (!draft.enabled || order != null), onClick = ::requestSave) { Text("保存") }
        },
        dismissButton = { TextButton(onClick = { discard = false }) { Text("继续编辑") } })
    if (confirmStory) AlertDialog(onDismissRequest = { confirmStory = false }, title = { Text("当前对话已有剧情") },
        text = { Text("新建对话将使用所选开场。仅更新设置会保留原首楼与后续消息。") },
        confirmButton = { TextButton(onClick = { save(true) }) { Text("用此卡新开对话") } },
        dismissButton = { TextButton(onClick = { save(false) }) { Text("仅更新设置") } })
    pendingCard?.let { card ->
        AlertDialog(
            onDismissRequest = { pendingCard = null },
            title = { Text("导入预览 · ${card.profile.character}") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (!assistantDefaults && card.embeddedBook != null) Text("含世界书。导入后点击「读取卡内世界书」单独确认。")
                    draft.world?.let { Text("换卡后仍保留原世界书 ${it.source}，如不需要请在保存前解绑。") }
                    Text("版本 ${card.version}；确认只更新草稿，顶部保存后生效。确认后在草稿启用 RP（需有可用预设方案），可在角色页关闭。")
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
                draft = draft.withCard(card).copy(enabled = order != null || draft.enabled)
                page = 0
                pendingCard = null
                showReport = false
                showProfile = false
            }) { Text("确认导入草稿") } },
            dismissButton = { TextButton(onClick = { pendingCard = null }) { Text("取消") } },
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
                if (!edit.marker) RpField("内容", edit.content) { edit = edit.copy(content = it) }
                Text("位置=${edit.position} · depth=${edit.depth} · order=${edit.injectionOrder}；导入值保留。其他深度/触发器不执行。")
            }
        },
        confirmButton = { TextButton(onClick = { onSave(edit) }) { Text("完成") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}
